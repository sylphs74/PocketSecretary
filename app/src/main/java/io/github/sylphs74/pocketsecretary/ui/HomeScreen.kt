package io.github.sylphs74.pocketsecretary.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.AppExit
import io.github.sylphs74.pocketsecretary.chat.ChatActivity
import io.github.sylphs74.pocketsecretary.notify.AiNotificationListener
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.overlay.InputFieldLocator
import io.github.sylphs74.pocketsecretary.overlay.StateMonitor
import io.github.sylphs74.pocketsecretary.ui.components.NavRow
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: SettingsViewModel, onNavigate: (String) -> Unit) {
    val context = LocalContext.current
    val s = vm.settings.collectAsStateWithLifecycle().value ?: return
    val running by MascotBus.serviceRunning.collectAsStateWithLifecycle()
    val mood by MascotBus.mood.collectAsStateWithLifecycle()
    val mascots by vm.c.mascots.mascots.collectAsStateWithLifecycle()
    val mascot = mascots.firstOrNull { it.id == s.activeMascotId } ?: mascots.firstOrNull()
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }

    // 権限の状態は設定画面から戻ったときに読み直す
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val overlayOk = remember(tick) { Settings.canDrawOverlays(context) }
    val usageOk = remember(tick) { StateMonitor.hasUsageAccess(context) }
    val notifOk = remember(tick) { ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED }
    val notifyOk = remember(tick) { AiNotificationListener.isEnabled(context) }
    val locatorOk = remember(tick) { InputFieldLocator.isEnabled(context) }
    val residentHidden = remember(tick) { io.github.sylphs74.pocketsecretary.overlay.MascotService.residentHidden(context) }
    val micOk = remember(tick) { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    var preview by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(mascot?.id, mascot?.version, mood.pose) {
        preview = withContext(Dispatchers.IO) { mascot?.let { vm.c.mascots.bitmap(it, mood.pose, 600) } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("PocketSecretary") },
                actions = {
                    TextButton(onClick = { AppExit.exit(context) }) {
                        Icon(Icons.Filled.PowerSettingsNew, null)
                        Text("終了", Modifier.padding(start = 4.dp))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Card(
                    Modifier.fillMaxWidth().padding(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(110.dp, 150.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            preview?.let { Image(it.asImageBitmap(), contentDescription = mascot?.name, Modifier.fillMaxSize().padding(6.dp)) }
                                ?: Text("未作成", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(mascot?.name ?: "ポケットセクレタリーがいません", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                if (running) mood.status.ifBlank { "待機中" } else "常駐していません",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (running) OutlinedButton(onClick = { vm.setServiceEnabled(false) }) { Text("停止") }
                                else Button(onClick = { vm.setServiceEnabled(true) }, enabled = overlayOk || !s.displayMode.overlay) { Text("常駐開始") }
                                FilledTonalButton(onClick = { context.startActivity(ChatActivity.intent(context, voice = false)) }) { Text("話す") }
                            }
                        }
                    }
                }
            }
            if (mascot == null) {
                item {
                    Text(
                        "まずは「ポケットセクレタリー」から、好きなキャラクターの画像を選んでポケットセクレタリーを作ってください。",
                        Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            item { SectionHeader("権限") }
            item {
                PermissionRow("他のアプリの上に重ねて表示", "フローティング表示に必要", overlayOk) {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
            }
            item {
                PermissionRow("使用状況へのアクセス", "使っているアプリで「スマホを見る / 仕事」を判定", usageOk) {
                    context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }
            }
            item { PermissionRow("通知", "定期実行の結果・通勤の案内など、裏で新しいことがあったときに知らせる", notifOk) { perm.launch(Manifest.permission.POST_NOTIFICATIONS) } }
            item {
                PermissionRow(
                    "常駐のアイコンを隠す",
                    "任意。動き続けるための通知（Android の決まり）のアイコンを消します。オフにすると、通知のアイコンが出るのは裏で新しいことがあったときだけになります（ポケットセクレタリーはそのまま動き、終了はこの画面から）",
                    residentHidden,
                    action = "設定を開く",
                ) {
                    runCatching { context.startActivity(io.github.sylphs74.pocketsecretary.overlay.MascotService.residentSettingsIntent(context)) }
                }
            }
            item { PermissionRow("マイク", "音声で話しかける", micOk) { perm.launch(Manifest.permission.RECORD_AUDIO) } }
            item {
                PermissionRow("通知へのアクセス", "届いた通知をポケットセクレタリーが要約して報告", notifyOk) {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }

            item {
                PermissionRow("ユーザー補助（入力欄の上に立つ）", "任意。キーボードが出たとき、入力欄の位置だけを調べて入力フォームの上にぴったり立つ（文字や画面の内容は読みません）", locatorOk) {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }

            item { SectionHeader("設定") }
            item {
                val connectors by vm.c.connectors.list.collectAsStateWithLifecycle()
                val ready = connectors.count { it.enabled && it.status == io.github.sylphs74.pocketsecretary.connect.ConnectorStatus.Ready }
                NavRow("外部サービス連携", "Gmail・Office365・MCP など（$ready 件が使えます）") { onNavigate("connectors") }
            }
            item {
                NavRow("ブラウザ", "Web サイトでの作業をポケットセクレタリーに任せる") {
                    context.startActivity(io.github.sylphs74.pocketsecretary.browser.BrowserActivity.intent(context))
                }
            }
            item {
                val schedules by vm.c.schedules.list.collectAsStateWithLifecycle()
                val active = schedules.count { it.enabled }
                NavRow("定期実行", if (schedules.isEmpty()) "AI への質問・リマインダー・端末操作を決まった時間に" else "$active 件が有効 ・ 連携 AI の結果もここから") { onNavigate("schedules") }
            }
            item {
                val commute by vm.c.commute.config.collectAsStateWithLifecycle()
                NavRow(
                    "通勤",
                    if (!commute.enabled) "最寄り駅・乗換駅を登録すると、駅に近づいたときにルートと到着時刻を案内"
                    else listOfNotNull(commute.home?.name, commute.work?.name).joinToString(" ⇄ ") { "${it}駅" } + " を案内中",
                ) { onNavigate("commute") }
            }
            item { NavRow("ポケットセクレタリー", "画像の登録・名前と性格・AI の接続先・使う機能") { onNavigate("mascots") } }
            item { NavRow("API キーと共通設定", "各社の API キー・既定のモデル・画像生成") { onNavigate("ai") } }
            item { NavRow("AI 接続コネクター", "AI の接続先の一覧・定義ファイルの取り込み（仕様に沿って独自の接続先を追加できる）") { onNavigate("ai-connectors") } }
            item { NavRow("音声", "入力: ${s.sttEngine.label} ／ 応答: ${s.replyMode.label}") { onNavigate("voice") } }
            item {
                NavRow("通知の報告", if (s.notifyReport) "全アプリ（${s.notifyExcluded.size} 個を除外）" else "オフ") { onNavigate("notify") }
            }
            item { NavRow("表示と状態判定", "${s.displayMode.label} ・ サイズ ${s.mascotSizeDp}dp") { onNavigate("display") } }
            item { NavRow("テーマ", s.palette.label) { onNavigate("theme") } }
            item { NavRow("フォント", "UI と会話のフォント・文字サイズ") { onNavigate("fonts") } }
            item { NavRow("バックアップと移行", "設定・キャラクターを書き出す／読み込む（暗号化できます）") { onNavigate("backup") } }
            item {
                // アプリのバージョン（不具合の報告や、更新できたかの確認に）
                val ver = remember {
                    runCatching {
                        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
                        "Ver.${pi.versionName}（ビルド番号 ${pi.longVersionCode}）"
                    }.getOrDefault("不明")
                }
                androidx.compose.material3.ListItem(
                    headlineContent = { Text("バージョン") },
                    supportingContent = { Text("PocketSecretary（ポケットセクレタリー） $ver") },
                )
            }
            item {
                Text(
                    "ホーム画面を長押し →「ウィジェット」から PocketSecretary を置くと、ホーム画面にもポケットセクレタリーを表示できます。",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PermissionRow(title: String, desc: String, ok: Boolean, action: String = "許可する", onGrant: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline, null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!ok) TextButton(onClick = onGrant) { Text(action) }
    }
}
