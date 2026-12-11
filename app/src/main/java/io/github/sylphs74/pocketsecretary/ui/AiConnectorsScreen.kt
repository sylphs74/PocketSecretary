package io.github.sylphs74.pocketsecretary.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.core.connector.AiConnector
import io.github.sylphs74.pocketsecretary.core.connector.InvalidConnectorException
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import io.github.sylphs74.pocketsecretary.ui.components.SettingTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 公開している仕様のページ（PocketSecretary のリポジトリ）。 */
private const val SPEC_URL = "https://github.com/sylphs74/PocketSecretary/blob/main/docs/AI_CONNECTOR_SPEC.md"

/**
 * AI 接続コネクターの一覧と管理。アプリ専用フォルダーの定義ファイル（*.json）を読み込み、キャラクターの「AI の接続先」に出す。
 * 仕様（docs/AI_CONNECTOR_SPEC.md）に沿ったファイルを取り込めば、独自の接続先を追加できる。
 */
@Composable
fun AiConnectorsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val reg = vm.c.aiConnectors
    val list by reg.list.collectAsStateWithLifecycle()
    val errors by reg.errors.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var removing by remember { mutableStateOf<AiConnector?>(null) }
    fun message(m: String) = scope.launch { snackbar.showSnackbar(m) }

    // 画面を開いたら、フォルダーに置かれたファイルを読み直す
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { reg.reload() } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { reg.import(uri) } }
                .onSuccess { message("「${it.name}」を取り込みました。キャラクターの「AI の接続先」で選べます") }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    message("取り込めませんでした: " + ((e as? InvalidConnectorException)?.errors?.joinToString("／") ?: e.message))
                }
        }
    }

    Scaffold(topBar = { BackTopBar("AI 接続コネクター", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "AI の接続先は、定義ファイル（JSON）で決まります。下のフォルダーに置いたファイルは自動で読み込まれ、キャラクターの「AI の接続先」に表示されます。" +
                        "公開している仕様に沿ってファイルを書けば、独自の接続先を追加できます（コードは読み込まず、決められた項目だけを読みます）。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("フォルダー", style = MaterialTheme.typography.labelMedium)
                    Text(reg.folder.absolutePath, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        OutlinedButton(onClick = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text("ファイルを取り込む") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { reg.reload() }
                                message("読み直しました（${reg.list.value.size} 件）")
                            }
                        }) { Text("読み直す") }
                    }
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SPEC_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text("仕様を見る（AI_CONNECTOR_SPEC.md）") }
                }
            }

            if (errors.isNotEmpty()) {
                item { SectionHeader("読み込めなかったファイル") }
                items(errors) { e ->
                    Text(
                        "✗ ${e.file}\n" + e.reasons.joinToString("\n") { "・$it" },
                        Modifier.padding(16.dp, 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            item { SectionHeader("読み込んだコネクター（${list.size}）") }
            items(list, key = { it.id }) { def ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(def.name + if (def.bundled) "（標準）" else "（追加）", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "id: ${def.id} ・ 方式: ${def.protocol.key}" + (if (def.baseUrl.isNotBlank()) " ・ ${def.baseUrl}" else "") +
                                listOfNotNull("画像".takeIf { def.vision }, "Web 検索".takeIf { def.webSearch }, "少しずつ表示".takeIf { def.streaming })
                                    .takeIf { it.isNotEmpty() }?.joinToString("・", prefix = "\nできること: ").orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (def.description.isNotBlank()) Text(def.description, style = MaterialTheme.typography.bodySmall)
                        if (def.bundled) {
                            Text(
                                "API キーと既定のモデルは「設定 → API キーと共通設定」で設定します。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            // 追加したコネクターの API キー・既定のモデル・ベース URL
                            if (def.auth.type != "none") {
                                SettingTextField(
                                    "API キー" + if (def.auth.required) "" else "（任意）", reg.key(def.keyId),
                                    onCommit = { reg.setKey(def.keyId, it) }, secret = true,
                                    supporting = listOf(def.auth.hint, def.auth.url).filter { it.isNotBlank() }.joinToString("　").ifBlank { null },
                                )
                            }
                            SettingTextField(
                                "既定のモデル", reg.model(def.id).ifBlank { def.defaultModel },
                                onCommit = { reg.setModel(def.id, it) },
                                supporting = def.modelSuggestions.takeIf { it.isNotEmpty() }?.joinToString(" / ", prefix = "例: "),
                            )
                            if (def.baseUrlEditable) {
                                SettingTextField("ベース URL", reg.baseUrl(def.id).ifBlank { def.baseUrl }, onCommit = { reg.setBaseUrl(def.id, it) })
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                val s = settings ?: return@TextButton
                                message("${def.name} に接続しています…")
                                scope.launch {
                                    runCatching {
                                        vm.c.composition.build(def, null, s)
                                            .complete("一言で元気に挨拶してください。", listOf(io.github.sylphs74.pocketsecretary.llm.Turn("user", "こんにちは")))
                                    }
                                        .onSuccess { message("✓ 接続OK　${def.name}: ${it.text.take(60)}") }
                                        .onFailure { e -> if (e is CancellationException) throw e else message("✗ 接続NG　${e.message}") }
                                }
                            }) { Text("接続確認") }
                            TextButton(onClick = { removing = def }) {
                                Text(if (def.bundled) "元に戻す" else "削除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.padding(24.dp)) }
        }
    }

    removing?.let { def ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(if (def.bundled) "「${def.name}」を元に戻しますか？" else "「${def.name}」を削除しますか？") },
            text = {
                Text(
                    if (def.bundled) "フォルダーの定義ファイルを消し、アプリに同梱の内容に戻します。"
                    else "フォルダーの定義ファイル（${def.id}）を削除します。この接続先を使っているキャラクターは、接続先を選び直す必要があります。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    reg.remove(def.id)
                    removing = null
                    message(if (def.bundled) "元に戻しました" else "削除しました")
                }) { Text(if (def.bundled) "元に戻す" else "削除") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("キャンセル") } },
        )
    }
}

