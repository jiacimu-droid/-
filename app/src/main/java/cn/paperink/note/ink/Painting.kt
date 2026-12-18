package cn.paperink.note.ink

import android.graphics.*
import androidx.core.graphics.withSave
import cn.paperink.note.data.*
import cn.paperink.note.data.Pattern
import kotlin.math.*

/** Incremental variable-width outline. One filled path avoids double-darkening a highlighter. */
class Nib(val type: Brush, val width: Float, val mask: Boolean = false) {
    val path = Path()
    private var previous: Pt? = null
    private var radius = 0f
    fun append(v: Pt) {
        val last = previous
        var r = (if (mask) v.pressure else diameter(type, width, v, last)) * .5f
        if (last != null && (!mask || last.time == v.time)) {
            if (!mask) r = .6f * radius + .4f * r
            val d = last.distance(v)
            if (d > .001f) {
                val nx = (last.y - v.y) / d
                val ny = (v.x - last.x) / d
                path.moveTo(last.x + nx * radius, last.y + ny * radius)
                path.lineTo(last.x - nx * radius, last.y - ny * radius)
                path.lineTo(v.x - nx * r, v.y - ny * r)
                path.lineTo(v.x + nx * r, v.y + ny * r)
                path.close()
            }
        }
        path.addCircle(v.x, v.y, r, Path.Direction.CW)
        previous = v
        radius = r
    }
}

fun brushPaint(brush: Brush, color: Int, opacity: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color
    val alphaFactor = when (brush) {
        Brush.HIGHLIGHT -> min(opacity, .55f)
        Brush.PENCIL -> opacity * .68f
        else -> opacity
    }
    alpha = (255 * alphaFactor).roundToInt().coerceIn(0, 255)
}

fun textMark(page: String, content: String, size: Float, color: Int, bold: Boolean, fill: Int, at: Pt): Mark {
    val paint = Paint().apply { textSize = size; isFakeBoldText = bold }
    val lines = content.lines()
    return Mark(page = page, kind = Kind.TEXT, payload = content, color = color, width = size, bold = bold,
        fill = fill, x = at.x, y = at.y, w = lines.maxOf { paint.measureText(it) } + 12,
        h = lines.size * 1.4f * size + 10)
}

class Drawing(val mark: Mark) {
    val points = Samples.decode(mark.points)
    val holes by lazy { Samples.decode(mark.holes) }
    val ink = Nib(mark.brush, mark.width).apply { points.forEach(::append) }
    private val cut = if (mark.holes.isEmpty()) null else Nib(Brush.BALL, 0f, true).apply { holes.forEach(::append) }
    private val paint = brushPaint(mark.brush, mark.color, mark.opacity)
    private val text = if (mark.kind == Kind.TEXT) mark.payload.lines() else emptyList()
    private val localRect = RectF(0f, 0f, mark.w, mark.h)
    val bounds = RectF().apply {
        if (mark.kind == Kind.STROKE) ink.path.computeBounds(localRect, true)
        val matrix = Matrix().apply {
            setScale(mark.scale, mark.scale)
            postRotate(mark.angle)
            postTranslate(mark.x, mark.y)
        }
        matrix.mapRect(this, localRect)
    }
    fun hit(pt: Pt, radius: Float): Boolean {
        val p = mark.local(pt)
        val r = radius / mark.scale
        if (p.x < localRect.left - r || p.y < localRect.top - r || p.x > localRect.right + r || p.y > localRect.bottom + r) return false
        if (mark.kind != Kind.STROKE) return true
        val d = r + mark.width * .6f
        return points.indices.any { segmentDistance(p, points[it], points[max(0, it - 1)]) <= d }
    }
    fun inside(polygon: List<Pt>): Boolean =
        containsPoint(polygon, Pt(bounds.centerX(), bounds.centerY())) ||
            (mark.kind == Kind.STROKE && points.any { containsPoint(polygon, mark.world(it)) }) ||
            (mark.kind != Kind.STROKE && polygon.any { localRect.contains(mark.local(it).x, mark.local(it).y) })

    fun outline(): Path = cut?.let { mask ->
        Path().apply { check(op(ink.path, mask.path, Path.Op.DIFFERENCE)) }
    } ?: ink.path

    fun draw(c: Canvas, image: (String) -> Bitmap?) = c.withSave {
        translate(mark.x, mark.y)
        rotate(mark.angle)
        scale(mark.scale, mark.scale)
        when (mark.kind) {
            Kind.STROKE -> {
                cut?.let { clipOutPath(it.path) }
                drawPath(ink.path, paint)
                if (mark.brush == Brush.PENCIL && points.isNotEmpty()) {
                    val grain = Paint(paint).apply { alpha /= 2 }
                    points.forEachIndexed { i, p ->
                        val n = ((i * 2654435761L).ushr(8) % 997) / 997f - .5f
                        drawCircle(p.x + n * mark.width, p.y - n * mark.width, .18f * mark.width, grain)
                    }
                }
            }
            Kind.IMAGE -> image(mark.payload)?.let { bitmap ->
                val src = Rect((bitmap.width * mark.left).toInt(), (bitmap.height * mark.top).toInt(),
                    (bitmap.width * mark.right).roundToInt(), (bitmap.height * mark.bottom).roundToInt())
                paint.isFilterBitmap = true
                drawBitmap(bitmap, src, localRect, paint)
            }
            Kind.TEXT -> {
                if (mark.fill != 0) drawRoundRect(localRect, 4f, 4f, Paint().apply { color = mark.fill })
                paint.textSize = mark.width
                paint.isFakeBoldText = mark.bold
                text.forEachIndexed { i, line -> drawText(line, 6f, 5f - paint.ascent() + i * 1.4f * mark.width, paint) }
            }
        }
    }
}

fun darkPaper(color: Int) = Color.luminance(color) < .34f
fun drawPaper(c: Canvas, p: Page) {
    val w = p.w.toFloat()
    val h = p.h.toFloat()
    c.drawColor(p.paper)
    if (p.pattern == Pattern.BLANK) return
    val dark = darkPaper(p.paper)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (dark) 0x55dee4df else 0x51456268
        strokeWidth = .55f
    }
    val unit = min(w, h) / 595f
    val a = 30 * unit
    val b = w - a
    val y1 = 60 * unit
    val y2 = h - a
    fun lines(gap: Float, start: Float = a, end: Float = b, top: Float = y1, bottom: Float = y2) {
        var y = top
        while (y <= bottom) { c.drawLine(start, y, end, y, paint); y += gap * unit }
    }
    fun vertical(x: Float, y: Float = y1, last: Float = y2) = c.drawLine(x, y, x, last, paint)
    when (p.pattern) {
        Pattern.BLANK -> Unit
        Pattern.WIDE -> lines(32f)
        Pattern.RULED -> lines(24f)
        Pattern.NARROW -> lines(17f)
        Pattern.GRID, Pattern.DOTS -> {
            var x = 0f
            val step = 15 * unit
            if (p.pattern == Pattern.GRID) lines(15f, 0f, w, 0f, h)
            while (x <= w) {
                if (p.pattern == Pattern.GRID) vertical(x, 0f, h)
                else {
                    var y = 0f
                    while (y <= h) { c.drawCircle(x, y, unit, paint); y += step }
                }
                x += step
            }
        }
        Pattern.CORNELL -> {
            lines(23f, w * .3f, b, y1, h * .79f)
            paint.strokeWidth = unit
            c.drawLine(a, y1, b, y1, paint)
            vertical(w * .3f, y1, h * .8f)
            c.drawLine(a, h * .8f, b, h * .8f, paint)
        }
        Pattern.COMPARE -> { vertical(w / 2); c.drawLine(a, y1, b, y1, paint) }
        Pattern.TASKS -> {
            lines(34f)
            var y = y1 + 10 * unit
            paint.style = Paint.Style.STROKE
            while (y + 14 * unit < y2) {
                c.drawRoundRect(a, y, a + 14 * unit, y + 14 * unit, 2f, 2f, paint)
                y += 34 * unit
            }
        }
        Pattern.REVIEW -> {
            val labels = listOf("学习内容", "当天", "1 天", "2 天", "4 天", "7 天", "15 天", "30 天")
            val end = y1 + floor((y2 - y1) / (32 * unit)) * 32 * unit
            lines(32f)
            vertical(a, y1, end)
            val step = (b - a) / 12f
            val label = Paint(paint).apply {
                color = if (dark) Color.WHITE else INK
                textSize = 12 * unit
                textAlign = Paint.Align.CENTER
            }
            labels.forEachIndexed { i, s ->
                val x = a + (i + 5) * step
                vertical(x, y1, end)
                c.drawText(s, x - step * (if (i == 0) 2.5f else .5f), y1 + 21 * unit, label)
            }
        }
    }
}
