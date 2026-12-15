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
    fun ignoresHiddenDotfilesWhenCollectingLiveMakerCandidates() {
        val dir = temporaryFolder.newFolder("hidden_dotfiles_only")
        dir.resolve("._game.dat").writeBytes(syntheticVf(version = 102, names = listOf("live.lpb", "main.lsb")))
        dir.resolve(".hidden.ext").writeBytes(syntheticVf(version = 102, names = listOf("live.lpb")))
        dir.resolve(".hidden.dat").writeBytes(ByteArray(128))
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(dir).engine)

        // Many AppleDouble ._* dummy files must not exhaust the .dat probe budget before a valid non-game .dat.
        val withNoise = temporaryFolder.newFolder("appledouble_noise")
        for (i in 1..25) {
            withNoise.resolve("._a_%02d.dat".format(i)).writeBytes(ByteArray(128) { 0x41 })
        }
        withNoise.resolve("z_pack.dat").writeBytes(syntheticVf(version = 102, names = listOf("live.lpb", "main.lsb")))
        assertEquals(EngineType.LIVEMAKER, EngineScanner.detectEngine(withNoise).engine)
    }

    @Test
    fun acceptsLargeEntryCountUpTo65536WhenHeaderSliceExceeds64KiBWindow() {
        val dir = temporaryFolder.newFolder("large_commercial")
        // Real >64 KiB directory table: declares 40000 entries (>32768, <=65536) and truly exceeds HEAD_SLICE_LIMIT
        // with valid .lsb/.gal/.lpm assets in the first 64 KiB window.
        val largeNames = buildList {
            add("00000001.lsb")
            add("bg\\title.gal")
            add("sys\\window.lpm")
            for (i in 0 until 2_800) {
                add("assets\\scene_image_%05d.png".format(i))
            }
        }
        val largeBytes = syntheticVfWithDeclaredCount(version = 102, declaredCount = 40_000, names = largeNames)
        assertTrue("Fixture must truly exceed HEAD_SLICE_LIMIT", largeBytes.size > LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)
        dir.resolve("game.dat").writeBytes(largeBytes)
        assertEquals(EngineType.LIVEMAKER, EngineScanner.detectEngine(dir).engine)

        // Save thumbnails like `save:__savescr0.gal` in a genuinely >64 KiB truncated container must NOT trip detection.
        val fakeSave = temporaryFolder.newFolder("truncated_save_container")
        val saveNames = buildList {
            add("save:__savescr0.gal")
            add("readme.txt")
            for (i in 0 until 2_800) {
                add("save:slot_thumb_%05d.gal".format(i))
            }
        }
        val saveBytes = syntheticVfWithDeclaredCount(version = 102, declaredCount = 5_000, names = saveNames)
        assertTrue("Save fixture must truly exceed HEAD_SLICE_LIMIT", saveBytes.size > LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)
        fakeSave.resolve("game.dat").writeBytes(saveBytes)
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(fakeSave).engine)
    }

    @Test
    fun rejectsPrematureEofVfHeadersEvenWhenLiveMakerAssetsArePresent() {
        // Declares 2 entries but file ends at EOF right after a single `main.lsb` (22 bytes total).
        val shortCorrupt = temporaryFolder.newFolder("short_premature_eof")
        val shortBytes = syntheticVfWithDeclaredCount(
            version = 102,
            declaredCount = 2,
            names = listOf("main.lsb"),
            trailingBytes = 0,
        )
        assertEquals(22, shortBytes.size)
        shortCorrupt.resolve("game.dat").writeBytes(shortBytes)
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(shortCorrupt).engine)

        // Even when `live.lpb` appears first, a non-truncated file ending before declared entry count must be rejected.
        val shortLiveLpbEof = temporaryFolder.newFolder("short_live_lpb_eof")
        shortLiveLpbEof.resolve("game.dat").writeBytes(
            syntheticVfWithDeclaredCount(
                version = 102,
                declaredCount = 2,
                names = listOf("live.lpb"),
                trailingBytes = 0,
            ),
        )
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(shortLiveLpbEof).engine)

        // Exact 64 KiB file whose directory table is still incomplete at EOF (no remaining bytes beyond the window)
        // must be treated as premature EOF, not window truncation.
        val exactWindowNames = buildList {
            add("00000001.lsb")
            for (i in 0 until 2_800) {
                add("assets\\scene_image_%05d.png".format(i))
            }
        }
        val exactWindowBytes = syntheticVfWithDeclaredCount(
            version = 102,
            declaredCount = 40_000,
            names = exactWindowNames,
            trailingBytes = 0,
        ).copyOf(LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)
        val exactWindowDir = temporaryFolder.newFolder("exact_64k_eof")
        exactWindowDir.resolve("game.dat").writeBytes(exactWindowBytes)
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(exactWindowDir).engine)

        // Appended VF inside .exe that hits premature EOF before declared entry count must also be rejected.
        val corruptExeDir = temporaryFolder.newFolder("corrupt_appended_exe")
        val prefix = "MZ\u0090\u0000PE_STUB_PAYLOAD".toByteArray(Charsets.ISO_8859_1)
        val exeOut = ByteArrayOutputStream()
        exeOut.write(prefix)
        exeOut.write(shortBytes)
        writeLe32(exeOut, prefix.size)
        exeOut.write(byteArrayOf('l'.code.toByte(), 'v'.code.toByte()))
        corruptExeDir.resolve("Broken.exe").writeBytes(exeOut.toByteArray())
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(corruptExeDir).engine)

        // Even in a >64 KiB file, a valid leading `live.lpb` followed by corrupted entries (nameLen = 0) must be rejected.
        val corruptLargeDir = temporaryFolder.newFolder("corrupt_large_after_lpb")
        corruptLargeDir.resolve("game.dat").writeBytes(
            syntheticVfWithDeclaredCount(
                version = 102,
                declaredCount = 100,
                names = listOf("live.lpb"),
                trailingBytes = LiveMakerArchiveProbe.HEAD_SLICE_LIMIT + 1024,
            ),
        )
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(corruptLargeDir).engine)
    }

    private fun syntheticVfWithDeclaredCount(
        version: Int,
        declaredCount: Int,
        names: List<String>,
        trailingBytes: Int = 64,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write('v'.code)
        out.write('f'.code)
        writeLe32(out, version)
        writeLe32(out, declaredCount)
        var nameKey = 0
        for (name in names) {
            val raw = name.toByteArray(Charsets.US_ASCII)
            writeLe32(out, raw.size)
            for (b in raw) {
                nameKey = nameKey * 5 + 0x75d6ee39
                out.write((b.toInt() and 0xFF) xor (nameKey and 0xFF))
            }
        }
        if (trailingBytes > 0) {
            out.write(ByteArray(trailingBytes))
        }
        return out.toByteArray()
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
