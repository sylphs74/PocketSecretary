package io.github.sylphs74.pocketsecretary.theme.vscode

/**
 * TextMate のテーマ（.tmTheme）などの XML プロパティリストを読む小さなパーサー。
 * dict・array・string・integer・real・true・false・date・data だけを扱い、DTD や外部の参照は読まない（ネットワークに出ない）。
 * 結果は [Jsonc] と同じ形（Map<String, Any?> / List<Any?> / String / Double / Boolean）。
 */
object Plist {
    class ParseException(msg: String) : Exception(msg)

    fun parse(text: String): Any? {
        val p = Parser(text.removePrefix("﻿"))
        p.skipProlog()
        val root = p.expectOpen()
        val v = if (root.name == "plist") {
            val inner = if (root.selfClosing) null else p.value()
            if (!root.selfClosing) p.expectClose("plist")
            inner
        } else {
            p.valueOf(root)
        }
        return v
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw ParseException("プロパティリストの辞書ではありません")

    private data class Tag(val name: String, val selfClosing: Boolean)

    private class Parser(val s: String) {
        var i = 0

        /** 空白・コメント・<?xml ?>・<!DOCTYPE> を読み飛ばす。 */
        fun skipMisc() {
            while (i < s.length) {
                when {
                    s[i].isWhitespace() -> i++
                    s.startsWith("<!--", i) -> i = s.indexOf("-->", i + 4).let { if (it < 0) s.length else it + 3 }
                    s.startsWith("<?", i) -> i = s.indexOf("?>", i + 2).let { if (it < 0) s.length else it + 2 }
                    s.startsWith("<!", i) -> i = skipDeclaration(i)
                    else -> return
                }
            }
        }

        fun skipProlog() = skipMisc()

        /** <!DOCTYPE ... [ ... ]> の終わりまで（内部サブセットの [] も含めて）読み飛ばす。 */
        private fun skipDeclaration(start: Int): Int {
            var j = start + 2
            var depth = 0
            while (j < s.length) {
                when (s[j]) {
                    '[' -> depth++
                    ']' -> depth--
                    '>' -> if (depth <= 0) return j + 1
                }
                j++
            }
            return s.length
        }

        fun expectOpen(): Tag {
            skipMisc()
            if (i >= s.length || s[i] != '<' || s.startsWith("</", i)) throw ParseException("要素がありません（$i 文字目）")
            val end = s.indexOf('>', i)
            if (end < 0) throw ParseException("タグが閉じていません")
            var body = s.substring(i + 1, end).trim()
            i = end + 1
            val self = body.endsWith("/")
            if (self) body = body.dropLast(1).trim()
            val name = body.takeWhile { !it.isWhitespace() }
            if (name.isEmpty()) throw ParseException("タグ名がありません")
            return Tag(name, self)
        }

        fun expectClose(name: String) {
            skipMisc()
            val tag = "</$name"
            if (!s.startsWith(tag, i)) throw ParseException("</$name> がありません（$i 文字目）")
            val end = s.indexOf('>', i)
            if (end < 0) throw ParseException("タグが閉じていません")
            i = end + 1
        }

        fun peekClose(): Boolean {
            skipMisc()
            return s.startsWith("</", i)
        }

        fun value(): Any? = valueOf(expectOpen())

        fun valueOf(t: Tag): Any? = when (t.name) {
            "dict" -> if (t.selfClosing) LinkedHashMap<String, Any?>() else dict()
            "array" -> if (t.selfClosing) ArrayList<Any?>() else array()
            "string", "date", "data" -> if (t.selfClosing) "" else text(t.name)
            "key" -> throw ParseException("<key> が dict の外にあります")
            "integer", "real" -> if (t.selfClosing) 0.0 else text(t.name).trim().toDoubleOrNull() ?: 0.0
            "true" -> { if (!t.selfClosing) expectClose("true"); true }
            "false" -> { if (!t.selfClosing) expectClose("false"); false }
            else -> throw ParseException("対応していない要素 <${t.name}>")
        }

        private fun dict(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            while (!peekClose()) {
                val k = expectOpen()
                if (k.name != "key") throw ParseException("dict の中に <key> がありません（<${k.name}>）")
                val key = if (k.selfClosing) "" else text("key")
                out[key] = value()
            }
            expectClose("dict")
            return out
        }

        private fun array(): List<Any?> {
            val out = ArrayList<Any?>()
            while (!peekClose()) out += value()
            expectClose("array")
            return out
        }

        /** 終わりのタグまでの文字（CDATA と文字参照を解く）。 */
        private fun text(name: String): String {
            val sb = StringBuilder()
            while (i < s.length) {
                when {
                    s.startsWith("<![CDATA[", i) -> {
                        val end = s.indexOf("]]>", i + 9)
                        if (end < 0) throw ParseException("CDATA が閉じていません")
                        sb.append(s, i + 9, end)
                        i = end + 3
                    }
                    s.startsWith("<!--", i) -> i = s.indexOf("-->", i + 4).let { if (it < 0) s.length else it + 3 }
                    s.startsWith("</", i) -> {
                        expectClose(name)
                        return sb.toString()
                    }
                    s[i] == '<' -> throw ParseException("<$name> の中に要素があります")
                    s[i] == '&' -> {
                        val end = s.indexOf(';', i)
                        if (end < 0 || end - i > 10) { sb.append('&'); i++ } else {
                            sb.append(entity(s.substring(i + 1, end)))
                            i = end + 1
                        }
                    }
                    else -> { sb.append(s[i]); i++ }
                }
            }
            throw ParseException("</$name> がありません")
        }

        private fun entity(e: String): String = when {
            e == "lt" -> "<"
            e == "gt" -> ">"
            e == "amp" -> "&"
            e == "quot" -> "\""
            e == "apos" -> "'"
            e.startsWith("#x") || e.startsWith("#X") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: "&$e;"
            e.startsWith("#") -> e.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: "&$e;"
            else -> "&$e;"
        }
    }
}
