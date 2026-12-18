package cn.paperink.note.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import cn.paperink.note.*
import cn.paperink.note.data.*
import cn.paperink.note.data.Size
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*

private enum class Area(val label: String, val icon: ImageVector) {
    HOME("我的笔记", Icons.AutoMirrored.Outlined.LibraryBooks), RECENT("最近打开", Icons.Outlined.History),
    STARS("星标收藏", Icons.Outlined.StarOutline), POLISHED("精排回传", Icons.Outlined.AutoAwesome),
    BIN("回收站", Icons.Outlined.DeleteOutline)
}
private enum class Pop { CREATE, FOLDER, RENAME, MOVE, DELETE, PURGE, SETTINGS, NAV }
private val covers = listOf(0xffe1c9a0, 0xffaabda9, 0xff3f5868, 0xffd39476, 0xffd7d1c8, 0xff505248).map { Color(it) }

@Composable private fun Cover(style: Int, name: String, modifier: Modifier) {
    val shape = RoundedCornerShape(3.dp, 9.dp, 9.dp, 3.dp)
    val base = covers[style % covers.size]
    val pigment = if (style == 2 || style == 5) Paper else Coal
    Box(modifier.shadow(3.dp, shape).clip(shape).background(base)) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val line = pigment.copy(.28f)
            when (style) {
                0 -> {
                    drawCircle(Color(0xffbd6948), w * .12f, Offset(.7f * w, h * .58f))
                    listOf(.58f, .68f, .76f).forEachIndexed { i, top ->
                        val path = Path().apply {
                            moveTo(0f, h * top)
                            cubicTo(w * .31f, h * (top - .16f), w * .5f, h * (top + .25f), w, h * (top - .05f))
                            lineTo(w, h); lineTo(0f, h); close()
                        }
                        drawPath(path, listOf(Color(0xffaaa885), Color(0xff818d73), Color(0xff54695b))[i])
                    }
                }
                1 -> repeat(12) { i ->
                    val p = Path().apply {
                        moveTo(.22f * w, h)
                        cubicTo(.45f * w, .73f * h, (.26f + i * .07f) * w, .58f * h, .95f * w, (.38f + .04f * i) * h)
                    }
                    drawPath(p, line, style = Stroke(.006f * w))
                }
                2 -> repeat(6) { i ->
                    drawCircle(line, (.15f + i * .09f) * w, Offset(w * .73f, h * .79f), style = Stroke(w * .005f))
                }
                3 -> repeat(7) { i ->
                    val radius = w * (.09f + .055f * i)
                    drawRoundRect(line, Offset(w / 2 - radius, h * .73f - radius),
                        androidx.compose.ui.geometry.Size(radius * 2, h), CornerRadius(radius), style = Stroke(.009f * w))
                }
                4 -> repeat(26) { i ->
                    drawLine(line, Offset(0f, i * w / 18), Offset(w, i * w / 18), w * .002f)
                    drawLine(line, Offset(i * w / 18, 0f), Offset(i * w / 18, h), w * .002f)
                }
                else -> drawRect(Color(0xffc78a5f), Offset(w * .79f, 0f), androidx.compose.ui.geometry.Size(w * .045f, h))
            }
            drawRect(Color.Black.copy(.07f), size = androidx.compose.ui.geometry.Size(.064f * w, h))
            drawLine(Color.White.copy(.32f), Offset(.067f * w, 0f), Offset(.067f * w, h), .01f * w)
        }
        if (name.isNotBlank()) Column(Modifier.padding(horizontal = 18.dp, vertical = 23.dp)) {
            Text(name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, color = pigment)
            Spacer(Modifier.height(9.dp))
            Box(Modifier.width(26.dp).height(1.dp).background(pigment.copy(.72f)))
        }
    }
}

@Composable private fun LibraryNav(area: Area, folder: String?, all: List<Entry>, navigate: (Area, String?) -> Unit, settings: () -> Unit) {
    Column(Modifier.fillMaxHeight().background(Side).padding(16.dp)) {
        Row(Modifier.height(75.dp).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(cn.paperink.note.R.drawable.ic_note), null, Modifier.size(36.dp), tint = Color.Unspecified)
            Text("  笔记", fontWeight = FontWeight.Bold, fontSize = 23.sp)
            Text("  note", fontSize = 19.sp, fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, color = Pine)
        }
        Spacer(Modifier.height(15.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Area.entries.forEach { section ->
                val badge = if (section == Area.POLISHED) all.count { it.unread } else 0
                RowItem(section.label + if (badge > 0) "  ·  $badge" else "", section.icon, section == area && folder == null) {
                    navigate(section, null)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Label("文件夹")
            all.filter { it.folder && it.parent == null }.forEach { item ->
                RowItem(item.name, Icons.Outlined.Folder, item.id == folder) { navigate(Area.HOME, item.id) }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        RowItem("设置", Icons.Outlined.Settings, click = settings)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun Library(entries: List<Entry>) {
    val session = LocalSession.current
    val store = session.store
    var area by rememberSaveable { mutableStateOf(Area.HOME) }
    var parent by rememberSaveable { mutableStateOf<String?>(null) }
    var q by rememberSaveable { mutableStateOf("") }
    var list by rememberSaveable { mutableStateOf(store.prefs.getBoolean("list", false)) }
    var popup by remember { mutableStateOf<Pop?>(null) }
    var item by remember { mutableStateOf<Entry?>(null) }
    val tree = remember(entries) { Tree(entries) }
    val live = remember(tree) { entries.filter { tree.visible(it.id) } }
    val path = remember(tree, parent) { tree.ancestors(parent) }
    val match by produceState(emptySet<String>(), q, entries) {
        value = emptySet()
        if (q.isNotBlank()) { delay(180); value = store.dao.search(q.trim()).toSet() }
    }
    val shown = remember(area, live, parent, match, q) {
        when {
            q.isNotBlank() -> live.filter { it.name.contains(q.trim(), true) || it.id in match }
            area == Area.BIN -> entries.filter { it.deleted != null && tree.visible(it.parent) }.sortedByDescending { it.deleted }
            area == Area.RECENT -> live.filter { it.opened > 0 }.sortedByDescending { it.opened }
            area == Area.STARS -> live.filter { it.favorite }
            area == Area.POLISHED -> live.filter { it.remoteSource != null }.sortedByDescending { it.unread }
            else -> live.filter { it.parent == parent && (it.remoteSource == null || parent != null) }
                .sortedWith(compareByDescending<Entry> { it.pinned }.thenByDescending { it.folder })
        }
    }
    fun nav(next: Area, id: String?) { q = ""; parent = id; area = next; popup = null }
    val close = { popup = null }
    fun back() {
        when {
            q.isNotBlank() -> q = ""
            parent != null -> nav(Area.HOME, path.lastOrNull()?.parent)
            else -> nav(Area.HOME, null)
        }
    }
    BackHandler(parent != null || area != Area.HOME || q.isNotEmpty()) { back() }
    val trash = area == Area.BIN && q.isBlank()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp
        val small = maxWidth < 620.dp
        Row {
            if (wide) Box(Modifier.width(228.dp)) { LibraryNav(area, parent, live, ::nav) { popup = Pop.SETTINGS } }
            Column(Modifier.fillMaxSize().padding(horizontal = if (small) 14.dp else 32.dp)) {
                Row(Modifier.fillMaxWidth().height(86.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (small) 3.dp else 12.dp)) {
                    if (!wide) Action(Icons.Outlined.Menu, "导航") { popup = Pop.NAV }
                    Row(Modifier.weight(1f).height(46.dp).background(Side, Round).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Search, "全局搜索", tint = Muted, modifier = Modifier.size(21.dp))
                        BasicTextField(q, { q = it }, Modifier.weight(1f).padding(horizontal = 10.dp), singleLine = true,
                            textStyle = TextStyle(color = Coal, fontSize = 15.sp)) { inner ->
                            if (q.isEmpty()) Text(if (small) "搜索" else "搜索笔记、文件夹、书签与正文", color = Muted, fontSize = 14.sp, maxLines = 1)
                            inner()
                        }
                        if (q.isNotEmpty()) Action(Icons.Outlined.Close, "清除搜索") { q = "" }
                    }
                    if (!trash) {
                        if (small) Action(Icons.Outlined.FileDownload, "导入") { session.import(parent) }
                        else OutlinedButton({ session.import(parent) }, shape = Round, modifier = Modifier.height(46.dp), border = BorderStroke(1.dp, Hair)) {
                            Icon(Icons.Outlined.FileDownload, null, Modifier.size(20.dp)); Text("  导入")
                        }
                        Action(Icons.Outlined.CreateNewFolder, "新建文件夹") { popup = Pop.FOLDER }
                        Button({ popup = Pop.CREATE }, shape = Round, modifier = Modifier.height(46.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
                            Icon(Icons.Outlined.Add, "新建笔记", Modifier.size(20.dp))
                            if (!small) Text("  新建笔记")
                        }
                    }
                }
                if (parent != null && q.isBlank()) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Choice("我的笔记") { nav(Area.HOME, null) }
                    path.forEach { folder ->
                        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = Muted)
                        Choice(folder.name) { nav(Area.HOME, folder.id) }
                    }
                }
                Row(Modifier.fillMaxWidth().height(70.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (parent != null || q.isNotBlank()) Action(Icons.AutoMirrored.Outlined.ArrowBack, "返回上一级") { back() }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (q.isNotBlank()) "搜索结果" else path.lastOrNull()?.name ?: area.label,
                        color = Coal, fontSize = if (small) 23.sp else 28.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text("   ${shown.size}", color = Muted, fontSize = 14.sp)
                    }
                    Action(Icons.Outlined.GridView, "网格视图", !list) { list = false; store.prefs.edit().putBoolean("list", false).apply() }
                    Action(Icons.AutoMirrored.Outlined.ViewList, "列表视图", list) { list = true; store.prefs.edit().putBoolean("list", true).apply() }
                }
                HorizontalDivider()
                if (shown.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (area == Area.HOME && q.isBlank()) {
                            Box(Modifier.height(150.dp).width(196.dp), contentAlignment = Alignment.Center) {
                                Cover(1, "", Modifier.offset(x = (-42).dp, y = 8.dp).rotate(-14f).size(83.dp, 116.dp))
                                Cover(2, "", Modifier.offset(x = 42.dp, y = 8.dp).rotate(13f).size(83.dp, 116.dp))
                                Cover(0, "", Modifier.size(93.dp, 130.dp))
                            }
                            Spacer(Modifier.height(23.dp))
                            Text(if (parent == null) "从一页纸开始" else "文件夹里还没有笔记", fontSize = 22.sp, fontWeight = FontWeight.Medium)
                            Label("新建手写笔记，或导入 PDF、演示文稿与图片")
                            Spacer(Modifier.height(12.dp))
                            Button({ popup = Pop.CREATE }, shape = Round) { Text("新建笔记") }
                        } else {
                            Icon(if (q.isNotBlank()) Icons.Outlined.Search else area.icon, null, Modifier.size(44.dp), tint = Muted)
                            Label(when {
                                q.isNotBlank() -> "未找到相关内容"
                                area == Area.POLISHED -> "网盘回传的新 PDF 将显示在这里"
                                trash -> "回收站是空的"
                                else -> "暂无内容"
                            })
                            if (area == Area.POLISHED) Choice("云同步设置", true) { popup = Pop.SETTINGS }
                        }
                    }
                } else key(parent, area, list) {
                    LazyVerticalGrid(if (list) GridCells.Fixed(1) else GridCells.Adaptive(if (small) 133.dp else 164.dp),
                        contentPadding = PaddingValues(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalArrangement = Arrangement.spacedBy(if (list) 2.dp else 18.dp)) {
                        items(shown, key = { it.id }) { e ->
                            var menu by remember { mutableStateOf(false) }
                            fun open() {
                                when {
                                    trash -> menu = true
                                    e.folder -> nav(Area.HOME, e.id)
                                    else -> session.open(e)
                                }
                            }
                            val mod = Modifier.clip(Round).combinedClickable(onClick = ::open, onLongClick = { menu = true })
                            val more: @Composable () -> Unit = {
                                Box {
                                    Action(Icons.Outlined.MoreHoriz, "管理 ${e.name}") { menu = true }
                                    DropdownMenu(menu, { menu = false }) {
                                        fun show(pop: Pop) { item = e; popup = pop; menu = false }
                                        @Composable fun option(s: String, f: () -> Unit) = DropdownMenuItem(text = { Text(s) }, onClick = { f(); menu = false })
                                        if (trash) {
                                            option("恢复") { store.modify(e.id) { it.copy(deleted = null) } }
                                            option("永久删除") { show(Pop.PURGE) }
                                        } else {
                                            option("重命名") { show(Pop.RENAME) }
                                            option("移动到…") { show(Pop.MOVE) }
                                            option(if (e.favorite) "取消收藏" else "星标收藏") { store.modify(e.id) { it.copy(favorite = !it.favorite) } }
                                            option(if (e.pinned) "取消置顶" else "置顶") { store.modify(e.id) { it.copy(pinned = !it.pinned) } }
                                            option("移到回收站") { show(Pop.DELETE) }
                                        }
                                    }
                                }
                            }
                            if (list) {
                                Row(mod.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (e.folder) Icon(Icons.Outlined.Folder, null, Modifier.size(40.dp), tint = Pine)
                                    else Cover(e.cover, "", Modifier.size(39.dp, 52.dp))
                                    Spacer(Modifier.width(15.dp))
                                    Details(e, Modifier.weight(1f))
                                    more()
                                }
                                HorizontalDivider()
                            } else Column(mod.padding(3.dp)) {
                                Box(Modifier.fillMaxWidth().aspectRatio(.82f).background(Side, Round), contentAlignment = Alignment.Center) {
                                    if (e.folder) Icon(Icons.Outlined.Folder, null, Modifier.fillMaxWidth(.52f).aspectRatio(1f), tint = Pine.copy(.7f))
                                    else Cover(e.cover, e.name, Modifier.fillMaxHeight(.86f).aspectRatio(.73f))
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) { Details(e, Modifier.weight(1f)); more() }
                            }
                        }
                    }
                }
            }
        }
    }
    when (popup) {
        Pop.NAV -> Sheet("资料库", close) {
            Box(Modifier.height(490.dp)) { LibraryNav(area, parent, live, ::nav) { popup = Pop.SETTINGS } }
        }
        Pop.SETTINGS -> DriveSettings(close)
        Pop.CREATE, Pop.FOLDER, Pop.RENAME -> {
            val edit = popup == Pop.RENAME
            val createBook = popup == Pop.CREATE
            var name by remember { mutableStateOf(if (edit) item!!.name else "") }
            var cover by remember { mutableIntStateOf(0) }
            var paper by remember { mutableStateOf(Page(book = "")) }
            Sheet(if (edit) "重命名" else if (createBook) "新建笔记" else "新建文件夹", close, if (edit) "保存" else "创建",
                name.isNotBlank(), accept = {
                    if (edit) store.modify(item!!.id) { it.copy(name = name.trim()) }
                    else {
                        val entry = Entry(name = name.trim(), parent = parent, folder = !createBook, cover = cover)
                        store.submit {
                            store.create(entry, if (createBook) listOf(paper) else emptyList())
                            if (createBook) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { session.open(entry) }
                        }
                    }
                    close()
                }, width = 525) {
                Field(name, "名称") { name = it.take(128) }
                if (createBook) {
                    Label("封面")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        covers.indices.forEach { i ->
                            Cover(i, "", Modifier.border(if (cover == i) 2.dp else 0.dp, if (cover == i) Pine else Color.Transparent, Round)
                                .clickable { cover = i }.padding(6.dp).size(56.dp, 77.dp))
                        }
                    }
                    PaperFields(paper, true) { paper = it }
                }
            }
        }
        Pop.MOVE -> {
            val id = item!!.id
            val exclude = tree.subtree(id).map { it.id }.toSet()
            fun move(to: String?) { store.modify(id) { it.copy(parent = to) }; close() }
            Sheet("移动到", close) {
                RowItem("我的笔记", Icons.Outlined.Home) { move(null) }
                live.filter { it.folder && it.id !in exclude }.forEach { f ->
                    RowItem(tree.ancestors(f.id).joinToString(" / ") { it.name }, Icons.Outlined.Folder) { move(f.id) }
                }
            }
        }
        Pop.DELETE -> Ask("移到回收站？", "「${item!!.name}」及其内容可从回收站恢复。", "移入", close) {
            store.modify(item!!.id) { it.copy(deleted = now()) }
        }
        Pop.PURGE -> Ask("永久删除？", "将删除「${item!!.name}」及其全部内容，无法恢复。", "永久删除", close) { store.purge(item!!.id) }
        null -> Unit
    }
}

@Composable private fun Details(entry: Entry, modifier: Modifier) {
    Column(modifier.padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (entry.pinned) Icon(Icons.Outlined.PushPin, "已置顶", Modifier.size(16.dp), tint = Pine)
            if (entry.favorite) Icon(Icons.Outlined.Star, "星标", Modifier.size(16.dp), tint = Rust)
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        val date = remember(entry.modified) { SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date(entry.modified)) }
        Text(if (entry.unread) "已更新精排版" else date, color = if (entry.unread) Rust else Muted, fontSize = 12.sp)
    }
}
