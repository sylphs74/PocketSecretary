package io.github.sylphs74.pocketsecretary.chat

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Train
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.github.sylphs74.pocketsecretary.MainActivity
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.InputMode
import io.github.sylphs74.pocketsecretary.data.ReplyMode
import io.github.sylphs74.pocketsecretary.llm.ChatMessage
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.ui.AppThemed
import io.github.sylphs74.pocketsecretary.ui.chatTextStyle
import io.github.sylphs74.pocketsecretary.voice.ListenState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** ポケットセクレタリーに話しかける画面（他のアプリの上に半透明で開く）。 */
class ChatActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_VOICE = "voice"

        /** voice が null なら設定（ダブルタップ時の入力方法）に従う。 */
        fun intent(context: Context, voice: Boolean? = null): Intent =
            Intent(context, ChatActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                voice?.let { putExtra(EXTRA_VOICE, it) }
            }
    }

    private val vm: ChatViewModel by viewModels()
    private val voiceRequest = mutableStateOf(VoiceRequest(false, 0))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 画面回転などの再生成では自動で聞き取りを始めない
        if (savedInstanceState == null) voiceRequest.value = VoiceRequest(voiceExtra(intent), 1)
        lifecycleScope.launch { MascotBus.exit.collect { finishAndRemoveTask() } }
        setContent {
            AppThemed { s -> ChatScreen(vm, s, voiceRequest.value, onClose = { finish() }) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        voiceRequest.value = VoiceRequest(voiceExtra(intent), voiceRequest.value.seq + 1)
    }

    /** 明示されていなければ null（設定に従う）。 */
    private fun voiceExtra(i: Intent?): Boolean? =
        if (i?.hasExtra(EXTRA_VOICE) == true) i.getBooleanExtra(EXTRA_VOICE, false) else null

    override fun onResume() {
        super.onResume()
        MascotBus.chatVisible.value = true
    }

    override fun onPause() {
        MascotBus.chatVisible.value = false
        MascotBus.chatSheetTop.value = 0
        super.onPause()
    }
}

/** 開かれたときに音声入力を始めるか（voice が null なら設定に従う）。seq が変わるたびに評価する。 */
private data class VoiceRequest(val voice: Boolean?, val seq: Int)

@Composable
private fun ChatScreen(vm: ChatViewModel, s: AppSettings, voiceRequest: VoiceRequest, onClose: () -> Unit) {
    val context = LocalContext.current
    val messages by vm.messages.collectAsStateWithLifecycle()
    val thinking by vm.thinking.collectAsStateWithLifecycle()
    val streaming by vm.streaming.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val listen by vm.listen.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val mood by MascotBus.mood.collectAsStateWithLifecycle()
    val mascots by vm.c.mascots.mascots.collectAsStateWithLifecycle()
    val mascot = mascots.firstOrNull { it.id == s.activeMascotId } ?: mascots.firstOrNull()
    var input by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val rootView = LocalView.current
    val conn = vm.c.composition.connectionOf(mascot, s)
    val web = false
    val scope = rememberCoroutineScope()

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.startListening() else vm.notice.value = "マイクの権限が必要です"
    }
    fun listen() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startListening()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    // ダブルタップから音声モードで開かれたらすぐ聞き取りを始める
    LaunchedEffect(voiceRequest.seq) {
        if (!web && voiceRequest.seq > 0 && (voiceRequest.voice ?: (s.inputMode == InputMode.VOICE))) listen()
    }
    LaunchedEffect(messages.size, thinking, (streaming?.length ?: 0) / 60) {
        // 先頭の余白 1 行 + メッセージ + 考え中 の最後へ
        val shown = messages.count { visibleInChat(it) }
        if (shown > 0) listState.animateScrollToItem(shown + if (thinking || streaming != null) 1 else 0)
    }
    LaunchedEffect(notice) {
        if (notice != null) {
            kotlinx.coroutines.delay(3500)
            vm.notice.value = null
        }
    }

    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(mascot?.id, mascot?.version, mood.pose) {
        thumb = withContext(Dispatchers.IO) { mascot?.let { vm.c.mascots.bitmap(it, mood.pose, 200) } }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
    ) {
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.72f)
                // 会話画面の上端を、ポケットセクレタリーが立つ線として知らせる
                .onGloballyPositioned { coords ->
                    val loc = IntArray(2)
                    rootView.getLocationOnScreen(loc)
                    MascotBus.chatSheetTop.value = loc[1] + coords.positionInWindow().y.toInt()
                }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
        ) {
            Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                // ヘッダー
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
                            ?: Text((mascot?.name ?: "J").take(1), fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(mascot?.name ?: "PocketSecretary", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            "${vm.c.composition.labelOf(conn.connector)} ・ ${mood.status.ifBlank { "待機中" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (web) {
                        // ChatGPT Web の応答の読み上げ（キャラクターごとの設定）
                        IconButton(onClick = {
                            mascot?.let { m -> scope.launch { vm.c.mascots.update(m.id) { it.copy(connection = conn.copy(readAloudWeb = !conn.readAloudWeb)) } } }
                        }) {
                            if (conn.readAloudWeb) Icon(Icons.AutoMirrored.Filled.VolumeUp, "応答を読み上げる（タップで止める）")
                            else Icon(Icons.AutoMirrored.Filled.VolumeOff, "読み上げない（タップで読み上げる）")
                        }
                    } else {
                        IconButton(onClick = { vm.toggleVoiceReply() }) {
                            if (s.replyMode == ReplyMode.TEXT_AND_VOICE) Icon(Icons.AutoMirrored.Filled.VolumeUp, "音声で応答（タップで文字のみ）")
                            else Icon(Icons.AutoMirrored.Filled.VolumeOff, "文字のみ（タップで音声も）")
                        }
                        IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.DeleteSweep, "新しい会話") }
                    }
                    IconButton(onClick = {
                        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        onClose()
                    }) { Icon(Icons.Filled.Settings, "設定") }
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "閉じる") }
                }

                if (web) {
                } else {
                // 会話
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item { Spacer(Modifier.size(4.dp)) }
                    if (messages.isEmpty()) {
                        item {
                            Text(
                                "話しかけてみてください。\n例：「明日 7 時に起こして」「YouTube 開いて」「今日のニュースは？」\nメッセージを長押しするとコピーできます。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                    // 連携の生の結果（AI 用）は表示しない
                    val shown = messages.filter { visibleInChat(it) }
                    val lastShown = shown.lastOrNull()
                    items(shown) { m ->
                        // 失敗したら送り直せる：最後の発言の返答が取れなかったとき・通勤ルートを調べられなかったとき
                        val route = if (m.kind == "schedule" && m.text.startsWith("ルートを調べられませんでした")) commuteRoute(m.label) else null
                        val retry: (() -> Unit)? = when {
                            thinking || streaming != null -> null
                            m === lastShown && m.kind == "error" && io.github.sylphs74.pocketsecretary.llm.isFailure(m.text) -> { -> vm.retry() }
                            route != null -> { -> vm.retryCommute(route.first, route.second) }
                            else -> null
                        }
                        MessageRow(
                            m,
                            onRetry = retry,
                            onExclude = { vm.excludeApp(m.pkg, m.label) },
                            onCopy = { text ->
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm.setPrimaryClip(ClipData.newPlainText("PocketSecretary", text))
                                vm.notice.value = "コピーしました"
                            },
                        )
                    }
                    // 作っている途中の返答（少しずつ表示）
                    streaming?.let { partial ->
                        item {
                            Column {
                                MessageRow(ChatMessage("assistant", partial), onExclude = {}, onCopy = {})
                                TextButton(onClick = { vm.cancelThinking()?.let { t -> if (input.isBlank()) input = t } }) { Text("中止") }
                            }
                        }
                    }
                    if (thinking && streaming == null) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("考え中…", Modifier.padding(start = 8.dp).weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { vm.cancelThinking()?.let { t -> if (input.isBlank()) input = t } }) { Text("中止") }
                            }
                        }
                    }
                }

                notice?.let {
                    Text(it, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (speaking) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("読み上げ中", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        TextButton(onClick = { vm.stopSpeaking() }) { Text("止める") }
                    }
                }
                when (val l = listen) {
                    is ListenState.Listening -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                l.partial.ifBlank { "聞いています… 話しかけてください" },
                                Modifier.weight(1f),
                                style = chatTextStyle(),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            TextButton(onClick = { vm.finishListening() }) { Text("確定") }
                            TextButton(onClick = { vm.cancelListening() }) { Text("取消") }
                        }
                        LinearProgressIndicator(progress = { l.level.coerceIn(0.05f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                    ListenState.Transcribing -> Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("文字起こし中…", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    ListenState.Idle -> Unit
                }

                // 入力欄
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("${mascot?.name ?: "Secretary"} に話しかける") },
                        textStyle = chatTextStyle(),
                        maxLines = 4,
                        shape = RoundedCornerShape(20.dp),
                    )
                    val listening = listen !is ListenState.Idle
                    IconButton(onClick = { if (listening) vm.cancelListening() else listen() }) {
                        Icon(if (listening) Icons.Filled.Stop else Icons.Filled.Mic, if (listening) "音声入力をやめる" else "音声で話す")
                    }
                    FilledIconButton(
                        onClick = {
                            val t = input
                            input = ""
                            vm.send(t)
                        },
                        enabled = input.isNotBlank() && !thinking,
                    ) { Icon(Icons.AutoMirrored.Filled.Send, "送信") }
                }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("新しい会話を始めますか？") },
            text = { Text("これまでの会話の履歴を消去します。") },
            confirmButton = { TextButton(onClick = { vm.clear(); confirmClear = false }) { Text("消去") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("キャンセル") } },
        )
    }
}

/** メッセージを長押しでコピーできるようにする。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.copyable(m: ChatMessage, onCopy: (String) -> Unit): Modifier {
    val haptic = LocalHapticFeedback.current
    val text = fullText(m)
    return combinedClickable(
        onClick = {},
        onLongClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onCopy(text)
        },
    )
}

/**
 * 会話に表示するか。連携（MCP・Google など）の結果そのものと、呼び出しの記録（「連携: …」）は表示しない
 * （AI がその結果をもとに答えるので、答えだけを見せる）。
 */
private fun visibleInChat(m: ChatMessage): Boolean =
    m.kind != "tool" && !((m.kind == "action" || m.kind == "error") && m.text.startsWith("連携:"))

/** コピー用の全文（出典があれば URL も付ける）。 */
private fun fullText(m: ChatMessage): String = if (m.sources.isEmpty()) m.text
else m.text + "\n\n出典:\n" + m.sources.mapIndexed { i, src -> "${i + 1}. ${src.title} ${src.url}" }.joinToString("\n")

/** 「通勤ルート（A → B）」から出発駅とゴール。 */
private fun commuteRoute(label: String): Pair<String, String>? =
    Regex("通勤ルート（(.+) → (.+)）").find(label)?.let { it.groupValues[1] to it.groupValues[2] }

@Composable
private fun MessageRow(m: ChatMessage, onExclude: () -> Unit, onCopy: (String) -> Unit, onRetry: (() -> Unit)? = null) {
    val context = LocalContext.current
    when (m.kind) {
        // 長押しで文字を選んで、一部だけコピーできる
        "user" -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(
                    m.text,
                    style = chatTextStyle(),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
        "assistant", "report", "schedule" -> Column(
            Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp))
                .background(
                    when (m.kind) {
                        "report" -> MaterialTheme.colorScheme.tertiaryContainer
                        "schedule" -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ).padding(horizontal = 14.dp, vertical = 9.dp),
        ) {
            if (m.kind == "schedule") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                    // 通勤の案内は定期実行ではないので、見出しを分ける
                    val commute = commuteRoute(m.label)
                    Icon(if (commute != null) Icons.Filled.Train else Icons.Filled.Schedule, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    Text(
                        commute?.let { (a, b) -> "通勤：$a → $b" } ?: "定期実行: ${m.label}",
                        Modifier.padding(start = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            if (m.kind == "report") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                    Icon(Icons.Filled.Notifications, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                    Text(
                        "${m.label} の通知",
                        Modifier.padding(start = 4.dp).weight(1f, fill = false),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                    if (m.pkg.isNotBlank()) {
                        Text(
                            "今後は報告しない",
                            Modifier.padding(start = 10.dp).clickable(onClick = onExclude),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            // 長押しで文字を選んで、一部（または「すべて選択」で全文）をコピーできる
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(
                    m.text,
                    style = chatTextStyle(),
                    color = when (m.kind) {
                        "report" -> MaterialTheme.colorScheme.onTertiaryContainer
                        "schedule" -> MaterialTheme.colorScheme.onSecondaryContainer
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
            }
            if (m.sources.isNotEmpty()) {
                Text("出典", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                m.sources.forEachIndexed { i, src ->
                    Text(
                        "${i + 1}. ${src.title}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(src.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }.padding(vertical = 2.dp),
                    )
                }
            }
            // 「全文をコピー」は置かない（少しずつ表示される返答のたびに出て邪魔なため。全文は長押し→すべて選択でコピーできる）
            onRetry?.let { retry ->
                androidx.compose.material3.TextButton(onClick = retry, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("調べ直す") }
            }
        }
        else -> Row(Modifier.fillMaxWidth().copyable(m, onCopy).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val error = m.kind == "error"
            Icon(
                if (error) Icons.Filled.Warning else Icons.Filled.CheckCircle, null,
                Modifier.size(16.dp),
                tint = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
            )
            Text(
                m.text,
                Modifier.padding(start = 6.dp).weight(1f, fill = false),
                style = MaterialTheme.typography.bodySmall,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            onRetry?.let { retry ->
                androidx.compose.material3.TextButton(onClick = retry) { Text("再送") }
            }
        }
    }
}
