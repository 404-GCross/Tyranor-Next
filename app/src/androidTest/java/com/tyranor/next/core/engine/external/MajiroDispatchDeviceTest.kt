package com.tyranor.next.core.engine.external

import android.content.Intent
import androidx.documentfile.provider.DocumentFile
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.EngineScanner
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MajiroDispatchDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule
    val temp = TemporaryFolder(context.cacheDir)

    @Test
    fun finalIntentContainsOnlyStandardExtrasAndNoUriGrants() {
        val root = temp.newFolder()
        val game = ScanGame("Game", root.path, EngineType.MAJIRO, EngineScanner.LAUNCH_TARGET_GAME_DIR)
        val intent = ExternalEngineLauncher.dispatchIntent(
            context, MajiroExternalEngineModule, ExternalEngineLaunchRequest(game, root.path),
        )
        val keys = setOf("PROTOCOL_VERSION", "ENGINE", "GAME_ID", "GAME_NAME", "GAME_DIR", "SETTINGS_JSON", "LOCALE")
        assertEquals(keys.map { "com.tyranor.next.extra.$it" }.toSet(), intent.extras?.keySet())
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertEquals("com.tyranor.next.majiro.MajiroLaunchActivity", intent.component?.className)
    }

    @Test
    fun rejectsProviderPathsAndDocumentsOutsideTheSelectedTree() {
        val provider = "content://com.android.externalstorage.documents"
        val paths = listOf(
            "content://other.documents/tree/primary%3ADownload",
            "$provider/tree/primary%3ADownload2/document/primary%3ADownload",
            "$provider/document/primary%3ADownload",
            context.cacheDir.path,
        )
        for (path in paths) {
            org.junit.Assert.assertNull(path, GamePathUtils.resolveMajiroDirectory(context, path))
        }
    }

    @Test
    fun documentFileScanPreservesFullBgiIndexAndRecognizesMajiro() {
        val root = temp.newFolder()
        val arc = root.resolve("system.arc")
        arc.writeBytes(ByteArray(52).apply {
            "PackFile    ".toByteArray().copyInto(this)
            this[12] = 1
            "ipl._bp".toByteArray().copyInto(this, 16)
            this[36] = 4
        })
        fun detect() = EngineScanner.detectEngine(context, DocumentFile.fromFile(root)).engine
        assertEquals(EngineType.ETHORNELL, detect())
        arc.writeText("MajiroArcV3.000")
        assertEquals(EngineType.MAJIRO, detect())
    }
}
