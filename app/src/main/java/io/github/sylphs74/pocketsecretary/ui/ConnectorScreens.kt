package io.github.sylphs74.pocketsecretary.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.connect.ConnectorInfo
import io.github.sylphs74.pocketsecretary.connect.ConnectorStatus
import io.github.sylphs74.pocketsecretary.connect.GoogleConnector
import io.github.sylphs74.pocketsecretary.connect.MarketServer
import io.github.sylphs74.pocketsecretary.connect.McpConnector
import io.github.sylphs74.pocketsecretary.connect.McpMarketplace
import io.github.sylphs74.pocketsecretary.connect.OAuth2
import io.github.sylphs74.pocketsecretary.connect.Office365Connector
import io.github.sylphs74.pocketsecretary.connect.SpecConnector
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PocketSecretary", text))
}

private fun statusText(s: ConnectorStatus) = when (s) {
    ConnectorStatus.Ready -> "使えます"
    is ConnectorStatus.NeedsLogin -> s.reason
    is ConnectorStatus.NeedsSetup -> s.reason
}

// ===================== 連携の一覧 =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectorsScreen(vm: SettingsViewModel, onMarket: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val reg = vm.c.connectors
    val list by reg.list.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf<String?>(null) }
    var urlDialog by remember { mutableStateOf(false) }
    // 接続確認の結果（連携の id → OK か・説明）
    var tests by remember { mutableStateOf(mapOf<String, Pair<Boolean, String>>()) }
    var mcpDialog by remember { mutableStateOf(false) }

    fun message(m: String) = scope.launch { snackbar.showSnackbar(m) }
    fun task(id: String, block: suspend () -> String) {
        busy = id
        scope.launch {
            val r = runCatching { block() }.getOrElse { if (it is CancellationException) throw it else "失敗しました: ${it.message}" }
            busy = null
            reg.refreshState()
            if (r.isNotBlank()) message(r)
        }
    }

    // Google：端末の予定・連絡先の許可
    val devicePerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        reg.refreshState()
        message(if (r.values.all { it }) "端末の予定・連絡先を使えるようにしました" else "許可されなかった項目は使えません（端末の設定 → アプリ → 権限 から変更できます）")
    }
    // 仕様ファイルの取り込み
    val specPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        task("spec") {
            val text = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }
                ?: error("ファイルを読めませんでした")
            "「${reg.addSpec(text).name}」を追加しました"
        }
    }

    Scaffold(topBar = { BackTopBar("外部サービス連携", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "ポケットセクレタリーが、メール・予定・連絡先・タスクなどを代わりに確認・作成します（削除はしません）。" +
                        "会話で「未読メールをまとめて」「明日 10 時に打ち合わせを入れて」のように頼んでください。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { SectionHeader("連携") }
            items(list, key = { it.connector.id }) { info ->
                ConnectorCard(
                    info = info,
                    busy = busy == info.connector.id,
                    onEnabled = { reg.setEnabled(info.connector.id, it) },
                    onSetting = { k, v -> reg.setSetting(info.connector.id, k, v) },
                    onLogin = {
                        when (val c = info.connector) {
                            is GoogleConnector -> devicePerms.launch(GoogleConnector.PERMISSIONS)
                            else -> if (info.status is ConnectorStatus.NeedsSetup) message((info.status as ConnectorStatus.NeedsSetup).reason)
                            else runCatching { reg.oauth(c.id)?.startLogin(context) ?: error("ログインに対応していません") }
                                .onFailure { message("ログインを始められません: ${it.message}") }
                        }
                    },
                    onLogout = { reg.logout(info.connector.id); message("ログアウトしました") },
                    onRefresh = { task(info.connector.id) { reg.refreshMcp(info.connector.id); "操作の一覧を取得しました" } },
                    onRemove = { reg.remove(info.connector.id); message("削除しました") },
                    testResult = tests[info.connector.id],
                    onTest = {
                        val id = info.connector.id
                        busy = id
                        tests = tests - id
                        scope.launch {
                            val r = runCatching { reg.test(id) }
                            busy = null
                            r.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                            tests = tests + (id to (r.isSuccess to (r.getOrNull() ?: r.exceptionOrNull()?.message ?: "つながりませんでした")))
                        }
                    },
                    settingValue = { key -> reg.store.setting(info.connector.id, key) },
                )
            }

            item { SectionHeader("連携を追加") }
            item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onMarket) { Text("マーケットプレースから MCP を追加") }
                    OutlinedButton(onClick = { mcpDialog = true }) { Text("MCP サーバーを URL で追加") }
                    OutlinedButton(onClick = { specPicker.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("仕様ファイル（JSON）を追加") }
                    OutlinedButton(onClick = { urlDialog = true }) { Text("仕様を URL から追加") }
                }
                if (busy == "spec") CircularProgressIndicator(Modifier.padding(16.dp).size(20.dp), strokeWidth = 2.dp)
            }
            item {
                Text(
                    "連携仕様（pocketsecretary-connector/1）は誰でも作れます。書き方はリポジトリの docs/CONNECTOR_SPEC.md を参照してください。",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { SectionHeader("登録に使う値") }
            item {
                SetupValue("Office365・その他 OAuth のリダイレクト URI", OAuth2.REDIRECT_URI) { copy(context, it); message("コピーしました") }
            }
            item { Box(Modifier.size(48.dp)) }
        }
    }

    if (urlDialog) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { urlDialog = false },
            title = { Text("仕様を URL から追加") },
            text = { OutlinedTextField(url, { url = it }, label = { Text("JSON の URL") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    urlDialog = false
                    task("spec") { "「${reg.addSpecFromUrl(url).name}」を追加しました" }
                }, enabled = url.startsWith("http")) { Text("追加") }
            },
            dismissButton = { TextButton(onClick = { urlDialog = false }) { Text("キャンセル") } },
        )
    }
    if (mcpDialog) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var headers by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { mcpDialog = false },
            title = { Text("MCP サーバーを追加") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("名前") }, singleLine = true)
                    OutlinedTextField(url, { url = it }, label = { Text("URL（Streamable HTTP）") }, singleLine = true)
                    // 入力中は見えるように（入力欄を離れると伏せる）
                    var headersFocused by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        headers, { headers = it },
                        label = { Text("ヘッダー（任意。1 行に「名前: 値」）") },
                        minLines = 2,
                        visualTransformation = if (headersFocused) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.onFocusChanged { headersFocused = it.isFocused },
                    )
                    Text("ログインが必要なサーバーは、追加後に「ログイン」を押してください。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    mcpDialog = false
                    task("mcp") { "「${reg.addMcp(name, url, headers).name}」を追加しました" }
                }, enabled = url.startsWith("http")) { Text("追加") }
            },
            dismissButton = { TextButton(onClick = { mcpDialog = false }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun SetupValue(label: String, value: String, onCopy: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Text(value, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { onCopy(value) }) { Text("コピー") }
    }
}

@Composable
private fun ConnectorCard(
    info: ConnectorInfo,
    busy: Boolean,
    onEnabled: (Boolean) -> Unit,
    onSetting: (String, String) -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
    testResult: Pair<Boolean, String>?,
    onTest: () -> Unit,
    settingValue: (String) -> String,
) {
    val c = info.connector
    var open by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        statusText(info.status),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (info.status == ConnectorStatus.Ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                    if (c is GoogleConnector) Text(c.scopeText(), style = MaterialTheme.typography.bodySmall)
                }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Switch(checked = info.enabled, onCheckedChange = onEnabled)
            }
            Text(c.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)

            // 設定（クライアント ID・API キーなど）
            c.settings().forEach { f ->
                var value by remember(c.id, f.key) { mutableStateOf(settingValue(f.key)) }
                // 秘密の値も、入力中は見えるように（入力欄を離れると伏せる）
                var focused by remember(c.id, f.key) { mutableStateOf(false) }
                OutlinedTextField(
                    value, { value = it; onSetting(f.key, it) },
                    label = { Text(f.label) },
                    supportingText = { if (f.hint.isNotBlank()) Text(f.hint) },
                    singleLine = f.key != "headers",
                    minLines = if (f.key == "headers") 2 else 1,
                    visualTransformation = if (f.secret && !focused) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).onFocusChanged { focused = it.isFocused },
                )
            }

            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val needsLogin = info.status is ConnectorStatus.NeedsLogin
                if (c is GoogleConnector && !c.devicePermitted()) TextButton(onClick = onLogin) { Text("端末の予定・連絡先を使う") }
                val canLogin = c is Office365Connector || (c is SpecConnector && c.oauth != null) || (c is McpConnector && c.oauth != null)
                if (canLogin) {
                    if (needsLogin || info.status is ConnectorStatus.NeedsSetup && c !is McpConnector) TextButton(onClick = onLogin, enabled = !busy) { Text("ログイン") }
                    else TextButton(onClick = onLogout) { Text("ログアウト") }
                }
                // 情報を入れたら、実際につながるかを確かめられる
                TextButton(onClick = onTest, enabled = !busy) { Text("接続確認") }
                if (c is McpConnector) TextButton(onClick = onRefresh, enabled = !busy) { Text("操作を取得") }
                TextButton(onClick = { open = !open }) { Text(if (open) "操作を隠す" else "操作（${c.operations().size}）") }
                if (c.source != "builtin") TextButton(onClick = onRemove) { Text("削除", color = MaterialTheme.colorScheme.error) }
            }
            testResult?.let { (ok, text) ->
                Text(
                    (if (ok) "✓ 接続OK　" else "✗ 接続NG　") + text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (open) {
                c.operations().forEach { o ->
                    Text(
                        "・${o.id}${if (o.write) "（作成）" else ""}: ${o.description}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 1.dp),
                    )
                }
            }
        }
    }
}

// ===================== マーケットプレース =====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun McpMarketScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val reg = vm.c.connectors
    val market = reg.market
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var registries by remember { mutableStateOf(market.registries()) }
    var registry by remember { mutableStateOf(McpMarketplace.OFFICIAL) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<MarketServer>>(emptyList()) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf<MarketServer?>(null) }
    var addRegistry by remember { mutableStateOf(false) }

    fun search(more: Boolean) {
        loading = true
        scope.launch {
            runCatching { market.search(registry, query, if (more) cursor else null) }
                .onSuccess { (items, next) ->
                    results = if (more) (results + items).distinctBy { it.url } else items
                    cursor = next
                    searched = true
                }
                .onFailure { if (it !is CancellationException) snackbar.showSnackbar("検索に失敗しました: ${it.message}") }
            loading = false
        }
    }

    Scaffold(topBar = { BackTopBar("MCP マーケットプレース", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "MCP Registry（公式マーケットプレース）から、インターネット経由で使える MCP サーバー（Streamable HTTP）を探して追加します。" +
                        "同じ API のマーケットプレース（サブレジストリ）も追加できます。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    registries.forEach { r ->
                        FilterChip(
                            selected = r == registry,
                            onClick = { registry = r; results = emptyList(); searched = false },
                            label = { Text(if (r == McpMarketplace.OFFICIAL) "公式 MCP Registry" else r.removePrefix("https://").take(30)) },
                        )
                    }
                    TextButton(onClick = { addRegistry = true }) { Text("＋ マーケットプレースを追加") }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(query, { query = it }, label = { Text("検索（例: calendar, notion, github）") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { search(false) }, enabled = !loading, modifier = Modifier.padding(start = 8.dp)) { Text("検索") }
                }
            }
            if (searched && results.isEmpty() && !loading) {
                item { Text("インターネット経由で使えるサーバーは見つかりませんでした", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(results, key = { it.url }) { s ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(s.title, style = MaterialTheme.typography.titleSmall)
                        Text("${s.name}  v${s.version}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(s.description, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(s.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (s.headers.any { it.required } || s.variables.any { it.required }) {
                                Text("API キーなどの入力が必要", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                            } else Box(Modifier.weight(1f))
                            Button(onClick = { installing = s }) { Text("追加") }
                        }
                    }
                }
            }
            if (cursor != null) {
                item { TextButton(onClick = { search(true) }, enabled = !loading, modifier = Modifier.padding(16.dp)) { Text("さらに読み込む") } }
            }
            if (loading) item { CircularProgressIndicator(Modifier.padding(24.dp)) }
            item { Box(Modifier.size(48.dp)) }
        }
    }

    installing?.let { s ->
        val values = remember(s.url) { mutableStateOf(mapOf<String, String>()) }
        var running by remember(s.url) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!running) installing = null },
            title = { Text("「${s.title}」を追加") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("接続先: ${s.url}", style = MaterialTheme.typography.bodySmall)
                    (s.variables + s.headers).forEach { f ->
                        var focused by remember(f.name) { mutableStateOf(false) }
                        OutlinedTextField(
                            values.value[f.name] ?: f.default,
                            { v -> values.value = values.value + (f.name to v) },
                            label = { Text(f.name + if (f.required) "（必須）" else "") },
                            supportingText = { if (f.description.isNotBlank()) Text(f.description.take(120)) },
                            singleLine = true,
                            visualTransformation = if (f.secret && !focused) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                            modifier = Modifier.onFocusChanged { focused = it.isFocused },
                        )
                    }
                    Text(
                        "ログインが必要なサーバーは、追加後に連携の一覧で「ログイン」を押してください。" +
                            "外部のサーバーには、AI が判断した内容（検索語など）が送られます。信頼できるものだけ追加してください。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        running = true
                        scope.launch {
                            val r = runCatching { reg.installFromMarket(s, values.value) }
                            running = false
                            installing = null
                            snackbar.showSnackbar(r.fold({ "「${it.name}」を追加しました" }, { "追加できませんでした: ${it.message}" }))
                        }
                    },
                    enabled = !running && (s.variables + s.headers).filter { it.required }.all { (values.value[it.name] ?: it.default).isNotBlank() },
                ) { Text("追加") }
            },
            dismissButton = { TextButton(onClick = { installing = null }, enabled = !running) { Text("キャンセル") } },
        )
    }

    if (addRegistry) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addRegistry = false },
            title = { Text("マーケットプレースを追加") },
            text = {
                Column {
                    Text("MCP Registry API（/v0/servers）に対応した URL を入力します。", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(url, { url = it }, label = { Text("https://…") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { market.addRegistry(url) }
                        .onSuccess { registries = market.registries(); registry = url.trim().trimEnd('/') }
                        .onFailure { scope.launch { snackbar.showSnackbar(it.message.orEmpty()) } }
                    addRegistry = false
                }) { Text("追加") }
            },
            dismissButton = { TextButton(onClick = { addRegistry = false }) { Text("キャンセル") } },
        )
    }
}
