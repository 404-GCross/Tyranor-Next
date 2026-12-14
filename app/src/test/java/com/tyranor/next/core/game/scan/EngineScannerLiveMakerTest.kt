package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

class EngineScannerLiveMakerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun detectsStandaloneGameDatWithoutRuntimeMarker() {
        val dir = temporaryFolder.newFolder("tidal_signals")
        dir.resolve("game.dat").writeBytes(syntheticVf(version = 102, names = listOf("live.lpb", "gamemain.lsb")))

        val detection = EngineScanner.detectEngine(dir)
        assertEquals(EngineType.LIVEMAKER, detection.engine)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, detection.launchTarget)
        assertEquals("internal.livemaker", detection.externalModuleAlias)
    }

    @Test
    fun detectsExternalExtAndDatPair() {
        val dir = temporaryFolder.newFolder("gte_sp")
        dir.resolve("game.ext").writeBytes(syntheticVf(version = 101, names = listOf("live.lpb", "00000001.lsb")))
        dir.resolve("game.dat").writeBytes(ByteArray(128))

        val detection = EngineScanner.detectEngine(dir)
        assertEquals(EngineType.LIVEMAKER, detection.engine)
        assertEquals("internal.livemaker", detection.externalModuleAlias)

        // Missing companion .dat must not trigger detection.
        val extOnly = temporaryFolder.newFolder("ext_only")
        extOnly.resolve("game.ext").writeBytes(syntheticVf(version = 101, names = listOf("live.lpb")))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(extOnly).engine)
    }

    @Test
    fun detectsSelfContainedAppendedVfExeWithoutRenaming() {
        val dir = temporaryFolder.newFolder("shigetsu_youka")
        val vf = syntheticVf(version = 102, names = listOf("00000001.lsb", "live.lpb", "bg\\title.gal"))
        val prefix = "MZ\u0090\u0000PE_STUB_PAYLOAD".toByteArray(Charsets.ISO_8859_1)
        val out = ByteArrayOutputStream()
        out.write(prefix)
        out.write(vf)
        writeLe32(out, prefix.size)
        out.write(byteArrayOf('l'.code.toByte(), 'v'.code.toByte()))
        dir.resolve("SampleNovel.exe").writeBytes(out.toByteArray())
        // Real game directories often also include save.dat and helper DLLs.
        dir.resolve("save.dat").writeBytes(syntheticVf(version = 100, names = listOf("GAMESAVEDATA0", "STATUSSAVEDATA")))

        val detection = EngineScanner.detectEngine(dir)
        assertEquals(EngineType.LIVEMAKER, detection.engine)
        assertEquals("internal.livemaker", detection.externalModuleAlias)
    }

    @Test
    fun rejectsSaveDatOnlyRandomExeAndInvalidVf() {
        val saveOnly = temporaryFolder.newFolder("save_only")
        saveOnly.resolve("save.dat").writeBytes(syntheticVf(version = 100, names = listOf("GAMESAVEDATA0", "STATUSSAVEDATA")))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(saveOnly).engine)

        // Even if a save container is renamed away from save.dat, GAMESAVEDATA-only containers are rejected.
        val renamedSave = temporaryFolder.newFolder("renamed_save")
        renamedSave.resolve("game.dat").writeBytes(syntheticVf(version = 100, names = listOf("GAMESAVEDATA0", "STATUSSAVEDATA")))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(renamedSave).engine)

        val plainExe = temporaryFolder.newFolder("plain_exe")
        plainExe.resolve("app.exe").writeBytes("MZ\u0090\u0000not a livemaker archive at all".toByteArray(Charsets.US_ASCII))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(plainExe).engine)

        val badVersion = temporaryFolder.newFolder("bad_version")
        badVersion.resolve("game.dat").writeBytes(syntheticVf(version = 99, names = listOf("live.lpb")))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(badVersion).engine)

        // Complete VF directory table that fits in the head buffer must contain live.lpb.
        val scriptOnlySmallVf = temporaryFolder.newFolder("script_only_small_vf")
        scriptOnlySmallVf.resolve("game.dat").writeBytes(syntheticVf(version = 102, names = listOf("main.lsb")))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(scriptOnlySmallVf).engine)
    }

    @Test
    fun boundsDatProbingSkipsTinyFilesPrioritizesGameAndAvoidsLongLivedHeadCache() {
        val datNodes = linkedMapOf<String, String>()
        val sizes = mutableMapOf<String, Long>()
        val payload = ByteArray(1024) { 0x41 } // Non-vf, non-MZ data
        datNodes["00_tiny"] = "00_tiny.dat"
        sizes["00_tiny.dat"] = (LiveMakerArchiveProbe.MIN_VF_HEADER_LEN - 1).toLong()
        for (i in 1..40) {
            val stem = "pack_%02d".format(i)
            val name = "$stem.dat"
            datNodes[stem] = name
            sizes[name] = payload.size.toLong()
        }
        datNodes["game"] = "game.dat"
        sizes["game.dat"] = payload.size.toLong()

        val headCalls = mutableListOf<String>()
        val sliceCalls = mutableListOf<Triple<String, Long, Int>>()
        val detected = LiveMakerArchiveProbe.isValidLiveMakerDirectory(
            extNodes = emptyMap(),
            datNodes = datNodes,
            exeNodes = emptyList(),
            headOf = { node ->
                headCalls.add(node)
                payload
            },
            sizeOf = { node -> sizes[node] },
            readSlice = { node, offset, length ->
                sliceCalls.add(Triple(node, offset, length))
                payload.copyOfRange(offset.toInt(), minOf(payload.size, offset.toInt() + length))
            },
        )

        assertFalse(detected)
        assertTrue("headOf must not be called when readSlice succeeds", headCalls.isEmpty())
        assertFalse("Tiny files below MIN_VF_HEADER_LEN must be skipped", sliceCalls.any { it.first == "00_tiny.dat" })
        assertEquals("game.dat must be probed first", "game.dat", sliceCalls.first().first)
        assertTrue(
            "Probed .dat count must not exceed MAX_PROBED_DAT_FILES",
            sliceCalls.map { it.first }.distinct().size <= LiveMakerArchiveProbe.MAX_PROBED_DAT_FILES,
        )
        assertTrue(
            "Non-MZ .dat files must only read 2-byte prefix and skip trailer reads",
            sliceCalls.all { it.second == 0L && it.third == 2 },
        )
    }

    @Test
    fun fallsBackToHeadOfWhenReadSliceUnavailableAndSkipsTrailerForNonMzHead() {
        val vfBytes = syntheticVf(version = 102, names = listOf("live.lpb", "main.lsb"))
        assertTrue(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to "game.dat"),
                exeNodes = emptyList(),
                headOf = { vfBytes },
                sizeOf = { vfBytes.size.toLong() },
                readSlice = { _, _, _ -> null },
            ),
        )

        val nonMz = ByteArray(128) { 0x55 }
        val trailerReads = mutableListOf<Long>()
        assertFalse(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to "game.dat"),
                exeNodes = emptyList(),
                headOf = { nonMz },
                sizeOf = { nonMz.size.toLong() },
                readSlice = { _, offset, _ ->
                    if (offset > 0L) trailerReads.add(offset)
                    null
                },
            ),
        )
        assertTrue("Non-MZ head must short-circuit before trailer read", trailerReads.isEmpty())
    }

    @Test
    fun bundledWebManualDoesNotHijackLiveMakerAndExistingEnginesStayPriority() {
        val withManual = temporaryFolder.newFolder("lm_with_manual")
        withManual.resolve("game.dat").writeBytes(syntheticVf(version = 102, names = listOf("live.lpb", "main.lsb")))
        withManual.resolve("index.html").writeText("<html></html>")
        assertEquals(EngineType.LIVEMAKER, EngineScanner.detectEngine(withManual).engine)
        withManual.resolve("intro.swf").writeBytes(ByteArray(32))
        assertEquals(EngineType.LIVEMAKER, EngineScanner.detectEngine(withManual).engine)

        val mixedKrkr = temporaryFolder.newFolder("mixed_krkr")
        mixedKrkr.resolve("game.dat").writeBytes(syntheticVf(version = 102, names = listOf("live.lpb", "main.lsb")))
        mixedKrkr.resolve("data.xp3").writeBytes(ByteArray(32))
        assertEquals(EngineType.KIRIKIRI, EngineScanner.detectEngine(mixedKrkr).engine)
    }

    @Test
    fun detectsUnpackedLooseLiveLpbDirectoryAndRejectsInvalidLpb() {
        val unpacked = temporaryFolder.newFolder("loose_project")
        unpacked.resolve("live.lpb").writeBytes(syntheticLpb(version = 117, title = "Sample", width = 800, height = 600, entry = "00000001.lsb"))

        val detection = EngineScanner.detectEngine(unpacked)
        assertEquals(EngineType.LIVEMAKER, detection.engine)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, detection.launchTarget)
        assertEquals("internal.livemaker", detection.externalModuleAlias)

        val badLpb = temporaryFolder.newFolder("bad_lpb")
        badLpb.resolve("live.lpb").writeBytes(syntheticLpb(version = 117, title = "Bad", width = 800, height = 600, entry = "readme.txt"))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(badLpb).engine)

        val badVersionLpb = temporaryFolder.newFolder("bad_ver_lpb")
        badVersionLpb.resolve("live.lpb").writeBytes(syntheticLpb(version = 200, title = "Bad", width = 800, height = 600, entry = "00000001.lsb"))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(badVersionLpb).engine)
    }

    @Test
    fun acceptsLargeEntryCountUpTo65536WhenHeaderSliceContainsLiveMakerAssets() {
        val dir = temporaryFolder.newFolder("large_commercial")
        // Header claims 40000 entries (>32768, <=65536) and head slice contains valid .lsb/.gal names.
        val out = ByteArrayOutputStream()
        out.write('v'.code)
        out.write('f'.code)
        writeLe32(out, 102)
        writeLe32(out, 40_000)
        var nameKey = 0
        for (name in listOf("00000001.lsb", "bg\\title.gal", "sys\\window.lpm")) {
            val raw = name.toByteArray(Charsets.US_ASCII)
            writeLe32(out, raw.size)
            for (b in raw) {
                nameKey = nameKey * 5 + 0x75d6ee39
                out.write((b.toInt() and 0xFF) xor (nameKey and 0xFF))
            }
        }
        dir.resolve("game.dat").writeBytes(out.toByteArray())
        assertEquals(EngineType.LIVEMAKER, EngineScanner.detectEngine(dir).engine)

        // Save thumbnails like `save:__savescr0.gal` in a truncated container must NOT trip LiveMaker asset detection.
        val fakeSave = temporaryFolder.newFolder("truncated_save_container")
        val saveOut = ByteArrayOutputStream()
        saveOut.write('v'.code)
        saveOut.write('f'.code)
        writeLe32(saveOut, 102)
        writeLe32(saveOut, 500)
        var saveKey = 0
        for (name in listOf("save:__savescr0.gal", "readme.txt")) {
            val raw = name.toByteArray(Charsets.US_ASCII)
            writeLe32(saveOut, raw.size)
            for (b in raw) {
                saveKey = saveKey * 5 + 0x75d6ee39
                saveOut.write((b.toInt() and 0xFF) xor (saveKey and 0xFF))
            }
        }
        fakeSave.resolve("game.dat").writeBytes(saveOut.toByteArray())
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(fakeSave).engine)
    }

    private fun syntheticLpb(
        version: Int,
        title: String,
        width: Int,
        height: Int,
        entry: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        writeLe32(out, version)
        val titleBytes = title.toByteArray(Charsets.US_ASCII)
        writeLe32(out, titleBytes.size)
        out.write(titleBytes)
        writeLe32(out, width)
        writeLe32(out, height)
        out.write(ByteArray(8))
        val entryBytes = entry.toByteArray(Charsets.US_ASCII)
        writeLe32(out, entryBytes.size)
        out.write(entryBytes)
        return out.toByteArray()
    }

    private fun syntheticVf(version: Int, names: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write('v'.code)
        out.write('f'.code)
        writeLe32(out, version)
        writeLe32(out, names.size)
        var nameKey = 0
        for (name in names) {
            val raw = name.toByteArray(Charsets.US_ASCII)
            writeLe32(out, raw.size)
            for (b in raw) {
                nameKey = nameKey * 5 + 0x75d6ee39
                out.write((b.toInt() and 0xFF) xor (nameKey and 0xFF))
            }
        }
        // Minimal trailing bytes (offsets/methods/flags placeholder)
        out.write(ByteArray(64))
        return out.toByteArray()
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
