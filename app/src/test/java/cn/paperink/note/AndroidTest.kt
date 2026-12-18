package cn.paperink.note

import android.graphics.*
import android.os.Looper
import android.view.MotionEvent
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import cn.paperink.note.data.*
import cn.paperink.note.data.Pattern
import cn.paperink.note.ink.*
import cn.paperink.note.io.*
import cn.paperink.note.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w1200dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidTest {
    private val app get() = RuntimeEnvironment.getApplication() as NoteApp
    private lateinit var store: Store
    private val dao get() = store.dao
    private suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        store.submit { done.complete(Unit) }
        withTimeout(10000) { done.await() }
    }
    @Before fun setup() {
        store = Store(app, Room.inMemoryDatabaseBuilder(app, PaperDb::class.java).build())
    }
    @After fun finish() {
        store.scope.cancel()
        store.db.close()
    }

    @Test fun roomUndoRedoAndCrossDocumentMove() = runBlocking {
        val a = Entry(name = "A")
        val b = Entry(name = "B")
        val first = Page(book = a.id)
        val other = Page(book = b.id)
        store.create(a, listOf(first) + List(99) { Page(book = a.id) })
        store.create(b, listOf(other))
        val pen = Mark(page = first.id, points = Samples.encode(listOf(Pt(1f,2f))))
        store.edit(replaceMarks(emptyList(), listOf(pen)))
        store.paper(a.id, null) { it.copy(paper = Color.YELLOW, pattern = Pattern.GRID) }
        flush()
        assertEquals(100, dao.pages(a.id).count { it.paper == Color.YELLOW })
        assertEquals(pen.id, dao.marks(first.id).single().id)
        store.pagesAction(a.id, setOf(first.id), true)
        flush()
        val second = dao.pages(a.id)[1]
        val cloned = dao.marks(second.id).single()
        assertNotEquals(pen.id, cloned.id)
        store.undo(); flush()
        assertTrue(dao.marks(second.id).isEmpty())
        store.redo(); flush()
        assertEquals(cloned.id, dao.marks(second.id).single().id)
        store.move(a.id, second.id, first.id)
        store.pagesAction(a.id, setOf(first.id, second.id), false)
        flush()
        assertEquals(99, dao.pages(a.id).size)
        assertTrue(dao.marks(first.id).isEmpty())
        store.undo(); flush()
        assertEquals(second.id, dao.pages(a.id).first().id)
        assertArrayEquals(pen.points, dao.marks(first.id).single().points)
        store.edit(replaceMarks(listOf(pen), listOf(pen.copy(page = other.id))))
        flush()
        assertEquals(1, dao.marks(other.id).size)
        assertTrue(dao.marks(first.id).isEmpty())
        store.undo(); flush()
        assertTrue(dao.marks(other.id).isEmpty())
        assertEquals(1, dao.marks(first.id).size)
        store.redo(); store.clear(other); flush()
        assertTrue(dao.marks(other.id).isEmpty())
        store.undo(); flush()
        assertEquals(1, dao.marks(other.id).size)
        assertEquals((0..100).toList(), dao.pages(a.id).map { it.pos })
    }

    @Test fun nativePaintMaskAndLongPng() = runBlocking {
        val book = Entry(name = "PNG")
        val pages = List(4) { Page(book = book.id, w = 250, h = 400, paper = Color.WHITE) }
        store.create(book, pages)
        val mark = Mark(page = pages[0].id, brush = Brush.BALL, width = 12f, color = Color.RED,
            points = Samples.encode(listOf(Pt(8f, 40f), Pt(200f, 40f))),
            holes = Samples.encode(listOf(Pt(55f, 40f, 25f))))
        dao.marks(listOf(mark))
        val bytes = ByteArrayOutputStream()
        Export(Media(store)).png(pages, bytes, 250)
        val bmp = BitmapFactory.decodeByteArray(bytes.toByteArray(),0,bytes.size())
        assertEquals(1600, bmp.height)
        assertEquals(Color.WHITE, bmp.getPixel(55,40))
        assertEquals(Color.RED, bmp.getPixel(95,40))
        assertEquals(Color.WHITE, bmp.getPixel(95,440))
    }

    @Test fun driveRestPaginationAndResumableUpload() {
        MockWebServer().use { server ->
            server.start()
            val drive = Drive("test", server.url("/").toString().dropLast(1))
            server.enqueue(MockResponse().setBody("""{"nextPageToken":"p","files":[]}"""))
            server.enqueue(MockResponse().setBody("""{"files":[{"id":"rootA"}]}"""))
            assertEquals("rootA", drive.folder("root", "A's"))
            assertTrue(server.takeRequest().requestUrl!!.queryParameter("q")!!.contains("A\\'s"))
            assertEquals("p", server.takeRequest().requestUrl!!.queryParameter("pageToken"))
            val pdf = File(app.cacheDir, "test.pdf").apply { writeText("%PDF-1.7") }
            server.enqueue(MockResponse().setBody("""{"files":[]}"""))
            server.enqueue(MockResponse().setHeader("Location", server.url("/session")))
            server.enqueue(MockResponse().setBody("""{"id":"abc"}"""))
            assertEquals("abc", drive.put("rootA", Entry(name="note"), null, pdf))
            server.takeRequest()
            assertTrue(server.takeRequest().body.readUtf8().contains("paperId"))
            val put = server.takeRequest()
            assertEquals("PUT", put.method)
            assertEquals("%PDF-1.7", put.body.readUtf8())
        }
    }

    @Test fun pdfOverlayOutlineAndRevisionRace() = runBlocking {
        val b = Entry(name = "测试")
        val pages = List(2) { Page(book = b.id, pos = it, bookmark = "第${it + 1}节") }
        store.create(b, pages)
        val media = Media(store)
        val pdf = media.file(uid())
        Export(media).let { export -> pdf.outputStream().use { export.pdf(pages, it) } }
        val imported = media.pdf(pdf, b.id)
        assertEquals(2, imported.size)
        assertEquals("第2节", imported[1].outline.trim())
        val overlay = media.file(uid())
        dao.pages(imported)
        dao.marks(listOf(Mark(page=imported[0].id, color = Color.RED, width = 15f, brush = Brush.BALL, points=Samples.encode(listOf(Pt(10f,10f), Pt(400f, 10f))))))
        overlay.outputStream().use { Export(media).pdf(imported, it) }
        assertEquals(2, media.pdf(overlay, b.id).size)
        File("build/test-artifacts").mkdirs()
        overlay.copyTo(File("build/test-artifacts/overlay.pdf"), true)
        var count = 0
        val disk = object : CloudDisk {
            override fun folder(parent: String, name: String) = "$parent/$name"
            override fun put(parent: String, item: Entry, previous: String?, pdf: File): String {
                assertEquals("root/PaperInk/01_Handwritten", parent)
                count++
                if (count == 1) runBlocking { dao.touch(item.id) }
                return "remote"
            }
            override fun polished(parent: String) = listOf(CloudFile("id", "test.pdf", "7", parent))
            override fun download(id: String, output: File) { pdf.copyTo(output) }
        }
        val engine = SyncEngine(media, disk, "mock", "PaperInk")
        engine.run()
        assertEquals(Stage.DIRTY, dao.status(b.id)?.stage)
        engine.run(); engine.run()
        assertEquals(2, count)
        assertEquals(Stage.SYNCED, dao.status(b.id)?.stage)
        assertEquals(1, dao.all().count { it.unread })
    }

    @Test fun launchTablet() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        val view = c.get().window.decorView
        assertTrue(view.width > view.height)
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        assertTrue(Color.alpha(bmp.getPixel(400, 300)) > 0)
        File("build/test-artifacts").mkdirs()
        File("build/test-artifacts/library.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        c.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w720dp-h1100dp-port-mdpi")
    fun portraitEditorAndPenPersistence() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val vm = ViewModelProvider(activity.get())[Session::class.java]
        val book = Entry(name = "学习笔记")
        val pens = defaultPens().reversed().mapIndexed { index, p -> p.copy(pos = index) }
        store.pens(pens)
        runBlocking {
            flush()
            assertEquals(pens, dao.pens().first())
            vm.store.create(book, listOf(Page(book = book.id, pattern = Pattern.CORNELL)))
        }
        vm.open(book)
        val main = shadowOf(Looper.getMainLooper())
        val root = activity.get().window.decorView
        val bmp = Bitmap.createBitmap(720, 1100, Bitmap.Config.ARGB_8888)
        val deadline = System.nanoTime() + 4_000_000_000L
        do {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            main.idleFor(50,TimeUnit.MILLISECONDS)
            root.draw(Canvas(bmp))
            Thread.yield()
        } while (vm.desk?.left?.current == null && System.nanoTime() < deadline)
        assertNotNull(vm.desk?.left?.current)
        assertTrue(root.height > root.width)
        main.idleFor(100,TimeUnit.MILLISECONDS)
        root.draw(Canvas(bmp))
        File("build/test-artifacts").mkdirs()
        File("build/test-artifacts/portrait.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        activity.pause().stop().destroy()
    }

    @Test fun splitStylusPressureFingerRejectionAndSpread() {
        val book = Entry(name = "墨迹")
        val pages = List(4) { Page(book = book.id, pos = it, pattern = Pattern.GRID) }
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = c.get()
        val vm = ViewModelProvider(activity)[Session::class.java]
        val live = vm.store
        runBlocking { live.create(book, pages) }
        vm.open(book)
        val desk = requireNotNull(vm.desk)
        val right = Pane(book.id, pages[1].id)
        desk.right = right
        val main = shadowOf(Looper.getMainLooper())
        val root = activity.window.decorView
        val bmp = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        fun pump(until: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                main.idleFor(40,TimeUnit.MILLISECONDS)
                root.draw(Canvas(bmp))
                if (until()) return
                Thread.yield()
            } while (System.nanoTime() < deadline)
            File("build/test-artifacts").mkdirs()
            File("build/test-artifacts/failure.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            fail("Timed out with left=${desk.left.pages.size}, right=${right.pages.size}/${right.index}, history=${live.history.value}, view=${desk.left.view}")
        }
        pump { desk.left.pages.size == 4 && right.index == 1 }
        val v = desk.left.view!!
        fun drag(type: Int, start: Float, end: Float) {
            val prop = MotionEvent.PointerProperties().apply { id = 0; toolType = type }
            for (i in 0..10) {
                val coords = MotionEvent.PointerCoords().apply { x = start + (end - start) * i / 10; y = 150f; pressure = .2f + i * .07f }
                val event = MotionEvent.obtain(1000L, 1000L + i * 10,
                    when (i) { 0 -> MotionEvent.ACTION_DOWN; 10 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE },
                    1, arrayOf(prop), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
                v.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        drag(MotionEvent.TOOL_TYPE_FINGER, 100f, 250f)
        drag(MotionEvent.TOOL_TYPE_STYLUS, 100f, 250f)
        pump { live.history.value.undo == 1 }
        val stroke = runBlocking { live.dao.marks(pages[0].id) }.single()
        val pressure = Samples.decode(stroke.points)
        assertTrue(pressure.first().pressure < pressure.last().pressure)
        assertEquals(1, right.index)
        desk.left.browse(Mode.SPREAD)
        main.idleFor(100, TimeUnit.MILLISECONDS)
        root.draw(Canvas(bmp))
        drag(MotionEvent.TOOL_TYPE_STYLUS, 100f, 470f)
        pump { live.history.value.undo == 2 }
        assertEquals(1, runBlocking { live.dao.marks(pages[1].id) }.size)
        assertEquals(2, runBlocking { live.dao.marks(pages[0].id) }.size)
        desk.use(Tool.READ)
        drag(MotionEvent.TOOL_TYPE_STYLUS, 100f, 180f)
        pump { live.history.value.undo == 2 }
        desk.use(Tool.PEN)
        main.idleFor(100, TimeUnit.MILLISECONDS)
        root.draw(Canvas(bmp))
        File("build/test-artifacts").mkdirs()
        File("build/test-artifacts/split.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        c.pause().stop().destroy()
    }
}
