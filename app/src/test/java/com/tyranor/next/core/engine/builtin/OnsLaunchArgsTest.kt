package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.settings.EngineSettingsStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnsLaunchArgsTest {
    private val saveDir = File("/saves/demo")
    private val path = "/games/demo"
    private val font = "$path/default.ttf"

    @Test
    fun defaultArgsMatchLegacyOrdering() {
        assertEquals(
            listOf(
                "--root", path,
                "--font", font,
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
            ),
            buildOnsArgs(path, EngineSettingsStore.Ons(), saveDir),
        )
    }

    @Test
    fun trailingSlashPathUsesSingleSeparatorInFontPath() {
        val slashPath = "$path/"
        assertEquals(
            listOf(
                "--root", slashPath,
                "--font", font,
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
            ),
            buildOnsArgs(slashPath, EngineSettingsStore.Ons(), saveDir),
        )
    }

    @Test
    fun stretchFullAndDisableVideoControlIndependentSwitches() {
        val stretched = buildOnsArgs(path, EngineSettingsStore.Ons(stretchFull = true), saveDir)
        assertTrue(stretched.contains("--fullscreen2"))
        assertFalse(stretched.contains("--fullscreen"))

        val noVideo = buildOnsArgs(path, EngineSettingsStore.Ons(disableVideo = true), saveDir)
        assertEquals(
            listOf(
                "--root", path,
                "--font", font,
                "--fullscreen",
                "--no-video",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
            ),
            noVideo,
        )

        val both = buildOnsArgs(
            path,
            EngineSettingsStore.Ons(stretchFull = true, disableVideo = true),
            saveDir,
        )
        assertTrue(both.indexOf("--fullscreen2") < both.indexOf("--no-video"))
        assertTrue(both.indexOf("--no-video") < both.indexOf("--enc:gbk"))
    }

    @Test
    fun encodingIsNormalizedBeforeWritingArgument() {
        val cases = mapOf(
            "UTF-8" to "utf8",
            "utf8" to "utf8",
            "SJIS" to "sjis",
            "shift-jis" to "sjis",
            " shift_jis " to "sjis",
            "gbk" to "gbk",
            " GBK " to "gbk",
            "euc-jp" to "gbk",
            "" to "gbk",
            "   " to "gbk",
        )
        for ((input, expected) in cases) {
            val args = buildOnsArgs(path, EngineSettingsStore.Ons(encoding = input), saveDir)
            assertEquals("encoding=[$input]", "--enc:$expected", args.single { it.startsWith("--enc:") })
        }
    }

    @Test
    fun sharpnessSwitchAppendsValueAfterSaveDirectory() {
        val off = buildOnsArgs(path, EngineSettingsStore.Ons(sharpness = false, sharpnessValue = "4.5"), saveDir)
        assertFalse(off.contains("--sharpness"))
        assertEquals(saveDir.absolutePath, off.last())

        val on = buildOnsArgs(path, EngineSettingsStore.Ons(sharpness = true, sharpnessValue = " 4.5 "), saveDir)
        assertEquals(
            listOf(
                "--root", path,
                "--font", font,
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
                "--sharpness", "4.5",
            ),
            on,
        )
    }

    @Test
    fun combinedOptionsKeepExactArgumentOrder() {
        val slashPath = "$path/"
        val ons = EngineSettingsStore.Ons(
            scopedSaveDir = false,
            stretchFull = true,
            ignoreCutout = false,
            disableVideo = true,
            sharpness = true,
            sharpnessValue = " 3.5 ",
            encoding = " UTF-8 ",
        )
        assertEquals(
            listOf(
                "--root", slashPath,
                "--font", font,
                "--fullscreen2",
                "--no-video",
                "--enc:utf8",
                "--save-dir", saveDir.absolutePath,
                "--sharpness", "3.5",
            ),
            buildOnsArgs(slashPath, ons, saveDir),
        )
    }

    @Test
    fun safeSharpnessValueKeepsLegacyBoundsAndFallback() {
        val cases = mapOf(
            "0.1" to "0.1",
            "10.0" to "10.0",
            "10" to "10",
            "2" to "2",
            " 2.5 " to "2.5",
            "" to "2",
            "   " to "2",
            "abc" to "2",
            "0.09" to "2",
            "10.01" to "2",
            "-1" to "2",
            "NaN" to "2",
            "Infinity" to "2",
            "-Infinity" to "2",
        )
        for ((input, expected) in cases) {
            assertEquals("value=[$input]", expected, safeSharpnessValue(input))
        }

        val invalid = buildOnsArgs(path, EngineSettingsStore.Ons(sharpness = true, sharpnessValue = "99"), saveDir)
        assertEquals(listOf("--sharpness", "2"), invalid.takeLast(2))
    }
}
