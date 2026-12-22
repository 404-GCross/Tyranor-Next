package com.tyranor.next.core.game.storage

import com.tyranor.next.core.settings.PerGameSettingsStore.F_DEFAULT_FONT
import com.tyranor.next.core.settings.PerGameSettingsStore.F_LEGACY_MIGRATED
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置换键时对「没有设置」的判断要与关联前的对比一致，否则搬动会一直失败。 */
class GameOverrideTransferTest {
    private fun font(name: String) = JSONObject().put(F_DEFAULT_FONT, name)
    private fun marked(record: JSONObject = JSONObject()) = record.put(F_LEGACY_MIGRATED, true)

    private fun merge(source: JSONObject, target: JSONObject?) = GameOverridesRepository.mergeForTransfer(source, target)

    @Test
    fun emptyObjectAndMigrationMarkerAreNotSettings() {
        assertNull(GameOverridesRepository.effectiveSettings(JSONObject()))
        assertNull(GameOverridesRepository.effectiveSettings(marked()))
        val record = marked(font("a"))
        assertEquals(1, GameOverridesRepository.effectiveSettings(record)!!.length())
        assertTrue("不得改动传入的对象", record.has(F_LEGACY_MIGRATED))
    }

    @Test
    fun targetResetToDefaultsAcceptsTheIncomingSettings() {
        assertEquals("a", merge(font("a"), null).getString(F_DEFAULT_FONT))
        assertEquals("a", merge(font("a"), JSONObject()).getString(F_DEFAULT_FONT))
        val overMarker = merge(font("a"), marked())
        assertEquals("a", overMarker.getString(F_DEFAULT_FONT))
        assertTrue(overMarker.getBoolean(F_LEGACY_MIGRATED))
    }

    @Test
    fun markerDoesNotMakeEqualSettingsDiffer() {
        assertEquals("a", merge(marked(font("a")), font("a")).getString(F_DEFAULT_FONT))
        assertEquals("a", merge(font("a"), marked(font("a"))).getString(F_DEFAULT_FONT))
    }

    @Test
    fun differentSettingsAreNeverOverwritten() {
        assertThrows(IOException::class.java) { merge(font("a"), font("b")) }
        assertThrows(IOException::class.java) { merge(marked(font("a")), marked(font("b"))) }
    }

    @Test
    fun sourceWithoutSettingsLeavesTheTargetAsItIs() {
        assertEquals("b", merge(JSONObject(), font("b")).getString(F_DEFAULT_FONT))
        assertEquals("b", merge(marked(), font("b")).getString(F_DEFAULT_FONT))
    }
}
