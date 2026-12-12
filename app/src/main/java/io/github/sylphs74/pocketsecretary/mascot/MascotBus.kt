package io.github.sylphs74.pocketsecretary.mascot

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** ポケットセクレタリーの動き方。 */
enum class Motion { CALM, SLEEPY, BUSY, HOT, TALK, HAPPY, ANNOYED, SHY, SURPRISED, DIZZY, WAVE, EXERCISE }

/** 端末の状態から決めたポケットセクレタリーの様子。 */
data class Mood(
    val pose: Pose = Pose.IDLE,
    val motion: Motion = Motion.CALM,
    val status: String = "",
)

/** 状態判定に使った端末の情報（AI への文脈にも使う）。 */
data class DeviceSnapshot(
    val screenOn: Boolean = true,
    val charging: Boolean = false,
    val battery: Int = -1,
    val batteryTempC: Float = 0f,
    val thermalStatus: Int = 0,
    /** 発熱の余裕（0〜1、1 で制限が掛かる手前）。CPU 使用率は一般アプリから取れないため負荷の目安に使う。NaN は不明。 */
    val thermalHeadroom: Float = Float.NaN,
    val foregroundPackage: String = "",
    val foregroundLabel: String = "",
    val onHome: Boolean = false,
    val work: Boolean = false,
    /** ゲームを遊んでいる */
    val game: Boolean = false,
)

/** サービス・チャット画面・ウィジェット間で共有する状態（同一プロセス内）。 */
object MascotBus {
    val mood = MutableStateFlow(Mood())
    val snapshot = MutableStateFlow(DeviceSnapshot())

    /** AI が応答を考えている。 */
    val thinking = MutableStateFlow(false)

    /** 読み上げ中。 */
    val speaking = MutableStateFlow(false)

    /** チャット画面が開いている。 */
    val chatVisible = MutableStateFlow(false)

    /** 会話画面の上端（画面上の y 座標、0 = 出ていない）。開いている間はここに立つ。 */
    val chatSheetTop = MutableStateFlow(0)

    /** ポケットセクレタリーの吹き出しに出す文（null で消す）。 */
    val bubble = MutableSharedFlow<String?>(extraBufferCapacity = 4)

    /** 外から頼む反応（通知が届いた など）。 */
    val react = MutableSharedFlow<Trigger>(extraBufferCapacity = 4)

    /** アプリ終了の合図（開いている画面を閉じる）。 */
    val exit = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** フローティングのポケットセクレタリーが画面に出ている。 */
    val overlayVisible = MutableStateFlow(false)

    /** サービスが動いている。 */
    val serviceRunning = MutableStateFlow(false)
}
