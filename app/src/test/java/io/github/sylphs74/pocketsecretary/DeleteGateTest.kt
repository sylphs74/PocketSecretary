package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.connect.DeleteGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteGateTest {
    private var now = 1_000L
    private val gate = DeleteGate { now }
    private val key = DeleteGate.key("google", "calendar_delete", mapOf("id" to "42"))

    @Test fun needsUserReplyBetweenAskAndConfirm() {
        // 最初の依頼は確認待ちになる
        assertFalse(gate.allow(key, confirmed = false))
        // ユーザーの返事の前に confirmed で頼み直しても実行しない
        now += 100
        assertFalse(gate.allow(key, confirmed = true))
        // ユーザーが返事をしたあとなら実行できる
        now += 100
        gate.userSpoke()
        now += 100
        assertTrue(gate.allow(key, confirmed = true))
        // 1 回実行したら確認待ちは消える（もう一度消すには確認からやり直し）
        now += 100
        assertFalse(gate.allow(key, confirmed = true))
    }

    @Test fun confirmedWithoutAskingIsNotEnough() {
        gate.userSpoke()
        now += 100
        assertFalse(gate.allow(key, confirmed = true))
        now += 100
        gate.userSpoke()
        now += 100
        assertTrue(gate.allow(key, confirmed = true))
    }

    @Test fun otherTargetOrExpiredIsNotConfirmed() {
        assertFalse(gate.allow(key, confirmed = false))
        now += 100
        gate.userSpoke()
        now += 100
        val other = DeleteGate.key("google", "calendar_delete", mapOf("id" to "43"))
        assertFalse(gate.allow(other, confirmed = true))
        // 期限切れ
        now += DeleteGate.TTL_MS + 1
        gate.userSpoke()
        now += 100
        assertFalse(gate.allow(key, confirmed = true))
    }

    @Test fun keyIgnoresOrderAndConfirmed() {
        assertEquals(
            DeleteGate.key("m", "delete_page", mapOf("a" to "1", "b" to "2")),
            DeleteGate.key("m", "delete_page", mapOf("b" to "2", "confirmed" to "true", "a" to "1")),
        )
    }

    @Test fun destructiveNames() {
        listOf("delete_page", "removeItem", "Trash-File", "purge", "notion-delete-block", "rm").forEach { assertTrue(it, DeleteGate.isDestructiveName(it)) }
        listOf("create_page", "get_dropbox_file", "list_items", "search", "undeleteable_check", "removal_status").forEach { assertFalse(it, DeleteGate.isDestructiveName(it)) }
    }
}
