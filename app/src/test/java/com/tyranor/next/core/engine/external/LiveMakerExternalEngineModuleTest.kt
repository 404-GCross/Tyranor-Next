package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.game.storage.GameOverridePartitions
import com.tyranor.next.core.settings.LiveMakerSettings
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.ui.settings.EngineSettingsKind
import com.tyranor.next.ui.settings.engineSettingsKindOf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveMakerExternalEngineModuleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun registersModuleWithPublishedHostContract() {
        val module = LiveMakerExternalEngineModule
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.LIVEMAKER))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("internal.livemaker"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("external.livemaker"))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias("com.tyranor.next.livemaker"))
        assertTrue(ExternalEngineModuleRegistry.isExternalEngine(EngineType.LIVEMAKER))
        assertTrue(ExternalEngineModuleRegistry.isRegisteredPackage("com.tyranor.next.livemaker"))
        assertEquals(EngineSettingsKind.LIVEMAKER, engineSettingsKindOf(EngineType.LIVEMAKER))

        assertEquals("com.tyranor.next.livemaker", module.packageName)
        assertEquals("com.tyranor.next.livemaker.action.RUN", module.action)
        assertEquals("com.tyranor.next.livemaker.LiveMakerLaunchActivity", LiveMakerHostContract.LAUNCH_ACTIVITY)
        assertEquals(1L, module.minimumVersionCode)
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, ExternalEngineLauncher.versionCodeError(0L, module))
        assertNull(ExternalEngineLauncher.versionCodeError(1L, module))
        assertEquals(
            "https://github.com/SIRENA-Core/Tyranor-Next-Livemaker3/releases/latest/download/Tyranor-Next-LiveMaker.apk",
            module.installUrl,
        )
        val release = JSONObject("""{"tag_name":"v0.1.0","assets":[{"name":"Tyranor-Next-LiveMaker.apk"}]}""")
        assertEquals("0.1.0", ExternalEngineUpdateChecker.versionFromRelease(module.updateSource, release))
        assertNull(ExternalEngineUpdateChecker.versionFromRelease(module.updateSource, JSONObject("""{"message":"Not Found"}""")))
        assertFalse(GameSaveManager.supportsFileSaves(EngineType.LIVEMAKER, 36))
    }

    @Test
    fun validatesSharedAbsolutePathAndRejectsRestrictedDirectories() {
        val module = LiveMakerExternalEngineModule
        assertTrue(module.isValidGameDirectory("/storage/emulated/0/Games/LiveMakerTitle"))
        assertFalse(module.isValidGameDirectory(""))
        assertFalse(module.isValidGameDirectory("/"))
        assertFalse(module.isValidGameDirectory("content://example/tree/path"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/../game"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/./game"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/game\u0000"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/game\n"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/Android/data"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/android/DATA/com.tyranor.next.livemaker/files"))
        assertFalse(module.isValidGameDirectory("/storage/emulated/0/ANDROID/Obb/com.tyranor.next.livemaker"))
    }

    @Test
    fun buildsStandardV1LaunchSpecAndSettingsJson() {
        val dir = temporaryFolder.newFolder("lm_game")
        assertNull(LiveMakerExternalEngineModule.validateGameDirectoryForLaunch(dir.path))

        val defaultSpec = LiveMakerExternalEngineModule.buildLaunchIntentSpec(
            request(dir.path, title = "Sample LiveMaker"),
            "ja",
        )
        assertEquals("com.tyranor.next.livemaker.action.RUN", defaultSpec.action)
        assertEquals("com.tyranor.next.livemaker", defaultSpec.packageName)
        assertEquals("com.tyranor.next.livemaker.LiveMakerLaunchActivity", defaultSpec.launchActivity)
        assertEquals(
            setOf("PROTOCOL_VERSION", "ENGINE", "GAME_ID", "GAME_NAME", "GAME_DIR", "SETTINGS_JSON", "LOCALE")
                .map { "com.tyranor.next.extra.$it" }
                .toSet(),
            defaultSpec.extras.keys,
        )
        assertEquals(1, defaultSpec.extras["com.tyranor.next.extra.PROTOCOL_VERSION"])
        assertEquals("livemaker", defaultSpec.extras["com.tyranor.next.extra.ENGINE"])
        assertEquals(dir.path, defaultSpec.extras["com.tyranor.next.extra.GAME_ID"])
        assertEquals("Sample LiveMaker", defaultSpec.extras["com.tyranor.next.extra.GAME_NAME"])
        assertEquals(dir.canonicalFile.path, defaultSpec.extras["com.tyranor.next.extra.GAME_DIR"])
        assertEquals("ja", defaultSpec.extras["com.tyranor.next.extra.LOCALE"])
        assertEquals(0, JSONObject(defaultSpec.extras["com.tyranor.next.extra.SETTINGS_JSON"] as String).length())

        val fullSpec = LiveMakerExternalEngineModule.buildLaunchIntentSpec(
            request(dir.path),
            "zh-CN",
            LiveMakerSettings(
                textSpeed = 100,
                bgmVolume = 60,
                seVolume = 80,
                screenEffects = false,
                menuButton = false,
            ),
        )
        val json = JSONObject(fullSpec.extras["com.tyranor.next.extra.SETTINGS_JSON"] as String)
        assertEquals(5, json.length())
        assertEquals(100, json.getInt("textSpeed"))
        assertEquals(60, json.getInt("bgmVolume"))
        assertEquals(80, json.getInt("seVolume"))
        assertFalse(json.getBoolean("screenEffects"))
        assertFalse(json.getBoolean("menuButton"))
    }

    @Test
    fun overridesRoundTripThroughGameStorageAndFollowGlobalPerField() {
        assertTrue(GameOverridePartitions.KEY_LIVEMAKER_SETTINGS in GameOverridePartitions.TYRANO_KEYS)
        val overrides = JSONObject(
            """{"textSpeed":80,"bgmVolume":250,"screenEffects":false,"seVolume":null}""",
        )
        val blob = JSONObject().put(GameOverridePartitions.KEY_LIVEMAKER_SETTINGS, overrides)
        val reassembled = GameOverridePartitions.assemble(GameOverridePartitions.split("game", blob, 1L))
        val global = LiveMakerSettings(textSpeed = 20, seVolume = 70, menuButton = false)
        val resolved = PerGameSettingsStore.toLiveMakerOverride(reassembled).withFallback(global)

        assertEquals(80, resolved.textSpeed)
        assertEquals(100, resolved.bgmVolume)
        assertEquals(70, resolved.seVolume)
        assertEquals(false, resolved.screenEffects)
        assertEquals(false, resolved.menuButton)
    }

    @Test
    fun corruptedStoredValuesAreIgnoredAndInvalidDirsRejected() {
        assertEquals(LiveMakerSettings(), LiveMakerSettings.fromStoredJson("{broken"))
        assertEquals(
            LiveMakerSettings(seVolume = 0),
            LiveMakerSettings.fromStoredJson("""{"textSpeed":"fast","seVolume":-5,"menuButton":"no"}"""),
        )
        val clamped = LiveMakerSettings(textSpeed = 180, bgmVolume = -10, seVolume = 50).toJson()
        assertEquals(100, clamped.getInt("textSpeed"))
        assertEquals(0, clamped.getInt("bgmVolume"))
        assertEquals(50, clamped.getInt("seVolume"))
        val regularFile = temporaryFolder.newFile("game.dat")
        listOf(
            "",
            regularFile.path,
            temporaryFolder.root.resolve("missing").path,
            "/storage/emulated/0/Android/data/foo",
        ).forEach { path ->
            assertEquals(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                LiveMakerExternalEngineModule.validateGameDirectoryForLaunch(path)?.error,
            )
        }
    }

    @Test
    fun trimsAndTruncatesGameName() {
        val dir = temporaryFolder.newFolder("titles")
        val long = LiveMakerExternalEngineModule.buildLaunchIntentSpec(
            request("${dir.path}/", "  ${"L".repeat(250)}  "),
            "zh-CN",
        )
        assertEquals("L".repeat(200), long.extras["com.tyranor.next.extra.GAME_NAME"])
        assertEquals(dir.canonicalFile.path, long.extras["com.tyranor.next.extra.GAME_DIR"])
    }

    private fun request(path: String, title: String = "") = ExternalEngineLaunchRequest(
        game = ScanGame(
            title = title,
            uri = path,
            engine = EngineType.LIVEMAKER,
            launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR,
            externalModuleAlias = LiveMakerExternalEngineModule.defaultAlias,
        ),
        gameDirectoryPath = path,
    )
}
