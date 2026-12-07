package io.github.sylphs74.pocketsecretary.theme.vscode

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** アプリの配色（ARGB）。VS Code テーマから変換して保存する。 */
data class AppPalette(
    val dark: Boolean,
    val primary: Long, val onPrimary: Long, val primaryContainer: Long, val onPrimaryContainer: Long,
    val secondary: Long, val onSecondary: Long, val secondaryContainer: Long, val onSecondaryContainer: Long,
    val tertiary: Long, val onTertiary: Long, val tertiaryContainer: Long, val onTertiaryContainer: Long,
    val background: Long, val onBackground: Long,
    val surfaceVariant: Long, val onSurfaceVariant: Long, val outline: Long,
    val surfaceContainerLow: Long, val surfaceContainer: Long, val surfaceContainerHigh: Long, val surfaceContainerHighest: Long,
    val error: Long, val onError: Long,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "dark" to dark,
        "primary" to hex(primary), "onPrimary" to hex(onPrimary), "primaryContainer" to hex(primaryContainer), "onPrimaryContainer" to hex(onPrimaryContainer),
        "secondary" to hex(secondary), "onSecondary" to hex(onSecondary), "secondaryContainer" to hex(secondaryContainer), "onSecondaryContainer" to hex(onSecondaryContainer),
        "tertiary" to hex(tertiary), "onTertiary" to hex(onTertiary), "tertiaryContainer" to hex(tertiaryContainer), "onTertiaryContainer" to hex(onTertiaryContainer),
        "background" to hex(background), "onBackground" to hex(onBackground),
        "surfaceVariant" to hex(surfaceVariant), "onSurfaceVariant" to hex(onSurfaceVariant), "outline" to hex(outline),
        "surfaceContainerLow" to hex(surfaceContainerLow), "surfaceContainer" to hex(surfaceContainer),
        "surfaceContainerHigh" to hex(surfaceContainerHigh), "surfaceContainerHighest" to hex(surfaceContainerHighest),
        "error" to hex(error), "onError" to hex(onError),
    )

    companion object {
        // 保存は不透明色のみなので #RRGGBB（VS Code 形式の #RRGGBBAA と混同しない）
        fun hex(c: Long) = "#%06X".format(c and 0xFFFFFFL)

        fun fromMap(m: Map<String, Any?>): AppPalette? = runCatching {
            fun c(k: String) = VsColor.parse(m[k] as String)!!
            AppPalette(
                m["dark"] as Boolean,
                c("primary"), c("onPrimary"), c("primaryContainer"), c("onPrimaryContainer"),
                c("secondary"), c("onSecondary"), c("secondaryContainer"), c("onSecondaryContainer"),
                c("tertiary"), c("onTertiary"), c("tertiaryContainer"), c("onTertiaryContainer"),
                c("background"), c("onBackground"),
                c("surfaceVariant"), c("onSurfaceVariant"), c("outline"),
                c("surfaceContainerLow"), c("surfaceContainer"), c("surfaceContainerHigh"), c("surfaceContainerHighest"),
                c("error"), c("onError"),
            )
        }.getOrNull()
    }
}

/** 取り込んだ VS Code テーマ 1 つ（拡張機能内の 1 バリアント）。 */
data class VsTheme(
    val id: String,
    val label: String,
    val extension: String,
    val palette: AppPalette,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf("id" to id, "label" to label, "extension" to extension, "palette" to palette.toMap())

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): VsTheme? {
            val p = AppPalette.fromMap(m["palette"] as? Map<String, Any?> ?: return null) ?: return null
            return VsTheme(m["id"] as? String ?: return null, m["label"] as? String ?: "", m["extension"] as? String ?: "", p)
        }
    }
}

object VsColor {
    /** #RGB / #RGBA / #RRGGBB / #RRGGBBAA → ARGB。 */
    fun parse(s: String?): Long? {
        if (s == null) return null
        val h = s.trim().removePrefix("#")
        if (!h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        val (rgb, a) = when (h.length) {
            3 -> h.map { "$it$it" }.joinToString("") to "ff"
            4 -> h.substring(0, 3).map { "$it$it" }.joinToString("") to "${h[3]}${h[3]}"
            6 -> h to "ff"
            8 -> h.substring(0, 6) to h.substring(6)
            else -> return null
        }
        return (a.toLong(16) shl 24) or rgb.toLong(16)
    }

    fun a(c: Long) = ((c shr 24) and 0xFF) / 255.0
    fun r(c: Long) = ((c shr 16) and 0xFF).toInt()
    fun g(c: Long) = ((c shr 8) and 0xFF).toInt()
    fun b(c: Long) = (c and 0xFF).toInt()
    fun rgb(r: Int, g: Int, b: Int): Long = 0xFF000000L or (r.coerceIn(0, 255).toLong() shl 16) or (g.coerceIn(0, 255).toLong() shl 8) or b.coerceIn(0, 255).toLong()

    /** 半透明色を背景に重ねて不透明色にする。 */
    fun over(c: Long, bg: Long): Long {
        val al = a(c)
        if (al >= 0.999) return c or 0xFF000000L
        fun mixc(x: Int, y: Int) = (x * al + y * (1 - al)).toInt()
        return rgb(mixc(r(c), r(bg)), mixc(g(c), g(bg)), mixc(b(c), b(bg)))
    }

    /** a→b を t の割合で混ぜる。 */
    fun mix(a: Long, b: Long, t: Double): Long {
        fun m(x: Int, y: Int) = (x + (y - x) * t).toInt()
        return rgb(m(r(a), r(b)), m(g(a), g(b)), m(this.b(a), this.b(b)))
    }

    fun luminance(c: Long): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(r(c)) + 0.7152 * ch(g(c)) + 0.0722 * ch(b(c))
    }

    fun contrast(x: Long, y: Long): Double {
        val l1 = luminance(x); val l2 = luminance(y)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    const val WHITE = 0xFFFFFFFFL
    const val BLACK = 0xFF000000L

    /** 背景上で読みやすい文字色（白か黒）。 */
    fun onColor(bg: Long): Long = if (contrast(WHITE, bg) >= contrast(BLACK, bg)) WHITE else BLACK

    /** 背景とのコントラストが足りなければ明暗方向に寄せる。 */
    fun ensureContrast(c: Long, bg: Long, minRatio: Double): Long {
        var x = c
        val toward = if (luminance(bg) < 0.4) WHITE else BLACK
        var t = 0.0
        while (contrast(x, bg) < minRatio && t < 1.0) {
            t += 0.08
            x = mix(c, toward, t)
        }
        return x
    }
}

/** VS Code のテーマ JSON（include 解決済み）→ アプリ配色。 */
object VsThemeMapper {

    data class Resolved(val colors: Map<String, String>, val tokenColors: List<Map<String, Any?>>)

    fun map(t: Resolved, uiTheme: String?): AppPalette {
        val colors = t.colors
        val darkByUi = uiTheme?.let { it == "vs-dark" || it == "hc-black" }
        fun raw(vararg keys: String): Long? = keys.firstNotNullOfOrNull { VsColor.parse(colors[it]) }

        val bg0 = raw("editor.background")
        val dark = darkByUi ?: (bg0?.let { VsColor.luminance(it) < 0.35 } ?: true)
        val bg = (bg0 ?: if (dark) 0xFF1E1E1EL else 0xFFFFFFFFL) or 0xFF000000L
        fun col(vararg keys: String): Long? = raw(*keys)?.let { VsColor.over(it, bg) }

        val fg = VsColor.ensureContrast(col("editor.foreground", "foreground") ?: if (dark) 0xFFD4D4D4L else 0xFF333333L, bg, 4.5)

        val keyword = token(t.tokenColors, "keyword", "storage")?.let { VsColor.over(it, bg) }
        val string = token(t.tokenColors, "string")?.let { VsColor.over(it, bg) }
        val func = token(t.tokenColors, "entity.name.function", "support.function")?.let { VsColor.over(it, bg) }

        val accentCandidates = listOfNotNull(
            col("button.background"), col("focusBorder"), col("activityBarBadge.background"),
            col("textLink.foreground"), keyword, func,
        )
        // 背景と区別できるアクセントを選ぶ
        val primaryBase = accentCandidates.firstOrNull { VsColor.contrast(it, bg) >= 3.0 }
            ?: accentCandidates.firstOrNull() ?: if (dark) 0xFF4FC1FFL else 0xFF005FB8L
        val primary = VsColor.ensureContrast(primaryBase, bg, 3.0)
        val onPrimary = col("button.foreground")?.takeIf { VsColor.contrast(it, primary) >= 4.5 } ?: VsColor.onColor(primary)

        val selection = col("list.activeSelectionBackground", "editor.selectionBackground")
        val primaryContainer = selection?.takeIf { VsColor.contrast(it, bg) > 1.15 } ?: VsColor.mix(bg, primary, if (dark) 0.30 else 0.20)
        val onPrimaryContainer = col("list.activeSelectionForeground")?.takeIf { VsColor.contrast(it, primaryContainer) >= 4.5 }
            ?: VsColor.ensureContrast(fg, primaryContainer, 4.5)

        val secondary = VsColor.ensureContrast(func ?: keyword ?: VsColor.mix(primary, fg, 0.4), bg, 3.0)
        val tertiary = VsColor.ensureContrast(string ?: keyword ?: VsColor.mix(primary, bg, 0.3), bg, 3.0)
        val secondaryContainer = VsColor.mix(bg, secondary, if (dark) 0.28 else 0.18)
        val tertiaryContainer = VsColor.mix(bg, tertiary, if (dark) 0.28 else 0.18)

        val side = col("sideBar.background", "editorGroupHeader.tabsBackground")
        val low = side?.takeIf { it != bg } ?: VsColor.mix(bg, fg, 0.04)
        val surfaceVariant = VsColor.mix(bg, fg, 0.12)
        val onSurfaceVariant = VsColor.ensureContrast(col("descriptionForeground", "editorLineNumber.activeForeground") ?: VsColor.mix(bg, fg, 0.72), bg, 4.5)
        val outline = VsColor.ensureContrast(col("editorLineNumber.foreground", "input.border", "panel.border") ?: VsColor.mix(bg, fg, 0.45), bg, 2.0)
        val error = VsColor.ensureContrast(col("errorForeground", "editorError.foreground") ?: if (dark) 0xFFF48771L else 0xFFE51400L, bg, 3.0)

        return AppPalette(
            dark = dark,
            primary = primary, onPrimary = onPrimary, primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
            secondary = secondary, onSecondary = VsColor.onColor(secondary),
            secondaryContainer = secondaryContainer, onSecondaryContainer = VsColor.ensureContrast(fg, secondaryContainer, 4.5),
            tertiary = tertiary, onTertiary = VsColor.onColor(tertiary),
            tertiaryContainer = tertiaryContainer, onTertiaryContainer = VsColor.ensureContrast(fg, tertiaryContainer, 4.5),
            background = bg, onBackground = fg,
            surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant, outline = outline,
            surfaceContainerLow = low,
            surfaceContainer = VsColor.mix(bg, fg, 0.07),
            surfaceContainerHigh = VsColor.mix(bg, fg, 0.10),
            surfaceContainerHighest = VsColor.mix(bg, fg, 0.14),
            error = error, onError = VsColor.onColor(error),
        )
    }

    /** tokenColors から、指定スコープ（前方一致）の前景色を探す。後に書かれた規則を優先。 */
    private fun token(rules: List<Map<String, Any?>>, vararg prefixes: String): Long? {
        for (prefix in prefixes) for (exact in listOf(true, false)) {
            for (rule in rules.asReversed()) {
                val scopes: List<String> = when (val sc = rule["scope"]) {
                    is String -> sc.split(',').map { it.trim() }
                    is List<*> -> sc.filterIsInstance<String>().map { it.trim() }
                    else -> emptyList()
                }
                // まず完全一致（"string"）、無ければ前方一致（"string.quoted"）
                if (scopes.any { if (exact) it == prefix else it.startsWith("$prefix.") }) {
                    @Suppress("UNCHECKED_CAST")
                    val fgc = ((rule["settings"] as? Map<String, Any?>)?.get("foreground") as? String)?.let(VsColor::parse)
                    if (fgc != null) return fgc
                }
            }
        }
        return null
    }
}

/** .vsix（zip）や単体のテーマ JSON から VsTheme を取り出す。 */
object VsixReader {

    class NoThemeException(msg: String) : Exception(msg)

    fun readVsix(bytes: ByteArray, fallbackExtensionName: String = ""): List<VsTheme> {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.replace('\\', '/')
                // テーマに必要なのは JSON と TextMate のテーマだけ（画像などは読まない）
                if (!e.isDirectory && isThemeSource(name)) {
                    files[name] = zip.readBytes()
                }
            }
        }
        val pkgPath = files.keys.firstOrNull { it == "extension/package.json" }
            ?: files.keys.filter { it.endsWith("package.json") }.minByOrNull { it.length }
            ?: throw NoThemeException("package.json が見つかりません（VS Code 拡張機能の .vsix ではないようです）")
        val root = pkgPath.substringBeforeLast("package.json")
        val pkg = Jsonc.parseObject(String(files.getValue(pkgPath), Charsets.UTF_8))
        val nls = files["${root}package.nls.json"]?.let { runCatching { Jsonc.parseObject(String(it, Charsets.UTF_8)) }.getOrNull() } ?: emptyMap()
        fun nlsText(s: String?): String? = s?.let { v ->
            if (v.startsWith("%") && v.endsWith("%")) (nls[v.trim('%')] as? String) ?: v.trim('%') else v
        }
        val extName = nlsText(pkg["displayName"] as? String) ?: (pkg["name"] as? String) ?: fallbackExtensionName
        val extId = listOfNotNull(pkg["publisher"] as? String, pkg["name"] as? String).joinToString(".").ifBlank { extName }

        @Suppress("UNCHECKED_CAST")
        val themes = ((pkg["contributes"] as? Map<String, Any?>)?.get("themes") as? List<Map<String, Any?>>).orEmpty()
        if (themes.isEmpty()) throw NoThemeException("この拡張機能には配色テーマが含まれていません（アイコンテーマ等の可能性）")

        return themes.mapNotNull { t ->
            val path = (t["path"] as? String) ?: return@mapNotNull null
            val full = normalize(root + path.removePrefix("./"))
            val resolved = runCatching { resolve(full, files, 0) }.getOrNull() ?: return@mapNotNull null
            val label = nlsText(t["label"] as? String) ?: (t["id"] as? String) ?: baseName(path)
            VsTheme(
                id = sanitizeId("$extId.${(t["id"] as? String) ?: label}"),
                label = label,
                extension = extName,
                palette = VsThemeMapper.map(resolved, t["uiTheme"] as? String),
            )
        }.ifEmpty { throw NoThemeException("テーマファイルを読み込めませんでした") }
    }

    /** 単体のテーマ JSON（include なし or 同梱なし）。 */
    fun readThemeJson(text: String, fileName: String): VsTheme = readThemeFile(text, fileName)

    /** 単体のテーマファイル（VS Code の .json / TextMate の .tmTheme）。 */
    fun readThemeFile(text: String, fileName: String): VsTheme {
        val tm = isTmTheme(fileName) || text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("<")
        val o = if (tm) Plist.parseObject(text) else Jsonc.parseObject(text)
        val r = resolvedFrom(o, emptyList(), emptyMap()) { null }
        val label = (o["name"] as? String)?.takeIf { it.isNotBlank() } ?: baseName(fileName)
        val ui = (o["type"] as? String)?.let { if (it == "dark" || it == "hc" || it == "hcDark") "vs-dark" else if (it == "light" || it == "hcLight") "vs" else null }
        return VsTheme(sanitizeId("file.$label"), label, "ファイル", VsThemeMapper.map(r, ui))
    }

    /** VS Code のテーマ JSON・TextMate のテーマ（.tmTheme）か。 */
    fun isThemeSource(name: String): Boolean =
        name.endsWith(".json", true) || name.endsWith(".jsonc", true) || isTmTheme(name)

    private fun isTmTheme(name: String) = name.endsWith(".tmTheme", true) || name.endsWith(".plist", true)

    private fun baseName(path: String) = path.substringAfterLast('/').substringBeforeLast('.')

    /**
     * 拡張機能の中のファイルを探す。package.json に書かれたパスと実際のファイル名で大文字・小文字が違う
     * （Windows・Mac では動く）ものや、空白などが %20 のように書かれたものも見つける。
     */
    private fun lookup(files: Map<String, ByteArray>, path: String): ByteArray? {
        files[path]?.let { return it }
        val decoded = runCatching { java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path)
        files[decoded]?.let { return it }
        return files.entries.firstOrNull { it.key.equals(path, true) || it.key.equals(decoded, true) }?.value
    }

    private fun parseFile(path: String, bytes: ByteArray): Any? {
        val text = String(bytes, Charsets.UTF_8)
        return if (isTmTheme(path) || text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("<")) Plist.parse(text) else Jsonc.parse(text)
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolve(path: String, files: Map<String, ByteArray>, depth: Int): VsThemeMapper.Resolved {
        if (depth > 8) throw IllegalStateException("include が深すぎます")
        val bytes = lookup(files, path) ?: throw IllegalStateException("見つかりません: $path")
        val o = parseFile(path, bytes) as? Map<String, Any?> ?: throw IllegalStateException("テーマの形式ではありません: $path")
        val dir = path.substringBeforeLast('/', "")
        var baseColors = emptyMap<String, String>()
        var baseTokens = emptyList<Map<String, Any?>>()
        (o["include"] as? String)?.let { inc ->
            val incPath = normalize("$dir/$inc")
            runCatching { resolve(incPath, files, depth + 1) }.getOrNull()?.let {
                baseColors = it.colors
                baseTokens = it.tokenColors
            }
        }
        // "tokenColors": "./syntax.tmTheme" のように、文字の色を別ファイルに書いたテーマ
        return resolvedFrom(o, baseTokens, baseColors) { rel ->
            val p = normalize("$dir/$rel")
            lookup(files, p)?.let { b -> runCatching { tokenRules(parseFile(p, b)) }.getOrNull() }
        }
    }

    /** 文字の色の規則（配列そのもの、または tokenColors / settings を持つ辞書）を取り出す。 */
    @Suppress("UNCHECKED_CAST")
    private fun tokenRules(v: Any?): List<Map<String, Any?>>? = when (v) {
        is List<*> -> v.filterIsInstance<Map<*, *>>().map { it as Map<String, Any?> }
        is Map<*, *> -> ((v["tokenColors"] ?: v["settings"]) as? List<*>)?.filterIsInstance<Map<*, *>>()?.map { it as Map<String, Any?> }
        else -> null
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolvedFrom(
        o: Map<String, Any?>,
        baseTokens: List<Map<String, Any?>>,
        baseColors: Map<String, String>,
        loadTokens: (String) -> List<Map<String, Any?>>?,
    ): VsThemeMapper.Resolved {
        val colors = LinkedHashMap(baseColors)
        (o["colors"] as? Map<String, Any?>)?.forEach { (k, v) -> if (v is String) colors[k] = v }
        // tmTheme 形式（settings 配列）の古いテーマ、tokenColors に別ファイルのパスを書いたテーマにも対応
        val tokens = when (val tc = o["tokenColors"]) {
            is List<*> -> tc.filterIsInstance<Map<*, *>>().map { it as Map<String, Any?> }
            is String -> loadTokens(tc).orEmpty()
            else -> tokenRules(o["settings"]).orEmpty()
        }
        if (colors["editor.background"] == null) {
            // 古い形式: 先頭のグローバル設定に background / foreground がある
            val global = tokens.firstOrNull { it["scope"] == null }?.get("settings") as? Map<String, Any?>
            (global?.get("background") as? String)?.let { colors["editor.background"] = it }
            (global?.get("foreground") as? String)?.let { colors.putIfAbsent("editor.foreground", it) }
        }
        return VsThemeMapper.Resolved(colors, baseTokens + tokens)
    }

    private fun normalize(p: String): String {
        val out = ArrayList<String>()
        for (seg in p.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out += seg
            }
        }
        return out.joinToString("/")
    }

    private fun sanitizeId(s: String) = s.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-').take(120)
}
