package io.github.sylphs74.pocketsecretary.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.core.adapter.asStatelessClient
import io.github.sylphs74.pocketsecretary.ui.AppThemed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * AI が操作するアプリ内ブラウザ。ログインの状態（Cookie）はアプリ内に保たれる。
 * 開いている間だけ動き、閉じれば何も動かない（電池を使わない）。
 */
class BrowserActivity : ComponentActivity(), BrowserDriver {

    companion object {
        private const val EXTRA_TASK = "task"

        fun intent(context: Context, task: String? = null): Intent =
            Intent(context, BrowserActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { task?.let { putExtra(EXTRA_TASK, it) } }
    }

    private val c by lazy { (application as PocketSecretaryApp).container }
    private lateinit var web: WebView
    private var loading = false
    private var agentJob: Job? = null

    // 画面の状態
    private val progress = mutableStateOf<String?>(null)
    private val result = mutableStateOf<String?>(null)
    private val pageTitle = mutableStateOf("")
    private val confirmRequest = mutableStateOf<Pair<String, CompletableDeferred<Boolean>>?>(null)
    private val askRequest = mutableStateOf<Pair<String, CompletableDeferred<String?>>?>(null)
    private val showVault = mutableStateOf(false)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportMultipleWindows(false)
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    loading = true
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    loading = false
                    pageTitle.value = view.title.orEmpty().ifBlank { url.orEmpty() }
                }

                // http(s) 以外（アプリを開くリンクなど）は開かない
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.url.scheme !in setOf("http", "https")
            }
            setDownloadListener { _, _, _, _, _ ->
                Toast.makeText(this@BrowserActivity, "ダウンロードは行いません", Toast.LENGTH_SHORT).show()
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        if (savedInstanceState == null) web.loadUrl("https://www.google.com/") else web.restoreState(savedInstanceState)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })

        setContent { AppThemed { BrowserScreen() } }
        intent.getStringExtra(EXTRA_TASK)?.takeIf { it.isNotBlank() && savedInstanceState == null }?.let { startTask(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_TASK)?.takeIf { it.isNotBlank() }?.let { startTask(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        agentJob?.cancel()
        web.destroy()
        super.onDestroy()
    }

    private fun startTask(input: String) {
        val text = input.trim()
        if (text.startsWith("http://") || text.startsWith("https://")) {
            web.loadUrl(text)
            return
        }
        agentJob?.cancel()
        result.value = null
        agentJob = lifecycleScope.launch {
            progress.value = "準備中…"
            val r = runCatching {
                // 常駐中のキャラクターの接続先を使う（別の AI には切り替えない）
                val ses = c.assistant.session()
                if (io.github.sylphs74.pocketsecretary.core.character.CharacterModule.BROWSER !in ses.modules) {
                    error("このキャラクターの接続先（${ses.adapter.label}）ではブラウザ操作を使えないか、無効になっています")
                }
                BrowserAgent(ses.adapter.asStatelessClient(), this@BrowserActivity, c.vault) { progress.value = it }.run(text)
            }.getOrElse { if (it is kotlinx.coroutines.CancellationException) "中止しました" else "エラー: ${it.message}" }
            progress.value = null
            result.value = r
            // 会話にも結果を残し、ポケットセクレタリーが吹き出しで知らせる
            c.assistant.postBrowserResult(text, r)
        }
    }

    // ---- BrowserDriver ----

    override suspend fun js(script: String): String = suspendCancellableCoroutine { cont ->
        web.evaluateJavascript(script) { v -> if (cont.isActive) cont.resume(v ?: "") }
    }

    override suspend fun navigate(url: String) {
        web.loadUrl(url)
        delay(300)
    }

    override suspend fun back() {
        if (web.canGoBack()) web.goBack()
        delay(300)
    }

    override suspend fun settle() {
        withTimeoutOrNull(15_000) { while (loading) delay(200) }
        delay(700)
    }

    override suspend fun confirm(message: String): Boolean {
        val d = CompletableDeferred<Boolean>()
        confirmRequest.value = message to d
        return d.await().also { confirmRequest.value = null }
    }

    override suspend fun askUser(message: String): String? {
        val d = CompletableDeferred<String?>()
        askRequest.value = message to d
        return d.await().also { askRequest.value = null }
    }

    // ---- 画面 ----

    @Composable
    private fun BrowserScreen() {
        var input by remember { mutableStateOf("") }
        val prog by progress
        val res by result
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        pageTitle.value.ifBlank { "ブラウザ" },
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = { showVault.value = true }) { Icon(Icons.Filled.Key, "パスワード") }
                    IconButton(onClick = { finish() }) { Icon(Icons.Filled.Close, "閉じる") }
                }
                if (prog != null) {
                    Card(Modifier.fillMaxWidth().padding(8.dp, 0.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(prog.orEmpty(), Modifier.padding(start = 8.dp).weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { agentJob?.cancel() }) { Text("中止") }
                        }
                    }
                }
                if (res != null) {
                    Card(Modifier.fillMaxWidth().padding(8.dp, 4.dp)) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(res.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { result.value = null }) { Text("閉じる") }
                        }
                    }
                }
                AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        input, { input = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("してほしいこと（または URL）") },
                        maxLines = 3,
                    )
                    FilledIconButton(
                        onClick = { startTask(input); input = "" },
                        enabled = input.isNotBlank() && prog == null,
                        modifier = Modifier.padding(start = 6.dp),
                    ) { Icon(Icons.AutoMirrored.Filled.Send, "実行") }
                }
            }
        }

        confirmRequest.value?.let { (msg, d) ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text("確定の確認") },
                text = { Text(msg) },
                confirmButton = { TextButton(onClick = { d.complete(true) }) { Text("押してよい") } },
                dismissButton = { TextButton(onClick = { d.complete(false) }) { Text("止める") } },
            )
        }
        askRequest.value?.let { (msg, d) ->
            var answer by remember(msg) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = {},
                title = { Text("確認") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(msg)
                        OutlinedTextField(answer, { answer = it }, placeholder = { Text("答え（ご自身で操作した場合は空欄のまま）") })
                    }
                },
                confirmButton = { TextButton(onClick = { d.complete(answer.ifBlank { "（ユーザーが操作した）" }) }) { Text("続行") } },
                dismissButton = { TextButton(onClick = { d.complete(null) }) { Text("中止") } },
            )
        }
        if (showVault.value) VaultDialog(onClose = { showVault.value = false })
    }

    @Composable
    private fun VaultDialog(onClose: () -> Unit) {
        val list by c.vault.list.collectAsStateWithLifecycle()
        var host by remember { mutableStateOf(Uri.parse(web.url ?: "").host.orEmpty().removePrefix("www.")) }
        var user by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text("ログイン用のアカウント") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "AI がログインするときに、アプリがこのアカウントを入力します（AI にはパスワードを見せません）。暗号化して端末内に保存します。カード番号は保存しません。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    LazyColumn(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        items(list) { cr ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${cr.host} / ${cr.username}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                IconButton(onClick = { c.vault.remove(cr.host, cr.username) }) { Icon(Icons.Filled.Delete, "削除") }
                            }
                        }
                    }
                    OutlinedTextField(host, { host = it }, label = { Text("サイト（例: example.com）") }, singleLine = true)
                    OutlinedTextField(user, { user = it }, label = { Text("ユーザー名・メール") }, singleLine = true)
                    OutlinedTextField(
                        pass, { pass = it }, label = { Text("パスワード") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        c.vault.put(Credential(host, user, pass))
                        user = ""
                        pass = ""
                        Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                    },
                    enabled = host.isNotBlank() && user.isNotBlank() && pass.isNotBlank(),
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = onClose) { Text("閉じる") } },
        )
    }
}
