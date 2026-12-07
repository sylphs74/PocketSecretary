package io.github.sylphs74.pocketsecretary.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.data.Palette
import io.github.sylphs74.pocketsecretary.data.ThemeMode
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.RadioRow
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import io.github.sylphs74.pocketsecretary.ui.components.SwitchRow
import io.github.sylphs74.pocketsecretary.ui.theme.paletteSwatch
import io.github.sylphs74.pocketsecretary.theme.vscode.VsTheme
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

@Composable
fun ThemeScreen(vm: SettingsViewModel, onBrowseVsCode: () -> Unit, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val vsThemes by vm.vsThemes.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    var confirmDelete by remember { mutableStateOf<VsTheme?>(null) }
    val dark = when (s.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val systemDark = isSystemInDarkTheme()
    val preferDark = when (s.themeMode) { ThemeMode.SYSTEM -> systemDark; ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importVsThemeFile(it, preferDark) } }

    Scaffold(topBar = { BackTopBar("テーマ", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { SectionHeader("明るさ") }
            ThemeMode.entries.forEach { m ->
                item { RadioRow(m.label, selected = s.themeMode == m) { vm.update { it.copy(themeMode = m) } } }
            }
            item {
                SwitchRow("ダーク時は真っ黒の背景", "有機 EL 画面で省電力", s.pureBlack) { v -> vm.update { it.copy(pureBlack = v) } }
            }
            item { SectionHeader("配色") }
            Palette.entries.forEach { p ->
                if (p == Palette.DYNAMIC && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@forEach
                if (p == Palette.VSCODE) return@forEach
                item {
                    val selected = s.palette == p
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { vm.update { it.copy(palette = p) } }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val colors = if (p == Palette.DYNAMIC) {
                                listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiary)
                            } else paletteSwatch(p, dark)
                            colors.forEach { col ->
                                Box(
                                    Modifier.size(32.dp).clip(CircleShape).background(col)
                                        .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                )
                            }
                        }
                        Text(p.label, Modifier.weight(1f).padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                        if (selected) Text("使用中", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            item { SectionHeader("VS Code テーマ") }
            item {
                Text(
                    "VS Code の配色テーマを取り込んで、アプリの配色にできます。VS Code テーマ使用中は、明暗はテーマ側で決まります。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            vsThemes.forEach { t ->
                item(key = "vs-" + t.id) {
                    val selected = s.palette == Palette.VSCODE && s.vscodeThemeId == t.id
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.selectVsTheme(t) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VsSwatch(t)
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(t.label, style = MaterialTheme.typography.bodyLarge)
                            Text(t.extension + if (t.palette.dark) " ・ ダーク" else " ・ ライト",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (selected) Text("使用中", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        IconButton(onClick = { confirmDelete = t }) { Icon(Icons.Filled.Delete, contentDescription = "削除") }
                    }
                }
            }
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onBrowseVsCode) { Text("テーマを探す") }
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("ファイルから取り込む") }
                }
                Text(
                    "「テーマを探す」は Open VSX から検索します。VS Code Marketplace のテーマは、ブラウザで .vsix をダウンロードして「ファイルから取り込む」で使えます（.vsix とテーマの .json に対応）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            item { SectionHeader("プレビュー") }
            item {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(16.dp),
                ) {
                    Text("見出しのサンプル", style = MaterialTheme.typography.titleLarge)
                    Text("会話のサンプルです。ポケットセクレタリーとのやり取りはこのように表示されます。", style = chatTextStyle())
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {}) { Text("送信") }
                        FilledTonalButton(onClick = {}) { Text("トーン") }
                        OutlinedButton(onClick = {}) { Text("枠線") }
                    }
                }
            }
        }
    }

    confirmDelete?.let { t ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("「${t.label}」を削除しますか？") },
            confirmButton = { TextButton(onClick = { vm.deleteVsTheme(t); confirmDelete = null }) { Text("削除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("キャンセル") } },
        )
    }
}

@Composable
fun VsSwatch(t: VsTheme) {
    val p = t.palette
    fun k(v: Long) = Color(v.toInt() or 0xFF000000.toInt())
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(k(p.background))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf(p.primary, p.secondary, p.tertiary).forEach { c ->
                Box(Modifier.size(9.dp).clip(CircleShape).background(k(c)))
            }
        }
    }
}
