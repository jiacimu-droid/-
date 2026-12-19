package cn.paperink.note.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.util.UUID

fun uid() = UUID.randomUUID().toString()
fun now() = System.currentTimeMillis()
const val WARM = 0xfff6f4ef.toInt()
const val INK = 0xff292c2b.toInt()
enum class Size(val title: String, val w: Int, val h: Int) {
    A4("A4", 595, 842), B5("B5", 499, 709), LONG("竖屏长页", 595, 1200), WIDE("横屏宽页", 960, 600)
}
enum class Pattern(val title: String) {
    BLANK("空白"), WIDE("宽横线"), RULED("中横线"), NARROW("窄横线"), GRID("方格"), DOTS("点阵"),
    CORNELL("康奈尔"), COMPARE("双栏对比"), TASKS("待办清单"), REVIEW("艾宾浩斯复习表")
}
enum class Brush(val title: String) { PEN("钢笔"), BALL("圆珠笔"), HIGHLIGHT("荧光笔"), PENCIL("铅笔"), CALLIGRAPHY("行书笔") }
enum class Kind { STROKE, IMAGE, TEXT }

@Entity(tableName = "entries", indices = [Index("parent"), Index("remoteSource")])
data class Entry(
    @PrimaryKey val id: String = uid(), val name: String, val parent: String? = null,
    val folder: Boolean = false, val cover: Int = 0, val favorite: Boolean = false,
    val pinned: Boolean = false, val deleted: Long? = null, val modified: Long = now(),
    val opened: Long = 0, val lastPage: String? = null, val rev: Long = 1,
    val remoteSource: String? = null, val sourceVersion: String? = null, val unread: Boolean = false
)

@Entity(tableName = "pages", indices = [Index("book", "pos")],
    foreignKeys = [ForeignKey(Entry::class, ["id"], ["book"], onDelete = ForeignKey.CASCADE)])
data class Page(
    @PrimaryKey val id: String = uid(), val book: String, val pos: Int = 0,
    val w: Int = 595, val h: Int = 842, val paper: Int = WARM, val pattern: Pattern = Pattern.BLANK,
    val background: String? = null, val pdfIndex: Int = -1,
    val bookmark: String = "", val outline: String = ""
) {
    fun blank() = copy(id = uid(), background = null, pdfIndex = -1, bookmark = "", outline = "")
}

@Entity(tableName = "marks", indices = [Index("page", "z")],
    foreignKeys = [ForeignKey(Page::class, ["id"], ["page"], onDelete = ForeignKey.CASCADE)])
data class Mark(
    @PrimaryKey val id: String = uid(), val page: String, val z: Long = now(), val kind: Kind = Kind.STROKE,
    val brush: Brush = Brush.PEN, val color: Int = INK, val width: Float = 2f, val opacity: Float = 1f,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val points: ByteArray = byteArrayOf(),
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val holes: ByteArray = byteArrayOf(),
    val x: Float = 0f, val y: Float = 0f, val scale: Float = 1f, val angle: Float = 0f,
    val payload: String = "", val w: Float = 0f, val h: Float = 0f, val bold: Boolean = false,
    val fill: Int = 0, val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f
)

@Entity(tableName = "pens")
data class Pen(
    @PrimaryKey val id: String = uid(), val pos: Int, val brush: Brush = Brush.PEN,
    val width: Float = 1.8f, val color: Int = INK, val opacity: Float = 1f
)
fun defaultPens() = listOf(
    Pen(pos = 0), Pen(pos = 1, brush = Brush.BALL, width = 1.6f, color = 0xff355d94.toInt()),
    Pen(pos = 2, color = 0xffb64a36.toInt()),
    Pen(pos = 3, brush = Brush.HIGHLIGHT, width = 13f, color = 0xfff1bd34.toInt(), opacity = .4f),
    Pen(pos = 4, brush = Brush.PENCIL, width = 1.4f, color = 0xff556459.toInt(), opacity = .8f)
)

enum class Stage { DIRTY, EXPORTING, UPLOADING, SYNCED, RETRY, AUTH }
@Entity(tableName = "sync", foreignKeys = [ForeignKey(Entry::class, ["id"], ["book"], onDelete = ForeignKey.CASCADE)])
data class SyncRecord(@PrimaryKey val book: String, val sent: Long = 0, val remote: String? = null,
                      val stage: Stage = Stage.DIRTY, val error: String? = null, val account: String = "")

@Dao
interface Notes {
    @Query("SELECT * FROM entries ORDER BY pinned DESC, modified DESC") fun library(): Flow<List<Entry>>
    @Query("SELECT * FROM entries") suspend fun all(): List<Entry>
    @Query("SELECT * FROM entries WHERE id=:id") suspend fun entry(id: String): Entry?
    @Upsert suspend fun put(item: Entry)
    @Query("DELETE FROM entries WHERE id IN (:ids)") suspend fun purge(ids: List<String>)
    @Query("UPDATE entries SET rev=rev+1, modified=:at WHERE id=:id") suspend fun touch(id: String, at: Long = now())
    @Query("UPDATE entries SET opened=:at, unread=0 WHERE id=:id") suspend fun open(id: String, at: Long = now())
    @Query("UPDATE entries SET lastPage=:page WHERE id=:id") suspend fun position(id: String, page: String)
    @Query("SELECT * FROM pages WHERE book=:book AND pos>=0 ORDER BY pos") fun watch(book: String): Flow<List<Page>>
    @Query("SELECT * FROM pages WHERE book=:book AND pos>=0 ORDER BY pos") suspend fun pages(book: String): List<Page>
    @Query("SELECT * FROM pages WHERE id=:id AND pos>=0") suspend fun page(id: String): Page?
    @Upsert suspend fun pages(rows: List<Page>)
    @Query("UPDATE pages SET pos=-1 WHERE id IN (:ids)") suspend fun archivePages(ids: List<String>)
    @Query("DELETE FROM pages WHERE pos<0") suspend fun discardArchived()
    @Query("""INSERT INTO marks (id,page,z,kind,brush,color,width,opacity,points,holes,x,y,scale,angle,
        payload,w,h,bold,fill,`left`,top,`right`,bottom)
        SELECT lower(hex(randomblob(16))),:dest,z,kind,brush,color,width,opacity,points,holes,x,y,scale,angle,
        payload,w,h,bold,fill,`left`,top,`right`,bottom FROM marks WHERE page=:source""")
    suspend fun duplicateMarks(source: String, dest: String)
    @Query("SELECT * FROM marks WHERE page=:page AND EXISTS(SELECT 1 FROM pages WHERE id=:page AND pos>=0) ORDER BY z,id") suspend fun marks(page: String): List<Mark>
    @Upsert suspend fun marks(rows: List<Mark>)
    @Delete suspend fun removeMarks(rows: List<Mark>)
    @Query("SELECT DISTINCT p.book FROM pages p LEFT JOIN marks m ON p.id=m.page WHERE p.pos>=0 AND (instr(lower(p.bookmark),lower(:q))>0 OR instr(lower(p.outline),lower(:q))>0 OR (m.kind='TEXT' AND instr(lower(m.payload),lower(:q))>0))") suspend fun search(q: String): List<String>
    @Query("SELECT background FROM pages WHERE background IS NOT NULL UNION SELECT payload FROM marks WHERE kind='IMAGE'") suspend fun assets(): List<String>
    @Query("SELECT * FROM pens ORDER BY pos") fun pens(): Flow<List<Pen>>
    @Query("SELECT COUNT(*) FROM pens") suspend fun penCount(): Int
    @Upsert suspend fun savePens(rows: List<Pen>)
    @Query("DELETE FROM pens") suspend fun clearPens()
    @Query("SELECT * FROM sync WHERE book=:id") suspend fun status(id: String): SyncRecord?
    @Query("SELECT * FROM sync") fun statuses(): Flow<List<SyncRecord>>
    @Upsert suspend fun saveSync(row: SyncRecord)
    @Query("UPDATE sync SET stage='DIRTY' WHERE book=:id") suspend fun dirty(id: String)
}

@Database(entities = [Entry::class, Page::class, Mark::class, Pen::class, SyncRecord::class], version = 1)
abstract class PaperDb : RoomDatabase() { abstract fun notes(): Notes }

// A deleted folder hides its subtree without rewriting individual deletion dates.
class Tree(items: List<Entry>) {
    val byId = items.associateBy { it.id }
    private val children = items.groupBy { it.parent }
    fun ancestors(id: String?): List<Entry> {
        val result = ArrayList<Entry>()
        var next = id
        val visited = HashSet<String>()
        while (next != null && visited.add(next)) {
            val item = byId[next] ?: break
            result.add(item)
            next = item.parent
        }
        return result.asReversed()
    }
    fun visible(id: String?) = ancestors(id).none { it.deleted != null }
    fun subtree(id: String): List<Entry> = buildList {
        val queue = ArrayDeque<String>()
        val seen = hashSetOf<String>()
        queue.add(id)
        while (queue.isNotEmpty()) {
            val key = queue.removeFirst()
            if (seen.add(key)) {
                byId[key]?.let { add(it) }
                children[key]?.forEach { queue.add(it.id) }
            }
        }
    }
}
