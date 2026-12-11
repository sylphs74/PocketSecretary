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
    /** 内側の輪の id（自宅・職場の駅のすぐ近く）。外側の輪の中に職場・自宅があっても、駅へ歩いていけば内側の輪で気づける。 */
    const val CORE = "#core"

    /** 内側の輪の半径（m）。 */
    fun coreRadius(c: CommuteConfig): Float = (c.radiusM / 2.5f).coerceIn(80f, 150f)

    private fun locationIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 7002,
        Intent(context, CommuteReceiver::class.java).setAction(CommuteReceiver.ACTION_LOCATION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    /** 位置の確認（併用）を始める・止める。 */
    @SuppressLint("MissingPermission")
    private fun refreshAssist(context: Context, c: CommuteConfig, on: Boolean) {
        val fused = LocationServices.getFusedLocationProviderClient(context)
        val pi = locationIntent(context)
        if (!on) {
            runCatching { fused.removeLocationUpdates(pi) }
            return
        }
        // 大まかな位置（Wi-Fi・基地局。100m 前後）を 2 分ごと・100m 動いたときだけ。GPS は使わない
        val req = com.google.android.gms.location.LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 120_000L)
            .setMinUpdateIntervalMillis(60_000L)
            .setMinUpdateDistanceMeters(100f)
            .build()
        runCatching { fused.requestLocationUpdates(req, pi) }
    }

    @SuppressLint("MissingPermission")
    fun refresh(context: Context, c: CommuteConfig): String {
        val app = context.applicationContext
        val store = (app as? io.github.sylphs74.pocketsecretary.PocketSecretaryApp)?.container?.commute
        val client = LocationServices.getGeofencingClient(app)
        val pi = pendingIntent(app)
        fun done(text: String): String { store?.setRegistration(text); return text }
        val usable = c.enabled && hasForeground(app) && hasBackground(app) && c.watched().isNotEmpty()
        refreshAssist(app, c, usable && c.locationAssist)
        if (!c.enabled) { runCatching { client.removeGeofences(pi) }; return done("通勤の案内はオフです") }
        if (!hasForeground(app) || !hasBackground(app)) { runCatching { client.removeGeofences(pi) }; return done("位置情報の許可（常に許可）が必要です") }
        val watched = c.watched()
        if (watched.isEmpty()) { runCatching { client.removeGeofences(pi) }; return done("位置が分かる駅がありません（駅の位置を調べてください）") }
        val fences = ArrayList<Geofence>()
        watched.forEach { (id, s) ->
            fences += fence(id, s, c.radiusM.toFloat())
            // 自宅・職場の駅は、駅のすぐ近くにもう一つ輪を置く（職場・自宅が外側の輪の中にあると、外側の輪には「入る」ことがないため）
            if (id == CommuteConfig.ID_HOME || id == CommuteConfig.ID_WORK) fences += fence(id + CORE, s, coreRadius(c))
        }
        val req = GeofencingRequest.Builder()
            .setInitialTrigger(0) // 登録した時点で範囲の中にいても知らせない（近づいたときだけ）
            .addGeofences(fences)
            .build()
        // 外してから付ける（同時に頼むと、外すほうが後で効いて全部消えることがあるため、外し終わってから付ける）
        runCatching {
            client.removeGeofences(pi)
                .continueWithTask { client.addGeofences(req, pi) }
                .addOnSuccessListener { done("${watched.size} 駅で、近づいたら案内します（登録済み" + (if (c.locationAssist) "・位置の確認も併用" else "") + "）") }
                .addOnFailureListener { e -> done("登録できませんでした: " + reason(e)) }
        }.onFailure { e -> return done("登録できませんでした: " + reason(e)) }
        return "${watched.size} 駅を登録しています…"
    }

    private fun fence(id: String, s: Station, radius: Float): Geofence = Geofence.Builder()
        .setRequestId(id)
        .setCircularRegion(s.lat, s.lon, radius)
        .setExpirationDuration(Geofence.NEVER_EXPIRE)
        .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
        // 入った瞬間のぶれで何度も知らせないよう、少し待ってから知らせてもらう
        .setNotificationResponsiveness(30_000)
        .build()

    /** 登録できなかった理由（よくあるもの）。 */
    fun reason(e: Throwable): String {
        val code = (e as? com.google.android.gms.common.api.ApiException)?.statusCode
        return when (code) {
            com.google.android.gms.location.GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE ->
                "端末の位置情報がオフか、「Google 位置情報の精度」がオフです（設定 → 位置情報）"
            com.google.android.gms.location.GeofenceStatusCodes.GEOFENCE_TOO_MANY_GEOFENCES -> "登録できる駅の数を超えています"
            com.google.android.gms.location.GeofenceStatusCodes.GEOFENCE_INSUFFICIENT_LOCATION_PERMISSION -> "位置情報の許可（常に許可・正確な位置）が必要です"
            com.google.android.gms.location.GeofenceStatusCodes.GEOFENCE_REQUEST_TOO_FREQUENT -> "登録のし直しが多すぎます。少し待ってから開き直してください"
            else -> e.message ?: e.javaClass.simpleName
        }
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
