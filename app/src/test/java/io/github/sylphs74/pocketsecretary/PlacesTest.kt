package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.commute.Places
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesTest {
    @Test fun nearestFirstAndMergedByName() {
        val o = JSONObject(
            """{"elements":[
              {"type":"node","lat":35.6660,"lon":139.6400,"tags":{"railway":"station","name":"下高井戸"}},
              {"type":"node","lat":35.6662,"lon":139.6402,"tags":{"railway":"station","name":"下高井戸","name:ja":"下高井戸","operator":"東急電鉄"}},
              {"type":"node","lat":35.6661,"lon":139.6403,"tags":{"railway":"station","name":"下高井戸","operator":"京王電鉄"}},
              {"type":"node","lat":35.6700,"lon":139.6500,"tags":{"railway":"station","name":"桜上水駅"}},
              {"type":"node","lat":35.6600,"lon":139.6300,"tags":{"railway":"station"}},
              {"type":"way","center":{"lat":35.6800,"lon":139.6600},"tags":{"railway":"station","name":"明大前"}}
            ]}""",
        )
        val r = Places.parseStations(o, 35.6661, 139.6401)
        assertEquals(listOf("下高井戸", "桜上水", "明大前"), r.map { it.station.name })
        assertTrue(r[0].distanceM < 50)
        assertEquals(listOf("東急電鉄", "京王電鉄"), r[0].operators)
    }

    @Test fun distance() {
        // 東京駅〜新宿駅 およそ 6km
        val d = Places.distanceM(35.6812, 139.7671, 35.6896, 139.7006)
        assertTrue(d in 5_500..6_500)
    }

    @Test fun heartRails() {
        val o = JSONObject(
            """{"response":{"station":[
              {"name":"京王多摩センター","line":"京王相模原線","x":139.4243,"y":35.6252},
              {"name":"多摩センター","line":"多摩都市モノレール線","x":139.4239,"y":35.6243},
              {"name":"唐木田","line":"小田急多摩線","x":139.4115,"y":35.6176},
              {"name":"多摩センター","line":"多摩都市モノレール線","x":139.4239,"y":35.6243}
            ]}}""",
        )
        val r = Places.parseHeartRails(o, 35.6180, 139.4120)
        assertEquals(listOf("唐木田", "多摩センター", "京王多摩センター"), r.map { it.station.name })
        assertEquals(listOf("多摩都市モノレール線"), r[1].operators)
        assertEquals(Places.HEARTRAILS_CREDIT, r[0].credit)
    }
}
