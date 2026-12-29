package io.github.sylphs74.pocketsecretary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.actions.DeviceActions
import io.github.sylphs74.pocketsecretary.notify.AiNotificationListener
import io.github.sylphs74.pocketsecretary.data.DisplayMode
import io.github.sylphs74.pocketsecretary.data.ImageProvider
import io.github.sylphs74.pocketsecretary.data.InputMode
import io.github.sylphs74.pocketsecretary.data.OpenAiVoices
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.data.ReplyMode
import io.github.sylphs74.pocketsecretary.data.VoiceEngine
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.overlay.StateMonitor
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.Choice
import io.github.sylphs74.pocketsecretary.ui.components.ChoiceDialog
import io.github.sylphs74.pocketsecretary.ui.components.NavRow
import io.github.sylphs74.pocketsecretary.ui.components.RadioRow
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import io.github.sylphs74.pocketsecretary.ui.components.SettingTextField
import io.github.sylphs74.pocketsecretary.ui.components.SliderRow
import io.github.sylphs74.pocketsecretary.ui.components.SwitchRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun rememberSnackbar(vm: SettingsViewModel): SnackbarHostState {
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    return snackbar
}

// ===================== AI =====================

@Composable
fun AiSettingsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val snackbar = rememberSnackbar(vm)
    val models by vm.modelList.collectAsStateWithLifecycle()
    val loading by vm.loadingModels.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()

    Scaffold(topBar = { BackTopBar("API キーと共通設定", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "会話に使う AI（接続先・モデル）は、ポケットセクレタリーごとに選びます（ホーム → ポケットセクレタリー → 編集 →「AI の接続先」）。" +
                        "ここでは各社の API キーと、ポケットセクレタリーでモデルを空欄にしたときに使う既定のモデルを設定します。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                Row(Modifier.padding(16.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { vm.testChat() }, enabled = !testing) { Text("常駐中のポケットセクレタリーで接続テスト") }
                    if (testing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            item { SectionHeader("API キー（端末内で暗号化して保存）") }
            Provider.entries.forEach { p ->
                item {
                    SettingTextField(
                        p.label, s.keyFor(p),
                        onCommit = { v -> vm.update { it.copy(apiKeys = it.apiKeys + (p to v.trim())) } },
                        secret = true,
                        supporting = p.keyHint,
                    )
                }
            }

            item { SectionHeader("既定のモデル（ポケットセクレタリーでモデルを空欄にしたとき）") }
            Provider.entries.forEach { p ->
                item(key = "model-${p.name}") {
                    SettingTextField(
                        p.label,
                        s.models[p].orEmpty(),
                        onCommit = { v -> vm.update { it.copy(models = it.models + (p to v.trim())) } },
                        supporting = "空欄なら ${p.defaultModel.ifBlank { "（要入力）" }}",
                        trailing = {
                            if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else IconButton(onClick = { vm.fetchModels(p) }) { Icon(Icons.AutoMirrored.Filled.List, "一覧から選ぶ") }
                        },
                    )
                }
            }
            item {
                SettingTextField(
                    "OpenAI 互換 API のベース URL", s.customBaseUrl,
                    onCommit = { v -> vm.update { it.copy(customBaseUrl = v.trim()) } },
                    keyboardType = KeyboardType.Uri,
                    supporting = "例: https://openrouter.ai/api/v1 ・ http://192.168.0.10:11434/v1",
                )
            }

            item { ScheduleDefaults(vm) }
            item { LocationPrecisionSetting(vm) }

            item { SectionHeader("画像生成（ポケットセクレタリー作成）") }
            ImageProvider.entries.forEach { p ->
                item { RadioRow(p.label, null, s.imageProvider == p) { vm.update { it.copy(imageProvider = p) } } }
            }
            item {
                SettingTextField(
                    "OpenAI の画像モデル", s.openAiImageModel,
                    onCommit = { v -> vm.update { it.copy(openAiImageModel = v.trim()) } },
                    supporting = "空欄なら ${ImageProvider.OPENAI.defaultModel}",
                )
            }
            item {
                SettingTextField(
                    "Gemini の画像モデル", s.geminiImageModel,
                    onCommit = { v -> vm.update { it.copy(geminiImageModel = v.trim()) } },
                    supporting = "空欄なら ${ImageProvider.GEMINI.defaultModel}",
                )
            }

            item { SectionHeader("命令") }
            item {
                SwitchRow(
                    "スマホの操作を許可",
                    "アプリ起動・アラーム・タイマー・検索・地図・ライトなど。電話の発信や予定の保存はアプリ画面で自分が確定します",
                    s.allowActions,
                ) { v -> vm.update { it.copy(allowActions = v) } }
            }
            item {
                SwitchRow(
                    "会話を全員で共有する",
                    "ポケットセクレタリーを切り替えても、同じ会話の続きから話せます（話し方は切り替えた先のもの）。オフにすると、それぞれの会話に戻ります",
                    s.sharedHistory,
                ) { on -> vm.update { it.copy(sharedHistory = on) } }
                SliderRow("会話を覚えておく往復数", s.historyTurns.toFloat(), 0f..30f, steps = 29, format = { "${it.toInt()} 往復" }) { v ->
                    vm.update { it.copy(historyTurns = v.toInt()) }
                }
            }
            item { Box(Modifier.size(32.dp)) }
        }
    }

    models?.let { (p, list) ->
        ChoiceDialog(
            title = "モデルを選ぶ（${p.label}）",
            choices = list.map { Choice(it, it) },
            selected = s.modelFor(p),
            onDismiss = { vm.modelList.value = null },
            onSelect = { v -> vm.update { it.copy(models = it.models + (p to v)) }; vm.modelList.value = null },
        )
    }
}

// ===================== 音声 =====================

@Composable
fun VoiceSettingsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val snackbar = rememberSnackbar(vm)
    var voiceDialog by remember { mutableStateOf(false) }
    val openAiKeyMissing = s.keyFor(Provider.OPENAI).isBlank()

    Scaffold(topBar = { BackTopBar("音声", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { SectionHeader("ポケットセクレタリーをダブルタップしたとき") }
            InputMode.entries.forEach { m ->
                item { RadioRow(m.label, null, s.inputMode == m) { vm.update { it.copy(inputMode = m) } } }
            }
            item { SectionHeader("応答") }
            ReplyMode.entries.forEach { m ->
                item { RadioRow(m.label, null, s.replyMode == m) { vm.update { it.copy(replyMode = m) } } }
            }

            item { SectionHeader("音声入力（聞き取り）") }
            VoiceEngine.entries.forEach { e ->
                item {
                    RadioRow(
                        e.label,
                        if (e == VoiceEngine.OPENAI && openAiKeyMissing) "OpenAI の API キーが必要です" else null,
                        s.sttEngine == e,
                    ) { vm.update { it.copy(sttEngine = e) } }
                }
            }
            if (s.sttEngine == VoiceEngine.OPENAI) {
                item {
                    SettingTextField("文字起こしモデル", s.sttModel, onCommit = { v -> vm.update { it.copy(sttModel = v.trim()) } },
                        supporting = "例: gpt-4o-mini-transcribe / gpt-4o-transcribe")
                }
            }

            item { SectionHeader("読み上げ") }
            VoiceEngine.entries.forEach { e ->
                item {
                    RadioRow(
                        e.label,
                        if (e == VoiceEngine.OPENAI && openAiKeyMissing) "OpenAI の API キーが必要です" else null,
                        s.ttsEngine == e,
                    ) { vm.update { it.copy(ttsEngine = e) } }
                }
            }
            if (s.ttsEngine == VoiceEngine.ANDROID) {
                item {
                    SliderRow("話す速さ", s.androidTtsRate, 0.5f..2.0f, steps = 14, format = { "%.1f".format(it) }) { v ->
                        vm.update { it.copy(androidTtsRate = v) }
                    }
                }
                item {
                    SliderRow("声の高さ", s.androidTtsPitch, 0.5f..2.0f, steps = 14, format = { "%.1f".format(it) }) { v ->
                        vm.update { it.copy(androidTtsPitch = v) }
                    }
                }
                item {
                    Text(
                        "声の種類は 端末の設定 → テキスト読み上げ で変更できます。",
                        Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                item { NavRow("声", s.ttsVoice) { voiceDialog = true } }
                item { SettingTextField("読み上げモデル", s.ttsModel, onCommit = { v -> vm.update { it.copy(ttsModel = v.trim()) } }) }
                item {
                    SettingTextField(
                        "話し方の指示", s.ttsInstructions,
                        onCommit = { v -> vm.update { it.copy(ttsInstructions = v) } },
                        singleLine = false,
                        supporting = "例: 元気な少女のように / 落ち着いた執事のように",
                    )
                }
            }
            item {
                Button(onClick = { vm.testSpeech() }, Modifier.padding(16.dp)) { Text("読み上げテスト") }
            }
        }
    }

    if (voiceDialog) {
        ChoiceDialog(
            title = "声を選ぶ",
            choices = OpenAiVoices.all.map { Choice(it, it) },
            selected = s.ttsVoice,
            onDismiss = { voiceDialog = false },
            onSelect = { v -> vm.update { it.copy(ttsVoice = v) }; voiceDialog = false },
        )
    }
}

// ===================== 表示と状態判定 =====================

@Composable
fun DisplayScreen(vm: SettingsViewModel, onWorkApps: () -> Unit, onGameApps: () -> Unit, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val snackbar = rememberSnackbar(vm)
    val context = LocalContext.current
    val mood by MascotBus.mood.collectAsStateWithLifecycle()
    val snap by MascotBus.snapshot.collectAsStateWithLifecycle()
    val running by MascotBus.serviceRunning.collectAsStateWithLifecycle()
    val usageOk = remember { StateMonitor.hasUsageAccess(context) }

    Scaffold(topBar = { BackTopBar("表示と状態判定", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { SectionHeader("常駐") }
            item {
                SwitchRow(
                    "端末の起動時に自動で常駐",
                    "再起動やアプリ更新のあと、常駐中だった場合に自動で再開します（「終了」は今だけ止める操作です）",
                    s.autoStart,
                ) { v -> vm.update { it.copy(autoStart = v) } }
            }
            item { SectionHeader("表示方法") }
            DisplayMode.entries.forEach { m ->
                item { RadioRow(m.label, null, s.displayMode == m) { vm.update { it.copy(displayMode = m) } } }
            }
            item {
                SliderRow("ポケットセクレタリーの大きさ", s.mascotSizeDp.toFloat(), 72f..240f, steps = 20, format = { "${it.toInt()}dp" }) { v ->
                    vm.update { it.copy(mascotSizeDp = v.toInt()) }
                }
            }
            item {
                SwitchRow(
                    "ホーム画面でだけ表示",
                    if (usageOk) "アプリを使っている間は隠れます" else "「使用状況へのアクセス」の許可が必要です",
                    s.onlyOnHome,
                ) { v -> vm.update { it.copy(onlyOnHome = v) } }
            }
            item {
                SliderRow("吹き出しの表示時間", s.bubbleSeconds.toFloat(), 3f..20f, steps = 16, format = { "${it.toInt()} 秒〜" }) { v ->
                    vm.update { it.copy(bubbleSeconds = v.toInt()) }
                }
            }

            item { SectionHeader("いまの判定") }
            item {
                val detail = buildList {
                    add(if (running) mood.status.ifBlank { "待機中" } else "常駐していません")
                    if (snap.battery >= 0) add("電池 ${snap.battery}%${if (snap.charging) "（充電中）" else ""}・${"%.0f".format(snap.batteryTempC)}℃")
                    if (snap.foregroundLabel.isNotBlank()) add("前面: ${snap.foregroundLabel}${if (snap.work) "（仕事）" else ""}${if (snap.onHome) "（ホーム）" else ""}")
                    if (!snap.thermalHeadroom.isNaN()) add("負荷の目安: ${(snap.thermalHeadroom * 100).toInt()}%")
                }.joinToString("\n")
                ListItem(headlineContent = { Text("ポーズ: ${mood.pose.label}") }, supportingContent = { Text(detail) })
            }

            item { SectionHeader("状態判定に使う情報") }
            item {
                SwitchRow(
                    "使っているアプリで判定",
                    "SNS・動画など → スマホを見る ／ 仕事アプリ → 仕事" + if (!usageOk) "（使用状況へのアクセスが未許可）" else "",
                    s.useUsageStats,
                ) { v -> vm.update { it.copy(useUsageStats = v) } }
            }
            item { NavRow("仕事アプリを選ぶ", "${s.workPackages.size} 個選択中（生産性カテゴリのアプリは自動で仕事扱い）", onWorkApps) }
            item {
                SwitchRow(
                    "ゲーム中は隠す",
                    if (usageOk) "ゲームを遊んでいる間はポケットセクレタリーを隠します（描画も止まります）" else "「使用状況へのアクセス」の許可が必要です",
                    s.hideInGames,
                ) { v -> vm.update { it.copy(hideInGames = v) } }
            }
            item { NavRow("ゲームとして扱うアプリ", "自動判定 ＋ ${s.gamePackages.size} 個を指定", onGameApps) }
            item {
                SwitchRow(
                    "端末の発熱・負荷で判定",
                    "熱いと汗をかき、負荷が高いと忙しそうにします（CPU 使用率は Android の制限で取得できないため、発熱の余裕度を目安にします）",
                    s.useThermal,
                ) { v -> vm.update { it.copy(useThermal = v) } }
            }
            item {
                SliderRow("眠くなる電池残量", s.lowBattery.toFloat(), 0f..50f, steps = 9, format = { "${it.toInt()}% 以下" }) { v ->
                    vm.update { it.copy(lowBattery = v.toInt()) }
                }
            }
            item {
                SliderRow("就寝の開始", s.nightStart.toFloat(), 0f..23f, steps = 22, format = { "${it.toInt()} 時" }) { v ->
                    vm.update { it.copy(nightStart = v.toInt()) }
                }
            }
            item {
                SliderRow("就寝の終了", s.nightEnd.toFloat(), 0f..23f, steps = 22, format = { "${it.toInt()} 時" }) { v ->
                    vm.update { it.copy(nightEnd = v.toInt()) }
                }
            }
            item {
                Text(
                    "判定の優先順: AI 応答中（仕事）→ 読み上げ中 → 画面 OFF（寝る）→ 電池残量わずか（眠い）→ 発熱 → 夜のホーム画面（寝る）→ 仕事アプリ → その他のアプリ（スマホを見る）→ ホーム（待機）",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun WorkAppsScreen(vm: SettingsViewModel, onBack: () -> Unit) = AppPickerScreen(
    vm, "仕事アプリ", onBack,
    note = "チェックしたアプリを使っている間は「仕事」の姿になります。生産性カテゴリのアプリは自動で仕事扱いです。",
    selected = { it.workPackages },
    update = { st, set -> st.copy(workPackages = set) },
)

@Composable
fun GameAppsScreen(vm: SettingsViewModel, onBack: () -> Unit) = AppPickerScreen(
    vm, "ゲームとして扱うアプリ", onBack,
    note = "Android で「ゲーム」に分類されたアプリは自動でゲーム扱いです（「自動」と表示）。分類されていないゲームはチェックしてください。",
    selected = { it.gamePackages },
    update = { st, set -> st.copy(gamePackages = set) },
    auto = { pm, pkg ->
        @Suppress("DEPRECATION")
        runCatching {
            val ai = pm.getApplicationInfo(pkg, 0)
            ai.category == android.content.pm.ApplicationInfo.CATEGORY_GAME ||
                (ai.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0
        }.getOrDefault(false)
    },
)

/** アプリを選ぶ画面（仕事アプリ・ゲームなど）。auto は自動で対象になるアプリの判定。 */
@Composable
private fun AppPickerScreen(
    vm: SettingsViewModel,
    title: String,
    onBack: () -> Unit,
    note: String,
    selected: (io.github.sylphs74.pocketsecretary.data.AppSettings) -> Set<String>,
    update: (io.github.sylphs74.pocketsecretary.data.AppSettings, Set<String>) -> io.github.sylphs74.pocketsecretary.data.AppSettings,
    auto: ((android.content.pm.PackageManager, String) -> Boolean)? = null,
) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var autoSet by remember { mutableStateOf<Set<String>>(emptySet()) }
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val list = DeviceActions.launchableApps(context)
            autoSet = if (auto == null) emptySet() else list.map { it.second }.filter { auto(context.packageManager, it) }.toSet()
            apps = list
        }
    }
    val chosen = selected(s)

    Scaffold(topBar = { BackTopBar(title, onBack) }) { pad ->
        val list = apps
        if (list == null) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        val shown = list.filter { filter.isBlank() || it.first.contains(filter, true) || it.second.contains(filter, true) }
            .sortedWith(compareByDescending<Pair<String, String>> { it.second in autoSet || it.second in chosen })
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(note, Modifier.padding(16.dp, 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                OutlinedTextField(
                    filter, { filter = it },
                    label = { Text("絞り込み") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(16.dp, 8.dp),
                )
            }
            items(shown, key = { it.second }) { (label, pkg) ->
                val isAuto = pkg in autoSet
                ListItem(
                    headlineContent = { Text(label) },
                    supportingContent = { Text(if (isAuto) "自動 ・ $pkg" else pkg, style = MaterialTheme.typography.bodySmall) },
                    trailingContent = {
                        Checkbox(
                            checked = isAuto || pkg in chosen,
                            enabled = !isAuto,
                            onCheckedChange = { v -> vm.update { st -> update(st, if (v) selected(st) + pkg else selected(st) - pkg) } },
                        )
                    },
                )
            }
        }
    }
}

// ===================== 通知の報告 =====================

@Composable
fun NotifyScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { tick++ }
    val granted = remember(tick) { AiNotificationListener.isEnabled(context) }
    val recent by vm.c.reporter.recent.collectAsStateWithLifecycle()
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { DeviceActions.launchableApps(context) } }

    // 最近通知を出したアプリ → 除外中 → その他 の順に並べる
    val all = (recent.map { it.value to it.key } + apps).distinctBy { it.second }
    val shown = all
        .filter { filter.isBlank() || it.first.contains(filter, true) || it.second.contains(filter, true) }
        .sortedWith(compareByDescending<Pair<String, String>> { it.second in recent }.thenByDescending { it.second in s.notifyExcluded })

    Scaffold(topBar = { BackTopBar("通知の報告", onBack) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SwitchRow(
                    "通知を報告する",
                    "届いた通知を、ポケットセクレタリーが自分の口調で要約して吹き出しで知らせます（読み上げはしません）",
                    s.notifyReport,
                ) { v -> vm.update { it.copy(notifyReport = v) } }
            }
            if (!granted) {
                item {
                    ListItem(
                        headlineContent = { Text("「通知へのアクセス」が未許可です", color = MaterialTheme.colorScheme.error) },
                        supportingContent = { Text("一覧から PocketSecretary をオンにしてください") },
                        trailingContent = {
                            Button(onClick = {
                                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }) { Text("許可する") }
                        },
                    )
                }
            }
            item {
                Text(
                    "・要約には常駐中のキャラクターの接続先 AI を使います（通知の内容がその AI に送られ、利用料がかかります）。失敗したときは通知の文面をそのまま出します\n" +
                        "・常駐・進行中・音楽操作・システムの通知、そのアプリを開いている最中の通知、同じ内容の繰り返しは報告しません\n" +
                        "・認証コードらしき数字は伏せてから記録・報告します\n" +
                        "・会話履歴に残るので、続けて「詳しく教えて」などと聞けます",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { SectionHeader("報告する時間帯") }
            item {
                fun hm(m: Int) = "%d:%02d".format(m / 60, m % 60)
                fun pick(initial: Int, onPicked: (Int) -> Unit) {
                    android.app.TimePickerDialog(context, { _, h, m -> onPicked(h * 60 + m) }, initial / 60, initial % 60, true).show()
                }
                ListItem(
                    headlineContent = { Text("${hm(s.reportStartMin)} 〜 ${hm(s.reportEndMin)}") },
                    supportingContent = {
                        Text(
                            "この時間の外に届いた通知は保留し、時間帯に入ったらまとめて知らせます（「重要」のアプリは除く）。開始と終了を同じにすると終日",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    trailingContent = {
                        Row {
                            TextButton(onClick = { pick(s.reportStartMin) { v -> vm.update { it.copy(reportStartMin = v) } } }) { Text("開始") }
                            TextButton(onClick = { pick(s.reportEndMin) { v -> vm.update { it.copy(reportEndMin = v) } } }) { Text("終了") }
                        }
                    },
                )
            }
            item { SectionHeader("アプリごとの扱い") }
            item {
                Text(
                    "重要：時間帯の外でもすぐ報告 ／ 通常：時間帯の中で報告 ／ 記録のみ：吹き出しを出さず会話の履歴にだけ残す ／ 報告しない",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                OutlinedTextField(
                    filter, { filter = it },
                    label = { Text("絞り込み") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp),
                )
            }
            items(shown, key = { it.second }) { (label, pkg) ->
                val level = when (pkg) {
                    in s.notifyExcluded -> 0
                    in s.notifySilent -> 1
                    in s.notifyImportant -> 3
                    else -> 2
                }
                var menu by remember { mutableStateOf(false) }
                val names = listOf("報告しない", "記録のみ", "通常", "重要")
                ListItem(
                    headlineContent = { Text(label) },
                    supportingContent = {
                        Text(
                            if (pkg in recent) "最近通知あり ・ $pkg" else pkg,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    trailingContent = {
                        Box {
                            TextButton(onClick = { menu = true }) {
                                Text(names[level], color = if (level == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                            }
                            androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                names.forEachIndexed { i, n ->
                                    androidx.compose.material3.DropdownMenuItem(text = { Text(n) }, onClick = {
                                        menu = false
                                        vm.update {
                                            it.copy(
                                                notifyExcluded = if (i == 0) it.notifyExcluded + pkg else it.notifyExcluded - pkg,
                                                notifySilent = if (i == 1) it.notifySilent + pkg else it.notifySilent - pkg,
                                                notifyImportant = if (i == 3) it.notifyImportant + pkg else it.notifyImportant - pkg,
                                            )
                                        }
                                    })
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

/** 会話で現在地を AI に渡すときの細かさ。 */
@Composable
private fun LocationPrecisionSetting(vm: SettingsViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val st = settings ?: return
    SectionHeader("会話で使う現在地")
    Text(
        "「近くの」「ここから」のように現在地が必要なとき、AI に渡す位置の細かさです。番地までにすると、細かい道案内に強くなる代わりに、いる場所がほぼ特定できる情報を AI に送ります。",
        Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.FilterChip(
            selected = !st.exactLocation,
            onClick = { vm.update { it.copy(exactLocation = false) } },
            label = { Text("町名まで（約 100m）") },
        )
        androidx.compose.material3.FilterChip(
            selected = st.exactLocation,
            onClick = { vm.update { it.copy(exactLocation = true) } },
            label = { Text("番地まで（正確）") },
        )
    }
}
