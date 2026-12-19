package cn.paperink.note.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import cn.paperink.note.LocalSession
import cn.paperink.note.data.*
import cn.paperink.note.ink.*
import kotlinx.coroutines.*
import kotlin.math.*

@Composable fun PenBox(desk: Desk, pens: List<Pen>, edit: (Pen?) -> Unit) {
    val store = desk.store
    var collapsed by remember { mutableStateOf(false) }
    fun activate(pen: Pen) {
        desk.pen = pen
        store.prefs.edit().putString("activePen", pen.id).apply()
        desk.use(Tool.PEN)
    }
    Action(if (collapsed) Icons.Outlined.Draw else Icons.Outlined.ChevronLeft, if (collapsed) "展开笔盒" else "折叠笔盒") {
        collapsed = !collapsed
    }
    for (p in if (collapsed) listOf(desk.pen) else pens) key(p.id) {
        val selected = desk.tool == Tool.PEN && p.id == desk.pen.id
        var dx by remember { mutableFloatStateOf(0f) }
        Column(Modifier.size(48.dp).zIndex(if (dx == 0f) 0f else 1f).graphicsLayer { translationX = dx }
            .clip(Round).background(if (selected) Sage else if (dx != 0f) Side else Color.Transparent)
            .semantics { contentDescription = "${p.brush.title} ${p.width}，再次点按编辑，长按拖动排序" }
            .pointerInput(pens, collapsed) {
                if (!collapsed) detectDragGesturesAfterLongPress(
                    onDragEnd = {
                        val end = (p.pos + (dx / size.width).roundToInt()).coerceIn(pens.indices)
                        if (end != p.pos) store.pens(pens.toMutableList().apply { add(end, removeAt(p.pos)) })
                        dx = 0f
                    }, onDragCancel = { dx = 0f }
                ) { change, delta -> change.consume(); dx += delta.x }
            }.clickable { if (selected) edit(p) else activate(p) },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(when (p.brush) {
                Brush.PEN, Brush.CALLIGRAPHY -> Icons.Outlined.Draw
                Brush.BALL -> Icons.Outlined.Edit
                Brush.HIGHLIGHT -> Icons.Outlined.BorderColor
                Brush.PENCIL -> Icons.Outlined.Create
            }, null, Modifier.size(22.dp), tint = if (p.color == -1) Muted else Color(p.color))
            Spacer(Modifier.height(3.dp))
            Box(Modifier.width(22.dp).height(p.width.coerceIn(2f, 7f).dp).background(Color(p.color).copy(alpha = p.opacity), CircleShape)
                .border(.5.dp, Coal.copy(.2f), CircleShape))
        }
    }
    if (!collapsed) Action(Icons.Outlined.Add, "新增笔") { edit(null) }
}

@Composable fun PenDialog(pens: List<Pen>, original: Pen?, desk: Desk, close: () -> Unit) {
    var p by remember { mutableStateOf(original ?: Pen(pos = pens.size)) }
    Sheet(if (original == null) "新增常用笔" else "编辑常用笔", close, "保存", accept = {
        val next = if (original == null) pens + p else pens.map { if (it.id == original.id) p else it }
        desk.store.prefs.edit().putString("activePen", p.id).apply()
        desk.pen = p
        desk.use(Tool.PEN)
        desk.store.pens(next)
        close()
    }) {
        Choices(Brush.entries, p.brush, { it.title }) {
            val high = it == Brush.HIGHLIGHT
            p = p.copy(brush = it, width = if (high) 14f else 1.8f, opacity = if (high) .42f else 1f)
        }
        val high = p.brush == Brush.HIGHLIGHT
        Box(Modifier.fillMaxWidth().height(57.dp).background(Paper, Round)) {
            Canvas(Modifier.fillMaxSize()) {
                drawLine(Color(p.color).copy(alpha = p.opacity), Offset(size.width * .15f, size.height / 2),
                    Offset(size.width * .85f, size.height / 2), p.width.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
        }
        Level("粗细", p.width, if (high) 3f..36f else .4f..12f) { p = p.copy(width = it) }
        Level("不透明度", p.opacity * 100, 5f..(if (high) 55f else 100f)) { p = p.copy(opacity = it / 100) }
        Palette(p.color) { p = p.copy(color = it) }
        if (original != null && pens.size > 1) RowItem("从笔盒移除", Icons.Outlined.DeleteOutline, color = Rust) {
            desk.store.pens(pens.filterNot { it.id == original.id }); close()
        }
    }
}

@Composable fun SelectionBar(desk: Desk, show: (Panel) -> Unit) {
    val items = desk.selected
    val single = items.singleOrNull()
    Row(Modifier.fillMaxWidth().background(Sage).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("已选 ${items.size} 项", fontSize = 14.sp, color = Pine)
        Action(Icons.Outlined.OpenWith, "缩放与旋转") { show(Panel.TRANSFORM) }
        Action(Icons.AutoMirrored.Outlined.RotateRight, "顺时针旋转 15 度") { desk.transform(angle = 15f) }
        if (items.any { it.kind != Kind.IMAGE }) Action(Icons.Outlined.Palette, "变色") { show(Panel.SELECT_COLOR) }
        if (single?.kind == Kind.IMAGE) Action(Icons.Outlined.Crop, "裁剪") { show(Panel.CROP) }
        if (single?.kind == Kind.TEXT) Action(Icons.Outlined.Edit, "编辑文本") { desk.editText = single }
        Action(Icons.Outlined.FlipToFront, "置于顶层") {
            desk.replace(items, items.mapIndexed { i, m -> m.copy(z = now() + i) })
        }
        Action(Icons.Outlined.FlipToBack, "置于底层") {
            desk.replace(items, items.mapIndexed { i, m -> m.copy(z = -now() + i) })
        }
        Action(Icons.Outlined.ContentCopy, "复制") { desk.clipboard = items; desk.store.notify("已复制，可切换分屏后粘贴") }
        Action(Icons.Outlined.DeleteOutline, "删除", tint = Rust) { desk.replace(items, emptyList()) }
        Action(Icons.Outlined.Done, "完成选择") { desk.select(emptyList()) }
    }
}

@Composable fun SelectionDialog(desk: Desk, mode: Panel, close: () -> Unit) {
    val marks = desk.selected
    when (mode) {
        Panel.TRANSFORM -> {
            var scale by remember { mutableFloatStateOf(1f) }
            var angle by remember { mutableFloatStateOf(0f) }
            Sheet("缩放与旋转", close, "应用", accept = { desk.transform(scale, angle); close() }) {
                Level("缩放 %", scale * 100, 10f..400f) { scale = it / 100 }
                Level("角度 °", angle, -180f..180f) { angle = it }
            }
        }
        Panel.CROP -> {
            val original = marks.first()
            val session = LocalSession.current
            var x by remember { mutableStateOf(original.left..original.right) }
            var y by remember { mutableStateOf(original.top..original.bottom) }
            val bitmap by produceState<android.graphics.Bitmap?>(null, original.payload) {
                value = withContext(Dispatchers.IO) { session.media.image(original.payload, 720) }
            }
            Sheet("裁剪图片", close, "裁剪", accept = {
                val ww = original.w / (original.right - original.left)
                val hh = original.h / (original.bottom - original.top)
                val pos = original.world(Pt(ww * (x.start - original.left), hh * (y.start - original.top)))
                desk.replace(marks, listOf(original.copy(x = pos.x, y = pos.y, left = x.start, right = x.endInclusive,
                    top = y.start, bottom = y.endInclusive, w = ww * (x.endInclusive - x.start), h = hh * (y.endInclusive - y.start))))
                close()
            }) {
                bitmap?.let { bmp ->
                    Box(Modifier.fillMaxWidth().height(210.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.aspectRatio(bmp.width.toFloat() / bmp.height)) {
                            Image(bmp.asImageBitmap(), "裁剪预览", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            Canvas(Modifier.fillMaxSize()) {
                                val w = size.width; val h = size.height
                                val shade = Color.Black.copy(alpha = .5f)
                                drawRect(shade, size = size.copy(height = h * y.start))
                                drawRect(shade, Offset(0f, h * y.endInclusive))
                                val inside = h * (y.endInclusive - y.start)
                                drawRect(shade, Offset(0f, h * y.start), size.copy(width = w * x.start, height = inside))
                                drawRect(shade, Offset(w * x.endInclusive, h * y.start), size.copy(height = inside))
                            }
                        }
                    }
                }
                Label("水平范围")
                RangeSlider(x, { if (it.endInclusive - it.start > .03f) x = it })
                Label("垂直范围")
                RangeSlider(y, { if (it.endInclusive - it.start > .03f) y = it })
            }
        }
        Panel.SELECT_COLOR -> {
            var color by remember { mutableIntStateOf(marks.first().color) }
            Sheet("更改颜色", close, "应用", accept = {
                desk.replace(marks, marks.map { if (it.kind == Kind.IMAGE) it else it.copy(color = color) }); close()
            }) { Palette(color) { color = it } }
        }
        else -> Unit
    }
}

@Composable fun TextDialog(desk: Desk, m: Mark) {
    val close = { desk.editText = null }
    var content by remember { mutableStateOf(m.payload) }
    var color by remember { mutableIntStateOf(m.color) }
    var fill by remember { mutableIntStateOf(m.fill) }
    var size by remember { mutableFloatStateOf(m.width) }
    var bold by remember { mutableStateOf(m.bold) }
    Sheet("文本框", close, "完成", content.isNotBlank(), accept = {
        val updated = textMark(m.page, content, size, color, bold, fill, Pt(m.x, m.y)).copy(
            id = m.id, z = m.z, angle = m.angle, scale = m.scale)
        desk.use(Tool.LASSO)
        desk.replace(if (m.payload.isBlank()) emptyList() else listOf(m), listOf(updated))
        close()
    }) {
        Field(content, "输入文字", false) { content = it.take(12000) }
        Level("字号", size, 8f..85f) { size = it }
        Toggle("加粗", bold) { bold = it }
        Label("文字颜色")
        Palette(color) { color = it }
        Toggle("文本底色", fill != 0) { fill = if (it) WARM else 0 }
        if (fill != 0) Palette(fill, papers) { fill = it }
    }
}
