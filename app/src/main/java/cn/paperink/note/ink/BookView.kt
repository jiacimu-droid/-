package cn.paperink.note.ink

import android.content.Context
import android.graphics.*
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import android.view.VelocityTracker
import androidx.core.graphics.withSave
import androidx.annotation.RequiresApi
import cn.paperink.note.NoteApp
import cn.paperink.note.data.*
import cn.paperink.note.io.Media
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.*

/** A pane owns its viewport and pointer stream. Document changes are shared via Store. */
class BookView(context: Context, val pane: Pane, val desk: Desk) : View(context) {
    private val store = desk.store
    private val media = (context.applicationContext as NoteApp).media
    private val dp = resources.displayMetrics.density
    private val edge = 14 * dp
    private val paperShadow = Paint().apply { color = 0x1c39382f }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff327c6c.toInt()
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(7 * dp, 5 * dp), 0f)
        strokeWidth = 1.4f * dp
    }
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = hashSetOf<String>()
    private val failed = hashSetOf<String>()
    private val loads = hashMapOf<String, Job>()
    private val slots = hashMapOf<String, MutableList<Drawing>>()
    private val loading = hashSetOf<String>()
    private val current = hashSetOf<String>()
    private var pages = listOf<Page>()
    private data class Sheet(val page: Page, val bounds: RectF)
    private val sheets = ArrayList<Sheet>()
    private var docW = 0f
    private var docH = 0f
    private var ox = 0f
    private var oy = 0f
    private var base = 1f
    private val ratio get() = base * pane.zoom
    private val fling = OverScroller(context)
    private var tracker: VelocityTracker? = null

    init {
        isFocusable = true
        isClickable = true
        contentDescription = "手写画布"
        setBackgroundColor(0xffe5e3dc.toInt())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pane.view = this
        if (!scope.isActive) scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            store.updates.collect { change ->
                val removed = change.before.marks.mapTo(hashSetOf()) { it.id }
                val new = change.after.marks
                val edited = desk.selected
                if (desk.active == pane && edited.any { it.id in removed }) {
                    val map = new.associateBy { it.id }
                    desk.select(edited.mapNotNull { if (it.id in removed) map[it.id] else it })
                }
                for (key in change.changedPages()) {
                    slots[key]?.let { list ->
                        list.removeAll { it.mark.id in removed }
                        new.filter { it.page == key }.forEach { m ->
                            if (!pending.remove(m.id)) list.add(Drawing(m))
                        }
                        list.sortBy { it.mark.z }
                    }
                }
                refresh()
            }
        }
    }
    override fun onDetachedFromWindow() {
        cancelInput()
        scope.cancel()
        slots.clear()
        loads.clear()
        loading.clear()
        pending.clear()
        if (pane.view === this) pane.view = null
        super.onDetachedFromWindow()
    }

    fun show(next: List<Page>) {
        if (next == pages || next.isEmpty()) return
        val before = pages
        val requested = pane.pendingPage?.let { id -> next.indexOfFirst { it.id == id } } ?: -1
        if (requested >= 0) pane.pendingPage = null
        val index = next.indexOfFirst { it.id == (if (requested >= 0) next[requested].id else pane.pageId) }.takeIf { it >= 0 } ?: min(pane.index, next.lastIndex)
        val geometry = before.size != next.size || next.indices.any {
            val a = before[it]; val b = next[it]
            a.w != b.w || a.h != b.h || a.id != b.id
        }
        pages = next
        pane.pages = pages
        setIndex(index)
        if (geometry) layoutDoc() else sheets.forEachIndexed { i, s -> sheets[i] = s.copy(page = next[s.page.pos]) }
        invalidate()
    }

    private fun setIndex(index: Int) {
        if (pane.pageId != pages[index].id && desk.active == pane && !writing) desk.select(emptyList())
        pane.index = index
        pane.pageId = pages[index].id
    }

    fun go(i: Int) {
        if (pages.isEmpty()) return
        setIndex(i.coerceIn(pages.indices))
        layoutDoc()
        invalidate()
    }
    fun turn(dir: Int) {
        val range = group(pane.index, pages.size, pane.mode, pane.cover)
        val target = if (dir > 0) range.last + 1 else range.first - 1
        if (target in pages.indices) go(target)
    }
    fun refit() { pane.zoom = 1f; layoutDoc(); invalidate() }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { layoutDoc() }

    private fun layoutDoc() {
        backdrop = null
        fling.forceFinished(true)
        sheets.clear()
        if (width == 0 || height == 0 || pages.isEmpty()) return
        val indices = if (pane.mode == Mode.SCROLL) pages.indices else group(pane.index, pages.size, pane.mode, pane.cover)
        val horizontal = pane.mode == Mode.SPREAD
        val gap = if (horizontal) 5f else 12f
        docW = if (horizontal) indices.sumOf { pages[it].w } + (indices.count() - 1) * gap
            else indices.maxOf { pages[it].w }.toFloat()
        docH = if (horizontal) indices.maxOf { pages[it].h }.toFloat()
            else indices.sumOf { pages[it].h } + (indices.count() - 1) * gap
        var offset = 0f
        for (i in indices) {
            val p = pages[i]
            val x = if (horizontal) offset else (docW - p.w) * .5f
            val y = if (horizontal) (docH - p.h) * .5f else offset
            sheets.add(Sheet(p, RectF(x, y, x + p.w, y + p.h)))
            offset += (if (horizontal) p.w else p.h) + gap
        }
        val target = sheets.first { it.page.id == pane.pageId }
        val fitW = max(1f, width - 2 * edge) / docW
        val fitH = max(1f, height - 2 * edge) / (if (horizontal) docH else target.bounds.height())
        base = if (pane.fit == Fit.WIDTH) fitW else min(fitW, fitH)
        ox = (width - ratio * docW) * .5f
        oy = edge - target.bounds.top * ratio
        constrain()
    }
    private fun constrain() {
        fun clamp(v: Float, size: Int, doc: Float): Float =
            if (doc * ratio + 2 * edge < size) (size - doc * ratio) / 2
            else v.coerceIn(size - doc * ratio - edge, edge)
        ox = clamp(ox, width, docW)
        oy = clamp(oy, height, docH)
    }
    private fun local(x: Float, y: Float) = Pt((x - ox) / ratio, (y - oy) / ratio)
    private fun Sheet.point(p: Pt) = Pt(p.x - bounds.left, p.y - bounds.top, p.pressure, p.time)
    private fun sheetAt(p: Pt) = sheets.firstOrNull { it.bounds.contains(p.x, p.y) }
    private fun viewport() = RectF(-ox / ratio, -oy / ratio, (width - ox) / ratio, (height - oy) / ratio)
    fun visibleCenter(id: String): Pt? {
        val s = sheets.find { it.page.id == id } ?: return null
        val r = viewport()
        if (!r.intersect(s.bounds)) return null
        return s.point(Pt(r.centerX(), r.centerY()))
    }
    private fun updateIndex() {
        if (pane.mode != Mode.SCROLL || pages.isEmpty()) return
        val view = viewport()
        val nearest = sheets.maxByOrNull { min(it.bounds.bottom, view.bottom) - max(it.bounds.top, view.top) } ?: return
        setIndex(nearest.page.pos)
    }

    private fun readPage(id: String) {
        if (id in slots || !loading.add(id)) return
        store.submit {
            try {
                val list = store.dao.marks(id).mapTo(ArrayList(), ::Drawing)
                withContext(Dispatchers.Main.immediate) {
                    if (id in current && isAttachedToWindow) slots[id] = list
                    refresh()
                }
            } finally { withContext(Dispatchers.Main.immediate) { loading.remove(id) } }
        }
    }

    private fun raster(key: String, load: () -> Bitmap): Bitmap? {
        media.cached(key)?.let { return it }
        if (key !in loads && key !in failed) {
            loads[key] = scope.launch {
                try { withContext(Dispatchers.IO) { decodePermits.withPermit { load() } } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { failed.add(key); store.notify("部分底图暂时无法读取") }
                finally { loads.remove(key); backdrop = null; postInvalidateOnAnimation() }
            }
        }
        return null
    }

    private fun photo(key: String, side: Int = 1600): Bitmap? = raster("$key@$side") { media.image(key, side) }
    private fun background(c: Canvas, p: Page, r: RectF) {
        drawPaper(c, p)
        val key = p.background ?: return
        val rect = RectF(0f, 0f, p.w.toFloat(), p.h.toFloat())
        if (p.pdfIndex < 0) {
            photo(key, 2048)?.let { c.drawBitmap(it, null, rect, bitmapPaint) }
            return
        }
        val longest = max(p.w, p.h)
        val low = 768f / longest
        val preview = Media.Tile(key, p.pdfIndex, max(1, (p.w * low).roundToInt()), max(1, (p.h * low).roundToInt()))
        raster(preview.key) { media.tile(preview) }?.let { c.drawBitmap(it, null, rect, bitmapPaint) }
        if (ratio <= low || pinching) return
        val scale = min(16f, 2f.pow(ceil(log2(ratio))))
        val tw = ceil(p.w * scale).toInt()
        val th = ceil(p.h * scale).toInt()
        val size = 640
        val firstX = max(0, (r.left * scale).toInt() / size * size)
        val firstY = max(0, (r.top * scale).toInt() / size * size)
        for (y in firstY until min(th, ceil(r.bottom * scale).toInt()) step size)
            for (x in firstX until min(tw, ceil(r.right * scale).toInt()) step size) {
                val tile = Media.Tile(key, p.pdfIndex, tw, th, x, y, min(size, tw - x), min(size, th - y))
                val bitmap = raster(tile.key) { media.tile(tile) } ?: continue
                c.drawBitmap(bitmap, null, RectF(x / scale, y / scale, (x + tile.w) / scale, (y + tile.h) / scale), bitmapPaint)
            }
    }

    // Record the steady scene just once during a stroke. Only the live path changes on each sample.
    @RequiresApi(29)
    private class Backdrop {
        val node = RenderNode("Paper and committed ink")
        fun replay(canvas: Canvas, w: Int, h: Int, record: (Canvas) -> Unit) {
            if (node.setPosition(0, 0, w, h) || !node.hasDisplayList()) {
                val buffer = node.beginRecording(w, h)
                try { record(buffer) } finally { node.endRecording() }
            }
            canvas.drawRenderNode(node)
        }
    }
    private var backdrop: Backdrop? = null
    private fun refresh() {
        backdrop = null
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        canvas.withSave {
            clipRect(0, 0, width, height)
            val wet = writing && action == Tool.PEN
            if (wet && Build.VERSION.SDK_INT >= 29 && isHardwareAccelerated) {
                val layer = backdrop ?: Backdrop().also { backdrop = it }
                layer.replay(this, width, height, ::drawScene)
            } else drawScene(this)
            if (wet) {
                translate(ox, oy)
                scale(ratio, ratio)
                for (s in sheets) if (s.page.id in current) withSave {
                    clipRect(s.bounds)
                    drawPath(nib.path, brushColor)
                }
            }
        }
    }

    private fun drawScene(canvas: Canvas) {
        val view = viewport()
        current.clear()
        val selected = if (desk.active == pane) desk.selected.mapTo(hashSetOf()) { it.id } else emptySet()
        val selectedBox = RectF()
        canvas.withSave {
            translate(ox, oy)
            scale(ratio, ratio)
            for (s in sheets) {
                if (!RectF.intersects(view, s.bounds)) continue
                val id = s.page.id
                current.add(id)
                readPage(id)
                withSave {
                    translate(s.bounds.left, s.bounds.top)
                    val localView = RectF(view).apply { offset(-s.bounds.left, -s.bounds.top) }
                    val w = s.bounds.width()
                    val h = s.bounds.height()
                    drawRect(0f, 1f, w + 1f, h + 2f, paperShadow)
                    clipRect(0f, 0f, w, h)
                    background(this, s.page, localView)
                    for (d in slots[id].orEmpty()) {
                        val isSelected = d.mark.id in selected
                        if (!isSelected && !RectF.intersects(localView, d.bounds)) continue
                        if (desk.whole && d.mark.id in erased) continue
                        withSave {
                            if (isSelected) {
                                translate(displacement.x, displacement.y)
                                selectedBox.union(RectF(d.bounds).apply { offset(s.bounds.left + displacement.x, s.bounds.top + displacement.y) })
                            }
                            if (d.mark.id in erased) clipOutPath(eraserPath.path)
                            d.draw(this) { photo(it) }
                        }
                    }
                }
            }
        }
        slots.keys.retainAll(current)
        if (!selectedBox.isEmpty) {
            val r = RectF(ox + selectedBox.left * ratio, oy + selectedBox.top * ratio,
                ox + selectedBox.right * ratio, oy + selectedBox.bottom * ratio).apply { inset(-5 * dp, -5 * dp) }
            canvas.drawRoundRect(r, 5 * dp, 5 * dp, outline)
        }
        if (writing && action == Tool.LASSO && !moving) canvas.drawPath(loop, outline)
        if (writing && action == Tool.ERASER) canvas.drawCircle(pointer.x, pointer.y, desk.eraser * ratio / 2, outline)
    }

    private var stylus = -1
    private var penNear = 0L
    private var writing = false
    private var action = Tool.PEN
    private var start: Sheet? = null
    private var origin = Pt(0f, 0f)
    private var pointer = origin
    private var displacement = origin
    private var moving = false
    private var pen = desk.pen
    private var began = 0L
    private val trace = ArrayList<Pt>()
    private var nib = Nib(pen.brush, pen.width)
    private var brushColor = brushPaint(pen.brush, pen.color, pen.opacity)
    private var snap: List<Pt>? = null
    private var anchor = origin
    private val loop = Path()
    private val erased = hashSetOf<String>()
    private var eraserPath = Nib(Brush.BALL, 0f, true)
    private val hold = Runnable {
        if (writing && action == Tool.PEN && desk.shape) {
            Shapes.snap(trace)?.let { regular ->
                snap = regular
                nib = Nib(pen.brush, pen.width).apply { regular.forEach(::append) }
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                invalidate()
            }
        }
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        if (isPen(e, 0)) penNear = e.eventTime
        return super.onHoverEvent(e)
    }
    private fun isPen(e: MotionEvent, i: Int) = e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS ||
        e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val kind = e.actionMasked
        val idx = e.actionIndex
        val down = kind == MotionEvent.ACTION_DOWN || kind == MotionEvent.ACTION_POINTER_DOWN
        val up = kind == MotionEvent.ACTION_UP || kind == MotionEvent.ACTION_POINTER_UP
        if (kind == MotionEvent.ACTION_CANCEL) { cancelInput(); stylus = -1; return true }
        if (down && isPen(e, idx)) {
            cancelInput()
            stylus = e.getPointerId(idx)
            penNear = e.eventTime
            requestUnbufferedDispatch(e)
            begin(e, idx, true)
        }
        if (stylus >= 0) {
            val i = e.findPointerIndex(stylus)
            if (i >= 0) {
                penNear = e.eventTime
                if (kind == MotionEvent.ACTION_MOVE) advance(e, i)
                if (up && idx == i) {
                    if (Build.VERSION.SDK_INT >= 33 && (e.flags and MotionEvent.FLAG_CANCELED) != 0) cancelInput()
                    else finish(e, i)
                    stylus = -1
                }
            }
            return true
        }
        if (!desk.finger && desk.tool != Tool.READ && e.getToolType(idx) != MotionEvent.TOOL_TYPE_MOUSE) {
            if (kind == MotionEvent.ACTION_DOWN) { cancelInput(); fling.forceFinished(true) }
            return true
        }
        if (e.eventTime - penNear < 320) return true
        if (kind == MotionEvent.ACTION_DOWN) {
            begin(e, 0, desk.finger || e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
        } else if (e.pointerCount >= 2) {
            if (writing) cancelInput()
            pinch(e, up)
        } else if (kind == MotionEvent.ACTION_MOVE) advance(e, 0)
        else if (kind == MotionEvent.ACTION_UP) finish(e, 0)
        return true
    }

    private fun begin(e: MotionEvent, idx: Int, allowInk: Boolean) {
        desk.focus(pane)
        parent?.requestDisallowInterceptTouchEvent(true)
        fling.forceFinished(true)
        pointer = Pt(e.getX(idx), e.getY(idx))
        origin = local(pointer.x, pointer.y)
        val s = sheetAt(origin)
        start = s
        if (s != null) setIndex(s.page.pos)
        action = when {
            desk.tool == Tool.READ -> Tool.READ
            e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER || e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0 -> Tool.ERASER
            else -> desk.tool
        }
        val hitSelection = s != null && desk.selected.any { it.page == s.page.id && Drawing(it).hit(s.point(origin), 14 * dp / ratio) }
        writing = s != null && action != Tool.READ && (allowInk || action == Tool.TEXT || hitSelection)
        if (!writing || s == null) { startPan(e, idx); return }
        pen = desk.pen
        if (pen.color == INK && darkPaper(s.page.paper) && s.page.background == null) pen = pen.copy(color = WARM)
        began = e.eventTime
        anchor = origin
        snap = null
        trace.clear()
        moving = action == Tool.LASSO && hitSelection
        if (!moving) desk.select(emptyList())
        loop.rewind()
        loop.moveTo(pointer.x, pointer.y)
        nib = Nib(pen.brush, pen.width)
        brushColor = brushPaint(pen.brush, pen.color, pen.opacity)
        eraserPath = Nib(Brush.BALL, 0f, true)
        sample(pointer.x, pointer.y, e.getPressure(idx), e.eventTime)
        invalidate()
    }

    private fun advance(e: MotionEvent, i: Int) {
        if (!writing) { pan(e, i); return }
        for (j in 0 until e.historySize) sample(e.getHistoricalX(i, j), e.getHistoricalY(i, j), e.getHistoricalPressure(i, j), e.getHistoricalEventTime(j))
        sample(e.getX(i), e.getY(i), e.getPressure(i), e.eventTime)
        invalidate()
    }

    private fun sample(x: Float, y: Float, pressure: Float, time: Long) {
        val s = start ?: return
        pointer = Pt(x, y)
        val p = local(x, y).copy(pressure = if (pressure > 0f) pressure else .5f, time = (time - began).toInt())
        val last = trace.lastOrNull()
        if (last != null && p.distance(last) * ratio < .45f) return
        trace.add(p)
        when (action) {
            Tool.PEN -> {
                if (anchor.distance(p) * ratio > 3 * dp) {
                    if (snap != null) {
                        snap = null
                        nib = Nib(pen.brush, pen.width).apply { trace.dropLast(1).forEach(::append) }
                    }
                    anchor = p
                    removeCallbacks(hold)
                    if (desk.shape) postDelayed(hold, 440)
                }
                if (snap == null) nib.append(p)
            }
            Tool.ERASER -> {
                val hit = s.point(p)
                eraserPath.append(hit.copy(pressure = desk.eraser, time = 0))
                val n = if (last == null) 1 else ceil(p.distance(last) / (desk.eraser * .4f)).toInt().coerceIn(1, 512)
                val list = slots[s.page.id].orEmpty()
                for (k in 1..n) {
                    val check = if (last == null || k == n) hit else s.point(last + (p - last) * (k.toFloat() / n))
                    for (d in list) if (d.mark.kind == Kind.STROKE && d.mark.id !in erased &&
                        (!desk.highlighterOnly || d.mark.brush == Brush.HIGHLIGHT) && d.hit(check, desk.eraser / 2)) erased.add(d.mark.id)
                }
            }
            Tool.LASSO -> if (moving) {
                displacement = p - origin
                desk.dragHint = dropTarget(x, y)?.first?.pane?.takeIf { it != pane }
            } else loop.lineTo(x, y)
            else -> Unit
        }
    }

    private fun dropTarget(x: Float, y: Float): Pair<BookView, Pt>? {
        val from = IntArray(2)
        val to = IntArray(2)
        getLocationOnScreen(from)
        for (target in listOfNotNull(desk.left.view, desk.right?.view)) {
            target.getLocationOnScreen(to)
            val p = target.local(x + from[0] - to[0], y + from[1] - to[1])
            if (target.sheetAt(p) != null && x + from[0] - to[0] in 0f..target.width.toFloat()) return target to p
        }
        return null
    }

    private fun finish(e: MotionEvent, i: Int) {
        val s = start
        if (!writing || s == null) {
            endPan(e, i)
            return
        }
        sample(e.getX(i), e.getY(i), e.getPressure(i), e.eventTime)
        when (action) {
            Tool.PEN -> {
                val pts = snap ?: trace
                val parts = mutableListOf<Mark>()
                // Split at sheet boundaries so moving a stroke later cannot reveal ink from its neighbour.
                for (sheet in sheets) {
                    if (sheet.page.id !in current) continue
                    val buf = ArrayList<Pt>()
                    fun flush() {
                        if (buf.isEmpty()) return
                        val mark = Mark(page = sheet.page.id, brush = pen.brush, width = pen.width, color = pen.color,
                            opacity = pen.opacity, points = Samples.encode(buf))
                        parts.add(mark)
                        slots[sheet.page.id]?.let { it.add(Drawing(mark)); pending.add(mark.id) }
                        buf.clear()
                    }
                    for (k in pts.indices) {
                        val pt = pts[k]
                        val inside = sheet.bounds.contains(pt.x, pt.y)
                        if (k > 0) {
                            val prev = pts[k - 1]
                            if (inside != sheet.bounds.contains(prev.x, prev.y)) {
                                val edgePt = sheet.point(if (inside) prev else pt)
                                buf.add(edgePt.copy(x = edgePt.x.coerceIn(0f, sheet.bounds.width()), y = edgePt.y.coerceIn(0f, sheet.bounds.height())))
                            }
                        }
                        if (inside) buf.add(sheet.point(pt)) else flush()
                        if (buf.size >= Samples.LIMIT - 1) { val last = buf.last(); flush(); buf.add(last) }
                    }
                    flush()
                }
                if (parts.isNotEmpty()) store.edit(replaceMarks(emptyList(), parts))
            }
            Tool.ERASER -> {
                val erasedDrawings = slots[s.page.id].orEmpty().filter { it.mark.id in erased }
                val next = if (desk.whole) emptyList() else erasedDrawings.mapNotNull { d ->
                    val id = (d.holes.lastOrNull()?.time ?: 0) + 1
                    val localPath = trace.map { d.mark.local(s.point(it)).copy(pressure = desk.eraser / d.mark.scale, time = id) }
                    val all = d.holes + localPath
                    if (all.size > Samples.LIMIT) { store.notify("局部擦除次数过多，可改用整笔擦除"); d.mark }
                    else d.mark.copy(holes = Samples.encode(all))
                }
                if (erasedDrawings.isNotEmpty()) store.edit(replaceMarks(erasedDrawings.map { it.mark }, next))
            }
            Tool.LASSO -> if (moving) {
                val old = desk.selected
                dropTarget(pointer.x, pointer.y)?.let { (view, p) ->
                    val dest = view.sheetAt(p) ?: return@let
                    val new = old.map { it.transform(s.point(origin), dest.point(p)).copy(page = dest.page.id) }
                    desk.focus(view.pane)
                    view.setIndex(dest.page.pos)
                    desk.replace(old, new)
                }
            } else {
                val polygon = trace.map { s.point(it) }
                val drawings = slots[s.page.id].orEmpty()
                val selected = if (polygon.size < 4) listOfNotNull(drawings.lastOrNull { it.hit(s.point(origin), 10 * dp / ratio) })
                    else drawings.filter { it.inside(polygon) }
                desk.select(selected.map { it.mark })
            }
            Tool.TEXT -> desk.editText = textMark(s.page.id, "", 20f, pen.color, false, 0, s.point(origin))
            Tool.READ -> Unit
        }
        cancelInput()
    }

    private fun cancelInput() {
        removeCallbacks(hold)
        writing = false
        backdrop = null
        moving = false
        start = null
        trace.clear()
        erased.clear()
        displacement = Pt(0f, 0f)
        desk.dragHint = null
        tracker?.recycle()
        tracker = null
        pinching = false
        invalidate()
    }

    private var panStart = Pt(0f, 0f)
    private var panOffset = panStart
    private var pinching = false
    private var span = 0f
    private var focusPoint = panStart
    private var ignorePan = false
    private fun startPan(e: MotionEvent, i: Int) {
        panStart = Pt(e.getX(i), e.getY(i))
        panOffset = Pt(ox, oy)
        ignorePan = false
        tracker?.recycle()
        tracker = VelocityTracker.obtain().apply { addMovement(e) }
    }
    private fun pan(e: MotionEvent, i: Int) {
        if (ignorePan || tracker == null) return
        tracker?.addMovement(e)
        ox = panOffset.x + e.getX(i) - panStart.x
        oy = panOffset.y + e.getY(i) - panStart.y
        constrain()
        updateIndex()
        invalidate()
    }
    private fun endPan(e: MotionEvent, i: Int) {
        val velocity = tracker ?: return
        if (!ignorePan) {
            val dx = e.getX(i) - panStart.x
            val dy = e.getY(i) - panStart.y
            if (pane.mode != Mode.SCROLL && abs(dx) > max(46 * dp, width * .11f) &&
                abs(dx) > abs(dy) * 1.2f && abs(ox - panOffset.x) < 16 * dp) turn(if (dx < 0) 1 else -1)
            else if (pane.mode == Mode.SCROLL) {
                velocity.computeCurrentVelocity(1000, ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat())
                if (docH * ratio + edge * 2 > height && abs(velocity.yVelocity) > 140 * dp) {
                    fling.fling(0, oy.roundToInt(), 0, velocity.yVelocity.toInt(), 0, 0,
                        (height - docH * ratio - edge).roundToInt(), edge.roundToInt())
                    postInvalidateOnAnimation()
                }
            }
            if (hypot(dx, dy) <= 4 * dp) performClick()
        }
        tracker?.recycle()
        tracker = null
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun computeScroll() {
        if (fling.computeScrollOffset()) {
            oy = fling.currY.toFloat()
            constrain()
            updateIndex()
            postInvalidateOnAnimation()
        }
    }
    private fun pinch(e: MotionEvent, up: Boolean) {
        ignorePan = true
        val center = Pt((e.getX(0) + e.getX(1)) / 2, (e.getY(0) + e.getY(1)) / 2)
        val distance = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)).coerceAtLeast(1f)
        if (pinching && !up) {
            val pivot = local(focusPoint.x, focusPoint.y)
            pane.zoom = (pane.zoom * distance / span).coerceIn(.5f, 5f)
            ox = center.x - pivot.x * ratio
            oy = center.y - pivot.y * ratio
            constrain()
            updateIndex()
        }
        span = distance
        focusPoint = center
        pinching = !up
        invalidate()
    }
    companion object { private val decodePermits = Semaphore(2) }
}
