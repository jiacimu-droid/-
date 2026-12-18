package cn.paperink.note

import android.os.Bundle
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import cn.paperink.note.data.*
import cn.paperink.note.ink.*
import cn.paperink.note.sync.DriveJobs
import cn.paperink.note.ui.*
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as NoteApp
        setContent {
            val state = viewModel<Session> { Session(app) }
            val snackbar = remember { SnackbarHostState() }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                if (uris.isNotEmpty()) state.receive?.invoke(uris)
                state.receive = null
            }
            val exporter = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) result.data?.data?.let { state.write?.invoke(it) }
                state.write = null
            }
            state.pick = { types, callback -> state.receive = callback; picker.launch(types) }
            state.save = { name, type, callback ->
                state.write = callback
                exporter.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    this.type = type
                    putExtra(android.content.Intent.EXTRA_TITLE, name)
                })
            }
            LaunchedEffect(Unit) { app.store.messages.collect { snackbar.showSnackbar(it, duration = SnackbarDuration.Short) } }
            val entries by remember { app.store.dao.library() }.collectAsState(emptyList())
            CompositionLocalProvider(LocalSession provides state) {
                MaterialTheme(colorScheme = scheme) {
                    Box(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().imePadding()) {
                        val desk = state.desk
                        val screens = rememberSaveableStateHolder()
                        if (desk == null) screens.SaveableStateProvider("library") { Library(entries) }
                        else key(desk) { Editor(desk, entries) }
                        if (state.progress != null) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                            Surface(Modifier.align(Alignment.BottomCenter).padding(20.dp), shape = Round, color = Coal) {
                                Text(state.progress.orEmpty(), color = Paper, modifier = Modifier.padding(16.dp))
                            }
                        }
                        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        DriveJobs.start(applicationContext)
    }
}

val LocalSession = staticCompositionLocalOf<Session> { error("Missing Note session") }
val documentTypes = arrayOf("application/pdf", "image/*", "application/vnd.ms-powerpoint",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation")

class Session(val app: NoteApp) : ViewModel() {
    val store = app.store
    val media = app.media
    var desk by mutableStateOf<Desk?>(null)
    var progress by mutableStateOf<String?>(null)
    var receive: ((List<Uri>) -> Unit)? = null
    var write: ((Uri) -> Unit)? = null
    lateinit var pick: (Array<String>, (List<Uri>) -> Unit) -> Unit
    lateinit var save: (String, String, (Uri) -> Unit) -> Unit

    fun run(label: String, block: suspend () -> Unit) {
        if (progress != null) { store.notify("请等待当前任务完成"); return }
        progress = label
        store.scope.launch {
            try { block() } catch (e: Exception) { store.notify(e.message ?: "操作失败") }
            finally { withContext(Dispatchers.Main) { progress = null } }
        }
    }
    fun open(entry: Entry) {
        store.clearHistory()
        store.submit { store.dao.open(entry.id) }
        desk = Desk(store, entry)
    }
    fun close(pane: Pane) {
        val page = pane.pageId
        store.submit {
            if (page != null) store.dao.position(pane.book, page)
            DriveJobs.save(app, pane.book, true)
        }
    }
    fun leave() {
        desk?.let { d -> d.right?.let(::close); close(d.left) }
        store.clearHistory()
        desk = null
    }
    fun import(parent: String?) = pick(documentTypes) { uris ->
        run("正在导入 ${uris.size} 个文件…") {
            val title = media.name(uris.first()).substringBeforeLast('.').ifBlank { "导入笔记" }
            val book = Entry(name = title, cover = 2, parent = parent)
            val pages = uris.flatMap { media.import(it, book.id) }
            store.create(book, pages)
            withContext(Dispatchers.Main) { open(book) }
        }
    }
}
