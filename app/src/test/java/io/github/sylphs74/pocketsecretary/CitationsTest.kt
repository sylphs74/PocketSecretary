package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.llm.Citations
import org.junit.Assert.assertEquals
import org.junit.Test

class CitationsTest {
    @Test fun movesInlineCitationsToTheEnd() {
        val (text, sources) = Citations.strip(
            "東京は晴れです。([tenki.jp](https://tenki.jp/a)) 明日は雨（[weathernews](https://wn.com/x)、[NHK](https://nhk.or.jp/y)）。詳しくは[気象庁](https://jma.go.jp)へ。",
        )
        assertEquals("東京は晴れです。 明日は雨。詳しくは気象庁へ。", text)
        assertEquals(listOf("https://tenki.jp/a", "https://wn.com/x", "https://nhk.or.jp/y", "https://jma.go.jp"), sources.map { it.url })
    }

    @Test fun keepsPlainText() {
        assertEquals("ふつうの文（カッコ付き）です。", Citations.strip("ふつうの文（カッコ付き）です。").first)
    }
}
