package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.commute.TransitSite
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class TransitSiteTest {
    private val t = LocalDateTime.of(2026, 3, 5, 7, 8)

    @Test fun yahooEncodesJapaneseStationNames() {
        // 符号化した駅名（%E6…）が書式と見なされて失敗しないこと
        val u = TransitSite.YAHOO.url("東京", "新宿", t)
        assertTrue(u, u.contains("from=%E6%9D%B1%E4%BA%AC&to=%E6%96%B0%E5%AE%BF"))
        assertTrue(u, u.contains("&m=03&d=05&hh=07&m1=0&m2=8"))
    }

    @Test fun yahooVia() {
        val u = TransitSite.YAHOO.url("東京", "新宿", t, via = listOf("笹塚"))
        assertTrue(u, u.endsWith("&s=0&via=%E7%AC%B9%E5%A1%9A"))
        // 経由駅を指定できないサイトでは付けない
        assertTrue(!TransitSite.JORUDAN.url("東京", "新宿", t, via = listOf("笹塚")).contains("via"))
    }

    @Test fun jorudanEncodesJapaneseStationNames() {
        val u = TransitSite.JORUDAN.url("東京", "新 宿", t)
        assertTrue(u, u.contains("eki1=%E6%9D%B1%E4%BA%AC&eki2=%E6%96%B0%20%E5%AE%BF"))
    }
}
