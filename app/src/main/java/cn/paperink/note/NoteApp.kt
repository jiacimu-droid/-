package cn.paperink.note

import android.app.Application
import androidx.room.Room
import cn.paperink.note.data.*
import cn.paperink.note.io.Media
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class NoteApp : Application() {
    val store by lazy { Store(this, Room.databaseBuilder(this, PaperDb::class.java, "paper.db").build()) }
    val media by lazy { Media(store) }
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(this)
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        media.trim()
    }
}
