package cn.paperink.note

import cn.paperink.note.data.*
import cn.paperink.note.ink.*
import cn.paperink.note.io.Legacy
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class InkTest {
    @Test fun pressureAndSpeedRoundTrip() {
        val a = Pt(0f, 0f, .2f, 10)
        val b = Pt(20f, .1f, 1f, 47)
        val pts = listOf(a,b)
        assertEquals(pts, Samples.decode(Samples.encode(pts)))
        assertEquals(32, Samples.encode(pts).size)
        assertTrue(diameter(Brush.PEN, 2f, a, null) < diameter(Brush.PEN, 2f, b, a))
        assertTrue(diameter(Brush.PEN, 2f, b, a) > diameter(Brush.PEN, 2f, b.copy(time=12), a))
        assertEquals(2f, diameter(Brush.BALL, 2f, b, a))
        assertTrue(runCatching { Samples.decode(byteArrayOf(1)) }.isFailure)
    }
    @Test fun transformsPreserveMaskCoordinates() {
        val mark = Mark(page = "one", x = 15f, y = 80f, angle = 25f, scale = .8f)
        val at = Pt(16.2f, 5f)
        val target = Pt(300f, 340f)
        val copy = mark.transform(mark.world(at), target, 1.7f, -82f)
        assertTrue(copy.local(target).distance(at) < .001f)
        assertTrue(copy.world(at).distance(target) < .001f)
    }
    @Test fun snapLineCircleRectangleArrowAndLeaveScribble() {
        val line = List(30) { Pt(it * 4f, (it % 3).toFloat()) }
        assertNotNull(Shapes.snap(line))
        val circle = List(100) { Pt(50 * cos(it * PI / 50).toFloat(), 50 * sin(it * PI / 50).toFloat()) }
        assertEquals(181, Shapes.snap(circle)?.size)
        val rect = listOf(Pt(0f, 0f), Pt(100f, 0f), Pt(100f, 50f), Pt(0f, 50f), Pt(0f, 0f))
        assertTrue(containsPoint(rect, Pt(49f, 25f)))
        assertNotNull(Shapes.snap(rect))
        val arrow = Shapes.snap(line + listOf(Pt(94f, 15f), line.last(), Pt(94f, -15f)))
        assertTrue(arrow!!.any { it.y > 5f } && arrow.any { it.y < -5f })
        assertNull(Shapes.snap(listOf(Pt(10f, 10f), Pt(50f, 40f), Pt(6f, 70f), Pt(80f, 82f))))
    }
    @Test fun everySpreadHasCorrectCoverAndTail() {
        for (n in 1..130) for (i in 0 until n) for (cover in listOf(true,false)) {
            val set = group(i, n, Mode.SPREAD, cover)
            assertTrue(i in set && set.last < n && set.first >= 0)
            assertEquals(set, group(set.first, n, Mode.SPREAD, cover))
            if (cover && i == 0) assertEquals(0..0, set)
        }
    }
    @Test fun treeHidesDeletedAncestorsAndDoesNotRecurse() {
        val chain = List(1600) { Entry(id = it.toString(), name = "f$it", parent = if (it > 0) (it-1).toString() else null,
            deleted = if (it == 19) 1L else null) }
        val tree = Tree(chain)
        assertTrue(tree.visible("18"))
        assertFalse(tree.visible("1599"))
        assertEquals(1600, tree.ancestors("1599").size)
        assertEquals(1581, tree.subtree("19").size)
        assertEquals(1, Tree(listOf(chain[0].copy(parent = "0"))).subtree("0").size)
    }
    @Test fun legacySlidesSplitAndDecodeChinese() {
        fun record(type: Int, data: ByteArray, v: Short = 0): ByteArray =
            ByteBuffer.allocate(8 + data.size).order(ByteOrder.LITTLE_ENDIAN).putShort(v).putShort(type.toShort()).putInt(data.size).put(data).array()
        val text = listOf("复习", "测试")
        val stream = text.map { record(1011, ByteArray(20)) + record(4000, it.toByteArray(Charsets.UTF_16LE)) }.reduce { a, b -> a + b }
        assertEquals(text, Legacy.extract(record(4080, stream, 15)).flatten())
    }
}
