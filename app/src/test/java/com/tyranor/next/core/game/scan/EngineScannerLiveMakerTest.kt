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
        // Complete valid >64 KiB directory table: declares and writes all 40000 entries (>32768, <=65536),
        // placing .lsb/.gal/.lpm inside the first 64 KiB window and `live.lpb` after the 64 KiB window.
        val largeNames = buildList(40_000) {
            add("00000001.lsb")
            add("bg\\title.gal")
            add("sys\\window.lpm")
            for (i in 0 until 39_996) {
                add("assets\\scene_image_%05d.png".format(i))
            }
            add("live.lpb")
        }
        assertEquals(40_000, largeNames.size)
        val largeBytes = syntheticVf(version = 102, names = largeNames)
        assertTrue("Fixture must truly exceed HEAD_SLICE_LIMIT", largeBytes.size > LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)
        assertTrue(
            "live.lpb must fall past the 64 KiB head window",
            syntheticVfWithDeclaredCount(
                version = 102,
                declaredCount = largeNames.size - 1,
                names = largeNames.dropLast(1),
                trailingBytes = 0,
            ).size > LiveMakerArchiveProbe.HEAD_SLICE_LIMIT,
        )
        dir.resolve("game.dat").writeBytes(largeBytes)
        assertEquals(EngineType.LIVEMAKER, EngineScanner.detectEngine(dir).engine)

        // Complete valid >64 KiB save container (`save:*` entries only) must NOT trip detection.
        val fakeSave = temporaryFolder.newFolder("truncated_save_container")
        val saveNames = buildList(5_000) {
            add("save:__savescr0.gal")
            add("readme.txt")
            for (i in 0 until 4_998) {
                add("save:slot_thumb_%05d.gal".format(i))
            }
        }
        assertEquals(5_000, saveNames.size)
        val saveBytes = syntheticVf(version = 102, names = saveNames)
        assertTrue("Save fixture must truly exceed HEAD_SLICE_LIMIT", saveBytes.size > LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)
        fakeSave.resolve("game.dat").writeBytes(saveBytes)
        assertEquals(EngineType.UNKNOWN, EngineScanner.detectEngine(fakeSave).engine)
    }

    @Test
    fun distinguishesExact64KiBEofFromWindowTruncationWhenFileSizeIsUnknown() {
        val fullLargeNames = buildList(4_000) {
            add("00000001.lsb")
            for (i in 0 until 3_998) {
                add("assets\\scene_image_%05d.png".format(i))
            }
            add("live.lpb")
        }
        val fullLargeBytes = syntheticVf(version = 102, names = fullLargeNames)
        assertTrue(fullLargeBytes.size > LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)
        val exact64KiBEofBytes = fullLargeBytes.copyOf(LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)
        assertEquals(LiveMakerArchiveProbe.HEAD_SLICE_LIMIT, exact64KiBEofBytes.size)

        // 1. Unknown size (SAF COLUMN_SIZE == null) via readSlice: exact 64 KiB EOF must be rejected,
        //    while genuinely >64 KiB archive must be accepted via the +1 byte probe.
        val probeLengths = mutableListOf<Int>()
        assertFalse(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to exact64KiBEofBytes),
                exeNodes = emptyList(),
                headOf = { it.copyOf(minOf(it.size, LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)) },
                sizeOf = { null },
                readSlice = { bytes, offset, length ->
                    probeLengths.add(length)
                    val start = offset.toInt()
                    if (start >= bytes.size) null else bytes.copyOfRange(start, minOf(bytes.size, start + length))
                },
            ),
        )
        assertTrue(
            "Unknown-size probe must request HEAD_SLICE_LIMIT + 1 bytes",
            probeLengths.contains(LiveMakerArchiveProbe.HEAD_SLICE_LIMIT + 1),
        )

        assertTrue(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to fullLargeBytes),
                exeNodes = emptyList(),
                headOf = { it.copyOf(minOf(it.size, LiveMakerArchiveProbe.HEAD_SLICE_LIMIT)) },
                sizeOf = { null },
                readSlice = { bytes, offset, length ->
                    val start = offset.toInt()
                    if (start >= bytes.size) null else bytes.copyOfRange(start, minOf(bytes.size, start + length))
                },
            ),
        )

        // 2. Unknown size with readSlice unavailable (headOf fallback): rely on lengthUpTo to distinguish
        //    exact 64 KiB EOF (rejected) and unknown length (rejected) from >64 KiB truncation (accepted).
        assertFalse(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to exact64KiBEofBytes),
                exeNodes = emptyList(),
                headOf = { it },
                sizeOf = { null },
                readSlice = { _, _, _ -> null },
                lengthUpTo = { bytes, limit -> minOf(bytes.size.toLong(), limit) },
            ),
        )
        assertFalse(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to exact64KiBEofBytes),
                exeNodes = emptyList(),
                headOf = { it },
                sizeOf = { null },
                readSlice = { _, _, _ -> null },
                lengthUpTo = { _, _ -> null },
            ),
        )
        assertTrue(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to fullLargeBytes),
                exeNodes = emptyList(),
                headOf = { it.copyOf(LiveMakerArchiveProbe.HEAD_SLICE_LIMIT) },
                sizeOf = { null },
                readSlice = { _, _, _ -> null },
                lengthUpTo = { bytes, limit -> minOf(bytes.size.toLong(), limit) },
            ),
        )

        // Non-VF >= 64 KiB fallback file must short-circuit on magic bytes without calling lengthUpTo.
        var lengthUpToCalls = 0
        val nonVfLarge = ByteArray(LiveMakerArchiveProbe.HEAD_SLICE_LIMIT) { 0x41 }
        assertFalse(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to nonVfLarge),
                exeNodes = emptyList(),
                headOf = { it },
                sizeOf = { null },
                readSlice = { _, _, _ -> null },
                lengthUpTo = { _, _ ->
                    lengthUpToCalls++
                    LiveMakerArchiveProbe.HEAD_SLICE_LIMIT.toLong() + 1L
                },
            ),
        )
        assertEquals("Non-VF head must not trigger lengthUpTo stream read", 0, lengthUpToCalls)
    }

    @Test
    fun detectsAppendedVfExeAndMzDatWhenSizeUnknownButFdLengthAvailable() {
        val vf = syntheticVf(version = 102, names = listOf("00000001.lsb", "live.lpb", "bg\\title.gal"))
        val prefix = "MZ\u0090\u0000PE_STUB_PAYLOAD".toByteArray(Charsets.ISO_8859_1)
        val out = ByteArrayOutputStream()
        out.write(prefix)
        out.write(vf)
        writeLe32(out, prefix.size)
        out.write(byteArrayOf('l'.code.toByte(), 'v'.code.toByte()))
        val containerBytes = out.toByteArray()

        fun sliceOf(bytes: ByteArray, offset: Long, length: Int): ByteArray? {
            val start = offset.toInt()
            if (start < 0 || start >= bytes.size) return null
            return bytes.copyOfRange(start, minOf(bytes.size, start + length))
        }

        // Paired check for Novel.exe: known size vs unknown size (SAF COLUMN_SIZE == null) with seekable FD metadata.
        var exactSizeCallsWhenKnown = 0
        assertTrue(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = emptyMap(),
                exeNodes = listOf(containerBytes),
                headOf = { null },
                sizeOf = { it.size.toLong() },
                readSlice = ::sliceOf,
                resolveExactSize = {
                    exactSizeCallsWhenKnown++
                    it.size.toLong()
                },
            ),
        )
        assertEquals("resolveExactSize must not be called when sizeOf is already known", 0, exactSizeCallsWhenKnown)

        assertTrue(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = emptyMap(),
                exeNodes = listOf(containerBytes),
                headOf = { null },
                sizeOf = { null },
                readSlice = ::sliceOf,
                resolveExactSize = { it.size.toLong() },
            ),
        )
        assertFalse(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = emptyMap(),
                exeNodes = listOf(containerBytes),
                headOf = { null },
                sizeOf = { null },
                readSlice = ::sliceOf,
                resolveExactSize = { null },
            ),
        )

        // Paired check for MZ-prefixed .dat copy: known size vs unknown size with FD metadata vs unavailable length.
        assertTrue(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to containerBytes),
                exeNodes = emptyList(),
                headOf = { null },
                sizeOf = { it.size.toLong() },
                readSlice = ::sliceOf,
            ),
        )
        assertTrue(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to containerBytes),
                exeNodes = emptyList(),
                headOf = { null },
                sizeOf = { null },
                readSlice = ::sliceOf,
                resolveExactSize = { it.size.toLong() },
            ),
        )
        assertFalse(
            LiveMakerArchiveProbe.isValidLiveMakerDirectory(
                extNodes = emptyMap(),
                datNodes = mapOf("game" to containerBytes),
                exeNodes = emptyList(),
                headOf = { null },
                sizeOf = { null },
                readSlice = ::sliceOf,
                resolveExactSize = { null },
            ),
        )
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

    private fun syntheticVf(version: Int, names: List<String>): ByteArray =
        syntheticVfWithDeclaredCount(version = version, declaredCount = names.size, names = names, trailingBytes = 64)

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
