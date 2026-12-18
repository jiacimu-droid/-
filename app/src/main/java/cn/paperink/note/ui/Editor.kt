package cn.paperink.note.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import cn.paperink.note.*
import cn.paperink.note.data.*
import cn.paperink.note.ink.*
import cn.paperink.note.io.Export
import kotlinx.coroutines.*
import kotlin.math.*

enum class Panel { PAGES, PAPER, INSERT, MARK, VIEW, MENU, SPLIT, PEN, ERASER, CLEAR, SELECT_COLOR, CROP, TRANSFORM, EXPORT }

@Composable fun Editor(desk: Desk, entries: List<Entry>) {
    val session = LocalSession.current
    val store = desk.store
    val history by store.history.collectAsState()
    val pens by remember { store.dao.pens() }.collectAsState(emptyList())
    val pane = desk.active
    val page = pane.current
    val book = entries.find { it.id == pane.book }
    val read = desk.tool == Tool.READ
    var panel by remember { mutableStateOf<Panel?>(null) }
    var pen by remember { mutableStateOf<Pen?>(null) }
    var compact by remember { mutableStateOf(false) }
    val show: (Panel) -> Unit = { panel = it }
    val close = { panel = null }
    fun closeSplit() {
        desk.right?.let { session.close(it) }
        desk.focus(desk.left)
        desk.right = null
    }
    BackHandler {
        when {
            desk.selected.isNotEmpty() -> desk.select(emptyList())
            compact -> compact = false
            desk.right != null -> closeSplit()
            else -> session.leave()
        }
    }
    LaunchedEffect(pens) {
        if (pens.isNotEmpty()) {
            val id = store.prefs.getString("activePen", null)
            desk.pen = pens.firstOrNull { it.id == id } ?: pens.first()
        }
    }
    fun image() {
        val target = page ?: return
        session.pick(arrayOf("image/*")) { uris ->
            session.run("正在插入图片…") {
                val photo = session.media.import(uris.first(), target.book).first()
                val scale = min(.6f * target.w / photo.w, .6f * target.h / photo.h)
                val w = photo.w * scale
                val h = photo.h * scale
                withContext(Dispatchers.Main) {
                    val at = pane.view?.visibleCenter(target.id) ?: Pt(target.w / 2f, target.h / 2f)
                    val mark = Mark(page = target.id, kind = Kind.IMAGE, payload = requireNotNull(photo.background),
                        x = (at.x - w / 2).coerceIn(0f, target.w - w), y = (at.y - h / 2).coerceIn(0f, target.h - h), w = w, h = h)
                    desk.use(Tool.LASSO)
                    desk.replace(emptyList(), listOf(mark))
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (!compact) {
            BoxWithConstraints {
                val large = maxWidth >= 660.dp
                Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Action(Icons.AutoMirrored.Outlined.ArrowBack, "返回资料库") { session.leave() }
                    Text(book?.name.orEmpty(), Modifier.weight(1f).padding(horizontal = 6.dp), fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
                    if (large) {
                        Action(Icons.AutoMirrored.Outlined.Undo, "撤销", enabled = history.undo > 0 && !read) { desk.select(emptyList()); store.undo() }
                        Action(Icons.AutoMirrored.Outlined.Redo, "重做", enabled = history.redo > 0 && !read) { desk.select(emptyList()); store.redo() }
                        VerticalDivider(Modifier.height(20.dp))
                        Action(if (page?.bookmark.isNullOrBlank()) Icons.Outlined.BookmarkBorder else Icons.Outlined.Bookmark,
                            "目录书签", enabled = !read) { panel = Panel.MARK }
                    }
                    Action(Icons.Outlined.GridView, "页面管理与目录") { panel = Panel.PAGES }
                    Action(Icons.Outlined.VerticalSplit, "双开分屏", desk.right != null) { panel = Panel.SPLIT }
                    if (large) Action(Icons.AutoMirrored.Outlined.MenuBook, "浏览与缩放") { panel = Panel.VIEW }
                    Action(if (read) Icons.Outlined.Lock else Icons.Outlined.Visibility, "纯阅读", read) {
                        desk.use(if (read) Tool.PEN else Tool.READ)
                    }
                    Action(Icons.Outlined.MoreHoriz, "更多") { panel = Panel.MENU }
                    Action(Icons.Outlined.KeyboardArrowUp, "收起工具栏") { compact = true }
                }
            }
            HorizontalDivider()
            if (!read) {
                Row(Modifier.fillMaxWidth().background(CanvasWhite).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width < with(LocalDensity.current) { 660.dp.toPx() }) {
                        Action(Icons.AutoMirrored.Outlined.Undo, "撤销", enabled = history.undo > 0) { desk.select(emptyList()); store.undo() }
                        Action(Icons.AutoMirrored.Outlined.Redo, "重做", enabled = history.redo > 0) { desk.select(emptyList()); store.redo() }
                    }
                    PenBox(desk, pens) { pen = it; panel = Panel.PEN }
                    VerticalDivider(Modifier.height(26.dp).padding(horizontal = 7.dp))
                    Action(Icons.Outlined.AutoFixNormal, "橡皮擦 · 再点设置", desk.tool == Tool.ERASER) {
                        if (desk.tool == Tool.ERASER) panel = Panel.ERASER else desk.use(Tool.ERASER)
                    }
                    Action(Icons.Outlined.Gesture, "套索", desk.tool == Tool.LASSO) { desk.use(Tool.LASSO) }
                    Action(Icons.Outlined.Image, "插入图片") { image() }
                    Action(Icons.Outlined.TextFields, "插入文本框", desk.tool == Tool.TEXT) { desk.use(Tool.TEXT) }
                    Action(Icons.Outlined.ContentPaste, "粘贴", enabled = desk.clipboard.isNotEmpty()) { desk.paste() }
                    VerticalDivider(Modifier.height(26.dp).padding(horizontal = 7.dp))
                    Action(Icons.AutoMirrored.Outlined.NoteAdd, "插入页面") { panel = Panel.INSERT }
                    Action(Icons.Outlined.ColorLens, "纸张与底纹") { panel = Panel.PAPER }
                    Action(Icons.Outlined.TouchApp, "手指书写", desk.finger) {
                        desk.finger = !desk.finger
                        store.prefs.edit().putBoolean("finger", desk.finger).apply()
                        store.notify(if (desk.finger) "手指可书写，双指可缩放和平移" else "仅手写笔书写，手指用于浏览")
                    }
                }
            }
        }
        if (desk.selected.isNotEmpty() && !read) SelectionBar(desk, show)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val total = constraints.maxWidth.toFloat()
            val dividerWidth = with(LocalDensity.current) { 22.dp.toPx() }
            val right = desk.right
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(if (right == null) 1f else desk.ratio)) {
                    Window(desk, desk.left, entries, show)
                }
                if (right != null) {
                    Box(Modifier.fillMaxHeight().width(22.dp).background(Side).semantics { contentDescription = "拖动调整分屏比例" }
                        .draggable(rememberDraggableState { change ->
                            desk.ratio = (desk.ratio + change / max(1f, total - dividerWidth)).coerceIn(.2f, .8f)
                        }, Orientation.Horizontal), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(4.dp, 56.dp).background(Muted, CircleShape))
                    }
                    Box(Modifier.weight(1f - desk.ratio)) { key(right) { Window(desk, right, entries, show) } }
                }
            }
            if (compact) Surface(Modifier.align(Alignment.TopCenter).padding(6.dp), color = CanvasWhite, shape = Round, shadowElevation = 2.dp) {
                Action(Icons.Outlined.KeyboardArrowDown, "展开工具栏") { compact = false }
            }
        }
    }
    when (panel) {
        Panel.PAGES -> Pages(desk, pane, close, show)
        Panel.PAPER, Panel.INSERT -> if (page != null) PaperDialog(pane, page, panel == Panel.INSERT, close)
        Panel.MARK -> if (page != null) {
            var title by remember { mutableStateOf(page.bookmark) }
            Sheet("第 ${page.pos + 1} 页 · 书签", close, "保存", accept = {
                store.paper(page.book, setOf(page.id)) { it.copy(bookmark = title.trim()) }; close()
            }) { Field(title, "书签名称，留空可移除") { title = it.take(128) } }
        }
        Panel.PEN -> PenDialog(pens, pen, desk, close)
        Panel.ERASER -> Sheet("橡皮擦", close) {
            Choices(listOf(true, false), desk.whole, { if (it) "整笔擦除" else "局部擦除" }) { desk.whole = it }
            Level("直径", desk.eraser, 3f..95f) { desk.eraser = it }
            Toggle("仅擦除荧光笔", desk.highlighterOnly) { desk.highlighterOnly = it }
        }
        Panel.VIEW -> Sheet("页面浏览", close) {
            Mode.entries.forEach { mode ->
                RowItem(mode.title, when (mode) {
                    Mode.SCROLL -> Icons.Outlined.ViewDay
                    Mode.FLIP -> Icons.Outlined.SwipeRight
                    Mode.SPREAD -> Icons.AutoMirrored.Outlined.MenuBook
                }, pane.mode == mode) { pane.browse(mode) }
            }
            if (pane.mode == Mode.SPREAD) Toggle("首页单独显示", pane.cover) { pane.browse(Mode.SPREAD, it) }
            HorizontalDivider()
            RowItem("适配页面宽度", Icons.Outlined.FitScreen, pane.fit == Fit.WIDTH) {
                pane.fit = Fit.WIDTH; pane.view?.refit(); close()
            }
            RowItem("适配整页", Icons.Outlined.CropPortrait, pane.fit == Fit.PAGE) {
                pane.fit = Fit.PAGE; pane.view?.refit(); close()
            }
            Label("双指缩放 50% – 500%  ·  当前 ${(pane.zoom * 100).roundToInt()}%")
        }
        Panel.MENU -> Sheet("笔记选项", close) {
            RowItem("页面浏览与缩放", Icons.AutoMirrored.Outlined.MenuBook) { panel = Panel.VIEW }
            if (!read) {
                RowItem("纸张颜色与模板", Icons.Outlined.Palette) { panel = Panel.PAPER }
                RowItem("添加或编辑书签", Icons.Outlined.BookmarkBorder) { panel = Panel.MARK }
                RowItem("插入新页或导入文件", Icons.AutoMirrored.Outlined.NoteAdd) { panel = Panel.INSERT }
                Toggle("停笔自动规整图形", desk.shape) { desk.shape = it; store.prefs.edit().putBoolean("shape", it).apply() }
                Toggle("仅手写笔书写 · 防误触", !desk.finger) {
                    desk.finger = !it; store.prefs.edit().putBoolean("finger", !it).apply()
                }
            }
            HorizontalDivider()
            RowItem("导出 PDF 或长图", Icons.Outlined.IosShare) { panel = Panel.EXPORT }
            if (!read) RowItem("清空当前页", Icons.Outlined.DeleteSweep, color = Rust) { panel = Panel.CLEAR }
        }
        Panel.SPLIT -> {
            val tree = remember(entries) { Tree(entries) }
            Sheet("选择右侧笔记", close) {
                if (desk.right != null) RowItem("关闭分屏", Icons.Outlined.Close) { closeSplit(); close() }
                entries.filter { !it.folder && tree.visible(it.id) }.sortedByDescending { it.id == desk.left.book }.forEach { e ->
                    val same = e.id == desk.left.book
                    RowItem(e.name + (if (same) "  ·  同本双开" else ""), Icons.AutoMirrored.Outlined.MenuBook, e.id == desk.right?.book) {
                        closeSplit()
                        val right = Pane(e.id, if (same) desk.left.pageId else e.lastPage)
                        desk.right = right
                        desk.focus(right)
                        store.submit { store.dao.open(e.id) }
                        close()
                    }
                }
            }
        }
        Panel.CLEAR -> if (page != null) Ask("清空第 ${page.pos + 1} 页？", "笔迹、图片和文本框将被移除，纸张底图会保留。可撤销。", "清空", close) {
            desk.select(emptyList()); store.clear(page)
        }
        Panel.EXPORT -> if (page != null) ExportDialog(book?.name ?: "笔记", pane, page, close)
        Panel.SELECT_COLOR, Panel.TRANSFORM, Panel.CROP -> if (desk.selected.isNotEmpty()) SelectionDialog(desk, panel!!, close)
        null -> Unit
    }
    desk.editText?.let { TextDialog(desk, it) }
}

@Composable private fun Window(desk: Desk, pane: Pane, entries: List<Entry>, show: (Panel) -> Unit) {
    val pages by remember(pane) { desk.store.dao.watch(pane.book) }.collectAsState(emptyList())
    val split = desk.right != null
    val active = pane === desk.active
    val focus = { desk.focus(pane) }
    Column(Modifier.fillMaxSize()) {
        if (split) Row(Modifier.fillMaxWidth().height(37.dp).background(if (active) Sage else Side).clickable { focus() }.padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(if (active) Pine else Muted, CircleShape))
            Text(entries.find { it.id == pane.book }?.name.orEmpty(), Modifier.weight(1f).padding(horizontal = 9.dp),
                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${(pane.zoom * 100).roundToInt()}%", color = Muted, fontSize = 12.sp)
        }
        Box(Modifier.fillMaxSize()) {
            AndroidView(factory = { BookView(it, pane, desk) }, modifier = Modifier.fillMaxSize().clipToBounds(), update = { it.show(pages) })
            if (desk.dragHint == pane) Box(Modifier.fillMaxSize().border(3.dp, Pine))
            if (pages.isNotEmpty()) Surface(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), shape = CircleShape,
                color = CanvasWhite.copy(.94f), shadowElevation = 1.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Action(Icons.Outlined.ChevronLeft, "上一页", enabled = pane.index > 0) { focus(); pane.view?.turn(-1) }
                    Text("${pane.index + 1} / ${pages.size}", fontSize = 13.sp, modifier = Modifier.clickable { focus(); show(Panel.PAGES) }.padding(8.dp))
                    Action(Icons.Outlined.ChevronRight, "下一页", enabled = pane.index < pages.lastIndex) { focus(); pane.view?.turn(1) }
                }
            }
        }
    }
}

@Composable private fun ExportDialog(name: String, pane: Pane, page: Page, close: () -> Unit) {
    val session = LocalSession.current
    var pdf by remember { mutableStateOf(true) }
    var all by remember { mutableStateOf(true) }
    Sheet("导出", close, "选择保存位置", accept = {
        val suffix = if (pdf) ".pdf" else ".png"
        val mime = if (pdf) "application/pdf" else "image/png"
        session.save(name + (if (all) "" else "-${page.pos + 1}") + suffix, mime) { uri ->
            session.run("正在导出…") {
                val pages = if (all) session.store.dao.pages(page.book) else listOf(page)
                val engine = Export(session.media)
                requireNotNull(session.app.contentResolver.openOutputStream(uri, "wt")).use { output ->
                    if (pdf) engine.pdf(pages, output) else engine.png(pages, output)
                }
                session.store.notify("导出完成")
            }
        }
        close()
    }) {
        Choices(listOf(true, false), pdf, { if (it) "高清 PDF" else "PNG 长图" }) { pdf = it }
        Choices(listOf(true, false), all, { if (it) "整本 · ${pane.pages.size} 页" else "当前页" }) { all = it }
    }
}
