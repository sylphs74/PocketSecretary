package io.github.sylphs74.pocketsecretary.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.backup.BackupManager
import io.github.sylphs74.pocketsecretary.backup.BackupPreview
import io.github.sylphs74.pocketsecretary.backup.Conflict
import io.github.sylphs74.pocketsecretary.backup.ExportOptions
import io.github.sylphs74.pocketsecretary.backup.RestoreOptions
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
private fun Check(label: String, checked: Boolean, enabled: Boolean = true, sub: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** 設定・キャラクターのエクスポート／インポート（端末の移行用）。 */
@Composable
fun BackupScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { BackupManager(context.applicationContext, vm.c) }
    val mascots by vm.c.mascots.mascots.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf<String?>(null) }

    // ---- エクスポートの選択 ----
    var allChars by remember { mutableStateOf(true) }
    val chosen = remember { mutableStateMapOf<String, Boolean>() }
    var settings by remember { mutableStateOf(true) }
    var schedules by remember { mutableStateOf(true) }
    var connectors by remember { mutableStateOf(true) }
    var looks by remember { mutableStateOf(true) }
    var chatIds by remember { mutableStateOf(false) }
    var apiKeys by remember { mutableStateOf(false) }
    var passwords by remember { mutableStateOf(false) }
    var encrypt by remember { mutableStateOf(false) }
    var pw1 by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    val needEncrypt = apiKeys || passwords
    val useEncrypt = encrypt || needEncrypt
    val pwOk = !useEncrypt || (pw1.length >= 8 && pw1 == pw2)

    fun message(m: String) = scope.launch { snackbar.showSnackbar(m) }

    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val opt = ExportOptions(
            characters = if (allChars) null else chosen.filterValues { it }.keys,
            settings = settings, schedules = schedules, connectors = connectors, looks = looks,
            chatIds = chatIds, apiKeys = apiKeys, passwords = passwords,
            password = if (useEncrypt) pw1.toCharArray() else null,
        )
        busy = if (useEncrypt) "暗号化して書き出しています…" else "書き出しています…"
        scope.launch {
            val r = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { manager.export(it, opt) } ?: error("ファイルを作れませんでした")
            }
            opt.password?.fill(' ')
            busy = null
            message(r.fold({ "書き出しました" }, { if (it is CancellationException) "中止しました" else "書き出せませんでした: ${it.message}" }))
        }
    }

    // ---- インポート ----
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var askPassword by remember { mutableStateOf(false) }
    var importPw by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<BackupPreview?>(null) }

    fun inspect(uri: Uri, password: CharArray?) {
        busy = "読み込んで確認しています…"
        scope.launch {
            val r = runCatching { context.contentResolver.openInputStream(uri)?.use { manager.inspect(it, password) } ?: error("ファイルを開けませんでした") }
            password?.fill(' ')
            busy = null
            r.onSuccess { preview = it; askPassword = false; importPw = "" }
                .onFailure { e ->
                    when (e) {
                        is BackupManager.NeedPassword -> askPassword = true
                        is CancellationException -> Unit
                        else -> { message("読み込めませんでした: ${e.message}"); askPassword = false }
                    }
                }
        }
    }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        pickedUri = uri
        inspect(uri, null)
    }

    Scaffold(topBar = { BackTopBar("バックアップと移行", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "機種変更などのために、設定やキャラクターをファイルに書き出し、ほかの端末で読み込めます。自動では同期しません。" +
                        "会話・通知の本文、ChatGPT などのログインの状態は含みません（移行先でログインし直してください）。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { SectionHeader("書き出す") }
            item { Check("すべてのキャラクター", allChars) { allChars = it } }
            if (!allChars) {
                mascots.forEach { m ->
                    item(key = "c-${m.id}") {
                        Check("　${m.name}", chosen[m.id] == true) { chosen[m.id] = it }
                    }
                }
            }
            item { Check("アプリの設定", settings, sub = "表示・音声・通知の報告・テーマなど") { settings = it } }
            item { Check("定期実行", schedules) { schedules = it } }
            item { Check("外部サービス連携の構成", connectors, sub = "連携仕様・MCP サーバーの登録（ログインの状態は含みません）") { connectors = it } }
            item { Check("テーマ・フォント", looks) { looks = it } }
            item {
                Check("会話の識別子", chatIds, sub = "ChatGPT の会話 URL・OpenAI の会話 ID。個人を特定しうる情報です") { chatIds = it }
            }
            item { Check("AI の API キー", apiKeys, sub = "含めるときは暗号化が必須です") { apiKeys = it } }
            item { Check("ブラウザのパスワード・連携の設定値", passwords, sub = "含めるときは暗号化が必須です") { passwords = it } }
            item {
                Check(
                    "パスワードで暗号化する", useEncrypt, enabled = !needEncrypt,
                    sub = "AES-256-GCM（鍵は Argon2id でパスワードから作成）。パスワードを忘れると復元できません",
                ) { encrypt = it }
            }
            if (useEncrypt) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            pw1, { pw1 = it }, label = { Text("パスワード（8 文字以上）") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            pw2, { pw2 = it }, label = { Text("パスワード（確認）") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            isError = pw2.isNotEmpty() && pw1 != pw2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            item {
                val anyChar = allChars || chosen.values.any { it }
                Button(
                    onClick = { createDoc.launch("PocketSecretary-backup-${LocalDate.now()}.pjbak") },
                    enabled = busy == null && pwOk && (anyChar || settings || schedules || connectors || looks),
                    modifier = Modifier.padding(16.dp),
                ) { Text("ファイルに書き出す") }
            }

            item { SectionHeader("読み込む") }
            item {
                Text(
                    "書き出したファイルを選ぶと、内容を確認してから復元できます。復元のあとはアプリが再起動します。",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                OutlinedButton(onClick = { openDoc.launch(arrayOf("*/*")) }, enabled = busy == null, modifier = Modifier.padding(16.dp)) {
                    Text("ファイルを選んで読み込む")
                }
            }
            busy?.let { b ->
                item {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(b, Modifier.padding(start = 8.dp))
                    }
                }
            }
            item { Box(Modifier.size(48.dp)) }
        }
    }

    if (askPassword) {
        AlertDialog(
            onDismissRequest = { askPassword = false; importPw = "" },
            title = { Text("パスワードを入力") },
            text = {
                OutlinedTextField(
                    importPw, { importPw = it }, label = { Text("書き出したときのパスワード") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            },
            confirmButton = {
                TextButton(onClick = { pickedUri?.let { inspect(it, importPw.toCharArray()) }; importPw = "" }, enabled = importPw.isNotEmpty()) { Text("開く") }
            },
            dismissButton = { TextButton(onClick = { askPassword = false; importPw = "" }) { Text("キャンセル") } },
        )
    }

    preview?.let { p ->
        val policy = remember(p) { mutableStateMapOf<String, Conflict>().apply { p.characters.forEach { put(it.id, if (it.exists) Conflict.SKIP else Conflict.OVERWRITE) } } }
        var rSettings by remember(p) { mutableStateOf(p.hasSettings) }
        var rSchedules by remember(p) { mutableStateOf(p.hasSchedules) }
        var rConnectors by remember(p) { mutableStateOf(p.hasConnectors) }
        var rLooks by remember(p) { mutableStateOf(p.hasLooks) }
        var rChatIds by remember(p) { mutableStateOf(p.hasChatIds) }
        var rSecrets by remember(p) { mutableStateOf(p.hasSecrets) }
        var running by remember(p) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!running) { manager.discard(p); preview = null } },
            title = { Text("復元する内容") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    run {
                        Text(
                            "作成: ${p.created.take(16).replace('T', ' ')} ・ アプリ ${p.appVersion}${if (p.encrypted) " ・ 暗号化" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    p.characters.forEach { ch ->
                        androidx.compose.runtime.key(ch.id) {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(ch.name + if (ch.exists) "（この端末に同じキャラクターがあります）" else "", style = MaterialTheme.typography.bodyMedium)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Conflict.entries.filter { ch.exists || it != Conflict.RENAME }.forEach { c ->
                                        FilterChip(selected = policy[ch.id] == c, onClick = { policy[ch.id] = c }, label = { Text(if (!ch.exists && c == Conflict.OVERWRITE) "追加" else c.label, style = MaterialTheme.typography.labelSmall) })
                                    }
                                }
                            }
                        }
                    }
                    if (p.hasSettings) run { Check("アプリの設定", rSettings) { rSettings = it } }
                    if (p.hasSchedules) run { Check("定期実行（いまの定期実行は置き換わります）", rSchedules) { rSchedules = it } }
                    if (p.hasConnectors) run { Check("外部サービス連携の構成", rConnectors) { rConnectors = it } }
                    if (p.hasLooks) run { Check("テーマ・フォント", rLooks) { rLooks = it } }
                    if (p.hasChatIds) run { Check("会話の識別子", rChatIds) { rChatIds = it } }
                    if (p.hasSecrets) run { Check("API キー・パスワード（この端末の鍵で暗号化し直します）", rSecrets) { rSecrets = it } }
                    if (running) run { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !running,
                    onClick = {
                        running = true
                        scope.launch {
                            val r = runCatching {
                                manager.restore(p, RestoreOptions(policy.toMap(), rSettings, rSchedules, rConnectors, rLooks, rChatIds, rSecrets))
                            }
                            running = false
                            preview = null
                            r.onSuccess { restart(context) }.onFailure { message(it.message ?: "復元できませんでした") }
                        }
                    },
                ) { Text("復元して再起動") }
            },
            dismissButton = { TextButton(enabled = !running, onClick = { manager.discard(p); preview = null }) { Text("キャンセル") } },
        )
    }
}

/** 復元した内容を読み込み直すため、アプリを再起動する（常駐していたら起動後に再開）。 */
private fun restart(context: android.content.Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    val i = Intent.makeRestartActivityTask(launch.component).putExtra("after_restore", true)
    context.startActivity(i)
    (context as? Activity)?.finishAffinity()
    Runtime.getRuntime().exit(0)
}
