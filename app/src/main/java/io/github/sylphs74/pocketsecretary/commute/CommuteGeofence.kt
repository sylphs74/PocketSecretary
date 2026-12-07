package io.github.sylphs74.pocketsecretary.commute

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 登録した駅のまわり（既定 300m）に入ったことを、端末のジオフェンスで知る。
 * 常に位置を追い続けるのではなく、端末が駅の範囲に入ったときだけ知らせてくれるので、電池をほとんど使わない。
 */
object CommuteGeofence {

    fun hasForeground(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 7001,
        Intent(context, CommuteReceiver::class.java).setAction(CommuteReceiver.ACTION_GEOFENCE),
        // ジオフェンスの情報を書き込んでもらうため、変更可能にする
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    /** 設定に合わせてジオフェンスを登録し直す。無効・許可なし・駅の位置なしなら外すだけ。 */
    @SuppressLint("MissingPermission")
    fun refresh(context: Context, c: CommuteConfig): String {
        val client = LocationServices.getGeofencingClient(context)
        val pi = pendingIntent(context)
        runCatching { client.removeGeofences(pi) }
        if (!c.enabled) return "通勤の案内はオフです"
        if (!hasForeground(context) || !hasBackground(context)) return "位置情報の許可（常に許可）が必要です"
        val watched = c.watched()
        if (watched.isEmpty()) return "位置が分かる駅がありません（駅の位置を調べてください）"
        val fences = watched.map { (id, s) ->
            Geofence.Builder()
                .setRequestId(id)
                .setCircularRegion(s.lat, s.lon, c.radiusM.toFloat())
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
                // 入った瞬間のぶれで何度も知らせないよう、少し待ってから知らせてもらう
                .setNotificationResponsiveness(30_000)
                .build()
        }
        val req = GeofencingRequest.Builder()
            .setInitialTrigger(0) // 登録した時点で範囲の中にいても知らせない（近づいたときだけ）
            .addGeofences(fences)
            .build()
        runCatching { client.addGeofences(req, pi) }
        return "${watched.size} 駅で、近づいたら案内します"
    }

    /** 駅名から位置を調べる（端末のジオコーダー）。 */
    suspend fun locate(context: Context, name: String): Station = withContext(Dispatchers.IO) {
        val n = name.trim().removeSuffix("駅")
        if (n.isEmpty()) throw IOException("駅名を入力してください")
        @Suppress("DEPRECATION")
        val list = runCatching { Geocoder(context, Locale.JAPAN).getFromLocationName("${n}駅", 1) }.getOrNull()
        val a = list?.firstOrNull() ?: throw IOException("「${n}駅」の位置が見つかりませんでした（駅にいるときに「現在地を使う」でも登録できます）")
        Station(n, a.latitude, a.longitude)
    }

    /** いまいる場所を駅の位置にする。 */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context, name: String): Station {
        if (!hasForeground(context)) throw IOException("位置情報の許可が必要です")
        val loc: Location = LocationServices.getFusedLocationProviderClient(context)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).await()
            ?: throw IOException("現在地を取得できませんでした")
        return Station(name.trim().removeSuffix("駅"), loc.latitude, loc.longitude)
    }

    private suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
        addOnCanceledListener { cont.cancel() }
    }
}
