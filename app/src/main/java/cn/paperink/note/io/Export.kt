package cn.paperink.note.io

import android.graphics.*
import android.graphics.pdf.PdfDocument
import cn.paperink.note.data.*
import cn.paperink.note.ink.Drawing
import cn.paperink.note.data.Pattern
import cn.paperink.note.ink.brushPaint
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import cn.paperink.note.ink.drawPaper
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.*
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix
import java.io.*
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.*

/** Each Android PDF contains one page only. PDFBox spools merged content streams to disk. */
class Export(private val media: Media) {
    private val store = media.store
    private val work = store.context.cacheDir
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)

    suspend fun pdf(pages: List<Page>, output: OutputStream) {
        require(pages.isNotEmpty())
        PDDocument(scratch(work)).use { result ->
            val outline = PDDocumentOutline()
            result.documentCatalog.documentOutline = outline
            val stack = mutableListOf<PDOutlineItem>()
            var source: PDDocument? = null
            var key: String? = null
            try {
                for (page in pages) {
                    currentCoroutineContext().ensureActive()
                    val marks = store.dao.marks(page.id)
                    val vectorBase = page.background != null && page.pdfIndex >= 0
                    val sheet = PDPage(PDRectangle(page.w.toFloat(), page.h.toFloat()))
                    result.addPage(sheet)
                    PDPageContentStream(result, sheet).use { stream ->
                        if (vectorBase) {
                            if (page.background != key) {
                                source?.close()
                                source = PDDocument.load(media.file(page.background!!), scratch(work))
                                key = page.background
                            }
                            val base = source!!
                            val original = base.getPage(page.pdfIndex)
                            val box = original.cropBox
                            val rotated = original.rotation % 180 != 0
                            val form = LayerUtility(result).importPageAsForm(base, original)
                            // Apply an explicit crop + rotation, replacing LayerUtility's aspect compensation.
                            form.setMatrix(com.tom_roush.harmony.awt.geom.AffineTransform())
                            stream.saveGraphicsState()
                            stream.transform(PdfMatrix.getScaleInstance(page.w / (if (rotated) box.height else box.width),
                                page.h / (if (rotated) box.width else box.height)))
                            when (original.rotation) {
                                90 -> stream.transform(PdfMatrix(0f, -1f, 1f, 0f, 0f, box.width))
                                180 -> stream.transform(PdfMatrix(-1f, 0f, 0f, -1f, box.width, box.height))
                                270 -> stream.transform(PdfMatrix(0f, 1f, -1f, 0f, box.height, 0f))
                            }
                            stream.transform(PdfMatrix.getTranslateInstance(-box.lowerLeftX, -box.lowerLeftY))
                            stream.drawForm(form)
                            stream.restoreGraphicsState()
                        }
                        // Direct paths keep ordinary ink editable by PDF tools and avoid rasterizing a full sheet.
                        if ((vectorBase || (page.background == null && page.pattern == Pattern.BLANK)) &&
                            marks.all { it.kind == Kind.STROKE && it.brush != Brush.PENCIL }) {
                            if (!vectorBase) {
                                stream.rgb(page.paper)
                                stream.addRect(0f, 0f, page.w.toFloat(), page.h.toFloat())
                                stream.fill()
                            }
                            stream.transform(PdfMatrix(1f, 0f, 0f, -1f, 0f, page.h.toFloat()))
                            val opacity = mutableMapOf<Int, PDExtendedGraphicsState>()
                            for (mark in marks) {
                                val ink = Drawing(mark).outline()
                                if (ink.isEmpty) continue
                                val alpha = brushPaint(mark.brush, mark.color, mark.opacity).alpha
                                stream.setGraphicsStateParameters(opacity.getOrPut(alpha) {
                                    PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = alpha / 255f }
                                })
                                stream.rgb(mark.color)
                                val tx = Matrix().apply {
                                    setScale(mark.scale, mark.scale)
                                    postRotate(mark.angle)
                                    postTranslate(mark.x, mark.y)
                                }
                                ink.transform(tx)
                                stream.path(ink)
                            }
                        } else {
                            val temp = File.createTempFile("overlay", ".pdf", work)
                            try {
                                val android = PdfDocument()
                                try {
                                    val p = android.startPage(PdfDocument.PageInfo.Builder(page.w, page.h, 1).create())
                                    try {
                                        if (!vectorBase) background(p.canvas, page, 2500)
                                        marks.forEach { mark -> Drawing(mark).draw(p.canvas) { media.image(it, 2200) } }
                                    } finally { android.finishPage(p) }
                                    temp.outputStream().use(android::writeTo)
                                } finally { android.close() }
                                PDDocument.load(temp, scratch(work)).use { overlay ->
                                    stream.drawForm(LayerUtility(result).importPageAsForm(overlay, 0))
                                }
                            } finally { temp.delete() }
                        }
                    }
                    val titles = page.outline.lines().filter { it.isNotBlank() } + listOfNotNull(page.bookmark.takeIf { it.isNotBlank() })
                    for (title in titles) {
                        val depth = ((title.length - title.trimStart().length) / 2).coerceAtMost(stack.size)
                        while (stack.size > depth) stack.removeAt(stack.lastIndex)
                        val item = PDOutlineItem().apply { this.title = title.trim(); setDestination(sheet) }
                        if (depth == 0) outline.addLast(item) else stack.last().addLast(item)
                        stack.add(item)
                    }
                }
                result.save(output)
            } finally { source?.close() }
        }
    }

    private fun PDPageContentStream.rgb(argb: Int) =
        setNonStrokingColor(Color.red(argb) / 255f, Color.green(argb) / 255f, Color.blue(argb) / 255f)

    private fun PDPageContentStream.path(ink: Path) {
        // Android assigns equal distance fractions on either side of a moveTo.
        val vertices = ink.approximate(.09f)
        var distance = -1f
        for (i in vertices.indices step 3) {
            if (i == 0 || distance == vertices[i]) moveTo(vertices[i + 1], vertices[i + 2])
            else lineTo(vertices[i + 1], vertices[i + 2])
            distance = vertices[i]
        }
        if (ink.fillType == Path.FillType.EVEN_ODD) fillEvenOdd() else fill()
    }

    private fun background(canvas: Canvas, page: Page, side: Int) {
        drawPaper(canvas, page)
        val file = page.background ?: return
        val rect = RectF(0f, 0f, page.w.toFloat(), page.h.toFloat())
        val bmp = if (page.pdfIndex < 0) media.image(file, side)
        else {
            val scale = side.toFloat() / max(page.w, page.h)
            media.tile(Media.Tile(file, page.pdfIndex, max(1, (page.w * scale).roundToInt()), max(1, (page.h * scale).roundToInt())))
        }
        canvas.drawBitmap(bmp, null, rect, filter)
    }

    suspend fun thumbnail(page: Page, side: Int = 300): Bitmap {
        val s = side.toFloat() / max(page.w, page.h)
        val b = Bitmap.createBitmap(max(1, (s * page.w).roundToInt()), max(1, (s * page.h).roundToInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(s, s)
        background(c, page, side)
        store.dao.marks(page.id).forEach { mark -> Drawing(mark).draw(c) { media.image(it, side) } }
        return b
    }

    /** Emit PNG scanlines in bounded strips even if the result is hundreds of thousands of pixels tall. */
    suspend fun png(pages: List<Page>, output: OutputStream, width: Int = 2048) {
        require(pages.isNotEmpty())
        val heights = pages.map { max(1, (it.h.toDouble() * width / it.w).roundToInt()) }
        val total = heights.sumOf { it.toLong() }
        require(total <= Int.MAX_VALUE) { "长图过高，请分批导出" }
        val png = StripPng(output, width, total.toInt())
        val band = Bitmap.createBitmap(width, 384, Bitmap.Config.ARGB_8888)
        try {
            pages.forEachIndexed { i, p ->
                val drawings = store.dao.marks(p.id).map(::Drawing)
                val scale = width.toFloat() / p.w
                for (y in 0 until heights[i] step band.height) {
                    currentCoroutineContext().ensureActive()
                    val rows = min(band.height, heights[i] - y)
                    val canvas = Canvas(band)
                    canvas.translate(0f, -y.toFloat())
                    canvas.scale(scale, scale)
                    if (p.background != null && p.pdfIndex >= 0) {
                        val tile = Media.Tile(p.background, p.pdfIndex, width, heights[i], 0, y, width, rows)
                        canvas.drawBitmap(media.tile(tile), null, RectF(0f, y / scale, p.w.toFloat(), (y + rows) / scale), filter)
                    } else background(canvas, p, 2500)
                    drawings.forEach { d ->
                        if (d.bounds.bottom * scale >= y && d.bounds.top * scale <= y + rows)
                            d.draw(canvas) { media.image(it, 2200) }
                    }
                    png.rows(band, rows)
                }
            }
            png.finish()
        } finally { png.release(); band.recycle() }
    }
}

private class StripPng(output: OutputStream, val width: Int, height: Int) {
    private val out = DataOutputStream(output.buffered())
    private val pixels = IntArray(width)
    private val line = ByteArray(width * 3 + 1)
    private val deflater = Deflater(4)
    private val z = DeflaterOutputStream(object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) = chunk("IDAT", b, off, len)
    }, deflater, 32768)
    init {
        out.writeLong(-8552249625308161526L)
        val header = java.nio.ByteBuffer.allocate(13).putInt(width).putInt(height).put(8).put(2).array()
        chunk("IHDR", header)
    }

    private fun chunk(name: String, bytes: ByteArray, off: Int = 0, count: Int = bytes.size) {
        val type = name.toByteArray(Charsets.US_ASCII)
        out.writeInt(count)
        out.write(type)
        out.write(bytes, off, count)
        out.writeInt(CRC32().apply { update(type); update(bytes, off, count) }.value.toInt())
    }
    fun rows(bmp: Bitmap, count: Int) {
        repeat(count) { y ->
            bmp.getPixels(pixels, 0, width, 0, y, width, 1)
            var i = 1
            for (p in pixels) {
                line[i++] = (p shr 16).toByte()
                line[i++] = (p shr 8).toByte()
                line[i++] = p.toByte()
            }
            z.write(line)
        }
    }
    fun finish() { z.finish(); chunk("IEND", byteArrayOf()); out.flush() }
    fun release() = deflater.end()
}
