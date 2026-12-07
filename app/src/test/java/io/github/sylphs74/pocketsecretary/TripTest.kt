package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.commute.Trip
import org.junit.Assert.assertEquals
import org.junit.Test

class TripTest {
    private val route = """
        発車：7:08 東急東横線（急行・和光市行き）
        乗換：池袋駅 7:52 着 → 7:58 発 JR埼京線
        到着：赤羽駅 8:10 着
        運行情報：平常どおり
    """.trimIndent()

    @Test fun changesOnlyWhereTheRouteSaysSo() {
        assertEquals(true, Trip.changesAt(route, "池袋"))
        assertEquals(true, Trip.changesAt(route, "池袋駅"))
        // 直通で通り過ぎる駅（渋谷）では乗り換えない
        assertEquals(false, Trip.changesAt(route, "渋谷"))
        // 名前の一部が同じ駅を取り違えない
        assertEquals(false, Trip.changesAt(route.replace("池袋駅", "東池袋駅"), "池袋"))
    }

    @Test fun noTransfer() {
        val direct = route.lines().map { if (it.startsWith("乗換")) "乗換：なし" else it }.joinToString("\n")
        assertEquals(false, Trip.changesAt(direct, "池袋"))
    }

    @Test fun unknownWhenNotARoute() {
        assertEquals(null, Trip.changesAt("", "池袋"))
        assertEquals(null, Trip.changesAt("ルートを調べられませんでした: タイムアウト", "池袋"))
    }
}
