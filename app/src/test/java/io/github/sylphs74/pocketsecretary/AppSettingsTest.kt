package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.data.AppSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {
    @Test
    fun nightWrapsAroundMidnight() {
        val s = AppSettings(nightStart = 23, nightEnd = 6)
        assertTrue(s.isNight(23))
        assertTrue(s.isNight(0))
        assertTrue(s.isNight(5))
        assertFalse(s.isNight(6))
        assertFalse(s.isNight(12))
    }

    @Test
    fun nightSameDay() {
        val s = AppSettings(nightStart = 0, nightEnd = 6)
        assertTrue(s.isNight(0))
        assertTrue(s.isNight(5))
        assertFalse(s.isNight(6))
        assertFalse(s.isNight(23))
    }

    @Test
    fun nightDisabledWhenEqual() {
        val s = AppSettings(nightStart = 3, nightEnd = 3)
        assertFalse(s.isNight(3))
    }
}
