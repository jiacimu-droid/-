package cn.paperink.note.ink

import cn.paperink.note.data.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

data class Pt(val x: Float, val y: Float, val pressure: Float = 1f, val time: Int = 0) {
    fun distance(other: Pt) = hypot(x - other.x, y - other.y)
    fun rotate(degrees: Float): Pt {
        val r = Math.toRadians(degrees.toDouble())
        return copy(x = (x * cos(r) - y * sin(r)).toFloat(), y = (x * sin(r) + y * cos(r)).toFloat())
    }
    operator fun plus(p: Pt) = copy(x = x + p.x, y = y + p.y)
    operator fun minus(p: Pt) = copy(x = x - p.x, y = y - p.y)
    operator fun times(f: Float) = copy(x = x * f, y = y * f)
}

fun Mark.world(p: Pt) = (p * scale).rotate(angle) + Pt(x, y)
fun Mark.local(p: Pt) = (p - Pt(x, y)).rotate(-angle) * (1f / scale)
fun Mark.transform(origin: Pt, destination: Pt, factor: Float = 1f, degrees: Float = 0f): Mark {
    val pos = ((Pt(x, y) - origin) * factor).rotate(degrees) + destination
    return copy(x = pos.x, y = pos.y, scale = (scale * factor).coerceIn(.02f, 80f), angle = (angle + degrees) % 360)
}

// Fixed-width 16 byte samples. Eraser masks reuse pressure as a local diameter and time as a path id.
object Samples {
    const val LIMIT = 32768
    fun encode(pts: List<Pt>): ByteArray {
        require(pts.size <= LIMIT) { "笔画过长，请分段书写" }
        val buffer = ByteBuffer.allocate(pts.size * 16).order(ByteOrder.LITTLE_ENDIAN)
        pts.forEach { buffer.putFloat(it.x).putFloat(it.y).putFloat(it.pressure).putInt(it.time) }
        return buffer.array()
    }
    fun decode(bytes: ByteArray): List<Pt> {
        require(bytes.size % 16 == 0)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return List(bytes.size / 16) { Pt(b.float, b.float, b.float, b.int) }
    }
}

fun diameter(type: Brush, width: Float, point: Pt, previous: Pt?): Float {
    val pressure = point.pressure.coerceIn(.03f, 1.3f)
    val speed = if (previous == null) 0f else point.distance(previous) / max(1, point.time - previous.time)
    return width * when (type) {
        Brush.PEN -> (.23f + sqrt(pressure) * 1.05f) / (1f + .18f * min(speed, 3f))
        Brush.CALLIGRAPHY -> if (previous == null) .22f else (.24f + sqrt(pressure) * 1.1f) / (1f + .65f * min(speed, 5f))
        Brush.PENCIL -> .4f + pressure * .75f
        else -> 1f
    }
}

fun segmentDistance(p: Pt, a: Pt, b: Pt): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / (dx * dx + dy * dy).coerceAtLeast(.00001f)).coerceIn(0f, 1f)
    return hypot(p.x - a.x - dx * t, p.y - a.y - dy * t)
}

fun containsPoint(poly: List<Pt>, p: Pt): Boolean {
    var inside = false
    var a = poly.lastOrNull() ?: return false
    for (b in poly) {
        if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
        a = b
    }
    return inside
}

object Shapes {
    fun snap(points: List<Pt>): List<Pt>? {
        if (points.size < 4) return null
        val a = points.first()
        val b = points.last()
        val l = points.minOf { it.x }
        val t = points.minOf { it.y }
        val w = points.maxOf { it.x } - l
        val h = points.maxOf { it.y } - t
        val diagonal = hypot(w, h)
        if (diagonal < 18f) return null
        fun spaced(edges: List<Pt>): List<Pt> {
            val out = mutableListOf<Pt>()
            edges.zipWithNext { u, v ->
                val n = (u.distance(v) / 3).toInt().coerceIn(1, 1500)
                for (i in 0 until n) out.add(u + (v - u) * (i.toFloat() / n))
            }
            return (out + edges.last()).mapIndexed { i, p -> p.copy(pressure = .7f, time = i * 10) }
        }
        if (a.distance(b) < .23f * diagonal && min(w, h) > 8) {
            val cx = l + w / 2
            val cy = t + h / 2
            val edges = listOf(Pt(l, t), Pt(l + w, t), Pt(l + w, t + h), Pt(l, t + h), Pt(l, t))
            if (edges.all { corner -> points.any { it.distance(corner) < .12f * min(w, h) } } &&
                points.count { min(w / 2 - abs(it.x - cx), h / 2 - abs(it.y - cy)) < .09f * min(w,h) } > points.size * .86f)
                return spaced(edges)
            val error = points.map { abs(hypot((it.x - cx) * 2 / w, (it.y - cy) * 2 / h) - 1) }.average()
            if (error < .18) {
                val r = (w + h) / 4
                val rx = if (abs(w - h) < .22f * max(w, h)) r else w / 2
                val ry = if (rx == r) r else h / 2
                return List(181) { i ->
                    val radians = i * PI / 90
                    Pt(cx + rx * cos(radians).toFloat(), cy + ry * sin(radians).toFloat(), .7f, i * 10)
                }
            }
        }
        val tip = points.indices.maxBy { a.distance(points[it]) }
        val c = points[tip]
        val length = a.distance(c)
        if (tip > 0 && tip < points.lastIndex - 1 && c.distance(b) in (length * .065f)..(length * .55f) &&
            (0..tip).all { segmentDistance(points[it], a, c) < length * .09f } &&
            points.drop(tip).all { it.distance(c) < length * .6f }) {
            val wing = (a - c) * min(.24f, 25f / length)
            return spaced(listOf(a, c, c + wing.rotate(28f), c, c + wing.rotate(-28f)))
        }
        if (points.all { segmentDistance(it, a, b) < max(3f, .065f * diagonal) }) return spaced(listOf(a, b))
        return null
    }
}

enum class Mode(val title: String) { SCROLL("连续竖向滚动"), FLIP("横向翻页"), SPREAD("双页并排") }
fun spreadStart(index: Int, cover: Boolean): Int =
    if (cover && index > 0) (index - 1) / 2 * 2 + 1 else index / 2 * 2
fun group(index: Int, total: Int, mode: Mode, cover: Boolean): IntRange {
    if (mode != Mode.SPREAD || (cover && index == 0)) return index..index
    val start = spreadStart(index, cover)
    return start..min(total - 1, start + 1)
}
