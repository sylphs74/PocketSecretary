package io.github.sylphs74.pocketsecretary.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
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
    // 登録の結果は後から届く（登録済み・失敗）ので、届いたらそちらを出す
    val registered by store.registration.collectAsStateWithLifecycle()

    // 自宅・勤務地を登録したら、続けて近くの駅を探して選んでもらう
    var homeAuto by remember { mutableIntStateOf(0) }
    var workAuto by remember { mutableIntStateOf(0) }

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
            item { SwitchRow("駅に近づいたら案内する", registered.ifBlank { status }.ifBlank { null }, cfg.enabled) { on -> save { it.copy(enabled = on) } } }
            item {
                SwitchRow(
                    "位置の確認も使う",
                    "端末の検知（ジオフェンス）に加えて、2 分ごとに大まかな位置（Wi-Fi・基地局）で駅との距離を測ります。検知が来ない・遅れる端末でも気づけます（GPS は使わず、電池は少し多く使います）",
                    cfg.locationAssist,
                ) { on -> save { it.copy(locationAssist = on) } }
            }
            item { SectionHeader("今すぐ調べる") }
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

            item { SectionHeader("位置情報の許可") }
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        (if (fine) "✓ 位置情報" else "× 位置情報") + "　" + (if (background) "✓ 常に許可（使っていないときも）" else "× 常に許可（使っていないときも）"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "駅のまわり ${cfg.radiusM}m に入ったときに端末が知らせる仕組み（ジオフェンス）と、「位置の確認」が ON なら 2 分ごとの大まかな位置で、駅に近づいたことを調べます。位置の履歴は残しません。",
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

            item { SectionHeader("自宅・勤務地") }
            item {
                Text(
                    "最寄り駅を近くから探すのと、天気など地域で答えが変わることを場所を言わずに聞いたときに使います。AI には地域名（市区町村・町名まで。番地は含めない）だけを伝えます。",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                PlaceEditor("自宅", cfg.homePlace, fine,
                    onLocate = { q -> scope.launch { runPlace({ io.github.sylphs74.pocketsecretary.commute.Places.locate(context, q) }, ::message) { p -> save { it.copy(homePlace = p) }; homeAuto++ } } },
                    onHere = { scope.launch { runPlace({ io.github.sylphs74.pocketsecretary.commute.Places.current(context) }, ::message) { p -> save { it.copy(homePlace = p) }; homeAuto++ } } },
                    onClear = { save { it.copy(homePlace = null) } },
                )
            }
            item {
                PlaceEditor("勤務地", cfg.workPlace, fine,
                    onLocate = { q -> scope.launch { runPlace({ io.github.sylphs74.pocketsecretary.commute.Places.locate(context, q) }, ::message) { p -> save { it.copy(workPlace = p) }; workAuto++ } } },
                    onHere = { scope.launch { runPlace({ io.github.sylphs74.pocketsecretary.commute.Places.current(context) }, ::message) { p -> save { it.copy(workPlace = p) }; workAuto++ } } },
                    onClear = { save { it.copy(workPlace = null) } },
                )
            }

            item { SectionHeader("駅") }
            item {
                NearbyStationsButton("自宅", cfg.homePlace, homeAuto, ::message) { s -> save { it.copy(home = s) }; message("${s.name}駅を自宅の最寄り駅にしました") }
                StationEditor("自宅の最寄り駅", cfg.home, fine,
                    onLocate = { name -> scope.launch { runLocate({ CommuteGeofence.locate(context, name) }, ::message) { s -> save { it.copy(home = s) } } } },
                    onHere = { name -> scope.launch { runLocate({ CommuteGeofence.current(context, name) }, ::message) { s -> save { it.copy(home = s) } } } },
                    onClear = { save { it.copy(home = null) } },
                )
            }
            item {
                NearbyStationsButton("勤務地", cfg.workPlace, workAuto, ::message) { s -> save { it.copy(work = s) }; message("${s.name}駅を職場の最寄り駅にしました") }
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
            item {
                // ふだんの乗換駅を経由しないルートにするのは、何分以上早いときか
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("乗換駅を使わないルートにするのは", style = MaterialTheme.typography.labelMedium)
                    Row(
                        Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(0, 3, 5, 10, 15).forEach { m ->
                            androidx.compose.material3.FilterChip(
                                selected = cfg.gainMinutes == m,
                                onClick = { save { it.copy(gainMinutes = m) } },
                                label = { Text(if (m == 0) "常に最速" else "${m}分以上早い") },
                            )
                        }
                    }
                    Text(
                        if (cfg.gainMinutes == 0) "乗換駅にこだわらず、いちばん早く着くルートを案内します。"
                        else "ふだんの乗換駅を経由する（乗り換える・直通で通り抜ける）ルートを基本にし、経由しないルートは ${cfg.gainMinutes} 分以上早く着くときだけ案内します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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

private suspend fun runPlace(find: suspend () -> io.github.sylphs74.pocketsecretary.commute.Place, message: (String) -> Any, onFound: (io.github.sylphs74.pocketsecretary.commute.Place) -> Unit) {
    runCatching { find() }
        .onSuccess { p -> onFound(p); message("位置を登録しました（${p.area.ifBlank { p.address }}）") }
        .onFailure { e -> if (e is CancellationException) throw e else message(e.message ?: "位置を調べられませんでした") }
}

@Composable
private fun PlaceEditor(
    title: String,
    place: io.github.sylphs74.pocketsecretary.commute.Place?,
    locationAllowed: Boolean,
    onLocate: (String) -> Unit,
    onHere: () -> Unit,
    onClear: () -> Unit,
) {
    var text by remember(place?.address, title) { mutableStateOf(place?.address.orEmpty()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        OutlinedTextField(
            text, { text = it },
            label = { Text("$title（住所・建物名・地名）") },
            singleLine = true,
            supportingText = {
                Text(if (place == null) "入れて「位置を調べる」を押してください" else "地域：${place.area.ifBlank { "（不明）" }}")
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onLocate(text) }, enabled = text.isNotBlank()) { Text("位置を調べる") }
            TextButton(onClick = onHere, enabled = locationAllowed) { Text("現在地を使う") }
            if (place != null) TextButton(onClick = onClear) { Text("削除", color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** 自宅・勤務地の近くの駅を探して選ぶ。 */
@Composable
private fun NearbyStationsButton(
    title: String,
    place: io.github.sylphs74.pocketsecretary.commute.Place?,
    trigger: Int,
    message: (String) -> Any,
    onPick: (Station) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<io.github.sylphs74.pocketsecretary.commute.Places.Nearby>?>(null) }
    fun search(p: io.github.sylphs74.pocketsecretary.commute.Place) = scope.launch {
        loading = true
        try {
            // 2km 以内に無ければ 5km まで広げる
            val list = io.github.sylphs74.pocketsecretary.commute.Places.nearbyStations(p)
                .ifEmpty { io.github.sylphs74.pocketsecretary.commute.Places.nearbyStations(p, 5_000) }
            if (list.isEmpty()) message("${title}の近く（5km 以内）に駅が見つかりませんでした。駅名を入れて登録してください") else found = list
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message(e.message ?: "近くの駅を調べられませんでした")
        } finally {
            loading = false
        }
    }
    // 自宅・勤務地を登録した直後は、押さなくても探す
    LaunchedEffect(trigger) { if (trigger > 0) place?.let { search(it) } }
    TextButton(
        onClick = { place?.let { search(it) } },
        enabled = place != null && !loading,
        modifier = Modifier.padding(horizontal = 8.dp),
    ) { Text(if (loading) "${title}の近くの駅を探しています…" else if (place == null) "${title}を登録すると、近くの駅から選べます" else "${title}の近くから駅を探す") }
    found?.let { list ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { found = null },
            title = { Text("${title}の近くの駅") },
            text = {
                Column {
                    list.forEach { n ->
                        val d = n.distanceM
                        Column(Modifier.fillMaxWidth().clickable { onPick(n.station); found = null }.padding(vertical = 8.dp)) {
                            Text(
                                "${n.station.name}駅（約 ${if (d >= 1000) "%.1fkm".format(d / 1000.0) else "${d}m"}）",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (n.operators.isNotEmpty()) Text(
                                n.operators.joinToString("・"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text("駅の情報：© OpenStreetMap contributors（同じ場所でも会社ごとに駅名が違うことがあります。ふだん乗る会社の駅を選んでください）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { found = null }) { Text("閉じる") } },
        )
    }
}
