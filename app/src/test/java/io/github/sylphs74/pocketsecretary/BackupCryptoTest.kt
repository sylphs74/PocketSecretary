package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.backup.BackupCrypto
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.mascot.Reaction
import io.github.sylphs74.pocketsecretary.mascot.ReactionPicker
import io.github.sylphs74.pocketsecretary.mascot.Trigger
import io.github.sylphs74.pocketsecretary.notify.Sensitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {
    private val salt = ByteArray(16) { it.toByte() }
    private val nonce = ByteArray(12) { (it * 3).toByte() }
    private val aad = "header".toByteArray()
    private val plain = "秘密のデータ".toByteArray()

    // テストは軽いパラメータで（下限 8 MiB）
    private fun key(pw: String) = BackupCrypto.deriveKey(pw.toCharArray(), salt, 8 * 1024, 1, 1)

    @Test fun roundTrip() {
        val enc = BackupCrypto.encrypt(key("password1"), nonce, aad, plain)
        assertArrayEquals(plain, BackupCrypto.decrypt(key("password1"), nonce, aad, enc))
    }

    @Test(expected = BackupCrypto.WrongPasswordException::class)
    fun wrongPassword() {
        val enc = BackupCrypto.encrypt(key("password1"), nonce, aad, plain)
        BackupCrypto.decrypt(key("password2"), nonce, aad, enc)
    }

    @Test(expected = BackupCrypto.WrongPasswordException::class)
    fun tamperedHeader() {
        val enc = BackupCrypto.encrypt(key("password1"), nonce, aad, plain)
        BackupCrypto.decrypt(key("password1"), nonce, "headeR".toByteArray(), enc)
    }

    @Test(expected = BackupCrypto.WrongPasswordException::class)
    fun tamperedBody() {
        val enc = BackupCrypto.encrypt(key("password1"), nonce, aad, plain)
        enc[0] = (enc[0].toInt() xor 1).toByte()
        BackupCrypto.decrypt(key("password1"), nonce, aad, enc)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHugeKdfParameters() {
        BackupCrypto.deriveKey("x".toCharArray(), salt, 4 * 1024 * 1024, 3, 1)
    }

    @Test fun keyDependsOnSalt() {
        val other = BackupCrypto.deriveKey("password1".toCharArray(), ByteArray(16) { 9 }, 8 * 1024, 1, 1)
        assertFalse(key("password1").contentEquals(other))
    }

    @Test fun reportWindow() {
        val s = AppSettings(reportStartMin = 7 * 60, reportEndMin = 23 * 60 + 30)
        assertTrue(s.inReportWindow(7 * 60))
        assertTrue(s.inReportWindow(23 * 60 + 29))
        assertFalse(s.inReportWindow(23 * 60 + 30))
        assertFalse(s.inReportWindow(3 * 60))
        val night = AppSettings(reportStartMin = 22 * 60, reportEndMin = 6 * 60)
        assertTrue(night.inReportWindow(23 * 60))
        assertFalse(night.inReportWindow(12 * 60))
    }

    @Test fun reactionPickerAvoidsImmediateRepeat() {
        var last: Reaction? = null
        repeat(50) {
            val r = ReactionPicker.pick(Trigger.IDLE)!!
            if (last != null) assertNotEquals(last, r)
            last = r
        }
        assertTrue(Trigger.PAT in ReactionPicker.pick(Trigger.PAT)!!.triggers)
    }

    @Test fun everyTriggerHasAReaction() {
        for (t in Trigger.entries) {
            assertTrue("反応がありません: $t", Reaction.entries.any { t in it.triggers })
            assertTrue(t in ReactionPicker.pick(t)!!.triggers)
        }
        // セリフを出す反応には、少なくとも 1 つのセリフがある
        for (r in Reaction.entries) assertTrue("$r", r.lineChance <= 0f || r.lines.isNotEmpty() || r == Reaction.NOTIFIED)
    }

    @Test fun masksVerificationCodes() {
        assertEquals("認証コードは •••• です", Sensitive.mask("認証コードは 482913 です"))
        assertEquals("Your verification code: ••••", Sensitive.mask("Your verification code: 1234"))
        // キーワードが無ければそのまま
        assertEquals("会議は 1500 円です", Sensitive.mask("会議は 1500 円です"))
    }
}
