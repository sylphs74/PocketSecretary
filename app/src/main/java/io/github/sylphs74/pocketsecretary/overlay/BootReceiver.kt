package io.github.sylphs74.pocketsecretary.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 再起動・アプリ更新・時刻変更のあと、定期実行のアラームを掛け直す。
 * 再起動・アプリ更新のときは、自動起動が有効で常駐中だったならポケットセクレタリーも起動し直す。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as PocketSecretaryApp
        app.container.schedules.refreshAll()
        // 再起動・更新で消えた駅のジオフェンスを登録し直す
        runCatching { io.github.sylphs74.pocketsecretary.commute.CommuteGeofence.refresh(context, app.container.commute.config.value) }
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val s = app.container.settings.current()
                if (s.autoStart && s.serviceEnabled) {
                    runCatching { MascotService.start(context) }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
