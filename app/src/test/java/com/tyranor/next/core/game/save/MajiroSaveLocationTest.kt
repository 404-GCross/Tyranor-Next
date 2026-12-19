package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.save.sync.migratesSavesOnExternalLaunch
import com.tyranor.next.core.game.save.sync.requiresExternalSaveExitConfirmation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MajiroSaveLocationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun resolvesOnlyTheHostSaveFolderWithoutCreatingIt() {
        val root = temporaryFolder.newFolder("game").canonicalFile
        fun location() = GameSaveManager.majiroSaveLocation(root, "game") { it.canonicalFile }
        val expected = root.resolve("savedata")
        assertEquals(expected, location().directory)
        assertFalse(expected.exists())
        val existing = root.resolve("SaveData").apply { mkdir() }
        assertEquals(existing, location().directory)
        assertTrue(location().available)
        assertTrue(requiresExternalSaveExitConfirmation(EngineType.MAJIRO, 30))
        assertTrue(migratesSavesOnExternalLaunch(EngineType.MAJIRO))
    }

    @Test
    fun recoversOriginalCaseOnlyFromAMatchingImport() {
        val root = temporaryFolder.newFolder("restore").canonicalFile
        val original = root.resolve("SaveData").apply { mkdir() }
        val backup = root.resolve("SaveData.import_backup")
        val staging = root.resolve("SaveData.import_staging").apply { mkdir() }
        original.resolve("majiro_last.sav").writeText("previous")
        val tx = SaveImportTransaction(original, "game")
        tx.prepare(staging)
        assertTrue(original.renameTo(backup))
        fun resolve(uri: String) = GameSaveManager.majiroSaveLocation(root, uri) { it }.directory
        assertEquals(root.resolve("savedata"), resolve("different"))
        assertEquals(original, resolve("game"))
        assertFalse(original.exists())
        tx.recoverBackup(backup, {}, {})
        assertEquals("previous", original.resolve("majiro_last.sav").readText())
    }

    @Test
    fun ignoresIncompleteOrCorruptRecoveryRecordsAndPrefersLiveDirectory() {
        val root = temporaryFolder.newFolder("pending").canonicalFile
        val backup = root.resolve("SaveData.import_backup").apply { mkdir() }
        val record = root.resolve("SaveData.import_transaction")
        fun resolve() = GameSaveManager.majiroSaveLocation(root, "game") { it }.directory
        val default = root.resolve("savedata")
        assertEquals(default, resolve())
        record.writeText("{")
        assertEquals(default, resolve())
        record.writeText("""{"uri":"game","token":""}""")
        assertEquals(default, resolve())
        record.writeText("""{"uri":"game","token":"pending"}""")
        val live = root.resolve("SAVEDATA").apply { mkdir() }
        assertEquals(live, resolve())
        assertTrue(live.delete())
        assertTrue(backup.delete())
        assertEquals(default, resolve())
    }

    @Test
    fun rejectsAFileInPlaceOfSaveDirectory() {
        val root = temporaryFolder.newFolder("game")
        root.resolve("savedata").createNewFile()
        assertFalse(GameSaveManager.majiroSaveLocation(root, "game") { it.canonicalFile }.available)
    }

    @Test
    fun acceptsOnePcWrapperAndKeepsFlatExports() {
        val root = temporaryFolder.newFolder("zip")
        val saves = root.resolve("SaveData").apply { mkdir() }
        saves.resolve("majiro_last.sav").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(saves, GameSaveManager.unwrapOuterDirs(root, EngineType.MAJIRO))
        assertEquals(saves, GameSaveManager.unwrapOuterDirs(saves, EngineType.MAJIRO))
    }
}
