package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.store.CharacterStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterStoreTest {
    private val json = JSONObject(
        """
        {"result_count": 3, "results": [
          {"id": "a-1", "title": "Robot", "creator": "alice", "license": "cc0", "url": "https://upload.wikimedia.org/robot.png",
           "thumbnail": "https://api.openverse.org/v1/images/a-1/thumb/", "foreign_landing_url": "https://commons.wikimedia.org/wiki/File:Robot.png",
           "width": 800, "height": 1200, "filetype": "png"},
          {"id": "b-2", "title": "Cat", "creator": null, "license": "by", "url": "https://example.com/cat.jpg"},
          {"id": "c-3", "title": "", "creator": "bob", "license": "pdm", "url": "https://example.com/old.jpg", "filetype": null, "thumbnail": null}
        ]}
        """.trimIndent(),
    )

    @Test fun keepsOnlyFreeLicenses() {
        val items = CharacterStore.parse(json)
        assertEquals(listOf("a-1", "c-3"), items.map { it.id })
    }

    @Test fun credit() {
        val (robot, old) = CharacterStore.parse(json)
        assertEquals("Robot / alice（CC0）\nhttps://commons.wikimedia.org/wiki/File:Robot.png", robot.credit)
        assertTrue(old.credit.startsWith("無題 / bob（パブリックドメイン）"))
        assertEquals("", old.filetype)
        // サムネイルが無ければ元の画像を使う
        assertEquals("https://example.com/old.jpg", old.thumbnail)
    }
}
