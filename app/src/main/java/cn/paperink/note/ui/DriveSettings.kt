package cn.paperink.note.ui

import android.app.Activity
import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.unit.dp
import cn.paperink.note.LocalSession
import cn.paperink.note.data.Stage
import cn.paperink.note.sync.*
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await

@Composable fun DriveSettings(close: () -> Unit) {
    val state = LocalSession.current
    val store = state.store
    val prefs = store.prefs
    val activity = requireNotNull(LocalActivity.current)
    val client = remember { Identity.getAuthorizationClient(activity) }
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf(prefs.getString(DriveJobs.ACCOUNT, null)) }
    var root by remember { mutableStateOf(prefs.getString(DriveJobs.ROOT, "PaperInk") ?: "PaperInk") }
    var report by remember { mutableStateOf(prefs.getString(DriveJobs.REPORT, null)) }
    var busy by remember { mutableStateOf(false) }
    val records by remember { store.dao.statuses() }.collectAsState(emptyList())
    DisposableEffect(Unit) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, k ->
            if (k == DriveJobs.REPORT) report = p.getString(k, null)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    fun fail(e: Exception) { report = "授权未完成，请检查 Google Play 服务及 OAuth 配置。 ${e.message.orEmpty()}"; busy = false }
    fun savePath() { root = root.trim().trim('/'); prefs.edit().putString(DriveJobs.ROOT, root).apply() }
    fun bind(result: AuthorizationResult) {
        scope.launch {
            try {
                require(DriveAuth.scopes.all { it.scopeUri in result.grantedScopes }) { "需要两项网盘授权" }
                val email = withContext(Dispatchers.IO) { Drive(requireNotNull(result.accessToken)).email() }
                account = email
                savePath()
                prefs.edit().putString(DriveJobs.ACCOUNT, email).apply()
                report = "等待网络连接并同步"
                DriveJobs.start(state.app)
            } catch (e: Exception) { fail(e) }
            finally { busy = false }
        }
    }
    val resolve = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        try {
            if (it.resultCode == Activity.RESULT_OK) bind(client.getAuthorizationResultFromIntent(it.data))
            else { busy = false; report = "已取消授权" }
        } catch (e: Exception) { fail(e) }
    }
    Sheet("设置  /  云同步", close, width = 510) {
        RowItem("Google Drive", Icons.Outlined.Cloud, account != null) {}
        Text(account ?: "尚未绑定，笔记仅保存在本机。", color = Pine)
        Field(root, "网盘根目录") { root = it }
        Label("01_Handwritten  ·  依照资料库层级上传 PDF\n02_Polished  ·  自动接收精排 PDF")
        Text("启用后将上传全部本地笔记。为读取外部服务放入回传目录的 PDF，需要网盘只读权限，另需管理本应用创建的文件。应用只在指定目录查找回传内容。", color = Muted)
        if (account != null) {
            Label("已同步 ${records.count { it.stage == Stage.SYNCED }} 本  ·  待处理 ${records.count { it.stage != Stage.SYNCED }} 本")
            Button({
                savePath()
                report = "已加入同步队列"
                DriveJobs.start(state.app)
            }, enabled = root.trim().trim('/').isNotBlank(), shape = Round) { Text("保存目录并立即同步") }
        }
        Button({
            busy = true
            scope.launch {
                try {
                    val result = client.authorize(DriveAuth.request(account)).await()
                    if (result.hasResolution()) resolve.launch(IntentSenderRequest.Builder(requireNotNull(result.pendingIntent)).build())
                    else bind(result)
                } catch (e: Exception) { fail(e) }
            }
        }, enabled = !busy && root.trim().trim('/').isNotBlank(), shape = Round) {
            Text(if (busy) "正在授权…" else if (account == null) "绑定 Google Drive" else "重新授权")
        }
        if (account != null) TextButton({ DriveJobs.disconnect(store); account = null; report = null }) { Text("解除本机绑定", color = Rust) }
        report?.let { Label(it) }
    }
}
