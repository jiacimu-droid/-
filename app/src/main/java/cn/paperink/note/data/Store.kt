package cn.paperink.note.data

import android.content.Context
import androidx.room.withTransaction
import cn.paperink.note.sync.DriveJobs
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.io.File

data class Rows(val pages: List<Page> = emptyList(), val marks: List<Mark> = emptyList())
data class Change(val before: Rows = Rows(), val after: Rows = Rows()) {
    fun reverse() = Change(after, before)
    val weight = (before.marks + after.marks).sumOf { it.points.size + it.holes.size + it.payload.length * 2 + 300 } +
        (before.pages.size + after.pages.size) * 256
    fun books() = (before.pages + after.pages).map { it.book }
    fun changedPages() = (before.marks + after.marks).map { it.page }.toSet()
}
data class History(val undo: Int = 0, val redo: Int = 0)
fun replaceMarks(old: List<Mark>, new: List<Mark>) = Change(Rows(marks = old), Rows(marks = new))

fun reorder(old: List<Page>, updated: List<Page>): Change {
    val next = updated.mapIndexed { i, page -> page.copy(pos = i) }
    val a = old.associateBy { it.id }
    val b = next.associateBy { it.id }
    return Change(Rows(old.filter { it != b[it.id] }), Rows(next.filter { it != a[it.id] }))
}

class Store(val context: Context, val db: PaperDb) {
    val dao = db.notes()
    val dir = File(context.filesDir, "assets").apply { mkdirs() }
    val prefs = context.getSharedPreferences("note", Context.MODE_PRIVATE)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val history = MutableStateFlow(History())
    val updates = MutableSharedFlow<Change>(extraBufferCapacity = 8)
    private val past = ArrayDeque<Change>()
    private val future = ArrayDeque<Change>()
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            dao.discardArchived()
            if (dao.penCount() == 0) dao.savePens(defaultPens())
            // Only reclaim after a restart, when no undo step or import can reference a detached asset.
            val used = dao.assets().toHashSet()
            val cutoff = now() - 86_400_000L
            dir.listFiles()?.filter { it.lastModified() < cutoff && it.name !in used }?.forEach { it.delete() }
            for (task in queue) {
                try { task() }
                catch (e: Exception) {
                    if (e is CancellationException && !isActive) throw e
                    messages.emit(e.message ?: "操作失败，请检查存储空间")
                }
            }
        }
    }

    fun submit(task: suspend () -> Unit) { queue.trySend(task).getOrThrow() }
    fun notify(message: String) { messages.tryEmit(message) }

    fun pens(list: List<Pen>) = submit {
        require(list.isNotEmpty())
        db.withTransaction {
            dao.clearPens()
            dao.savePens(list.mapIndexed { i, p -> p.copy(pos = i) })
        }
    }

    suspend fun create(entry: Entry, pages: List<Page>) {
        db.withTransaction {
            if (entry.parent != null) require(dao.entry(entry.parent)?.folder == true)
            require(entry.folder || pages.isNotEmpty()) { "文件中没有可用页面" }
            dao.put(entry)
            dao.pages(pages.mapIndexed { i, p -> p.copy(pos = i, book = entry.id) })
        }
        if (!entry.folder && entry.remoteSource == null) DriveJobs.save(context, entry.id)
    }

    fun modify(id: String, update: (Entry) -> Entry) = submit {
        val changed = db.withTransaction {
            val tree = Tree(dao.all())
            val old = tree.byId[id] ?: return@withTransaction emptyList<String>()
            val item = update(old)
            require(item.name.isNotBlank()) { "名称不能为空" }
            if (item.parent != null && item.parent != old.parent) {
                require(tree.byId[item.parent]?.folder == true && tree.visible(item.parent)) { "目标文件夹不存在" }
                require(tree.ancestors(item.parent).none { it.id == id }) { "不能移入自己的子文件夹" }
            }
            dao.put(item)
            if (item.deleted == null && (item.parent != old.parent || old.name != item.name || old.deleted != null)) {
                tree.subtree(id).filter { !it.folder }.map { dao.touch(it.id); dao.dirty(it.id); it.id }
            } else emptyList()
        }
        changed.forEach { DriveJobs.save(context, it) }
    }

    fun purge(id: String) = submit {
        db.withTransaction {
            val tree = Tree(dao.all())
            require(tree.byId[id]?.deleted != null)
            tree.subtree(id).map { it.id }.chunked(500).forEach { dao.purge(it) }
        }
        clearHistoryNow()
    }

    fun clearHistory() = submit { clearHistoryNow() }
    private suspend fun clearHistoryNow() {
        past.clear()
        future.clear()
        history.value = History()
        dao.discardArchived()
    }
    private suspend fun Notes.applyDelta(delta: Change): Set<String> {
        val a = delta.before
        val b = delta.after
        val retainPages = b.pages.mapTo(hashSetOf()) { it.id }
        val retainMarks = b.marks.mapTo(hashSetOf()) { it.id }
        removeMarks(a.marks.filterNot { it.id in retainMarks })
        // Keep removed pages on disk for undo instead of materializing every stroke in memory.
        a.pages.map { it.id }.filterNot { it in retainPages }.chunked(500).forEach { archivePages(it) }
        pages(b.pages)
        marks(b.marks)
        val changed = delta.books().toMutableSet()
        for (id in delta.changedPages()) page(id)?.let { changed.add(it.book) }
        changed.forEach { touch(it); dirty(it) }
        return changed
    }

    private suspend fun commit(direction: Int = 0, block: suspend Notes.() -> Change) {
        val (change, changed) = db.withTransaction {
            val change = dao.block()
            change to dao.applyDelta(change)
        }
        if (change.weight == 0) return
        when (direction) {
            -1 -> future.addLast(past.removeLast())
            1 -> past.addLast(future.removeLast())
            else -> {
                past.addLast(change)
                future.clear()
                while (past.size > 1 && (past.size > 100 || past.sumOf { it.weight.toLong() } > 24L * 1024 * 1024)) past.removeFirst()
            }
        }
        history.value = History(past.size, future.size)
        updates.emit(change)
        changed.forEach { DriveJobs.save(context, it) }
    }

    fun edit(change: Change) = submit { commit { change } }
    fun undo() = submit { if (past.isNotEmpty()) commit(-1) { past.last().reverse() } }
    fun redo() = submit { if (future.isNotEmpty()) commit(1) { future.last() } }
    fun clear(page: Page) = submit { commit { replaceMarks(marks(page.id), emptyList()) } }
    fun paper(book: String, ids: Set<String>?, transform: (Page) -> Page) = submit {
        commit {
            val old = pages(book).filter { ids == null || it.id in ids }
            Change(Rows(old), Rows(old.map(transform)))
        }
    }

    fun insert(book: String, anchor: String, after: Boolean, items: List<Page>) = submit {
        commit {
            val old = pages(book)
            val at = old.indexOfFirst { it.id == anchor }
            require(at >= 0 && items.isNotEmpty()) { "无法插入页面" }
            reorder(old, old.toMutableList().apply { addAll(at + if (after) 1 else 0, items.map { it.copy(book = book) }) })
        }
    }
    fun move(book: String, id: String, target: String) = submit {
        commit {
            val old = pages(book)
            val next = old.toMutableList()
            val from = next.indexOfFirst { it.id == id }
            val to = next.indexOfFirst { it.id == target }
            if (from >= 0 && to >= 0) next.add(to, next.removeAt(from))
            reorder(old, next)
        }
    }
    fun pagesAction(book: String, ids: Set<String>, duplicate: Boolean) = submit {
        commit {
            val old = pages(book)
            val next = old.toMutableList()
            if (duplicate) {
                val copies = old.filter { it.id in ids }.associateWith { it.copy(id = uid()) }
                pages(copies.values.toList())
                copies.forEach { (original, copy) -> duplicateMarks(original.id, copy.id) }
                next.addAll(old.indexOfLast { it.id in ids } + 1, copies.values)
                reorder(old, next)
            } else {
                next.removeAll { it.id in ids }
                require(next.isNotEmpty()) { "请至少保留一页" }
                reorder(old, next)
            }
        }
    }
}
