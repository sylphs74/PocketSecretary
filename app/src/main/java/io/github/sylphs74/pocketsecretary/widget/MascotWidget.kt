package io.github.sylphs74.pocketsecretary.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.R
import io.github.sylphs74.pocketsecretary.chat.ChatActivity
import io.github.sylphs74.pocketsecretary.mascot.Mascot
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.mascot.Mood
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ホーム画面ウィジェット。ポケットセクレタリーの今のポーズと様子を表示し、タップで話しかける。
 * （ウィジェットはアニメーションやダブルタップに対応できないため静止画＋シングルタップ）
 */
class MascotWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as PocketSecretaryApp
                val s = app.container.settings.current()
                updateAll(context, app.container.mascots.active(s.activeMascotId), MascotBus.mood.value)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** すべてのウィジェットを更新（IO スレッドで呼ぶ）。 */
        fun updateAll(context: Context, mascot: Mascot?, mood: Mood) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MascotWidget::class.java))
            if (ids.isEmpty()) return
            val app = context.applicationContext as PocketSecretaryApp
            // RemoteViews の転送上限に収まるよう小さめに
            val bmp = mascot?.let { app.container.mascots.bitmap(it, mood.pose, 360) }
            val views = RemoteViews(context.packageName, R.layout.widget_mascot)
            if (bmp != null) {
                views.setImageViewBitmap(R.id.widget_image, bmp)
                views.setViewVisibility(R.id.widget_image, View.VISIBLE)
            } else {
                views.setImageViewResource(R.id.widget_image, R.drawable.ic_launcher_foreground)
            }
            val status = when {
                mascot == null -> "ポケットセクレタリー未作成"
                !MascotBus.serviceRunning.value -> "${mascot.name}（常駐停止中）"
                else -> mood.status.ifBlank { mascot.name }
            }
            views.setTextViewText(R.id.widget_status, status)
            val pi = PendingIntent.getActivity(
                context, 10, ChatActivity.intent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, pi)
            manager.updateAppWidget(ids, views)
        }
    }
}
