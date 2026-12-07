package io.github.sylphs74.pocketsecretary.notify

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp

/**
 * 端末に届いた通知を受け取り、ポケットセクレタリーに報告させる（全アプリが対象。除外リストのアプリは報告しない）。
 * 「通知へのアクセス」をユーザーが許可したときだけ動く。
 */
class AiNotificationListener : NotificationListenerService() {

    private val labels = HashMap<String, String>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg == packageName || pkg in SYSTEM_PACKAGES) return
        val n = sbn.notification ?: return
        if (!isReportable(sbn, n)) return

        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return

        val label = labels.getOrPut(pkg) {
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        }
        val c = (applicationContext as PocketSecretaryApp).container
        c.reporter.onNotification(pkg, label, sbn.key, title, text)
    }

    /** 常駐・進行中・まとめ・メディア操作・システム系の通知は報告しない。 */
    private fun isReportable(sbn: StatusBarNotification, n: Notification): Boolean {
        if (sbn.isOngoing || !sbn.isClearable) return false
        if (n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_ONGOING_EVENT) != 0) return false
        if (n.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0) return false
        if (n.category in IGNORED_CATEGORIES) return false
        if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return false
        return true
    }

    companion object {
        private val SYSTEM_PACKAGES = setOf("android", "com.android.systemui", "com.android.providers.downloads")
        private val IGNORED_CATEGORIES = setOf(
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_TRANSPORT,
            Notification.CATEGORY_SYSTEM,
            Notification.CATEGORY_STATUS,
            Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_CALL,
            Notification.CATEGORY_STOPWATCH,
            Notification.CATEGORY_LOCATION_SHARING,
        )

        fun isEnabled(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
}
