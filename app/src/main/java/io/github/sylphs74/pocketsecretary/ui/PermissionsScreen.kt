package io.github.sylphs74.pocketsecretary.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.sylphs74.pocketsecretary.notify.AiNotificationListener
import io.github.sylphs74.pocketsecretary.overlay.InputFieldLocator
import io.github.sylphs74.pocketsecretary.overlay.StateMonitor
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar

/** 権限の一覧（ホームのサブメニュー）。許可の状態は設定画面から戻ったときに読み直す。 */
@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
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
    val locationOk = remember(tick) { ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED }
    // 正確な位置は、おおよその位置と一緒に頼む必要がある（Android 12 以降）
    val locationPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    Scaffold(topBar = { BackTopBar("権限", onBack) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "使う機能の分だけ許可してください。「他のアプリの上に重ねて表示」は、ポケットセクレタリーを画面に常駐させるのに必要です。",
                    Modifier.padding(16.dp, 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                PermissionRow("位置情報", "会話で「近くの」「ここから」など現在地が必要なときと、通勤の案内で使う（アプリを使っている間だけ）", locationOk) {
                    locationPerm.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            }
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
