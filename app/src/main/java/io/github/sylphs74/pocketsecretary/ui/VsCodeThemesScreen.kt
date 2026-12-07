package io.github.sylphs74.pocketsecretary.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.data.ThemeMode
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar

/** Open VSX で VS Code の配色テーマを検索して取り込む。 */
@Composable
fun VsCodeThemesScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val results by vm.ovsxResults.collectAsStateWithLifecycle()
    val loading by vm.ovsxLoading.collectAsStateWithLifecycle()
    val installing by vm.ovsxInstalling.collectAsStateWithLifecycle()
    val installed by vm.vsThemes.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    var query by rememberSaveable { mutableStateOf("") }
    // 最初は人気順（ダウンロード数順）で表示
    LaunchedEffect(Unit) { if (results.isEmpty()) vm.searchVsThemes("") }

    val systemDark = isSystemInDarkTheme()
    val preferDark = when (s.themeMode) { ThemeMode.SYSTEM -> systemDark; ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val installedExt = installed.map { it.id.substringBeforeLast('.') }.toSet()

    Scaffold(topBar = { BackTopBar("VS Code テーマを探す", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("テーマ名で検索（例: dracula, one dark, tokyo night）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { vm.searchVsThemes(query) }),
                    trailingIcon = {
                        IconButton(onClick = { vm.searchVsThemes(query) }) { Icon(Icons.Filled.Search, contentDescription = "検索") }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Text(
                    if (query.isBlank()) "人気順（Open VSX のダウンロード数）" else "「$query」の検索結果",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            items(results, key = { it.id }) { e ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${e.namespace} ・ ${formatCount(e.downloads)} DL",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (e.description.isNotBlank()) {
                                Text(e.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        when {
                            installing == e.id -> CircularProgressIndicator(Modifier.size(28.dp).padding(4.dp))
                            e.id.lowercase() in installedExt -> Text("取り込み済み", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            else -> FilledTonalButton(onClick = { vm.installVsTheme(e, preferDark) }, enabled = installing == null) { Text("取り込む") }
                        }
                    }
                }
            }
            item {
                Text(
                    "テーマは各作者のライセンスで配布されています。配色（色の値）だけをアプリ用に変換して保存します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

private fun formatCount(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.1fK".format(n / 1_000.0)
    else -> n.toString()
}
