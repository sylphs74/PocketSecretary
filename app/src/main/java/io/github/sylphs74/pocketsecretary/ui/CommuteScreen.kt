package io.github.sylphs74.pocketsecretary.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.commute.CommuteConfig
import io.github.sylphs74.pocketsecretary.commute.CommuteGeofence
import io.github.sylphs74.pocketsecretary.commute.Station
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import io.github.sylphs74.pocketsecretary.ui.components.SettingTextField
import io.github.sylphs74.pocketsecretary.ui.components.SwitchRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 通勤の設定：自宅・職場の最寄り駅と乗換駅を登録しておくと、駅に近づいたときに
 * 乗れる列車・乗換駅とその到着時刻・ゴールの到着時刻を調べて知らせる。
 */
@Composable
fun CommuteScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = vm.c.commute
    val cfg by store.config.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var permTick by remember { mutableIntStateOf(0) }
    val fine = remember(permTick) { CommuteGeofence.hasForeground(context) }
    val background = remember(permTick) { CommuteGeofence.hasBackground(context) }
    var status by remember { mutableStateOf("") }

    fun message(m: String) = scope.launch { snackbar.showSnackbar(m) }
    fun save(transform: (CommuteConfig) -> CommuteConfig) {
        store.update(transform)
        status = CommuteGeofence.refresh(context, store.config.value)
    }
    LaunchedEffect(permTick) { status = CommuteGeofence.refresh(context, store.config.value) }

    val finePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val bgPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        permTick++
        if (!ok) {
            // Android 11 以降は、アプリの設定画面で「常に許可」を選んでもらう
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            message("「権限 → 位置情報 → 常に許可」を選んでください")
        }
    }

    Scaffold(topBar = { BackTopBar("通勤", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "自宅・職場の最寄り駅（と乗換駅）に近づくと、そこから乗れる列車と運行情報をもとに、最適なルート・乗換駅とその到着時刻・" +
                        "ゴールの到着時刻を調べて知らせます。自宅・職場の最寄り駅では行き先（職場・自宅・別の目的地）を通知で確認し、" +
                        "答えが無ければ自宅⇄職場のまま案内します。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { SwitchRow("駅に近づいたら案内する", status.ifBlank { null }, cfg.enabled) { on -> save { it.copy(enabled = on) } } }

            item { SectionHeader("位置情報の許可") }
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        (if (fine) "✓ 位置情報" else "× 位置情報") + "　" + (if (background) "✓ 常に許可（使っていないときも）" else "× 常に許可（使っていないときも）"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "駅のまわり ${cfg.radiusM}m に入ったときだけ端末が知らせる仕組み（ジオフェンス）を使うので、位置を追い続けることはありません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!fine) Button(onClick = {
                            finePerm.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }) { Text("位置情報を許可") }
                        if (fine && !background) Button(onClick = { bgPerm.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }) { Text("常に許可にする") }
                    }
                }
            }

            item { SectionHeader("駅") }
            item {
                StationEditor("自宅の最寄り駅", cfg.home, fine,
                    onLocate = { name -> scope.launch { runLocate({ CommuteGeofence.locate(context, name) }, ::message) { s -> save { it.copy(home = s) } } } },
                    onHere = { name -> scope.launch { runLocate({ CommuteGeofence.current(context, name) }, ::message) { s -> save { it.copy(home = s) } } } },
                    onClear = { save { it.copy(home = null) } },
                )
            }
            item {
                StationEditor("職場の最寄り駅", cfg.work, fine,
                    onLocate = { name -> scope.launch { runLocate({ CommuteGeofence.locate(context, name) }, ::message) { s -> save { it.copy(work = s) } } } },
                    onHere = { name -> scope.launch { runLocate({ CommuteGeofence.current(context, name) }, ::message) { s -> save { it.copy(work = s) } } } },
                    onClear = { save { it.copy(work = null) } },
                )
            }
            cfg.transfers.forEachIndexed { i, st ->
                item(key = "t$i-${st.name}") {
                    StationEditor("乗換駅 ${i + 1}", st, fine,
                        onLocate = { name -> scope.launch { runLocate({ CommuteGeofence.locate(context, name) }, ::message) { s -> save { c -> c.copy(transfers = c.transfers.toMutableList().also { it[i] = s }) } } } },
                        onHere = { name -> scope.launch { runLocate({ CommuteGeofence.current(context, name) }, ::message) { s -> save { c -> c.copy(transfers = c.transfers.toMutableList().also { it[i] = s }) } } } },
                        onClear = { save { c -> c.copy(transfers = c.transfers.filterIndexed { j, _ -> j != i }) } },
                    )
                }
            }
            item {
                StationEditor("乗換駅を追加", null, fine,
                    onLocate = { name -> scope.launch { runLocate({ CommuteGeofence.locate(context, name) }, ::message) { s -> save { c -> c.copy(transfers = c.transfers + s) } } } },
                    onHere = { name -> scope.launch { runLocate({ CommuteGeofence.current(context, name) }, ::message) { s -> save { c -> c.copy(transfers = c.transfers + s) } } } },
                    onClear = null,
                )
            }

            item { SectionHeader("時刻表・運行情報") }
            item {
                Text(
                    "AI の Web 検索で乗換案内と運行情報を調べます。公共交通オープンデータのキーを入れると、対応している鉄道会社の正確な時刻表と運行情報も合わせて使います。",
                    Modifier.padding(16.dp, 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                var site by remember { mutableStateOf(store.transitSite) }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("乗換案内のサイト（毎回このサイトで調べます）", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        io.github.sylphs74.pocketsecretary.commute.TransitSite.entries.forEach { t ->
                            androidx.compose.material3.FilterChip(
                                selected = site == t,
                                onClick = { site = t; store.transitSite = t },
                                label = { Text(t.label) },
                            )
                        }
                    }
                }
            }
            item {
                SettingTextField(
                    "公共交通オープンデータのキー（任意）", store.odptKey, onCommit = { store.odptKey = it }, secret = true,
                    supporting = "developer.odpt.org で無料の開発者登録をすると発行されます",
                )
            }

            item { SectionHeader("試す") }
            item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val home = cfg.home
                    val work = cfg.work
                    OutlinedButton(enabled = home != null && work != null, onClick = {
                        message("${home!!.name}駅 → ${work!!.name}駅 のルートを調べています（結果は通知と会話に出ます）")
                        vm.c.scope.launch { vm.c.commutePlanner.plan(home.name, work.name, ask = false) }
                    }) { Text("自宅→職場") }
                    OutlinedButton(enabled = home != null && work != null, onClick = {
                        message("${work!!.name}駅 → ${home!!.name}駅 のルートを調べています（結果は通知と会話に出ます）")
                        vm.c.scope.launch { vm.c.commutePlanner.plan(work.name, home.name, ask = false) }
                    }) { Text("職場→自宅") }
                }
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(24.dp)) }
        }
    }
}

private suspend fun runLocate(find: suspend () -> Station, message: (String) -> Any, onFound: (Station) -> Unit) {
    runCatching { find() }
        .onSuccess { s -> onFound(s); message("${s.name}駅の位置を登録しました") }
        .onFailure { e -> if (e is CancellationException) throw e else message(e.message ?: "位置を調べられませんでした") }
}

@Composable
private fun StationEditor(
    title: String,
    station: Station?,
    locationAllowed: Boolean,
    onLocate: (String) -> Unit,
    onHere: (String) -> Unit,
    onClear: (() -> Unit)?,
) {
    var name by remember(station?.name, title) { mutableStateOf(station?.name.orEmpty()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        OutlinedTextField(
            name, { name = it },
            label = { Text("$title（駅名）") },
            singleLine = true,
            supportingText = {
                Text(
                    when {
                        station == null -> "駅名を入れて「位置を調べる」を押してください"
                        station.hasLocation -> "位置を登録済み（近づいたら案内します）"
                        else -> "位置が未登録（近づいても分かりません）"
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onLocate(name) }, enabled = name.isNotBlank()) { Text("位置を調べる") }
            TextButton(onClick = { onHere(name) }, enabled = name.isNotBlank() && locationAllowed) { Text("現在地を使う") }
            if (onClear != null && station != null) TextButton(onClick = onClear) { Text("削除", color = MaterialTheme.colorScheme.error) }
        }
    }
}
