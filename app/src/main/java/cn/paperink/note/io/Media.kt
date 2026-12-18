package cn.paperink.note.io

import android.graphics.*
import android.graphics.pdf.PdfRenderer
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import cn.paperink.note.data.*
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.io.File
import kotlin.math.*

fun scratch(dir: File): MemoryUsageSetting = MemoryUsageSetting.setupTempFileOnly().setTempDir(dir)

class Media(val store: Store) {
    private val resolver = store.context.contentResolver
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 7).coerceIn(
        12L shl 20, 72L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val pdfs = object : LruCache<String, PdfRenderer>(3) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: PdfRenderer, newValue: PdfRenderer?) {
            oldValue.close()
        }
    }
    fun trim() { cache.evictAll() }
    fun file(key: String) = File(store.dir, key)
    fun name(uri: Uri): String = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment ?: "导入笔记"

    fun import(uri: Uri, book: String): List<Page> {
        val ext = name(uri).substringAfterLast('.', "").lowercase()
        val mime = resolver.getType(uri).orEmpty().lowercase()
        val raw = file(uid())
        try {
            resolver.openInputStream(uri)?.use { input -> raw.outputStream().use { input.copyTo(it) } }
                ?: error("无法读取所选文件")
            return when {
                ext == "pdf" || "pdf" in mime -> pdf(raw, book)
                ext in listOf("ppt", "pptx") || "presentation" in mime || "powerpoint" in mime -> {
                    val target = file(uid())
                    try {
                        Slides.convert(raw, target, store.context.cacheDir)
                        pdf(target, book)
                    } finally { raw.delete() }
                }
                else -> listOf(photo(raw, book))
            }
        } catch (e: Exception) {
            raw.delete()
            throw IllegalArgumentException("导入失败，${e.message ?: "请检查文件格式或加密设置"}", e)
        }
    }

    fun photo(file: File, book: String): Page {
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, info)
        require(info.outWidth > 0 && info.outHeight > 0) { "图片格式不支持" }
        val flip = orientation(file) in 5..8
        val w = if (flip) info.outHeight else info.outWidth
        val h = if (flip) info.outWidth else info.outHeight
        val factor = min(595f / min(w, h), 2400f / max(w, h))
        return Page(book = book, background = file.name, w = max(1, (w * factor).roundToInt()),
            h = max(1, (h * factor).roundToInt()), paper = Color.WHITE)
    }

    fun pdf(file: File, book: String): List<Page> {
        return PDDocument.load(file, scratch(store.context.cacheDir)).use { doc ->
            val toc = outlines(doc)
            require(doc.numberOfPages > 0) { "PDF 不含页面" }
            doc.pages.mapIndexed { i, page ->
                val box = page.cropBox
                val rotated = page.rotation % 180 != 0
                val w = (if (rotated) box.height else box.width).roundToInt()
                val h = (if (rotated) box.width else box.height).roundToInt()
                require(w in 1..30000 && h in 1..30000) { "PDF 页面尺寸异常" }
                Page(book = book, pos = i, w = w, h = h, paper = Color.WHITE,
                    background = file.name, pdfIndex = i, outline = toc[i].orEmpty().joinToString("\n"))
            }
        }
    }

    private fun outlines(doc: PDDocument): Map<Int, List<String>> {
        val result = mutableMapOf<Int, MutableList<String>>()
        runCatching {
            val first = doc.documentCatalog.documentOutline?.firstChild ?: return result
            val pages = doc.pages.withIndex().associate { it.value.cosObject to it.index }
            val stack = ArrayDeque<Pair<PDOutlineItem, Int>>()
            val seen = hashSetOf<Any>()
            stack.add(first to 0)
            while (stack.isNotEmpty() && seen.size < 20000) {
                val (item, depth) = stack.removeLast()
                if (!seen.add(item.cosObject)) continue
                val page = runCatching { item.findDestinationPage(doc) }.getOrNull()
                pages[page?.cosObject]?.let {
                    val title = item.title.orEmpty().replace('\n', ' ').trim().take(256)
                    if (title.isNotEmpty()) result.getOrPut(it) { mutableListOf() }.add("  ".repeat(depth.coerceAtMost(24)) + title)
                }
                item.nextSibling?.let { stack.add(it to depth) }
                item.firstChild?.let { stack.add(it to depth + 1) }
            }
        }
        return result
    }

    fun cached(key: String): Bitmap? = cache.get(key)
    fun image(key: String, side: Int): Bitmap {
        val id = "$key@$side"
        cache.get(id)?.let { return it }
        return decode(file(key), side).also { cache.put(id, it) }
    }
    private fun orientation(file: File) = runCatching {
        ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
    }.getOrDefault(1)

    fun decode(file: File, side: Int): Bitmap {
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opt)
        opt.inJustDecodeBounds = false
        opt.inSampleSize = 1
        while (max(opt.outWidth, opt.outHeight) / opt.inSampleSize > side * 1.25) opt.inSampleSize *= 2
        val image = BitmapFactory.decodeFile(file.path, opt) ?: error("图片已损坏")
        val matrix = Matrix()
        when (orientation(file)) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> matrix.setScale(1f, -1f)
            5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            6 -> matrix.setRotate(90f)
            7 -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            8 -> matrix.setRotate(-90f)
            else -> return image
        }
        return Bitmap.createBitmap(image, 0, 0, image.width, image.height, matrix, true).also {
            if (it !== image) image.recycle()
        }
    }

    private fun renderer(file: File): PdfRenderer {
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
    }
    data class Tile(val source: String, val index: Int, val width: Int, val height: Int, val x: Int = 0, val y: Int = 0,
                    val w: Int = width, val h: Int = height) {
        val key = "$source#$index/$width/$height/$x/$y/$w/$h"
    }
    fun tile(t: Tile): Bitmap = synchronized(pdfs) {
        cache.get(t.key) ?: run {
            val pdf = pdfs.get(t.source) ?: renderer(file(t.source)).also { pdfs.put(t.source, it) }
            pdf.openPage(t.index).use { page ->
                val bitmap = Bitmap.createBitmap(t.w, t.h, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                val m = Matrix().apply {
                    setScale(t.width.toFloat() / page.width, t.height.toFloat() / page.height)
                    postTranslate(-t.x.toFloat(), -t.y.toFloat())
                }
                page.render(bitmap, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.put(t.key, bitmap)
                bitmap
            }
        }
    }
}
