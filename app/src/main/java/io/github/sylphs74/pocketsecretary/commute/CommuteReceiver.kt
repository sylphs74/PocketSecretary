package io.github.sylphs74.pocketsecretary.commute

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp

/** 駅に近づいた（ジオフェンス）・通知で行き先を選んだ、を受け取る。 */
class CommuteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // AI の Web 検索には時間がかかるので、受け取ったらすぐに WorkManager に任せる（最大 10 分まで動ける）
        val data = when (intent.action) {
            ACTION_GEOFENCE -> {
                val ev = GeofencingEvent.fromIntent(intent) ?: return
                if (ev.hasError() || ev.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER) return
                val id = ev.triggeringGeofences?.firstOrNull()?.requestId ?: return
                workDataOf("kind" to "enter", "id" to id)
            }
            ACTION_GOAL -> {
                val from = intent.getStringExtra(EXTRA_FROM).orEmpty()
                val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(EXTRA_INPUT)?.toString()
                val goal = typed ?: intent.getStringExtra(EXTRA_GOAL).orEmpty()
                if (from.isBlank() || goal.isBlank()) return
                workDataOf("kind" to "goal", "from" to from, "goal" to goal)
            }
            else -> return
        }
        val req = OneTimeWorkRequestBuilder<CommuteWorker>()
            .setInputData(data)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("commute", ExistingWorkPolicy.REPLACE, req)
    }

    companion object {
        const val ACTION_GEOFENCE = "io.github.sylphs74.pocketsecretary.commute.GEOFENCE"
        const val ACTION_GOAL = "io.github.sylphs74.pocketsecretary.commute.GOAL"
        const val EXTRA_FROM = "from"
        const val EXTRA_GOAL = "goal"
        const val EXTRA_INPUT = "destination"
    }
}

/** 駅に近づいたとき・行き先を選び直したときの調べもの（AI の Web 検索を含む）を行う。 */
class CommuteWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val planner = (applicationContext as PocketSecretaryApp).container.commutePlanner
        when (inputData.getString("kind")) {
            "enter" -> inputData.getString("id")?.let { planner.onEnter(it) }
            "goal" -> planner.changeGoal(inputData.getString("from").orEmpty(), inputData.getString("goal").orEmpty())
        }
        return Result.success()
    }

    /** すぐに実行できない（急ぎの枠が無い）ときは、ふつうの作業として実行される。Android 12 以上では呼ばれない。 */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = androidx.core.app.NotificationCompat.Builder(applicationContext, "commute")
            .setSmallIcon(io.github.sylphs74.pocketsecretary.R.drawable.ic_stat_secretary)
            .setContentTitle("通勤ルートを調べています")
            .build()
        return ForegroundInfo(CommutePlanner.NOTIFICATION_ID + 1, n)
    }
}
