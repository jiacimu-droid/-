package cn.paperink.note.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.paperink.note.data.*
import cn.paperink.note.data.Pattern
import cn.paperink.note.ink.darkPaper
import kotlin.math.roundToInt

val Paper = Color(WARM)
val Coal = Color(INK)
val Muted = Color(0xff706f67)
val Pine = Color(0xff355d4c)
val Sage = Color(0xffe0e9df)
val CanvasWhite = Color(0xfffffefa)
val Side = Color(0xffeeece5)
val Hair = Color(0xffdcd9d0)
val Rust = Color(0xffad5439)
val Round = RoundedCornerShape(13.dp)
val scheme = lightColorScheme(primary = Pine, onPrimary = Color.White, secondary = Rust, surface = CanvasWhite,
    background = Paper, onSurface = Coal, onBackground = Coal, surfaceContainer = Paper, outline = Muted,
    surfaceVariant = Side, onSurfaceVariant = Muted, outlineVariant = Hair, secondaryContainer = Sage,
    onSecondaryContainer = Pine, error = Rust)
val papers = listOf(WARM, 0xffffffff.toInt(), 0xffecd6ab.toInt(), 0xffdae8d6.toInt(), 0xff363a3b.toInt(), 0xff161919.toInt())
val colors = listOf(INK, 0xff355d94.toInt(), 0xffb64a36.toInt(), 0xff397358.toInt(), 0xffebb445.toInt(), 0xff82598f.toInt(), -1)

@Composable fun Label(s: String, color: Color = Muted) {
    Text(s, fontSize = 13.sp, color = color, fontWeight = FontWeight.Medium, modifier = Modifier.padding(vertical = 6.dp))
}
@Composable fun Action(icon: ImageVector, title: String, selected: Boolean = false, enabled: Boolean = true,
                       tint: Color = Coal, click: () -> Unit) {
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Box(Modifier.size(38.dp).background(if (selected) Sage else Color.Transparent, Round), contentAlignment = Alignment.Center) {
            Icon(icon, title, Modifier.size(22.dp), tint = when { !enabled -> Hair; selected -> Pine; else -> tint })
        }
    }
}
@Composable fun Choice(text: String, selected: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(Modifier.heightIn(min = 46.dp).clip(Round).background(if (selected) Sage else Color.Transparent)
        .clickable(onClick = onClick).padding(horizontal = 13.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(19.dp), tint = if (selected) Pine else Muted)
        Text(text, fontSize = 14.sp, color = if (selected) Pine else Coal, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
@Composable fun RowItem(text: String, icon: ImageVector, selected: Boolean = false, color: Color = Coal, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Round).background(if (selected) Sage else Color.Transparent)
        .clickable(onClick = click).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(21.dp), tint = if (selected) Pine else color)
        Spacer(Modifier.width(13.dp))
        Text(text, Modifier.weight(1f), color = if (selected) Pine else color, fontSize = 15.sp)
        if (selected) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = Pine)
    }
}
@Composable fun Toggle(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onChange(!value) }.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp)
        Switch(value, onCheckedChange = onChange)
    }
}
@Composable fun Sheet(title: String, close: () -> Unit, ok: String? = null, enabled: Boolean = true,
                      accept: () -> Unit = {}, width: Int = 470, content: @Composable ColumnScope.() -> Unit) {
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(22.dp), color = CanvasWhite,
            modifier = Modifier.padding(16.dp).widthIn(max = width.dp).fillMaxWidth().heightIn(max = 780.dp)) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    Action(Icons.Outlined.Close, "关闭", click = close)
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
                if (ok != null) Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(close) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(accept, shape = Round, enabled = enabled) { Text(ok) }
                }
            }
        }
    }
}
@Composable fun Ask(title: String, detail: String, action: String, close: () -> Unit, accept: () -> Unit) {
    Sheet(title, close, action, accept = { accept(); close() }) { Text(detail, color = Muted) }
}
@Composable fun Field(value: String, label: String, single: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = single,
        minLines = if (single) 1 else 3, shape = Round)
}
@Composable fun Level(title: String, value: Float, range: ClosedFloatingPointRange<Float>, change: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 14.sp, modifier = Modifier.widthIn(min = 64.dp))
        Slider(value.coerceIn(range), change, valueRange = range, modifier = Modifier.weight(1f))
        Text("%.1f".format(value), fontSize = 13.sp, color = Muted, modifier = Modifier.width(50.dp).padding(start = 6.dp))
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable fun Palette(current: Int, options: List<Int> = colors, change: (Int) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    FlowRow(verticalArrangement = Arrangement.Center) {
        for (value in options) Box(Modifier.size(48.dp).clip(CircleShape).clickable { change(value) }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(33.dp).background(Color(value), CircleShape).border(1.dp, Coal.copy(.15f), CircleShape), contentAlignment = Alignment.Center) {
                if (current == value) Icon(Icons.Outlined.Check, "已选颜色", Modifier.size(20.dp), tint = if (darkPaper(value)) Color.White else Coal)
            }
        }
        Action(Icons.Outlined.Palette, "自定义调色", custom) { custom = !custom }
    }
    if (custom) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(32.dp).background(Color(current), CircleShape).border(1.dp, Hair, CircleShape))
            Text("  #%06X".format(current and 0xffffff))
        }
        listOf("红", "绿", "蓝").forEachIndexed { i, text ->
            val shift = (2 - i) * 8
            Level(text, ((current shr shift) and 255).toFloat(), 0f..255f) {
                change((current and (255 shl shift).inv()) or (it.roundToInt() shl shift) or 0xff000000.toInt())
            }
        }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable fun <T> Choices(items: List<T>, current: T, label: (T) -> String, click: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        items.forEach { item -> Choice(label(item), current == item) { click(item) } }
    }
}
@Composable fun PaperFields(page: Page, size: Boolean, change: (Page) -> Unit) {
    if (size) {
        Label("纸张尺寸")
        Choices(Size.entries, Size.entries.firstOrNull { it.w == page.w && it.h == page.h } ?: Size.A4, { it.title }) {
            change(page.copy(w = it.w, h = it.h))
        }
    }
    Label("纸张颜色")
    Palette(page.paper, papers) { change(page.copy(paper = it)) }
    Label("底纹模板")
    Choices(Pattern.entries, page.pattern, { it.title }) { change(page.copy(pattern = it)) }
}
