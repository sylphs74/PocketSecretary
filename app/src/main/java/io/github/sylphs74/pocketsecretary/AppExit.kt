package io.github.sylphs74.pocketsecretary

import android.content.Context
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.overlay.MascotService

/**
 * アプリ終了。ポケットセクレタリー・常駐・応答・読み上げを今すぐ止め、画面も閉じる。
 * 常駐の設定は残すので、自動起動が有効なら次の端末起動時に再開する。
 */
object AppExit {
    fun exit(context: Context) {
        val c = (context.applicationContext as PocketSecretaryApp).container
        c.assistant.cancel()
        c.speech.stop()
        MascotService.stop(context)
        MascotBus.exit.tryEmit(Unit)
    }
}
