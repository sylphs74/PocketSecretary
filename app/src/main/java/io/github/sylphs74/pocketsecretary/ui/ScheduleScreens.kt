@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package io.github.sylphs74.pocketsecretary.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.schedule.RepeatType
import io.github.sylphs74.pocketsecretary.schedule.Schedule
import io.github.sylphs74.pocketsecretary.schedule.ScheduleKind
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.NavRow
import io.github.sylphs74.pocketsecretary.ui.components.RadioRow
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import io.github.sylphs74.pocketsecretary.ui.components.SettingTextField
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// ===================== 一覧 =====================

@Composable
fun ScheduleListScreen(vm: SettingsViewModel, onEdit: (String) -> Unit, onAiResults: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val list by vm.c.schedules.list.collectAsStateWithLifecycle()
    val results by vm.c.aiResults.list.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val exact = remember(tick) { vm.c.schedules.canExact() }

    Scaffold(
        topBar = { BackTopBar("定期実行", onBack) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { onEdit("new") }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("追加") })
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            if (!exact) {
                item {
                    ListItem(
                        headlineContent = { Text("時刻どおりに動かすには許可が必要です") },
                        supportingContent = { Text("「アラームとリマインダー」を許可しないと、数分ずれることがあります") },
                        trailingContent = {
                            TextButton(onClick = {
                                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
                            }) { Text("許可する") }
                        },
                    )
                }
            }
            item {
                Text(
                    "会話で「毎朝 7 時に今日のニュースを教えて」「平日 18 時に退勤を知らせて」のように頼んでも登録できます。" +
                        "AI・モデルを指定しない定期実行で使う既定の AI・モデルは、「API キーと共通設定」で決めます。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { NavRow("連携 AI から届いた結果", "ChatGPT などのタスクの結果（通知） ${results.size} 件", onAiResults) }

            item { SectionHeader("登録済み") }
            if (list.isEmpty()) {
                item { Text("まだありません", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(list.sortedBy { if (it.enabled && it.nextRun > 0) it.nextRun else Long.MAX_VALUE }, key = { it.id }) { s ->
                ListItem(
                    modifier = Modifier.clickable { onEdit(s.id) },
                    headlineContent = { Text(s.title.ifBlank { "（無題）" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(
                            "${s.kind.label} ・ ${s.describe()}\n" +
                                if (s.enabled && s.nextRun > 0) "次回 ${Schedule.formatTime(s.nextRun)}" else "停止中",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    trailingContent = { Switch(checked = s.enabled, onCheckedChange = { vm.c.schedules.setEnabled(s.id, it) }) },
                )
            }
            item { Box(Modifier.size(96.dp)) }
        }
    }
}

/** 定期実行の既定の AI・モデル（個別に指定していない定期実行で使う）。共通設定の画面に置く。 */
@Composable
internal fun ScheduleDefaults(vm: SettingsViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val st = settings ?: return
    val comp = vm.c.composition
    val mascot = vm.c.mascots.active(st.activeMascotId)
    val id = st.scheduleProvider.takeIf { it.isNotBlank() }?.let { io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry.BY_PROVIDER[it] ?: it }
    val conn = comp.connectionOf(mascot, st)
    val def = (id ?: conn.connector).let { comp.connectors.get(it) }
    val fallback = when {
        def == null -> ""
        id != null -> comp.defaultModel(def, st)
        else -> conn.backgroundModel.trim().ifBlank { comp.modelOf(conn, st) }
    }
    SectionHeader("定期実行の既定の AI・モデル")
    Text(
        "AI に質問する定期実行で、AI・モデルを個別に指定していないときに使います（会話から登録した定期実行も同じ）。",
        Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = id == null, onClick = { vm.update { it.copy(scheduleProvider = "", scheduleModel = "") } }, label = { Text("会話と同じ") })
        vm.c.aiConnectors.list.value.forEach { d ->
            FilterChip(
                selected = id == d.id,
                // AI を替えたら、前の AI のモデル名は使えないので空に戻す
                onClick = { if (id != d.id) vm.update { it.copy(scheduleProvider = d.id, scheduleModel = "") } },
                label = { Text(d.name) },
            )
        }
    }
    SettingTextField(
        "モデル",
        st.scheduleModel,
        { v -> vm.update { it.copy(scheduleModel = v.trim()) } },
        supporting = if (fallback.isBlank()) "空なら既定のモデル" else "空なら $fallback",
        trailing = { if (def != null) ModelListButton(vm, def, mascot) { m -> vm.update { it.copy(scheduleModel = m) } } },
    )
}

// ===================== 編集 =====================

/** 定期実行で選べる端末操作（DeviceActions の type と、1 つ目の引数）。 */
private data class ActionTemplate(val type: String, val label: String, val param: String, val hint: String)

private val ACTION_TEMPLATES = listOf(
    ActionTemplate("open_app", "アプリを開く", "name", "アプリ名（例: YouTube）"),
    ActionTemplate("open_url", "Web ページを開く", "url", "URL"),
    ActionTemplate("web_search", "検索する", "query", "検索する言葉"),
    ActionTemplate("play_music", "音楽を再生", "query", "曲名・アーティスト"),
    ActionTemplate("navigate", "経路案内を開く", "destination", "目的地"),
    ActionTemplate("open_settings", "設定画面を開く", "page", "wifi / bluetooth / display / sound / battery など"),
    ActionTemplate("flashlight", "ライトを点ける", "on", ""),
    ActionTemplate("flashlight_off", "ライトを消す", "on", ""),
)

@Composable
fun ScheduleEditorScreen(vm: SettingsViewModel, id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val original = remember(id) { vm.c.schedules.get(id) }
    var d by remember(id) { mutableStateOf(original ?: Schedule()) }
    var running by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    // 端末操作の入力欄
    val parsed = remember(id) { runCatching { JSONObject(d.action) }.getOrNull() }
    var actionType by remember(id) {
        mutableStateOf(
            when {
                parsed == null -> "open_app"
                parsed.optString("type") == "flashlight" && !parsed.optBoolean("on", true) -> "flashlight_off"
                else -> parsed.optString("type").ifBlank { "open_app" }
            }
        )
    }
    val template = ACTION_TEMPLATES.firstOrNull { it.type == actionType } ?: ACTION_TEMPLATES.first()
    var actionParam by remember(id) { mutableStateOf(parsed?.let { p -> ACTION_TEMPLATES.firstOrNull { it.type == p.optString("type") }?.let { p.optString(it.param) } }.orEmpty()) }

    fun buildAction(): String = when (template.type) {
        "flashlight" -> JSONObject().put("type", "flashlight").put("on", true)
        "flashlight_off" -> JSONObject().put("type", "flashlight").put("on", false)
        else -> JSONObject().put("type", template.type).put(template.param, actionParam.trim())
    }.toString()

    fun draft(): Schedule = d.copy(title = d.title.ifBlank { d.content.take(20).ifBlank { template.label } }, action = if (d.kind == ScheduleKind.ACTION) buildAction() else "")

    Scaffold(
        topBar = { BackTopBar(if (original == null) "定期実行を追加" else "定期実行を編集", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { SectionHeader("やること") }
            ScheduleKind.entries.forEach { k ->
                item { RadioRow(k.label, null, d.kind == k) { d = d.copy(kind = k) } }
            }
            item {
                OutlinedTextField(
                    d.title, { d = d.copy(title = it) },
                    label = { Text("タイトル") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp),
                )
            }
            when (d.kind) {
                ScheduleKind.AI -> {
                    item {
                        OutlinedTextField(
                            d.content, { d = d.copy(content = it) },
                            label = { Text("AI への質問・依頼") },
                            placeholder = { Text("例: 今日の主要ニュースを 3 つ、要点だけ教えて") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp),
                        )
                    }
                    item {
                        Text("使う AI", Modifier.padding(16.dp, 8.dp, 16.dp, 0.dp), style = MaterialTheme.typography.labelMedium)
                        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = d.provider.isBlank(), onClick = { d = d.copy(provider = "") }, label = { Text("既定") })
                            // 定期実行で使う AI 接続コネクター（以前の版の会社名で保存したものも同じものとして選ばれる）
                            vm.c.aiConnectors.list.value.forEach { def ->
                                val selected = d.provider == def.id ||
                                    io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry.BY_PROVIDER[d.provider] == def.id
                                FilterChip(selected = selected, onClick = { d = d.copy(provider = def.id) }, label = { Text(def.name) })
                            }
                        }
                    }
                    item {
                        // モデル：空ならその AI の既定（会話と同じ AI なら、裏方のモデル→会話のモデル）
                        val settings by vm.settings.collectAsStateWithLifecycle()
                        val st = settings
                        val comp = vm.c.composition
                        val mascot = st?.let { vm.c.mascots.active(it.activeMascotId) }
                        val useDefault = d.provider.isBlank()
                        val explicitId = (if (useDefault) st?.scheduleProvider.orEmpty() else d.provider).takeIf { it.isNotBlank() }
                            ?.let { io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry.BY_PROVIDER[it] ?: it }
                        val conn = st?.let { comp.connectionOf(mascot, it) }
                        val def = (explicitId ?: conn?.connector)?.let { comp.connectors.get(it) }
                        val fallback = when {
                            st == null || def == null -> ""
                            useDefault && st.scheduleModel.isNotBlank() -> st.scheduleModel
                            explicitId != null -> comp.defaultModel(def, st)
                            else -> conn?.backgroundModel?.trim()?.ifBlank { null } ?: comp.modelOf(conn!!, st)
                        }
                        OutlinedTextField(
                            d.model, { d = d.copy(model = it.trim()) },
                            label = { Text("モデル") },
                            placeholder = { Text(fallback.ifBlank { "既定のモデル" }) },
                            supportingText = { Text(if (fallback.isBlank()) "空なら既定のモデル" else "空なら $fallback") },
                            singleLine = true,
                            trailingIcon = { if (def != null) ModelListButton(vm, def, mascot) { d = d.copy(model = it) } },
                            modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp),
                        )
                    }
                }
                ScheduleKind.REMINDER -> item {
                    OutlinedTextField(
                        d.content, { d = d.copy(content = it) },
                        label = { Text("ポケットセクレタリーが伝える言葉") },
                        placeholder = { Text("例: そろそろゴミ出しの時間です！") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp),
                    )
                }
                ScheduleKind.ACTION -> {
                    ACTION_TEMPLATES.forEach { t ->
                        item { RadioRow(t.label, null, actionType == t.type) { actionType = t.type } }
                    }
                    if (template.hint.isNotBlank()) {
                        item {
                            OutlinedTextField(
                                actionParam, { actionParam = it },
                                label = { Text(template.hint) }, singleLine = true,
                                modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp),
                            )
                        }
                    }
                }
            }

            item { SectionHeader("いつ") }
            RepeatType.entries.forEach { r ->
                item { RadioRow(r.label, null, d.repeat == r) { d = d.copy(repeat = r) } }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    val pickTime = {
                        TimePickerDialog(context, { _, h, m -> d = d.copy(hour = h, minute = m) }, d.hour, d.minute, true).show()
                    }
                    when (d.repeat) {
                        RepeatType.DAILY -> {
                            OutlinedButton(onClick = pickTime) { Text("時刻 %d:%02d".format(d.hour, d.minute)) }
                            Text("曜日（選ばなければ毎日）", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Schedule.WEEKDAY_LABELS.forEachIndexed { i, label ->
                                    val day = i + 1
                                    FilterChip(
                                        selected = day in d.weekdays,
                                        onClick = { d = d.copy(weekdays = if (day in d.weekdays) d.weekdays - day else d.weekdays + day) },
                                        label = { Text(label) },
                                    )
                                }
                            }
                        }
                        RepeatType.INTERVAL -> {
                            Text("間隔", style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf(15, 30, 60, 120, 180, 360, 720, 1440).forEach { m ->
                                    FilterChip(
                                        selected = d.intervalMinutes == m,
                                        onClick = { d = d.copy(intervalMinutes = m) },
                                        label = { Text(if (m % 60 == 0) "${m / 60} 時間" else "$m 分") },
                                    )
                                }
                            }
                        }
                        RepeatType.ONCE -> {
                            val zone = ZoneId.systemDefault()
                            val at = if (d.onceAt > 0) Instant.ofEpochMilli(d.onceAt).atZone(zone) else null
                            val date = at?.toLocalDate() ?: LocalDate.now(zone).plusDays(1)
                            fun setOnce(day: LocalDate, h: Int, m: Int) {
                                d = d.copy(hour = h, minute = m, onceAt = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli())
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    DatePickerDialog(context, { _, y, mo, dd -> setOnce(LocalDate.of(y, mo + 1, dd), d.hour, d.minute) },
                                        date.year, date.monthValue - 1, date.dayOfMonth).show()
                                }) { Text(date.format(DateTimeFormatter.ofPattern("M月d日"))) }
                                OutlinedButton(onClick = {
                                    TimePickerDialog(context, { _, h, m -> setOnce(date, h, m) }, d.hour, d.minute, true).show()
                                }) { Text("%d:%02d".format(d.hour, d.minute)) }
                            }
                            if (at == null) Text("日付と時刻を選んでください", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        RepeatType.MONTHLY -> {
                            OutlinedButton(onClick = pickTime) { Text("時刻 %d:%02d".format(d.hour, d.minute)) }
                            Text("日にち（その月に無い日は月末）", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                (1..31).forEach { day ->
                                    FilterChip(selected = d.dayOfMonth == day, onClick = { d = d.copy(dayOfMonth = day) }, label = { Text("$day") })
                                }
                            }
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("有効", Modifier.weight(1f))
                    Switch(checked = d.enabled, onCheckedChange = { d = d.copy(enabled = it) })
                }
            }
            item {
                Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        val saved = vm.c.schedules.upsert(draft())
                        scope.launch {
                            snackbar.showSnackbar(
                                if (saved.enabled) "保存しました（次回 ${Schedule.formatTime(saved.nextRun)}）" else "保存しました（停止中）"
                            )
                        }
                        onBack()
                    }) { Text("保存") }
                    OutlinedButton(onClick = {
                        running = true
                        scope.launch {
                            val r = vm.c.scheduleRunner.run(draft())
                            running = false
                            snackbar.showSnackbar(r.text.take(120))
                        }
                    }, enabled = !running) { Text("今すぐ試す") }
                    if (running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
            if (original != null) {
                item { TextButton(onClick = { confirmDelete = true }, Modifier.padding(horizontal = 8.dp)) { Text("削除", color = MaterialTheme.colorScheme.error) } }
            }
            if (original != null && original.lastRun > 0) {
                item { SectionHeader("前回の結果（${Schedule.formatTime(original.lastRun)}）") }
                item { Text(original.lastResult, Modifier.padding(16.dp, 0.dp, 16.dp, 16.dp), style = MaterialTheme.typography.bodySmall) }
            }
            item { Box(Modifier.size(48.dp)) }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("「${d.title}」を削除しますか？") },
            confirmButton = { TextButton(onClick = { vm.c.schedules.delete(id); confirmDelete = false; onBack() }) { Text("削除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("キャンセル") } },
        )
    }
}

// ===================== 連携 AI の結果 =====================

@Composable
fun AiResultsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val list by vm.c.aiResults.list.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf<Long?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    Scaffold(topBar = { BackTopBar("連携 AI から届いた結果", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "ChatGPT・Claude・Gemini・Perplexity アプリの通知（タスクの結果など）を保管しています。" +
                        "会話で「ChatGPT のタスクの結果は？」と聞くと、ここから答えます。長押しでコピーできます。" +
                        "（「通知へのアクセス」の許可が必要です）",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (list.isEmpty()) {
                item { Text("まだありません", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                item { TextButton(onClick = { confirmClear = true }, Modifier.padding(horizontal = 8.dp)) { Text("すべて消去") } }
            }
            items(list) { r ->
                val open = expanded == r.time
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).combinedClickable(
                        onClick = { expanded = if (open) null else r.time },
                        onLongClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("PocketSecretary", listOf(r.title, r.text).filter { it.isNotBlank() }.joinToString("\n")))
                            scope.launch { snackbar.showSnackbar("コピーしました") }
                        },
                    ),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "${r.app} ・ ${Schedule.formatTime(r.time)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (r.title.isNotBlank()) Text(r.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            r.text,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = if (open) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            item { Box(Modifier.size(32.dp)) }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("保管した結果をすべて消去しますか？") },
            confirmButton = { TextButton(onClick = { vm.c.aiResults.clear(); confirmClear = false }) { Text("消去") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("キャンセル") } },
        )
    }
}
