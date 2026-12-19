package cn.paperink.note.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import cn.paperink.note.*
import cn.paperink.note.data.*
import cn.paperink.note.data.Pattern
import cn.paperink.note.ink.*
import cn.paperink.note.io.Export
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit

@Composable fun Pages(desk: Desk, pane: Pane, close: () -> Unit, show: (Panel) -> Unit) {
    val store = desk.store
    val session = LocalSession.current
    val pages = pane.pages
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = pane.index)
    val read = desk.tool == Tool.READ
    var selected by remember { mutableStateOf(setOf<String>()) }
    var multi by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var outline by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    var point by remember { mutableStateOf(Offset.Zero) }
    var initial by remember { mutableStateOf(Offset.Zero) }
    var scrolled by remember { mutableFloatStateOf(0f) }
    fun jump(index: Int) { pane.go(index); close() }
    fun hit(p: Offset): String? = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }?.key as? String
    fun reset() { dragging = null; target = null; scrolled = 0f }
    LaunchedEffect(dragging) {
        while (dragging != null) {
            val delta = when {
                point.y < 80 -> -16f
                point.y > grid.layoutInfo.viewportEndOffset - 80 -> 16f
                else -> 0f
            }
            if (delta != 0f) {
                scrolled += grid.scrollBy(delta)
                hit(point)?.let { target = it }
            }
            delay(16)
        }
    }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(.94f).fillMaxHeight(.91f), shape = RoundedCornerShape(22.dp), color = Paper) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        Choice("页面  ${pages.size}", !outline, Icons.Outlined.GridView) { outline = false }
                        Choice("目录与书签", outline, Icons.Outlined.Bookmarks) { outline = true }
                        if (!read && !outline) {
                            Choice(if (multi) "结束多选" else "多选", multi) { multi = !multi; selected = emptySet() }
                            Choice("插入", icon = Icons.AutoMirrored.Outlined.NoteAdd) { show(Panel.INSERT) }
                            Choice("书签", icon = Icons.Outlined.BookmarkAdd) { show(Panel.MARK) }
                        }
                    }
                    Action(Icons.Outlined.Close, "关闭", click = close)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (outline) {
                    val items = remember(pages) { pages.filter { it.bookmark.isNotBlank() || it.outline.isNotBlank() } }
                    if (items.isEmpty()) Label("还没有目录。可在页面上添加书签。")
                    LazyColumn(Modifier.weight(1f)) {
                        items(items.size) { i ->
                            val p = items[i]
                            if (p.bookmark.isNotBlank()) RowItem("${p.bookmark}    ·    ${p.pos + 1}", Icons.Outlined.Bookmark) { jump(p.pos) }
                            p.outline.lines().filter { it.isNotBlank() }.forEach { t ->
                                RowItem("$t    ·    ${p.pos + 1}", Icons.AutoMirrored.Outlined.Segment) { jump(p.pos) }
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(GridCells.Adaptive(122.dp), state = grid, modifier = Modifier.weight(1f)
                        .pointerInput(pages, multi, read) {
                            if (!read && !multi) detectDragGesturesAfterLongPress(
                                onDragStart = { p -> initial = p; point = p; dragging = hit(p); target = dragging },
                                onDragCancel = { reset() }, onDragEnd = {
                                    val from = dragging
                                    val to = target
                                    if (from != null && to != null && from != to) store.move(pane.book, from, to)
                                    reset()
                                }) { event, d ->
                                event.consume()
                                point += d
                                hit(point)?.let { target = it }
                            }
                        }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(pages, key = { it.id }) { p ->
                            val chosen = if (multi) p.id in selected else p.id == pane.pageId
                            val drag = p.id == dragging
                            val thumb by produceState<android.graphics.Bitmap?>(null, p) {
                                value = withContext(Dispatchers.IO) {
                                    thumbnailPermits.withPermit { runCatching { Export(session.media).thumbnail(p) }.getOrNull() }
                                }
                            }
                            Column(Modifier.zIndex(if (drag) 1f else 0f).graphicsLayer {
                                translationX = if (drag) point.x - initial.x else 0f
                                translationY = if (drag) point.y - initial.y + scrolled else 0f
                                alpha = if (drag) .75f else 1f
                            }.clip(Round).background(if (chosen) Sage else Side)
                                .border(2.dp, if (p.id == target) Rust else if (chosen) Pine else Color.Transparent, Round)
                                .clickable {
                                    if (multi) selected = if (p.id in selected) selected - p.id else selected + p.id
                                    else jump(p.pos)
                                }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.height(145.dp), contentAlignment = Alignment.Center) {
                                    thumb?.let { Image(it.asImageBitmap(), "第 ${p.pos + 1} 页", Modifier.fillMaxSize()) }
                                        ?: CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                }
                                Text("${p.pos + 1}   ${p.bookmark}", fontSize = 13.sp, color = Coal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (!read) {
                        val ids = if (multi) selected else setOfNotNull(pane.pageId)
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Label(if (multi) "已选 ${ids.size} 页" else "长按拖动排序    ·    当前第 ${pane.index + 1} 页")
                            Spacer(Modifier.width(10.dp))
                            Action(Icons.Outlined.ContentCopy, "复制页面", enabled = ids.isNotEmpty()) {
                                store.pagesAction(pane.book, ids, true); close()
                            }
                            Action(Icons.Outlined.DeleteOutline, "删除页面", enabled = ids.isNotEmpty() && ids.size < pages.size, tint = Rust) { confirm = true }
                        }
                        if (confirm) Ask("删除 ${ids.size} 页？", "可在编辑工具栏撤销。", "删除", { confirm = false }) {
                            desk.select(emptyList())
                            store.pagesAction(pane.book, ids, false)
                            close()
                        }
                    }
                }
            }
        }
    }
}
private val thumbnailPermits = kotlinx.coroutines.sync.Semaphore(2)

@Composable fun PaperDialog(pane: Pane, page: Page, insert: Boolean, close: () -> Unit) {
    val session = LocalSession.current
    val store = session.store
    var p by remember { mutableStateOf(if (insert) page.blank() else page) }
    var after by remember { mutableStateOf(true) }
    var all by remember { mutableStateOf(false) }
    var replaceBase by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf(emptyList<Page>()) }
    var index by remember { mutableIntStateOf(0) }
    var importing by remember { mutableStateOf(false) }
    val base = source.getOrNull(index)
    fun choose(template: Boolean) {
        session.pick(if (template) arrayOf("image/*", "application/pdf") else documentTypes) { uris ->
            importing = true
            session.run("读取所选文件…") {
                try {
                    val loaded = uris.flatMap { session.media.import(it, pane.book) }
                    if (template) {
                        withContext(Dispatchers.Main) { source = loaded; index = 0; replaceBase = true }
                    } else {
                        withContext(Dispatchers.Main) { pane.pendingPage = loaded.firstOrNull()?.id }
                        store.insert(pane.book, page.id, after, loaded)
                        withContext(Dispatchers.Main) { close() }
                    }
                } finally { withContext(Dispatchers.Main) { importing = false } }
            }
        }
    }
    Sheet(if (insert) "插入新页" else "纸张与底纹", close, if (insert) "插入" else "应用",
        !importing, accept = {
            fun update(old: Page): Page {
                val changed = old.copy(paper = p.paper, pattern = p.pattern)
                return if (replaceBase) changed.copy(background = base?.background, pdfIndex = base?.pdfIndex ?: -1,
                    pattern = if (base != null) Pattern.BLANK else p.pattern) else changed
            }
            if (insert) {
                val created = update(p)
                pane.pendingPage = created.id
                store.insert(pane.book, page.id, after, listOf(created))
            }
            else store.paper(pane.book, if (all) null else setOf(page.id), ::update)
            close()
        }, width = 525) {
        if (insert) {
            Choices(listOf(false, true), after, { if (it) "在当前页后" else "在当前页前" }) { after = it }
            RowItem("从图片、PDF 或演示文稿插入页面", Icons.Outlined.FileDownload) { choose(false) }
        } else {
            Choices(listOf(false, true), all, { if (it) "应用到整本" else "仅当前页" }) { all = it }
            if (page.background != null || all) {
                Toggle("替换或移除原有底图", replaceBase) { replaceBase = it; if (!it) source = emptyList() }
                Label("保留底图时，纸色与底纹位于原图下方。已有笔迹不受影响。")
            }
        }
        PaperFields(p, insert) { p = it }
        HorizontalDivider()
        RowItem(if (base == null) "自定义图片或 PDF 底纹" else "已选择自定义底纹 · 换一个", Icons.Outlined.Wallpaper) { choose(true) }
        if (source.size > 1) Level("底纹页码", (index + 1).toFloat(), 1f..source.size.toFloat()) { index = it.toInt() - 1 }
        if (base != null) Choice("取消自定义底纹") { source = emptyList(); replaceBase = false }
        if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
