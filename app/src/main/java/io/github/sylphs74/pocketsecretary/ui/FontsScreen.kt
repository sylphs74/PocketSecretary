package io.github.sylphs74.pocketsecretary.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import io.github.sylphs74.pocketsecretary.ui.components.SliderRow
import io.github.sylphs74.pocketsecretary.ui.theme.LocalChatStyle

private const val SAMPLE = "マスター、今日の予定を確認しますね。漢字・ひらがな・カタカナ\nThe quick brown fox jumps over the lazy dog. 0123456789"

@Composable
fun FontsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val fonts by vm.fonts.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importFont) }

    Scaffold(
        topBar = { BackTopBar("フォント", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picker.launch(arrayOf("font/ttf", "font/otf", "font/collection", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream", "*/*")) },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("フォントを登録") },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Card(
                    Modifier.fillMaxWidth().padding(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("会話プレビュー", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(SAMPLE, style = chatTextStyle())
                    }
                }
            }
            item {
                SliderRow("会話・吹き出しの文字サイズ", s.chatScale, 0.8f..1.6f, steps = 7, format = { "${(it * 100).toInt()}%" }) { v ->
                    vm.update { it.copy(chatScale = v) }
                }
            }
            item { SectionHeader("フォント一覧（UI / 会話 を個別に選べます）") }
            items(fonts, key = { it.id }) { f ->
                val family = vm.c.fonts.family(f.id)
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(f.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            if (!f.builtin) {
                                IconButton(onClick = { vm.deleteFont(f) }) { Icon(Icons.Filled.Delete, contentDescription = "削除") }
                            }
                        }
                        Text(
                            "あいう 漢字 ABC abc 123",
                            style = TextStyle(fontFamily = family ?: LocalChatStyle.current.family, fontSize = 18.sp),
                        )
                        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = s.uiFontId == f.id, onClick = { vm.update { it.copy(uiFontId = f.id) } }, label = { Text("UI") })
                            FilterChip(selected = s.chatFontId == f.id, onClick = { vm.update { it.copy(chatFontId = f.id) } }, label = { Text("会話") })
                        }
                    }
                }
            }
            item {
                Text(
                    "TTF / OTF / TTC を登録できます。登録したフォントはアプリ内にコピーされます。\n" +
                        "例: BIZ UDPゴシック、源ノ明朝、M PLUS 1 など（ライセンスを確認のうえ使用してください）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 96.dp),
                )
            }
        }
    }
}
