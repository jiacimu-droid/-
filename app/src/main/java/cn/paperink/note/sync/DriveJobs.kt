package cn.paperink.note.sync

import android.content.Context
import androidx.work.*
import cn.paperink.note.NoteApp
import cn.paperink.note.data.*
import cn.paperink.note.io.Export
import cn.paperink.note.io.Media
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.TimeUnit

object DriveJobs {
    const val ACCOUNT = "driveAccount"
    const val ROOT = "driveRoot"
    const val REPORT = "driveReport"
    private const val TAG = "paper-drive"
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private fun enabled(c: Context) = !c.getSharedPreferences("note", Context.MODE_PRIVATE).getString(ACCOUNT, null).isNullOrBlank()
    fun start(c: Context) {
        if (!enabled(c)) return
        val manager = WorkManager.getInstance(c)
        val job = PeriodicWorkRequestBuilder<DriveWorker>(1, TimeUnit.HOURS).setConstraints(online).addTag(TAG).build()
        manager.enqueueUniquePeriodicWork("$TAG-periodic", ExistingPeriodicWorkPolicy.KEEP, job)
        save(c, "", true)
    }
    fun save(c: Context, book: String, immediate: Boolean = false) {
        if (!enabled(c)) return
        val job = OneTimeWorkRequestBuilder<DriveWorker>().setConstraints(online)
            .setInitialDelay(if (immediate) 0L else 18L, TimeUnit.SECONDS)
            .setInputData(workDataOf("book" to book)).addTag(TAG).build()
        WorkManager.getInstance(c).enqueueUniqueWork("$TAG-save-$book", ExistingWorkPolicy.REPLACE, job)
    }
    fun disconnect(store: Store) {
        store.prefs.edit().remove(ACCOUNT).remove(REPORT).apply()
        WorkManager.getInstance(store.context).cancelAllWorkByTag(TAG)
    }
}

class DriveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        lock.withLock {
            val app = applicationContext as NoteApp
            val prefs = app.store.prefs
            val email = prefs.getString(DriveJobs.ACCOUNT, null) ?: return@withLock Result.success()
            val root = prefs.getString(DriveJobs.ROOT, "PaperInk") ?: "PaperInk"
            try {
                val disk = DriveAuth.disk(app, email)
                val engine = SyncEngine(app.media, disk, email, root)
                engine.run(inputData.getString("book").orEmpty())
                prefs.edit().putString(DriveJobs.REPORT, "上次同步成功 · " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date())).apply()
                Result.success()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                prefs.edit().putString(DriveJobs.REPORT, e.message ?: "同步暂时不可用").apply()
                if (e is AuthRequired || runAttemptCount >= 4) Result.failure() else Result.retry()
            }
        }
    }
    companion object { private val lock = Mutex() }
}

class SyncEngine(private val media: Media, private val disk: CloudDisk, private val email: String, private val path: String) {
    private val store = media.store
    private val dao = store.dao
    suspend fun run(book: String = "") {
        val root = path.split('/').filter { it.isNotBlank() }.fold("root") { parent, name -> disk.folder(parent, name) }
        val written = disk.folder(root, "01_Handwritten")
        val all = dao.all()
        val tree = Tree(all)
        var failure: Exception? = null
        for (entry in all) {
            currentCoroutineContext().ensureActive()
            if (entry.folder || !tree.visible(entry.id) || (book.isNotEmpty() && entry.id != book)) continue
            if (entry.remoteSource != null && entry.rev == 1L) continue
            val account = "$email/$path"
            val state = dao.status(entry.id)?.takeIf { it.account == account } ?: SyncRecord(entry.id, account = account)
            if (state.sent == entry.rev && state.stage == Stage.SYNCED) continue
            val pdf = File.createTempFile("drive", ".pdf", store.context.cacheDir)
            try {
                dao.saveSync(state.copy(stage = Stage.EXPORTING, error = null))
                pdf.outputStream().use { Export(media).pdf(dao.pages(entry.id), it) }
                if (dao.entry(entry.id)?.rev != entry.rev) continue
                val folder = tree.ancestors(entry.parent).fold(written) { parent, f -> disk.folder(parent, f.name) }
                currentCoroutineContext().ensureActive()
                dao.saveSync(state.copy(stage = Stage.UPLOADING, error = null))
                val remote = disk.put(folder, entry, state.remote, pdf)
                val stage = if (dao.entry(entry.id)?.rev == entry.rev) Stage.SYNCED else Stage.DIRTY
                dao.saveSync(SyncRecord(entry.id, entry.rev, remote, stage, account = account))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (dao.entry(entry.id) != null) dao.saveSync(state.copy(
                    stage = if (e is AuthRequired) Stage.AUTH else Stage.RETRY, error = e.message))
                failure = e
            } finally { pdf.delete() }
        }
        if (book.isBlank()) {
            val known = all.mapTo(hashSetOf()) { it.remoteSource to it.sourceVersion }
            for (item in disk.polished(disk.folder(root, "02_Polished"))) {
                currentCoroutineContext().ensureActive()
                if (!known.add(item.id to item.version)) continue
                val file = media.file(uid())
                try {
                    disk.download(item.id, file)
                    val polished = Entry(name = item.name.substringBeforeLast('.').ifBlank { "精排笔记" },
                        remoteSource = item.id, sourceVersion = item.version, unread = true, cover = 2)
                    val pages = media.pdf(file, polished.id)
                    currentCoroutineContext().ensureActive()
                    store.create(polished, pages)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { file.delete(); failure = e }
            }
        }
        failure?.let { throw it }
    }
}
