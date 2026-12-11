package io.github.sylphs74.pocketsecretary.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp

/** アラームで起こされたら、実行は WorkManager に任せる（AI の応答待ちで時間がかかるため）。 */
class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        enqueue(context)
    }

    companion object {
        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<ScheduleWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("schedule-run", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }
    }
}

/** 時刻になった定期実行をまとめて実行し、次のアラームを掛け直す。 */
class ScheduleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as PocketSecretaryApp).container
        val now = System.currentTimeMillis()
        for (s in c.schedules.due(now)) {
            val r = c.scheduleRunner.run(s)
            // 少し早く起きた場合でも同じ回を二重に実行しないよう、予定時刻以降として記録する
            c.schedules.markRun(s.id, maxOf(now, s.nextRun), r.text, r.ok)
        }
        c.schedules.arm()
        return Result.success()
    }
}
