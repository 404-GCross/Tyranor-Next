package com.tyranor.next.core.game.scan

import java.util.Locale

/**
 * LiveMaker 3（VF 封包）引擎通用档案探测工具。
 *
 * 支持四种真实发行形态（根目录直接子文件、大小写不敏感，不依赖任何手动标记文件）：
 * 1. 外置索引对：`<stem>.ext` + 同名 `<stem>.dat`（排除 `save.ext`），`.ext` 头部为合法 VF v100..102 索引；
 * 2. 独立封包：`*.dat`（排除 `save.dat`），头部为合法 VF v100..102 索引，或为 `MZ` + 尾部 `[u32 offset]["lv"]` 指向的 VF；
 * 3. 自解压可执行文件：`*.exe`，头部为 `MZ` 且末尾 6 字节为 `[u32 offset]["lv"]`，`offset` 处为合法 VF v100..102 索引；
 * 4. 散文件工程目录：根目录存在合法 `live.lpb`（版本 103..117、有效分辨率与 `.lsb` 入口脚本）。
 *
 * VF 目录校验使用 LiveMaker 固定的 LCG XOR（`state = state * 5 + 0x75d6ee39`）解密文件名表，
 * 排除 `save.dat` 类存档容器（仅含 `GAMESAVEDATA*` / `STATUSSAVEDATA`）与无关随机文件。
 */
internal object LiveMakerArchiveProbe {
    const val MIN_VF_VERSION = 100L
    const val MAX_VF_VERSION = 102L
    const val MAX_VF_ENTRIES = 65536L
    const val MIN_LPB_VERSION = 103L
    const val MAX_LPB_VERSION = 117L
    const val MAX_FILENAME_LEN = 4096
    const val MIN_VF_HEADER_LEN = 10
    const val MIN_LPB_HEADER_LEN = 28
    const val EXE_TRAILER_LEN = 6
    const val MIN_APPENDED_EXE_LEN = 24L
    const val HEAD_SLICE_LIMIT = 64 * 1024
    const val MAX_PROBED_EXT_PAIRS = 16
    const val MAX_PROBED_DAT_FILES = 16
    const val MAX_PROBED_EXE_FILES = 16

    private const val LCG_SEED = 0x75d6ee39
    private val LIVEMAKER_EXTENSIONS = setOf(".lpb", ".lsb", ".gal", ".lpm", ".lcm", ".lsc")

    fun isValidVfGameHeader(
        bytes: ByteArray?,
        isWindowTruncated: Boolean = false,
    ): Boolean {
        if (bytes == null || bytes.size < MIN_VF_HEADER_LEN) return false
        if (bytes[0] != 'v'.code.toByte() || bytes[1] != 'f'.code.toByte()) return false
        val version = readLittleEndianU32(bytes, 2)
        if (version !in MIN_VF_VERSION..MAX_VF_VERSION) return false
        val count = readLittleEndianU32(bytes, 6)
        if (count <= 0L || count > MAX_VF_ENTRIES) return false

        var offset = MIN_VF_HEADER_LEN
        var nameKey = 0
        var decodedCount = 0
        var hasLiveLpb = false
        var hasLiveMakerAsset = false
        var hasNonSaveEntry = false

        val totalEntries = count.toInt()
        for (entryIndex in 0 until totalEntries) {
            if (offset + 4 > bytes.size) break
            val nameLen = readLittleEndianU32(bytes, offset)
            if (nameLen <= 0L || nameLen > MAX_FILENAME_LEN.toLong()) return false
            val len = nameLen.toInt()
            offset += 4
            if (offset + len > bytes.size) break

            val sb = StringBuilder(len)
            for (i in 0 until len) {
                nameKey = nameKey * 5 + LCG_SEED
                val decoded = (bytes[offset + i].toInt() and 0xFF) xor (nameKey and 0xFF)
                // CP932 / ASCII 有效文件名绝不含控制字节（0x00..0x1F）。
                if (decoded < 0x20) return false
                sb.append(
                    when {
                        decoded == '\\'.code -> '/'
                        decoded in 'A'.code..'Z'.code -> (decoded + ('a'.code - 'A'.code)).toChar()
                        decoded < 0x80 -> decoded.toChar()
                        else -> '_'
                    },
                )
            }
            offset += len
            decodedCount++

            val asciiName = sb.toString()
            if (asciiName == "live.lpb") {
                hasLiveLpb = true
                hasNonSaveEntry = true
            } else if (!isSaveEntryName(asciiName)) {
                hasNonSaveEntry = true
                if (LIVEMAKER_EXTENSIONS.any(asciiName::endsWith)) {
                    hasLiveMakerAsset = true
                }
            }
        }

        if (decodedCount == 0 || !hasNonSaveEntry) return false
        // 若完整目录表已落在头缓冲区内，必须包含 live.lpb；
        // 仅当目录表因 64 KiB 读取窗口截断而未读完（而非文件提前到达 EOF）时，才放宽为包含 LiveMaker 专有扩展名。
        return if (decodedCount == totalEntries) {
            hasLiveLpb
        } else {
            isWindowTruncated && (hasLiveLpb || hasLiveMakerAsset)
        }
    }

    fun <T> isValidAppendedVfContainer(
        node: T,
        head: ByteArray?,
        size: Long?,
        readSlice: (T, Long, Int) -> ByteArray?,
        resolveExactSize: (T) -> Long? = { null },
    ): Boolean {
        if (head != null && (head.size < 2 || head[0] != 'M'.code.toByte() || head[1] != 'Z'.code.toByte())) {
            return false
        }
        val totalSize = size ?: resolveExactSize(node)?.takeIf { it > 0L } ?: return false
        if (totalSize < MIN_APPENDED_EXE_LEN) return false

        // 先检查末尾 6 字节 [u32 offset]["lv"]，避免为普通 Windows .exe 读取 64 KiB 头部缓存。
        val trailer = readSlice(node, totalSize - EXE_TRAILER_LEN, EXE_TRAILER_LEN) ?: return false
        if (trailer.size != EXE_TRAILER_LEN) return false
        if (trailer[4] != 'l'.code.toByte() || trailer[5] != 'v'.code.toByte()) return false

        val vfOffset = readLittleEndianU32(trailer, 0)
        val dataLimit = totalSize - EXE_TRAILER_LEN
        if (vfOffset <= 0L || vfOffset + MIN_VF_HEADER_LEN > dataLimit) return false

        val mz = if (head != null && head.size >= 2) head else readSlice(node, 0L, 2)
        if (mz == null || mz.size < 2 || mz[0] != 'M'.code.toByte() || mz[1] != 'Z'.code.toByte()) {
            return false
        }

        val remaining = dataLimit - vfOffset
        val sliceLen = minOf(HEAD_SLICE_LIMIT.toLong(), remaining).toInt()
        val vfHead = readSlice(node, vfOffset, sliceLen) ?: return false
        return isValidVfGameHeader(vfHead, isHeadWindowTruncated(vfHead, remaining))
    }

    fun isValidLiveLpbHeader(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < MIN_LPB_HEADER_LEN) return false
        val version = readLittleEndianU32(bytes, 0)
        if (version !in MIN_LPB_VERSION..MAX_LPB_VERSION) return false
        val titleLen = readLittleEndianU32(bytes, 4)
        if (titleLen > MAX_FILENAME_LEN.toLong()) return false
        var offset = 8 + titleLen.toInt()
        // width(4) + height(4) + unk2(8) + entryLen(4) = 20 bytes
        if (offset + 20 > bytes.size) return false
        val width = readLittleEndianU32(bytes, offset)
        val height = readLittleEndianU32(bytes, offset + 4)
        if (width !in 1L..16384L || height !in 1L..16384L) return false
        offset += 16
        val entryLen = readLittleEndianU32(bytes, offset)
        if (entryLen < 5L || entryLen > MAX_FILENAME_LEN.toLong()) return false
        offset += 4
        if (offset + entryLen.toInt() > bytes.size) return false
        val len = entryLen.toInt()
        for (i in 0 until len) {
            val b = bytes[offset + i].toInt() and 0xFF
            if (b < 0x20) return false
        }
        val tail = ByteArray(4) { bytes[offset + len - 4 + it] }
            .toString(Charsets.ISO_8859_1)
            .lowercase(Locale.ROOT)
        return tail == ".lsb"
    }

    fun <T> isValidLiveMakerDirectory(
        extNodes: Map<String, T>,
        datNodes: Map<String, T>,
        exeNodes: List<T>,
        headOf: (T) -> ByteArray?,
        sizeOf: (T) -> Long?,
        readSlice: (T, Long, Int) -> ByteArray? = { _, _, _ -> null },
        lengthUpTo: (T, Long) -> Long? = { _, _ -> null },
        resolveExactSize: (T) -> Long? = { null },
        lpbNode: T? = null,
    ): Boolean {
        fun readBoundedHead(node: T, size: Long?): ByteArray? {
            if (size != null && size <= 0L) return null
            val maxLen = size?.let { minOf(HEAD_SLICE_LIMIT.toLong(), it).toInt() } ?: HEAD_SLICE_LIMIT
            return readSlice(node, 0L, maxLen) ?: headOf(node)
        }

        fun isValidVfNode(node: T, size: Long?, fallbackHead: ByteArray? = null): Boolean {
            if (size != null && size <= 0L) return false
            if (fallbackHead == null) {
                val probeLen = size?.let { minOf(HEAD_SLICE_LIMIT.toLong() + 1L, it).toInt() }
                    ?: (HEAD_SLICE_LIMIT + 1)
                val sliced = readSlice(node, 0L, probeLen)
                if (sliced != null) {
                    val truncated = sliced.size > HEAD_SLICE_LIMIT
                    val head = if (truncated) sliced.copyOf(HEAD_SLICE_LIMIT) else sliced
                    return isValidVfGameHeader(head, isWindowTruncated = truncated)
                }
            }
            val head = fallbackHead ?: headOf(node) ?: return false
            if (head.size < MIN_VF_HEADER_LEN || head[0] != 'v'.code.toByte() || head[1] != 'f'.code.toByte()) {
                return false
            }
            if (head.size > HEAD_SLICE_LIMIT) {
                return isValidVfGameHeader(head.copyOf(HEAD_SLICE_LIMIT), isWindowTruncated = true)
            }
            val truncated = if (head.size < HEAD_SLICE_LIMIT) {
                false
            } else {
                val effectiveSize = size ?: lengthUpTo(node, HEAD_SLICE_LIMIT.toLong() + 1L)
                effectiveSize != null && effectiveSize > HEAD_SLICE_LIMIT.toLong()
            }
            return isValidVfGameHeader(head, isWindowTruncated = truncated)
        }

        // 1. <stem>.ext + <stem>.dat 外置索引对（排除 save.ext，保留 game 优先并限制探测数量）
        val orderedExtStems = buildList {
            if ("game" in extNodes && "game" in datNodes) add("game")
            extNodes.keys
                .filter { it != "game" && it != "save" && it in datNodes }
                .sorted()
                .forEach(::add)
        }
        var probedExtPairs = 0
        for (stem in orderedExtStems) {
            if (probedExtPairs >= MAX_PROBED_EXT_PAIRS) break
            val extNode = extNodes[stem] ?: continue
            val extSize = sizeOf(extNode)
            if (extSize != null && extSize < MIN_VF_HEADER_LEN) continue
            probedExtPairs++
            val prefix = readSlice(extNode, 0L, 2)
            if (prefix != null) {
                if (prefix.size < 2 || prefix[0] != 'v'.code.toByte() || prefix[1] != 'f'.code.toByte()) continue
                if (isValidVfNode(extNode, extSize)) return true
            } else {
                val head = headOf(extNode)
                if (head != null && isValidVfNode(extNode, extSize, fallbackHead = head)) return true
            }
        }
        // 2. 独立 .dat 封包（排除 save.dat），兼容原样复制的 MZ+VF 副本；
        //    保留 game 优先并限制每目录探测数量，优先通过 readSlice 做 2 字节魔数短读，避免污染扫描根长期头部缓存。
        val orderedDatStems = buildList {
            if ("game" in datNodes) add("game")
            datNodes.keys.filter { it != "game" && it != "save" }.sorted().forEach(::add)
        }
        var probedDatFiles = 0
        for (stem in orderedDatStems) {
            if (probedDatFiles >= MAX_PROBED_DAT_FILES) break
            val node = datNodes[stem] ?: continue
            val nodeSize = sizeOf(node)
            if (nodeSize != null && nodeSize < MIN_VF_HEADER_LEN) continue
            probedDatFiles++
            val prefix = readSlice(node, 0L, 2)
            if (prefix != null) {
                if (prefix.size < 2) continue
                when {
                    prefix[0] == 'v'.code.toByte() && prefix[1] == 'f'.code.toByte() -> {
                        if (isValidVfNode(node, nodeSize)) return true
                    }
                    prefix[0] == 'M'.code.toByte() && prefix[1] == 'Z'.code.toByte() -> {
                        if (isValidAppendedVfContainer(node, prefix, nodeSize, readSlice, resolveExactSize)) return true
                    }
                }
            } else {
                val head = headOf(node) ?: continue
                if (isValidVfNode(node, nodeSize, fallbackHead = head)) return true
                if (isValidAppendedVfContainer(node, head, nodeSize, readSlice, resolveExactSize)) return true
            }
        }
        // 3. 尾部附加 VF 的 .exe（无需改名；先查尾部 6 字节，不触发 64 KiB 头部缓存）
        var probedExeFiles = 0
        for (exe in exeNodes) {
            if (probedExeFiles >= MAX_PROBED_EXE_FILES) break
            val size = sizeOf(exe)
            if (size != null && size < MIN_APPENDED_EXE_LEN) continue
            probedExeFiles++
            if (isValidAppendedVfContainer(exe, null, size, readSlice, resolveExactSize)) return true
        }
        // 4. 散文件工程目录（根目录存在合法 live.lpb）
        if (lpbNode != null) {
            val lpbSize = sizeOf(lpbNode)
            if ((lpbSize == null || lpbSize >= MIN_LPB_HEADER_LEN) &&
                isValidLiveLpbHeader(readBoundedHead(lpbNode, lpbSize))
            ) {
                return true
            }
        }
        return false
    }

    private fun isHeadWindowTruncated(bytes: ByteArray?, totalAvailableBytes: Long): Boolean =
        bytes != null && bytes.size >= HEAD_SLICE_LIMIT && totalAvailableBytes > bytes.size.toLong()

    private fun isSaveEntryName(asciiLower: String): Boolean =
        asciiLower.startsWith("gamesavedata") ||
            asciiLower == "statussavedata" ||
            asciiLower.startsWith("save:")

    private fun readLittleEndianU32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}
