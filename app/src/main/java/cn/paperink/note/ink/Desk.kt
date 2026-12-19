package cn.paperink.note.ink

import androidx.compose.runtime.*
import cn.paperink.note.data.*

enum class Tool { PEN, ERASER, LASSO, TEXT, READ }
enum class Fit { WIDTH, PAGE }
class Pane(val book: String, start: String? = null) {
    var pendingPage: String? = null
    var view: BookView? = null
    var pageId by mutableStateOf(start)
    var index by mutableIntStateOf(0)
    var mode by mutableStateOf(Mode.SCROLL)
    var cover by mutableStateOf(false)
    var fit by mutableStateOf(Fit.WIDTH)
    var zoom by mutableFloatStateOf(1f)
    var pages by mutableStateOf(emptyList<Page>())
    val current get() = pages.getOrNull(index)
    fun go(i: Int) { view?.go(i) }
    fun browse(mode: Mode, cover: Boolean = this.cover) {
        this.mode = mode
        this.cover = cover
        fit = if (mode == Mode.SCROLL) Fit.WIDTH else Fit.PAGE
        view?.refit()
    }
}

class Desk(val store: Store, book: Entry) {
    val left = Pane(book.id, book.lastPage)
    var right by mutableStateOf<Pane?>(null)
    var active by mutableStateOf(left)
    var ratio by mutableFloatStateOf(.5f)
    var tool by mutableStateOf(Tool.PEN)
    var pen by mutableStateOf(defaultPens().first())
    var finger by mutableStateOf(store.prefs.getBoolean("finger", false))
    var shape by mutableStateOf(store.prefs.getBoolean("shape", true))
    var whole by mutableStateOf(true)
    var highlighterOnly by mutableStateOf(false)
    var eraser by mutableFloatStateOf(18f)
    var selected by mutableStateOf(emptyList<Mark>())
    var clipboard by mutableStateOf(emptyList<Mark>())
    var editText by mutableStateOf<Mark?>(null)
    var dragHint by mutableStateOf<Pane?>(null)

    fun focus(pane: Pane) {
        if (active != pane) { select(emptyList()); active = pane }
    }
    fun select(marks: List<Mark>) {
        selected = marks
        left.view?.invalidate()
        right?.view?.invalidate()
    }
    fun use(tool: Tool) {
        this.tool = tool
        if (tool != Tool.LASSO) select(emptyList())
    }
    fun replace(old: List<Mark>, updated: List<Mark>) {
        if (tool == Tool.READ) return
        store.edit(replaceMarks(old, updated))
        select(updated)
    }
    fun transform(scale: Float = 1f, angle: Float = 0f) {
        val anchor = center(selected)
        replace(selected, selected.map { it.transform(anchor, anchor, scale, angle) })
    }
    fun paste() {
        val dest = active.current ?: return
        val from = center(clipboard)
        val to = active.view?.visibleCenter(dest.id) ?: Pt(dest.w * .5f, dest.h * .5f)
        use(Tool.LASSO)
        replace(emptyList(), clipboard.mapIndexed { i, mark ->
            mark.transform(from, to).copy(page = dest.id, id = uid(), z = now() + i)
        })
    }
    fun center(marks: List<Mark>): Pt {
        val boxes = marks.map { Drawing(it).bounds }
        return Pt((boxes.minOf { it.left } + boxes.maxOf { it.right }) / 2,
            (boxes.minOf { it.top } + boxes.maxOf { it.bottom }) / 2)
    }
}
