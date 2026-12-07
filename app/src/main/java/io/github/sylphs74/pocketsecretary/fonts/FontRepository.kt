package io.github.sylphs74.pocketsecretary.fonts

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.text.font.FontFamily
import io.github.sylphs74.pocketsecretary.data.FontIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class FontEntry(val id: String, val name: String, val builtin: Boolean)

/** ユーザーが登録した TTF/OTF/TTC フォントの管理。 */
class FontRepository(private val context: Context) {

    private val dir: File get() = File(context.filesDir, "fonts").apply { mkdirs() }
    private val cache = HashMap<String, FontFamily>()

    private val _fonts = MutableStateFlow(scan())
    val fonts: StateFlow<List<FontEntry>> = _fonts

    private fun scan(): List<FontEntry> {
        val user = dir.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("ttf", "otf", "ttc") }
            .orEmpty().sortedBy { it.name.lowercase() }
            .map { FontEntry("file:${it.name}", it.nameWithoutExtension, false) }
        return builtins() + user
    }

    // 関数にしているのは、プロパティ初期化（_fonts）より前に呼ばれるため
    private fun builtins() = listOf(
        FontEntry(FontIds.SYSTEM, "システム標準", true),
        FontEntry(FontIds.SANS, "ゴシック体（Sans Serif）", true),
        FontEntry(FontIds.SERIF, "明朝体（Serif）", true),
        FontEntry(FontIds.MONO, "等幅（Monospace）", true),
    )

    fun refresh() {
        _fonts.value = scan()
    }

    /** 選択中フォントの FontFamily。null ならテーマ既定。 */
    fun family(id: String): FontFamily? = when (id) {
        FontIds.SYSTEM -> null
        FontIds.SANS -> FontFamily.SansSerif
        FontIds.SERIF -> FontFamily.Serif
        FontIds.MONO -> FontFamily.Monospace
        else -> cache.getOrPut(id) {
            val f = File(dir, id.removePrefix("file:"))
            if (!f.isFile) return null
            val tf = runCatching { Typeface.createFromFile(f) }.getOrNull() ?: return null
            FontFamily(androidx.compose.ui.text.font.Typeface(tf))
        }
    }

    /** View（吹き出しなど）用の Typeface。 */
    fun typeface(id: String): Typeface? = when (id) {
        FontIds.SYSTEM -> null
        FontIds.SANS -> Typeface.SANS_SERIF
        FontIds.SERIF -> Typeface.SERIF
        FontIds.MONO -> Typeface.MONOSPACE
        else -> File(dir, id.removePrefix("file:")).takeIf { it.isFile }?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
    }

    suspend fun import(uri: Uri): FontEntry = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = "font.ttf"
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: name
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in setOf("ttf", "otf", "ttc")) throw IOException("TTF / OTF / TTC ファイルを選んでください")
        val safe = name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_")
        val target = File(dir, safe)
        cr.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
            ?: throw IOException("ファイルを開けませんでした")
        // フォントとして読めるか検証
        val valid = runCatching { android.graphics.fonts.Font.Builder(target).build() }.isSuccess
        if (!valid) {
            target.delete()
            throw IOException("フォントとして読み込めませんでした")
        }
        cache.remove("file:$safe")
        refresh()
        FontEntry("file:$safe", target.nameWithoutExtension, false)
    }

    fun delete(entry: FontEntry) {
        if (entry.builtin) return
        File(dir, entry.id.removePrefix("file:")).delete()
        cache.remove(entry.id)
        refresh()
    }
}
