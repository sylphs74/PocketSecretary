package io.github.sylphs74.pocketsecretary.overlay

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** ほかのアプリのウィンドウ（id はウィンドウが開いている間変わらない）。 */
data class AppWindow(val id: Int, val bounds: Rect)

/**
 * ユーザー補助（任意）：次の 2 つの「位置」だけを調べる。
 * - キーボードが出ているとき、いま文字を入力している欄の位置（ポケットセクレタリーが入力フォームの上端に立つため）
 * - 分割画面・ポップアップ表示のアプリのウィンドウの位置（その上端に乗る・ウィンドウと一緒に動くため）
 * - 読むのは入力欄とそのまわりの枠・ウィンドウの座標だけ。入力中の文字・画面の内容は読まない・保存しない・送らない。
 * - 操作（タップ・入力の代行など）はしない。
 * - OFF のときは、キーボードの上端からの決まった高さに立つ（これまでどおり）。
 */
class InputFieldLocator : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    // 入力欄にフォーカスが来た・文字が変わった（複数行になって入力フォームが高くなるかもしれない）ときに、
    // 位置を測り直す合図だけを送る。出来事の中身（文字）は読まない
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) onWindowsChanged?.invoke() else onChange?.invoke()
    }

    /** 分割画面・ポップアップ表示など、画面いっぱいではないほかのアプリのウィンドウ（id と画面上の範囲）。 */
    private fun appWindows(): List<AppWindow> {
        val dm = resources.displayMetrics
        val sw = dm.widthPixels
        val sh = dm.heightPixels
        val out = ArrayList<AppWindow>()
        for (w in runCatching { windows }.getOrNull().orEmpty()) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION || w.isInPictureInPictureMode) continue
            val r = Rect().also { w.getBoundsInScreen(it) }
            if (r.isEmpty) continue
            // 画面いっぱいのウィンドウは縁にならない（上端はステータスバーの線と同じ）
            if (r.width() >= sw * 0.97f && r.height() >= sh * 0.85f) continue
            // 自分の画面（会話パネルなど）は除く
            val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
            if (pkg == packageName) continue
            out += AppWindow(w.id, Rect(r))
        }
        return out
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * 入力中の欄を囲む入力フォーム（枠・送信ボタンなどを含むまとまり）の上端（画面の y 座標）。
     * keyboardTop：キーボードの上端。maxHeight：入力フォームとみなす高さの上限。
     */
    private fun formTop(keyboardTop: Int, maxHeight: Int): Int? {
        val focus = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        if (focus.packageName?.toString() == packageName) return null
        if (!focus.isEditable) return null
        val field = Rect().also { focus.getBoundsInScreen(it) }
        if (field.isEmpty || field.bottom > keyboardTop + SLACK_PX) return null
        // 入力欄から親をたどり、送信ボタンなど入力欄以外の押せる部品を含む、いちばん内側のまとまりを入力フォームとみなす。
        // 大きすぎるまとまり（会話の一覧や注意書きまで含むもの）は使わない：入力欄より上に広がるのは 80dp まで
        val density = resources.displayMetrics.density
        val above = (80 * density).toInt()
        val r = Rect()
        var node: AccessibilityNodeInfo? = parentOf(focus)
        var depth = 0
        while (depth < MAX_DEPTH) {
            val cur = node ?: break
            cur.getBoundsInScreen(r)
            if (r.isEmpty || r.bottom > keyboardTop + SLACK_PX || r.height() > maxHeight || r.top < field.top - above) break
            if (hasOtherButton(cur, focus, 0)) return r.top
            node = parentOf(cur)
            depth++
        }
        // まとまりが見つからなければ、入力欄の枠の少し上
        return field.top - (8 * density).toInt()
    }

    /** n の中に、入力欄そのもの以外の押せる部品（送信・マイク・添付などのボタン）があるか（2 段下まで）。 */
    private fun hasOtherButton(n: AccessibilityNodeInfo, field: AccessibilityNodeInfo, level: Int): Boolean {
        if (level > 2) return false
        for (k in 0 until n.childCount) {
            val c = runCatching { n.getChild(k) }.getOrNull() ?: continue
            if (c == field || c.isEditable) continue
            if (c.isClickable && c.isVisibleToUser) return true
            if (hasOtherButton(c, field, level + 1)) return true
        }
        return false
    }

    private fun parentOf(n: AccessibilityNodeInfo): AccessibilityNodeInfo? = runCatching { n.parent }.getOrNull()

    companion object {
        private const val SLACK_PX = 8
        private const val MAX_DEPTH = 6

        @Volatile
        private var instance: InputFieldLocator? = null

        /** ほかのアプリのウィンドウが開いた・閉じた・動いたときの合図。 */
        @Volatile
        var onWindowsChanged: (() -> Unit)? = null

        /** 画面いっぱいではないほかのアプリのウィンドウ（OFF のときは空）。 */
        fun appWindows(): List<AppWindow> = runCatching { instance?.appWindows() }.getOrNull().orEmpty()

        /** 入力欄の位置が変わったかもしれないときの合図（ポケットセクレタリーの常駐サービスが受け取る）。 */
        @Volatile
        var onChange: (() -> Unit)? = null

        /** サービスが動いている（ユーザー補助で ON になっている）。 */
        val running: Boolean get() = instance != null

        /** 入力フォームの上端（見つからない・OFF のときは null）。 */
        fun inputFormTop(keyboardTop: Int, maxHeight: Int): Int? =
            runCatching { instance?.formTop(keyboardTop, maxHeight) }.getOrNull()

        /** 設定でユーザー補助が ON になっているか。 */
        fun isEnabled(context: Context): Boolean {
            val me = ComponentName(context, InputFieldLocator::class.java)
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
