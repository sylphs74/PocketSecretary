package io.github.sylphs74.pocketsecretary.theme.vscode

/**
 * VS Code のテーマ・package.json 向けの寛容な JSON パーサー。
 * コメント（// と /* */）と末尾カンマを許容する。
 * 結果は Map<String, Any?> / List<Any?> / String / Double / Boolean / null。
 */
object Jsonc {
    class ParseException(msg: String) : Exception(msg)

    fun parse(text: String): Any? = Parser(text.removePrefix("﻿")).run {
        val v = value()
        skip()
        if (i < s.length) throw ParseException("余分な文字があります（$i 文字目）")
        v
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw ParseException("JSON オブジェクトではありません")

    private class Parser(val s: String) {
        var i = 0

        fun skip() {
            while (i < s.length) {
                val c = s[i]
                when {
                    c == ' ' || c == '\t' || c == '\n' || c == '\r' -> i++
                    c == '/' && i + 1 < s.length && s[i + 1] == '/' -> {
                        while (i < s.length && s[i] != '\n') i++
                    }
                    c == '/' && i + 1 < s.length && s[i + 1] == '*' -> {
                        val end = s.indexOf("*/", i + 2)
                        i = if (end < 0) s.length else end + 2
                    }
                    else -> return
                }
            }
        }

        fun value(): Any? {
            skip()
            if (i >= s.length) throw ParseException("予期しない終端")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw ParseException("不正な文字 '$c'（$i 文字目）")
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw ParseException("不正なリテラル（$i 文字目）")
            i += word.length
            return v
        }

        fun num(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(start, i).toDoubleOrNull() ?: throw ParseException("不正な数値（$start 文字目）")
        }

        fun str(): String {
            i++ // "
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) break
                        when (val e = s[i++]) {
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseException("不正な \\u エスケープ")
                                sb.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw ParseException("文字列が閉じていません")
        }

        fun obj(): Map<String, Any?> {
            i++ // {
            val m = LinkedHashMap<String, Any?>()
            while (true) {
                skip()
                if (i < s.length && s[i] == '}') { i++; return m }
                if (i >= s.length || s[i] != '"') throw ParseException("キーが必要です（$i 文字目）")
                val k = str()
                skip()
                if (i >= s.length || s[i] != ':') throw ParseException("':' が必要です（$i 文字目）")
                i++
                m[k] = value()
                skip()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == '}') { i++; return m }
                throw ParseException("',' か '}' が必要です（$i 文字目）")
            }
        }

        fun arr(): List<Any?> {
            i++ // [
            val l = ArrayList<Any?>()
            while (true) {
                skip()
                if (i < s.length && s[i] == ']') { i++; return l }
                l += value()
                skip()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == ']') { i++; return l }
                throw ParseException("',' か ']' が必要です（$i 文字目）")
            }
        }
    }

    /** 保存用の最小限のシリアライザ（Map / List / String / Number / Boolean / null）。 */
    fun stringify(v: Any?): String = buildString { write(this, v) }

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> {
                sb.append('"')
                for (c in v) when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
                }
                sb.append('"')
            }
            is Boolean, is Int, is Long -> sb.append(v.toString())
            is Number -> {
                val d = v.toDouble()
                if (d == Math.floor(d) && kotlin.math.abs(d) < 1e15) sb.append(d.toLong()) else sb.append(d)
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, k.toString()); sb.append(':'); write(sb, x)
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                v.forEachIndexed { idx, x -> if (idx > 0) sb.append(','); write(sb, x) }
                sb.append(']')
            }
            else -> write(sb, v.toString())
        }
    }
}
