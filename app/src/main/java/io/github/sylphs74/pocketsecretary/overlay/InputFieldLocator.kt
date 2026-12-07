package io.github.sylphs74.pocketsecretary.overlay

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * ユーザー補助（任意）：キーボードが出ているとき、いま文字を入力している欄の「位置」だけを調べ、
 * ポケットセクレタリーが入力フォームの上端に立てるようにする。
 * - 読むのは入力欄とそのまわりの枠の座標だけ。入力中の文字・画面の内容は読まない・保存しない・送らない。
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
        onChange?.invoke()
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
