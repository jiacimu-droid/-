package cn.paperink.note.io

import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.withSave
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.*

/** Local conversion. Only packaged files are read. Relationships cannot fetch external content. */
object Slides {
    fun convert(input: File, target: File, work: File) {
        val magic = input.inputStream().use { it.read() }
        PDDocument(scratch(work)).use { pdf ->
            fun append(w: Int, h: Int, draw: (Canvas) -> Unit) {
                val doc = PdfDocument()
                val bytes = ByteArrayOutputStream()
                try {
                    val sheet = doc.startPage(PdfDocument.PageInfo.Builder(w, h, 1).create())
                    try { draw(sheet.canvas) } finally { doc.finishPage(sheet) }
                    doc.writeTo(bytes)
                } finally { doc.close() }
                val page = PDPage(PDRectangle(w.toFloat(), h.toFloat()))
                pdf.addPage(page)
                PDDocument.load(bytes.toByteArray()).use { src ->
                    PDPageContentStream(pdf, page).use { it.drawForm(LayerUtility(pdf).importPageAsForm(src, 0)) }
                }
            }
            if (magic == 80) ZipFile(input).use { pptx(it, ::append) }
            else {
                val slides = Legacy.read(input)
                require(slides.isNotEmpty()) { "无法读取旧版 PPT" }
                for (lines in slides) append(960, 540) { canvas ->
                    canvas.drawColor(Color.WHITE)
                    val words = lines.filter { it.isNotBlank() }
                    val title = words.firstOrNull() ?: return@append
                    block(canvas, title, RectF(48f, 32f, 910f, 110f), 33f, true, 0xff28463e.toInt())
                    block(canvas, words.drop(1).joinToString("\n"), RectF(48f, 123f, 910f, 505f), 22f, false, Color.DKGRAY)
                }
            }
            require(pdf.numberOfPages > 0) { "演示文稿不含幻灯片" }
            pdf.save(target)
        }
    }
    private fun Element.attr(key: String) = getAttribute(key)
    private fun Element.all(tag: String): List<Element> {
        val list = getElementsByTagNameNS("*", tag)
        return List(list.length) { list.item(it) as Element }
    }
    private fun Element.children() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.child(key: String) = children().firstOrNull { it.localName == key }
    private fun Element.first(key: String) = getElementsByTagNameNS("*", key).item(0) as? Element
    private fun Element.emu(key: String) = (attr(key).toFloatOrNull() ?: 0f) / 12700f
    private fun ZipFile.bytes(name: String, max: Int): ByteArray? {
        val entry = getEntry(name) ?: return null
        require(entry.size in 0..max.toLong()) { "幻灯片资源过大" }
        return getInputStream(entry).use { stream -> ByteArray(entry.size.toInt()).also { DataInputStream(stream).readFully(it) } }
    }
    private fun ZipFile.xml(name: String): Element? {
        val bytes = bytes(name, 5 shl 20) ?: return null
        require(!bytes.toString(Charsets.UTF_8).replace("\u0000", "").contains("<!DOCTYPE", true))
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true; isExpandEntityReferences = false }
        val builder = factory.newDocumentBuilder().apply { setEntityResolver { _, _ -> throw IOException("外部实体已禁用") } }
        return builder.parse(bytes.inputStream()).documentElement
    }
    private fun ZipFile.links(source: String): Map<String, String> {
        val dir = source.substringBeforeLast('/')
        return xml("$dir/_rels/${source.substringAfterLast('/')}.rels")?.all("Relationship")
            ?.filter { it.attr("TargetMode") != "External" }
            ?.associate { rel ->
                val target = rel.attr("Target")
                val path = if (target.startsWith("/")) target else "/$dir/$target"
                rel.attr("Id") to java.io.File(path).toPath().normalize().toString().removePrefix("/")
            }.orEmpty()
    }

    private fun Element.fill(fallback: Int): Int {
        val solid = child("solidFill") ?: return fallback
        val rgb = solid.first("srgbClr")?.attr("val")
        if (rgb != null) return runCatching { Color.parseColor("#$rgb") }.getOrDefault(fallback)
        return when (solid.first("schemeClr")?.attr("val")) {
            "lt1", "bg1" -> Color.WHITE
            "dk1", "tx1" -> Color.BLACK
            "accent1" -> 0xff4472c4.toInt()
            "accent2" -> 0xffed7d31.toInt()
            else -> fallback
        }
    }
    private fun Element.bounds(): RectF? {
        val xfrm = first("xfrm") ?: return null
        val o = xfrm.child("off") ?: return null
        val ext = xfrm.child("ext") ?: return null
        val x = o.emu("x"); val y = o.emu("y")
        return RectF(x, y, x + ext.emu("cx"), y + ext.emu("cy"))
    }
    private fun pptx(zip: ZipFile, add: (Int, Int, (Canvas) -> Unit) -> Unit) {
        val root = zip.xml("ppt/presentation.xml") ?: error("演示文稿不完整")
        val links = zip.links("ppt/presentation.xml")
        val size = root.first("sldSz")
        val w = (size?.emu("cx") ?: 960f).roundToInt().coerceIn(30, 5000)
        val h = (size?.emu("cy") ?: 540f).roundToInt().coerceIn(30, 5000)
        val files = root.all("sldId").mapNotNull { links[it.attr("r:id")] }
        for (file in files) {
            val slide = zip.xml(file) ?: error("幻灯片缺失")
            val refs = zip.links(file)
            val layout = refs.values.firstOrNull { it.contains("/slideLayouts/") }?.let { zip.xml(it) }
            val positions = layout?.all("sp")?.associate { it.first("ph")?.attr("idx").orEmpty() to it.bounds() }.orEmpty()
            add(w, h) { c ->
                c.drawColor(slide.first("bgPr")?.fill(Color.WHITE) ?: Color.WHITE)
                fun shapes(parent: Element, level: Int) {
                    require(level < 40)
                    for (shape in parent.children()) {
                        val type = shape.localName
                        if (type !in listOf("sp", "pic", "grpSp", "graphicFrame", "cxnSp")) continue
                        val ph = shape.first("ph")
                        val title = ph?.attr("type") in listOf("title", "ctrTitle")
                        val box = shape.bounds() ?: ph?.let { positions[it.attr("idx")] }
                            ?: if (title) RectF(30f, 20f, w - 30f, h * .23f) else RectF(30f, h * .24f, w - 30f, h - 20f)
                        c.withSave {
                            val xf = shape.first("xfrm")
                            rotate((xf?.attr("rot")?.toFloatOrNull() ?: 0f) / 60000, box.centerX(), box.centerY())
                            if (type == "grpSp") {
                                val o = xf?.child("chOff")
                                val e = xf?.child("chExt")
                                if (o != null && e != null) {
                                    translate(box.left, box.top)
                                    scale(box.width() / max(.1f, e.emu("cx")), box.height() / max(.1f, e.emu("cy")))
                                    translate(-o.emu("x"), -o.emu("y"))
                                }
                                shapes(shape, level + 1)
                                return@withSave
                            }
                            val props = shape.child("spPr")
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                            paint.color = props?.fill(Color.TRANSPARENT) ?: Color.TRANSPARENT
                            when (props?.first("prstGeom")?.attr("prst")) {
                                "ellipse" -> drawOval(box, paint)
                                "line" -> {
                                    paint.color = props.first("ln")?.fill(Color.GRAY) ?: Color.GRAY
                                    paint.strokeWidth = 1f
                                    drawLine(box.left, box.top, box.right, box.bottom, paint)
                                }
                                else -> if (paint.color != Color.TRANSPARENT) drawRect(box, paint)
                            }
                            val img = refs[shape.first("blip")?.attr("r:embed")]
                            if (img != null) zip.bytes(img, 32 shl 20)?.let { bytes ->
                                val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt)
                                opt.inSampleSize = 1
                                opt.inJustDecodeBounds = false
                                while (max(opt.outWidth, opt.outHeight) / opt.inSampleSize > 2000) opt.inSampleSize *= 2
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt)?.let { b ->
                                    drawBitmap(b, null, box, Paint(Paint.FILTER_BITMAP_FLAG))
                                }
                            }
                            val content = shape.all("p").joinToString("\n") { p -> p.all("t").joinToString("") { it.textContent } }
                            if (content.isNotBlank()) {
                                val style = shape.first("rPr")
                                val fontSize = style?.attr("sz")?.toFloatOrNull()?.div(100f) ?: if (title) 34f else 19f
                                val align = when (shape.first("pPr")?.attr("algn")) {
                                    "ctr" -> Layout.Alignment.ALIGN_CENTER
                                    "r" -> Layout.Alignment.ALIGN_OPPOSITE
                                    else -> Layout.Alignment.ALIGN_NORMAL
                                }
                                box.inset(4f, 2f)
                                block(this, content, box, fontSize, title || style?.attr("b") == "1", style?.fill(Color.BLACK) ?: Color.BLACK, align)
                            }
                        }
                    }
                }
                slide.first("spTree")?.let { shapes(it, 0) }
            }
        }
    }

    private fun block(c: Canvas, text: String, r: RectF, size: Float, bold: Boolean, color: Int,
                      align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL) {
        if (r.width() <= 1 || r.height() <= 1) return
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; isFakeBoldText = bold; textSize = size.coerceIn(5f, 250f) }
        fun layout() = StaticLayout.Builder.obtain(text, 0, text.length, paint, r.width().toInt().coerceIn(1, 10000))
            .setIncludePad(false).setAlignment(align).build()
        var content = layout()
        while (content.height > r.height() && paint.textSize > 6) { paint.textSize *= .92f; content = layout() }
        c.withSave { clipRect(r); translate(r.left, r.top); content.draw(this) }
    }
}

/** Bounded Compound File reader for the PowerPoint Document stream and SlideListWithText. */
internal object Legacy {
    private fun ByteArray.le() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.u16(i: Int) = getShort(i).toInt() and 65535
    fun read(file: File): List<List<String>> = RandomAccessFile(file, "r").use { f ->
        val head = ByteArray(512).also(f::readFully).le()
        require(head.getInt(0) == 0xe011cfd0.toInt()) { "旧版 PPT 格式错误" }
        val sector = 1 shl head.u16(30)
        require(sector == 512 || sector == 4096)
        val count = f.length() / sector - 1
        fun block(i: Int): ByteArray {
            require(i >= 0 && i < count)
            f.seek((i + 1L) * sector)
            return ByteArray(sector).also(f::readFully)
        }
        val fatIndex = (0 until 109).map { head.getInt(76 + 4 * it) }.filter { it >= 0 }.toMutableList()
        var ext = head.getInt(68)
        val seen = hashSetOf<Int>()
        while (ext >= 0 && seen.add(ext)) {
            val b = block(ext).le()
            for (i in 0 until sector - 4 step 4) if (b.getInt(i) >= 0) fatIndex.add(b.getInt(i))
            ext = b.getInt(sector - 4)
            require(fatIndex.size <= 131072)
        }
        val tables = mutableMapOf<Int, ByteBuffer>()
        fun chain(index: Int, limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            var i = index
            val used = hashSetOf<Int>()
            while (i >= 0 && used.add(i) && out.size() < limit) {
                val buf = block(i)
                out.write(buf, 0, min(sector, limit - out.size()))
                val t = tables.getOrPut(i / (sector / 4)) { block(fatIndex[i / (sector / 4)]).le() }
                i = t.getInt(i % (sector / 4) * 4)
            }
            return out.toByteArray()
        }
        val directory = chain(head.getInt(48), 4 shl 20)
        val d = directory.le()
        val entries = (0..directory.size - 128 step 128).associateBy {
            String(directory, it, (d.u16(it + 64) - 2).coerceIn(0, 62), Charsets.UTF_16LE)
        }
        val at = entries["PowerPoint Document"] ?: error("不支持加密的 PPT")
        val size = d.getInt(at + 120)
        require(size in 1..(48 shl 20)) { "PPT 文档流过大" }
        val raw = if (size >= head.getInt(56)) chain(d.getInt(at + 116), size) else {
            val root = entries.getValue("Root Entry")
            val mini = chain(d.getInt(root + 116), d.getInt(root + 120).coerceIn(0, 16 shl 20))
            val table = chain(head.getInt(60), 1 shl 20).le()
            var i = d.getInt(at + 116)
            val out = ByteArrayOutputStream()
            while (i >= 0 && out.size() < size) {
                out.write(mini, i * 64, min(64, size - out.size()))
                i = table.getInt(i * 4)
            }
            out.toByteArray()
        }
        extract(raw)
    }
    fun extract(bytes: ByteArray): List<List<String>> {
        val b = bytes.le()
        val master = mutableListOf<MutableList<String>>()
        val slides = mutableListOf<MutableList<String>>()
        fun scan(start: Int, end: Int, level: Int, list: Boolean, sink: MutableList<String>?) {
            require(level < 64)
            var at = start
            var current = sink
            while (at <= end - 8) {
                val vt = b.u16(at)
                val type = b.u16(at + 2)
                val len = b.getInt(at + 4)
                at += 8
                if (len < 0 || len > end - at) break
                when {
                    type == 4080 && (vt shr 4) == 0 -> { master.clear(); scan(at, at + len, level + 1, true, null) }
                    type == 1011 && list -> { current = mutableListOf(); master.add(current) }
                    type == 1006 -> {
                        val text = mutableListOf<String>()
                        slides.add(text)
                        scan(at, at + len, level + 1, false, text)
                    }
                    (type == 4000 || type == 4008) && current != null -> {
                        val str = String(bytes, at, len, if (type == 4000) Charsets.UTF_16LE else Charsets.ISO_8859_1)
                        current.add(str.replace('\r', '\n').replace('\u000b', '\n').trimEnd('\u0000'))
                    }
                    (vt and 15) == 15 || type == 0xf00d || type == 1036 -> scan(at, at + len, level + 1, list, current)
                }
                at += len
            }
        }
        scan(0, bytes.size, 0, false, null)
        return if (master.isNotEmpty()) master.mapIndexed { i, t -> (t + slides.getOrNull(i).orEmpty()).distinct() } else slides
    }
}
