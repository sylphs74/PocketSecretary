package io.github.sylphs74.pocketsecretary.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.ui.theme.ChatStyle
import io.github.sylphs74.pocketsecretary.ui.theme.SecretaryTheme
import io.github.sylphs74.pocketsecretary.ui.theme.LocalChatStyle

/** 設定（テーマ・フォント）を反映したテーマで中身を描く。設定の読み込み前は何も描かない。 */
@Composable
fun AppThemed(content: @Composable (AppSettings) -> Unit) {
    val c = (LocalContext.current.applicationContext as PocketSecretaryApp).container
    val s = c.settings.settings.collectAsStateWithLifecycle(initialValue = null).value ?: return
    val fontList by c.fonts.fonts.collectAsStateWithLifecycle()
    val uiFont = fontList.let { c.fonts.family(s.uiFontId) }
    val chat = ChatStyle(c.fonts.family(s.chatFontId) ?: uiFont, s.chatScale)
    val vsThemes by c.vsThemes.themes.collectAsStateWithLifecycle()
    val vsPalette = vsThemes.firstOrNull { it.id == s.vscodeThemeId }?.palette
    SecretaryTheme(s.themeMode, s.palette, s.pureBlack, uiFont, chat, vsPalette) { content(s) }
}

/** 会話用フォントのテキストスタイル。 */
@Composable
fun chatTextStyle(base: TextUnit = 15.sp): TextStyle {
    val cs = LocalChatStyle.current
    return TextStyle(fontFamily = cs.family, fontSize = base * cs.scale, lineHeight = base * cs.scale * 1.5f)
}
