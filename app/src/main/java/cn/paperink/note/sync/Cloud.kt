package cn.paperink.note.sync

import android.accounts.Account
import android.content.Context
import cn.paperink.note.data.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class CloudFile(val id: String, val name: String, val version: String, val parent: String)
interface CloudDisk {
    fun folder(parent: String, name: String): String
    fun put(parent: String, item: Entry, previous: String?, pdf: File): String
    fun polished(parent: String): List<CloudFile>
    fun download(id: String, output: File)
}

object DriveAuth {
    // drive.file alone cannot see PDFs written by an external AI service.
    val scopes = listOf("drive.file", "drive.readonly").map { Scope("https://www.googleapis.com/auth/$it") }
    fun request(email: String? = null): AuthorizationRequest = AuthorizationRequest.builder().apply {
        setRequestedScopes(scopes)
        if (!email.isNullOrBlank()) setAccount(Account(email, "com.google"))
    }.build()

    suspend fun disk(context: Context, email: String): Drive {
        val auth = Identity.getAuthorizationClient(context).authorize(request(email)).await()
        val token = auth.accessToken
        if (auth.hasResolution() || token.isNullOrBlank()) throw AuthRequired()
        return Drive(token).also { if (!it.email().equals(email, true)) throw AuthRequired() }
    }
}
class AuthRequired : IOException("请在云同步设置中重新授权 Google Drive")
class CloudError(val status: Int) : IOException("Google Drive 请求失败（$status）")

class Drive(private val token: String, private val host: String = "https://www.googleapis.com") : CloudDisk {
    private val json = "application/json; charset=utf-8".toMediaType()
    private val folders = mutableMapOf<Pair<String, String>, String>()
    private val folderType = "application/vnd.google-apps.folder"
    private fun request(path: String, params: Map<String, String> = emptyMap()): Request.Builder {
        val url = (host + path).toHttpUrl().newBuilder()
        params.forEach { (k, v) -> url.addQueryParameter(k, v) }
        return Request.Builder().url(url.build()).header("Authorization", "Bearer $token")
    }
    private fun <T> call(req: Request.Builder, read: (ResponseBody) -> T): T =
        client.newCall(req.build()).execute().use { res ->
            if (res.code == 401) throw AuthRequired()
            if (!res.isSuccessful) throw CloudError(res.code)
            read(requireNotNull(res.body))
        }
    private fun obj(req: Request.Builder) = call(req) { JSONObject(it.string()) }
    fun email(): String = obj(request("/drive/v3/about", mapOf("fields" to "user(emailAddress)")))
        .getJSONObject("user").getString("emailAddress")
    private fun esc(name: String) = name.replace("\\", "\\\\").replace("'", "\\'")
    private fun list(q: String): List<JSONObject> = buildList {
        var page = ""
        do {
            val params = mutableMapOf("q" to "trashed=false and ($q)", "pageSize" to "200",
                "fields" to "nextPageToken,files(id,name,mimeType,version,parents,appProperties)")
            if (page.isNotEmpty()) params["pageToken"] = page
            val result = obj(request("/drive/v3/files", params))
            val files = result.getJSONArray("files")
            repeat(files.length()) { add(files.getJSONObject(it)) }
            page = result.optString("nextPageToken")
        } while (page.isNotEmpty())
    }
    override fun folder(parent: String, name: String): String = folders.getOrPut(parent to name) {
        val q = "'${esc(parent)}' in parents and name='${esc(name)}' and mimeType='$folderType'"
        list(q).firstOrNull()?.getString("id") ?: run {
            val data = JSONObject().put("name", name).put("mimeType", folderType).put("parents", JSONArray().put(parent))
            obj(request("/drive/v3/files").post(data.toString().toRequestBody(json))).getString("id")
        }
    }
    override fun put(parent: String, item: Entry, previous: String?, pdf: File): String {
        val file = if (previous == null) {
            list("appProperties has { key='paperId' and value='${esc(item.id)}' }").firstOrNull()
        } else try {
            obj(request("/drive/v3/files/$previous", mapOf("fields" to "id,parents,trashed"))).takeUnless { it.optBoolean("trashed") }
        } catch (e: CloudError) { if (e.status == 404) null else throw e }
        val id = file?.getString("id")
        val meta = JSONObject().put("name", item.name + ".pdf")
            .put("appProperties", JSONObject().put("paperId", item.id).put("revision", item.rev.toString()))
        val params = mutableMapOf("uploadType" to "resumable", "fields" to "id")
        if (id == null) meta.put("parents", JSONArray().put(parent))
        else {
            val old = file.optJSONArray("parents")?.optString(0).orEmpty()
            if (old != parent) {
                params["addParents"] = parent
                if (old.isNotBlank()) params["removeParents"] = old
            }
        }
        val init = request("/upload/drive/v3/files" + (id?.let { "/$it" } ?: ""), params)
            .header("X-Upload-Content-Type", "application/pdf")
            .header("X-Upload-Content-Length", pdf.length().toString())
            .method(if (id == null) "POST" else "PATCH", meta.toString().toRequestBody(json))
        val location = client.newCall(init.build()).execute().use { res ->
            if (res.code == 401) throw AuthRequired()
            if (!res.isSuccessful) throw CloudError(res.code)
            requireNotNull(res.header("Location")).toHttpUrl()
        }
        val base = host.toHttpUrl()
        require(location.scheme == base.scheme && location.host == base.host && location.port == base.port)
        val upload = Request.Builder().url(location).header("Authorization", "Bearer $token")
            .put(pdf.asRequestBody("application/pdf".toMediaType()))
        return obj(upload).getString("id")
    }
    override fun polished(parent: String): List<CloudFile> = buildList {
        val queue = ArrayDeque<String>()
        val seen = hashSetOf<String>()
        queue.add(parent)
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            if (!seen.add(p)) continue
            for (f in list("'$p' in parents and (mimeType='application/pdf' or mimeType='$folderType')")) {
                val id = f.getString("id")
                if (f.getString("mimeType") == folderType) queue.add(id)
                else add(CloudFile(id, f.getString("name"), f.getString("version"), p))
            }
        }
    }
    override fun download(id: String, output: File) {
        call(request("/drive/v3/files/$id", mapOf("alt" to "media"))) { body ->
            output.outputStream().use { body.byteStream().copyTo(it) }
        }
    }
    companion object {
        private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build()
    }
}
