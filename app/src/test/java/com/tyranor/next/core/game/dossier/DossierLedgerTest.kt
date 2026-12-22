package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.dossierDataKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DossierLedgerTest {
    private var nextId = 0
    private fun ids(): String = "id-${++nextId}"

    private fun game(uri: String, engine: EngineType = EngineType.KIRIKIRI, title: String = "Title") = ScanGame(
        title = title, uri = uri, engine = engine, launchTarget = "data.xp3",
    )

    private fun register(game: ScanGame, vararg existing: GameDossierEntity) =
        DossierLedger.register(listOf(game), existing.toList(), now = 10L, newId = ::ids)

    @Test
    fun sameGameKeepsItsIdAcrossRemovalAndReimport() {
        val original = register(game("/games/a")).single()
        val detached = DossierLedger.detach(
            original, game("/games/a").copy(vndbId = "v1", launchFile = "start.exe", openTime = 99L), now = 20L,
        )
        assertNull(detached.boundUri)
        assertEquals(20L, detached.detachedAt)

        val returned = register(game("/games/a"), detached).single()
        assertEquals(original.dossierId, returned.dossierId)
        assertEquals("/games/a", returned.boundUri)
        assertNull(returned.detachedAt)

        val restored = DossierLedger.restoreProfile(game("/games/a", title = "folder"), detached) { true }
        assertEquals("Title", restored.title)
        assertEquals("v1", restored.vndbId)
        assertEquals("start.exe", restored.launchFile)
        assertEquals(99L, restored.openTime)
    }

    @Test
    fun movedOrRenamedGameIsNeverMatchedAutomatically() {
        val detached = DossierLedger.detach(register(game("/games/a")).single(), game("/games/a"), now = 20L)
        val moved = register(game("/other/a"), detached).single()
        assertNotEquals(detached.dossierId, moved.dossierId)
        assertEquals("/other/a", moved.dataKey)
    }

    @Test
    fun differentEngineAtTheSamePathReleasesTheKeyBeforeClaimingIt() {
        val detached = DossierLedger.detach(register(game("/games/a")).single(), game("/games/a"), now = 20L)
        val (released, claimed) = register(game("/games/a", EngineType.ONS), detached)

        assertEquals(detached.dossierId, released.dossierId)
        assertEquals(dossierDataKey(detached.dossierId), released.dataKey)
        assertNull(released.boundUri)
        val moves = DossierMove.decode(released.pendingMoves)
        assertEquals(DossierStore.entries.toSet(), moves.map { it.store }.toSet())
        assertTrue(moves.all { it.from == "/games/a" && it.to == released.dataKey && it.engine == "KIRIKIRI" })

        assertNotEquals(detached.dossierId, claimed.dossierId)
        assertEquals("/games/a", claimed.dataKey)
        assertNull(claimed.pendingMoves)
    }

    @Test
    fun unlinkedDossierIsNotReattachedByItsOldPath() {
        val row = register(game("/games/a")).single()
        val parked = row.copy(boundUri = null, dataKey = dossierDataKey(row.dossierId))
        assertFalse(DossierLedger.canReattach(parked, game("/games/a")))
        assertNotEquals(row.dossierId, register(game("/games/a"), parked).single().dossierId)
    }

    @Test
    fun registeredGamesAreLeftAlone() {
        val row = register(game("/games/a")).single()
        assertTrue(register(game("/games/a"), row).isEmpty())
    }

    @Test
    fun orphanedDataFromOlderVersionsGetsADetachedDossierOnlyOnce() {
        val known = register(game("/games/a")).single()
        val keys = listOf("/games/a", "/games/lost", "/games/lost", "", "dossier:id-9")
        val orphan = orphanDossiers(keys, listOf(known), 30L, { it.substringAfterLast('/') }, ::ids).single()
        assertEquals("lost", orphan.title)
        assertEquals("/games/lost", orphan.dataKey)
        assertNull(orphan.boundUri)
        assertTrue(orphanDossiers(keys, listOf(known, orphan), 30L, { it }, ::ids).isEmpty())

        // 引擎未知的历史档案按原路径接回，但只有文件夹名，不覆盖扫描得到的标题。
        val returned = register(game("/games/lost", EngineType.ONS), orphan).single()
        assertEquals(orphan.dossierId, returned.dossierId)
        assertEquals("Title", DossierLedger.restoreProfile(game("/games/lost"), orphan) { true }.title)
    }

    @Test
    fun coverMissingFromAppStorageFallsBackToTheScannedOne() {
        val row = register(game("/games/a").copy(coverUri = "file:///games/a/cover.png")).single()
        val scanned = game("/new/a").copy(coverUri = "file:///new/a/cover.png")
        assertEquals("file:///new/a/cover.png", DossierLedger.restoreProfile(scanned, row) { false }.coverUri)
    }

    @Test
    fun mirrorKeepsPermanentIdsAndDetachesGamesThatLeftTheLibrary() {
        val linked = register(game("/games/a", title = "A")).single().copy(createdAt = 7L)
        val parked = register(game("/games/b", title = "B")).single().let {
            it.copy(
                boundUri = null, dataKey = dossierDataKey(it.dossierId), detachedAt = 9L, replacedBy = linked.dossierId,
                pendingMoves = DossierMove.encode(DossierMove.all("/games/b", dossierDataKey(it.dossierId), it.toModel())),
            )
        }
        val text = DossierBackupCodec.encode(listOf(linked, parked))
        assertEquals(listOf(linked, parked), DossierBackupCodec.decode(text))

        val restored = DossierBackupCodec.decode(text).map { DossierBackupCodec.reconcile(it, games = emptyList()) }
        assertEquals(listOf(linked.dossierId, parked.dossierId), restored.map { it.dossierId })
        assertTrue(restored.all { it.boundUri == null && it.detachedAt != null })
        assertEquals(
            linked, DossierBackupCodec.reconcile(linked, listOf(game("/games/a"))),
        )
    }

    @Test
    fun damagedMirrorNeverBlocksStartup() {
        assertTrue(DossierBackupCodec.decode(null).isEmpty())
        assertTrue(DossierBackupCodec.decode("not json").isEmpty())
        val row = register(game("/games/a")).single()
        val text = DossierBackupCodec.encode(listOf(row, row.copy(dossierId = "other")))
        // 同一数据键只能属于一份档案，否则写回时会违反唯一约束。
        assertEquals(listOf(row), DossierBackupCodec.decode(text))
    }

    @Test
    fun finishingAMoveKeepsStepsAppendedWhileItRan() {
        // 搬动途中同一路径又扫到了另一种引擎的游戏：登记流程在日志末尾追加让出数据键的步骤。
        val running = DossierMove(DossierStore.SAVES, dossierDataKey("id-1"), "/games/a", "KIRIKIRI")
        val row = register(game("/games/a")).single().copy(pendingMoves = DossierMove.encode(listOf(running)))
        val detached = DossierLedger.detach(row, game("/games/a"), now = 20L)
        val released = register(game("/games/a", EngineType.ONS), detached).first()

        val left = DossierMove.decode(DossierMove.complete(released.pendingMoves, running))
        assertEquals(DossierMove.all("/games/a", released.dataKey, detached.toModel()), left)
        assertNull(DossierMove.complete(DossierMove.encode(listOf(running)), running))
        assertNull(DossierMove.complete(null, running))
        // 同一步排了两次时只划掉一次。
        val twice = DossierMove.encode(listOf(running, running))
        assertEquals(listOf(running), DossierMove.decode(DossierMove.complete(twice, running)))
    }

    @Test
    fun pendingStepsOfAnotherDossierAlsoBlockTheReplacedOne() {
        val main = register(game("/games/new")).single()
        val replaced = register(game("/games/x")).single().let { it.copy(boundUri = null, dataKey = dossierDataKey(it.dossierId)) }
        val other = register(game("/games/other")).single()
        val waiting = main.copy(
            pendingMoves = DossierMove.encode(listOf(DossierMove(DossierStore.NOTES, "/games/old", replaced.dataKey))),
        )
        assertTrue(DossierMove.touches(replaced, listOf(waiting)))
        assertTrue(DossierMove.touches(waiting, listOf(waiting)))
        assertFalse(DossierMove.touches(other, listOf(waiting)))
        assertFalse(DossierMove.touches(replaced, emptyList()))
    }

    @Test
    fun keysWaitingToBeMovedAreNotOrphans() {
        val row = register(game("/games/a")).single().let {
            it.copy(
                boundUri = null, dataKey = dossierDataKey(it.dossierId),
                pendingMoves = DossierMove.encode(DossierMove.all("/games/a", dossierDataKey(it.dossierId), it.toModel())),
            )
        }
        assertTrue(orphanDossiers(listOf("/games/a"), listOf(row), 30L, { it }, ::ids).isEmpty())
        assertEquals(1, orphanDossiers(listOf("/games/a"), listOf(row.copy(pendingMoves = null)), 30L, { it }, ::ids).size)
    }
}
