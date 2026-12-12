package io.github.sylphs74.pocketsecretary.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import io.github.sylphs74.pocketsecretary.core.character.CharacterModule
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.data.ImageProvider
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.mascot.GenState
import io.github.sylphs74.pocketsecretary.mascot.Mascot
import io.github.sylphs74.pocketsecretary.mascot.Pose
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.RadioRow
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import io.github.sylphs74.pocketsecretary.ui.components.SettingTextField
import io.github.sylphs74.pocketsecretary.ui.components.SwitchRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
private fun rememberBitmap(vm: SettingsViewModel, file: File?, version: Long, maxHeight: Int = 480): Bitmap? {
    var bmp by remember(file?.path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file?.path, version) {
        bmp = withContext(Dispatchers.IO) { file?.let { vm.c.mascots.bitmapOf(it, maxHeight) } }
    }
    return bmp
}

@Composable
private fun Thumb(bmp: Bitmap?, modifier: Modifier, empty: String = "なし") {
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize().padding(4.dp))
        else Text(empty, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun MascotListScreen(vm: SettingsViewModel, onEdit: (String) -> Unit, onStore: () -> Unit, onBack: () -> Unit) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val mascots by vm.c.mascots.mascots.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    var confirmDelete by remember { mutableStateOf<Mascot?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.createMascot(it, onEdit) }
    }
    // 3D モデル（VRM・GLB）から作る
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.createMascotFromModel(it, onEdit) }
    }
    val modelBusy by vm.modelImporting.collectAsStateWithLifecycle()
    val activeId = s.activeMascotId.ifBlank { mascots.firstOrNull()?.id.orEmpty() }

    Scaffold(
        topBar = {
            BackTopBar("ポケットセクレタリー", onBack) {
                TextButton(onClick = { modelPicker.launch(arrayOf("*/*")) }, enabled = !modelBusy) { Text("3D") }
                TextButton(onClick = onStore) { Text("ストア") }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("画像から作る") },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            if (modelBusy) {
                item {
                    Column(Modifier.padding(16.dp)) {
                        Text("3D モデルを描いています…", style = MaterialTheme.typography.bodyMedium)
                        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
            }
            if (mascots.isEmpty()) {
                item {
                    Text(
                        "好きなキャラクターの画像（上半身だけ・顔だけでも OK）を選ぶと、AI が全身のポケットセクレタリーと「寝る・スマホを見る・仕事」のポーズを作ります。手元に画像が無ければ、右上の「ストア」で自由に使える画像を探せます。VRM・GLB の 3D モデルからも作れます（右上の「3D」）。",
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(mascots, key = { it.id }) { m ->
                val bmp = rememberBitmap(vm, m.imageFor(Pose.IDLE), m.version, 240)
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clickable { onEdit(m.id) },
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = m.id == activeId, onClick = { vm.update { it.copy(activeMascotId = m.id) } })
                        Thumb(bmp, Modifier.size(64.dp, 88.dp))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(m.name, style = MaterialTheme.typography.titleMedium)
                            if (m.id == activeId) {
                                Text("使用中", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        IconButton(onClick = { onEdit(m.id) }) { Icon(Icons.Filled.Edit, "編集") }
                        IconButton(onClick = { confirmDelete = m }) { Icon(Icons.Filled.Delete, "削除") }
                    }
                }
            }
            item { Box(Modifier.size(96.dp)) }
        }
    }

    confirmDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("「${m.name}」を削除しますか？") },
            text = { Text("生成した画像もすべて削除されます。") },
            confirmButton = { TextButton(onClick = { vm.deleteMascot(m.id); confirmDelete = null }) { Text("削除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("キャンセル") } },
        )
    }
}

@Composable
fun MascotEditorScreen(vm: SettingsViewModel, id: String, onBack: () -> Unit, onConnectors: () -> Unit = {}) {
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val mascots by vm.c.mascots.mascots.collectAsStateWithLifecycle()
    val m = mascots.firstOrNull { it.id == id }
    val genAll by vm.c.generator.state.collectAsStateWithLifecycle()
    val gen = genAll[id] ?: GenState()
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.replaceBaseImage(id, it) }
    }
    // 元画像の登録し直し → 全身画像をどう作り直すか選ぶ
    var askRebuild by remember { mutableStateOf(false) }
    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.replaceSourceImage(id, it) { askRebuild = true } }
    }
    // 3D モデル（VRM・GLB）から登録し直す
    val sourceModelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.replaceSourceFromModel(id, it) }
    }
    val modelBusy by vm.modelImporting.collectAsStateWithLifecycle()
    if (askRebuild) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askRebuild = false },
            title = { Text("画像を登録し直しました") },
            text = { Text("全身画像と動きの画像を、新しい元画像から作り直しますか？") },
            confirmButton = {
                TextButton(onClick = { askRebuild = false; vm.c.generator.generateBase(id) }) { Text("AI で全身を作る") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { askRebuild = false; vm.c.generator.useSourceAsBase(id) }) { Text("そのまま使う") }
                    TextButton(onClick = { askRebuild = false }) { Text("あとで") }
                }
            },
        )
    }

    Scaffold(topBar = { BackTopBar(m?.name ?: "ポケットセクレタリー", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        if (m == null) {
            Text("ポケットセクレタリーが見つかりません", Modifier.padding(pad).padding(16.dp))
            return@Scaffold
        }
        val keyMissing = when (s.imageProvider) {
            ImageProvider.OPENAI -> s.keyFor(Provider.OPENAI).isBlank()
            ImageProvider.GEMINI -> s.keyFor(Provider.GEMINI).isBlank()
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            // 全身画像
            item {
                val base = rememberBitmap(vm, m.baseFile.takeIf { it.isFile } ?: m.sourceFile, m.version, 720)
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(200.dp, 280.dp)) {
                        Thumb(base, Modifier.fillMaxSize(), "未作成")
                        if (gen.baseBusy) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                    if (!m.baseFile.isFile) {
                        Text("（元画像）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (m.creditFile.isFile) {
                        Text(
                            "出典：" + runCatching { m.creditFile.readText() }.getOrDefault(""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    if (m.baseAnimFile.isFile) {
                        Text("動く画像（GIF・WebP）：待機中はこの動きのまま表示します", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    } else if (m.sourceAnimFile.isFile) {
                        Text("元画像は動く画像です。「登録した画像をそのまま使う」で、待機中にその動きのまま表示します", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // 画像の登録し直しはここ（選んだあとに、AI で全身を作るか・そのまま使うかを選ぶ）
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            sourcePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }, enabled = !gen.baseBusy) { Text("画像を登録し直す") }
                        OutlinedButton(onClick = { vm.c.generator.generateBase(id) }, enabled = !gen.baseBusy && !keyMissing) {
                            Text(if (m.baseFile.isFile) "AI で作り直す" else "AI で全身を作る")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.c.generator.useSourceAsBase(id) }, enabled = !gen.baseBusy) { Text("登録した画像をそのまま使う") }
                        TextButton(onClick = { sourceModelPicker.launch(arrayOf("*/*")) }, enabled = !gen.baseBusy && !modelBusy) {
                            Text(if (modelBusy) "3D を描いています…" else "3D から登録し直す")
                        }
                    }

                    gen.message?.let { text ->
                        Text(
                            text,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (gen.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // 動作用の画像は見せず、準備の進み具合だけ出す
                    if (m.baseFile.isFile && gen.posesTotal > 0) {
                        when {
                            gen.posesBusy -> {
                                LinearProgressIndicator(
                                    progress = { gen.posesDone.toFloat() / gen.posesTotal },
                                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                )
                                Text(
                                    "動きを準備中…（${gen.posesDone} / ${gen.posesTotal}）画面を離れても続きます",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            gen.posesFailed > 0 -> Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "一部の動きを準備できませんでした",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                TextButton(onClick = { vm.c.generator.ensurePoses(id) }) { Text("再試行") }
                            }
                        }
                    }
                    // 服の色をテーマに合わせる（服の範囲は画像ごとに AI で一度だけ作る。全身画像を作る前から ON にできる）
                    if (m.baseFile.isFile || m.sourceFile.isFile) {
                        SwitchRow(
                            "服の色をテーマに合わせる",
                            when {
                                gen.outfitBusy -> "服の範囲を準備中…（${gen.outfitDone} / ${gen.outfitTotal}）画面を離れても続きます"
                                gen.outfitFailed > 0 -> "${gen.outfitFailed} 枚は服の範囲を作れませんでした（その画像は元の色のまま）"
                                else -> "アプリのテーマの色に、服の色合いを合わせます（濃淡はそのまま。黒・白・灰色の服はテーマの色で染めます）。最初に画像ごとに 1 回、${s.imageProvider.label} で服の範囲を作ります（画像生成の料金がかかります）"
                            },
                            m.outfitTheme,
                        ) { on -> vm.setOutfitTheme(id, on) }
                        if (m.outfitTheme && !gen.outfitBusy && gen.outfitFailed > 0) {
                            TextButton(onClick = { vm.c.generator.ensureOutfitMasks(id) }) { Text("服の範囲を作り直す") }
                        }
                    }
                    // 手足の動き（関節の検出）の状況。検出できた画像だけ、手足を曲げて動く
                    if (m.baseFile.isFile && !gen.posesBusy) {
                        val rigVer by vm.c.mascots.rigVersion.collectAsStateWithLifecycle()
                        val (ok, failed, pending) = remember(m.id, m.version, rigVer) { vm.c.mascots.skeletonStats(m) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "手足の動き：${ok} 枚で使えます" +
                                    (if (failed > 0) "・${failed} 枚は関節を検出できず" else "") +
                                    (if (pending > 0) "・${pending} 枚は検出待ち" else ""),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (failed > 0 || pending > 0) {
                                TextButton(onClick = {
                                    vm.c.mascots.clearFailedSkeletons(m)
                                    vm.c.generator.ensureSkeletons(id)
                                    vm.message.value = "関節の検出を始めました（${s.imageProvider.label} を使います）"
                                }) { Text("検出し直す") }
                            }
                        }
                    }
                }
            }
            if (keyMissing) {
                item {
                    Text(
                        "${s.imageProvider.label} の API キーが未設定です（設定 → AI）",
                        Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (s.activeMascotId != m.id) {
                item {
                    Button(onClick = { vm.update { it.copy(activeMascotId = m.id) } }, Modifier.padding(16.dp, 8.dp)) { Text("このポケットセクレタリーを使う") }
                }
            }

            item { SectionHeader("名前と性格") }
            item { SettingTextField("名前", m.name, onCommit = { v -> vm.updateMascot(id) { it.copy(name = v) } }) }
            item {
                SettingTextField(
                    "性格・話し方（AI への指示）", m.persona,
                    onCommit = { v -> vm.updateMascot(id) { it.copy(persona = v) } },
                    singleLine = false, minLines = 3,
                    supporting = "例: クールで物知り。ユーザーを「マスター」と呼び、敬語で話す。",
                )
            }

            // ---- AI の接続先（キャラクターごと） ----
            item { SectionHeader("AI の接続先") }
            item {
                Text(
                    "このキャラクターが話すときに使う AI です。失敗しても別の AI に勝手に切り替えることはありません。",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val conn = vm.c.composition.connectionOf(m, s)
            val connectorDefs = vm.c.aiConnectors.list.value
            // AI 接続コネクター（アプリ専用フォルダーの定義ファイル）から選ぶ
            connectorDefs.forEach { def ->
                item(key = "conn-${def.id}") {
                    val noKey = def.auth.required && vm.c.composition.globalKey(def.keyId, s).isBlank() && vm.c.composition.characterKey(m.id, def.keyId).isBlank()
                    val keyNote = if (noKey) "（API キー未設定：設定 → ${if (def.bundled) "API キーと共通設定" else "AI 接続コネクター"}）" else ""
                    RadioRow(def.name + if (def.bundled) "" else "（追加）", def.description + keyNote, conn.connector == def.id) {
                        vm.updateMascot(id) { it.copy(connection = conn.copy(connector = def.id, model = if (def.id == conn.connector) conn.model else "")) }
                    }
                }
            }
            item(key = "conn-manage") {
                TextButton(onClick = onConnectors, modifier = Modifier.padding(horizontal = 8.dp)) { Text("AI 接続コネクターの追加・管理") }
            }
            if (connectorDefs.none { it.id == conn.connector }
            ) {
                item(key = "conn-missing") {
                    Text(
                        "選んでいた接続先「${conn.connector}」が見つかりません。ほかの接続先を選んでください。",
                        Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            connectorDefs.firstOrNull { it.id == conn.connector }?.let { def ->
                item(key = "model-${def.id}") {
                    SettingTextField(
                        "モデル（空欄なら既定）", conn.model,
                        onCommit = { v -> vm.updateMascot(id) { it.copy(connection = conn.copy(model = v.trim())) } },
                        supporting = "既定: " + vm.c.composition.defaultModel(def, s).ifBlank { "-" } +
                            if (def.modelSuggestions.isNotEmpty()) "（例: ${def.modelSuggestions.take(4).joinToString(" / ")}）" else "",
                        trailing = { ModelListButton(vm, def, m) { v -> vm.updateMascot(id) { it.copy(connection = conn.copy(model = v)) } } },
                    )
                }
                item(key = "bg-model-${def.id}") {
                    SettingTextField(
                        "裏方の仕事のモデル（空欄なら会話と同じ）", conn.backgroundModel,
                        onCommit = { v -> vm.updateMascot(id) { it.copy(connection = conn.copy(backgroundModel = v.trim())) } },
                        supporting = "通知の要約・定期実行・通勤ルートに使います。安いモデル（例: mini）にすると利用料を抑えられます",
                        trailing = { ModelListButton(vm, def, m) { v -> vm.updateMascot(id) { it.copy(connection = conn.copy(backgroundModel = v)) } } },
                    )
                }
                if (def.protocol == io.github.sylphs74.pocketsecretary.core.connector.AiProtocol.OPENAI_RESPONSES) {
                    item(key = "openai-conv") {
                        val scope = androidx.compose.runtime.rememberCoroutineScope()
                        androidx.compose.material3.ListItem(
                            headlineContent = { Text("AI 側の会話") },
                            supportingContent = { Text("会話の履歴は AI 側（${def.name}）に保存されます。保存の状態を確認できます", style = MaterialTheme.typography.bodySmall) },
                            trailingContent = {
                                TextButton(onClick = {
                                    scope.launch {
                                        val a = vm.c.composition.adapter(m, s) as? io.github.sylphs74.pocketsecretary.core.adapter.OpenAiConversationAdapter
                                        vm.message.value = runCatching { a?.inspect()?.let { (id, st) -> (id?.let { "ID: …${it.takeLast(8)} / " } ?: "") + st } ?: "確認できません" }
                                            .getOrElse { "確認できませんでした: ${it.message}" }
                                    }
                                }) { Text("確認") }
                            },
                        )
                    }
                }
                if (def.auth.type != "none") {
                    item(key = "key-${def.id}") {
                        SettingTextField(
                            "API キー（このキャラクター専用・任意）", vm.c.composition.characterKey(m.id, def.keyId),
                            onCommit = { v -> vm.c.composition.setCharacterKey(m.id, def.keyId, v) },
                            secret = true,
                            supporting = "空欄なら共通のキーを使います（${if (def.bundled) "設定 → API キーと共通設定" else "設定 → AI 接続コネクター"}）",
                        )
                    }
                }
            }

            // ---- 使う機能（モジュール） ----
            item { SectionHeader("使う機能") }
            val adapter = vm.c.composition.adapter(m, s)
            CharacterModule.entries.forEach { mod ->
                item {
                    val supported = adapter.has(mod.requires)
                    SwitchRow(
                        mod.label,
                        if (supported) mod.description else "${mod.description}（この接続先では使えません）",
                        m.moduleOn(mod),
                    ) { v -> vm.updateMascot(id) { it.copy(disabledModules = if (v) it.disabledModules - mod.key else it.disabledModules + mod.key) } }
                }
            }

            item { SectionHeader("全身画像の作り方") }
            item {
                val src = rememberBitmap(vm, m.sourceFile, m.version, 360)
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Thumb(src, Modifier.size(72.dp, 96.dp))
                    Text(
                        "登録した画像を元に、足りない部分を AI が補います。オプションを変えたら「AI で作り直す」を押してください。画像は上の「画像を登録し直す」で差し替えられます。",
                        Modifier.padding(start = 12.dp).weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SwitchRow("全身を補完する", "上半身や顔だけの画像から、足元まで描き足します", m.fullBody) { v -> vm.updateMascot(id) { it.copy(fullBody = v) } }
            }
            item { SwitchRow("ちびキャラ風にする", "2〜3 頭身のマスコットらしい体型にします", m.chibi) { v -> vm.updateMascot(id) { it.copy(chibi = v) } } }
            item {
                SwitchRow("背景を透過する", "白背景で生成し、背景を自動で切り抜きます", m.transparent) { v -> vm.updateMascot(id) { it.copy(transparent = v) } }
            }
            item {
                SettingTextField(
                    "追加の指示（任意・英語推奨）", m.extra,
                    onCommit = { v -> vm.updateMascot(id) { it.copy(extra = v) } },
                    singleLine = false,
                    supporting = "例: add cat ears / wearing a hoodie / 服を制服に",
                )
            }

            item { SectionHeader("画像生成 AI") }
            ImageProvider.entries.forEach { p ->
                item {
                    RadioRow(p.label, if (p == s.imageProvider) "モデル: ${s.imageModel}" else null, s.imageProvider == p) {
                        vm.update { it.copy(imageProvider = p) }
                    }
                }
            }
            item { Box(Modifier.size(48.dp)) }
        }
    }
}

/** モデルを一覧から選ぶボタン（押すとその接続先のモデルの一覧を取りに行く）。 */
@Composable
internal fun ModelListButton(
    vm: SettingsViewModel,
    def: io.github.sylphs74.pocketsecretary.core.connector.AiConnector,
    m: io.github.sylphs74.pocketsecretary.mascot.Mascot?,
    onPick: (String) -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var models by remember { mutableStateOf<List<String>?>(null) }
    var loading by remember { mutableStateOf(false) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    if (loading) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    } else {
        IconButton(onClick = {
            val s = settings ?: return@IconButton
            scope.launch {
                loading = true
                models = runCatching { vm.c.composition.listModels(def, s, m) }
                    .onFailure { vm.message.value = "モデルの一覧を取れませんでした: ${it.message}" }
                    .getOrNull()?.takeIf { it.isNotEmpty() }
                loading = false
                if (models == null) vm.message.value = vm.message.value ?: "モデルの一覧がありません（名前を入力してください）"
            }
        }) { Icon(Icons.AutoMirrored.Filled.List, "一覧から選ぶ") }
    }
    models?.let { list ->
        AlertDialog(
            onDismissRequest = { models = null },
            title = { Text("モデルを選ぶ") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(list.size) { i ->
                        Text(
                            list[i],
                            Modifier.fillMaxWidth().clickable { onPick(list[i]); models = null }.padding(vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { models = null }) { Text("閉じる") } },
        )
    }
}
