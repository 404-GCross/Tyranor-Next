package com.tyranor.next.core.engine.builtin

import com.core.nativeplugin.NativeRuntimePack
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.Element

/** 静态接入检查。运行库输入文件与容器内容仍由 VerifyEngineRuntimePack 校验。 */
class BuiltinIntegrationTest {
    private val processes = BuiltinRouteBaseline.routes.associate { it.activity to it.process } +
        BuiltinRouteBaseline.auxiliary.associate { it.activity to it.process }
    private val libraries = mapOf(
        "siglus" to listOf("libsiglus.so"),
        "fvp" to listOf("librfvp.so"),
        "ethornell" to listOf("libethornell.so"),
        "krkrsdl3" to listOf("libkrkrsdl3.so"),
        "ijk" to listOf("libijkffmpeg.so", "libijksdl.so", "libijkplayer.so"),
        "xsystem" to listOf("libxsystem35.so", "libxsystem4.so", "libSDL2x.so"),
        "cmvs" to listOf("libcmvs_android.so"),
        "systemnnn" to listOf("libsystemnnn.so"),
        "sena" to listOf("libsena.so"),
    )
    private val appDir = if (File("app/build.gradle.kts").isFile) File("app") else File(".")
    private val android = "http://schemas.android.com/apk/res/android"

    @Test
    fun mergedManifestsKeepBuiltinHostsPrivateAndInTheirOriginalProcesses() {
        // 普通 JVM 回归无需生成两个变体。专项检查须先构建清单，缺少任一产物即失败。
        assumeTrue("Merged manifests were not requested", System.getenv("TYRANOR_VERIFY_BUILTIN_MANIFESTS") == "1")
        val manifests = appDir.resolve("build/intermediates/merged_manifests")
        val debugFile = manifests.resolve("debug/processDebugManifest/AndroidManifest.xml")
        val releaseFile = manifests.resolve("release/processReleaseManifest/AndroidManifest.xml")
        assertTrue("Expected two distinct merged manifests", debugFile.canonicalFile != releaseFile.canonicalFile)
        verifyHosts("debug", activities(debugFile))
        verifyHosts("release", activities(releaseFile))
    }

    @Test
    fun missingDuplicateMovedAndExportedComponentsAreRejected() {
        val entries = activities(appDir.resolve("../engine/src/main/AndroidManifest.xml"))
        verifyHosts("baseline", entries)
        val auxiliary = entries.single { it.getAttributeNS(android, "name") == "com.core.xsys4.Xs4ManualActivity" }
        assertThrows(AssertionError::class.java) { verifyHosts("missing", entries - auxiliary) }
        assertThrows(AssertionError::class.java) { verifyHosts("duplicate", entries + auxiliary) }
        auxiliary.setAttributeNS(android, "android:process", ":xsys4audit")
        assertThrows(AssertionError::class.java) { verifyHosts("process", entries) }
        auxiliary.setAttributeNS(android, "android:process", ":xsys4")
        auxiliary.setAttributeNS(android, "android:exported", "true")
        assertThrows(AssertionError::class.java) { verifyHosts("exported", entries) }
    }

    @Test
    fun runtimeConstantsGradleAndRouteDeclarationsAgreeOnTheNinePacks() {
        val constants = NativeRuntimePack::class.java.fields.filter { it.name.startsWith("PACK_") }
            .associate { it.name to it.get(null) }
        assertEquals("NativeRuntimePack", libraries.keys.associateBy { "PACK_${it.uppercase()}" }, constants)
        assertEquals("Built-in routes", libraries.keys, BuiltinRouteBaseline.routes.mapNotNull { it.pack }.toSet())
        verifyPacks(appDir.resolve("build.gradle.kts").readText())
    }

    @Test
    fun commentedMissingDuplicatedAndRenamedLibrariesCannotSatisfyThePackContract() {
        val entries = libraries.mapValues { (id, files) ->
            val names = files.joinToString { "\"$it\"" }
            "\"$id\" to listOf($names),"
        }
        val line = entries.getValue("sena")
        fun fixture(lastEntry: String) =
            "val bundledEngineRuntimePacks = linkedMapOf(\n" +
                (entries - "sena").values.joinToString("\n") + "\n$lastEntry\n)"
        verifyPacks(fixture(line))
        val invalid = listOf("", "//$line", "/*\n$line\n*/", "$line\n$line", line.replace("libsena.so", "libother.so"))
        for (replacement in invalid) {
            assertThrows(AssertionError::class.java) { verifyPacks(fixture(replacement)) }
        }
    }

    private fun activities(file: File): List<Element> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val entries = factory.newDocumentBuilder().parse(file).getElementsByTagName("activity")
        return List(entries.length) { entries.item(it) as Element }
    }

    private fun verifyHosts(source: String, entries: List<Element>) {
        val declared = entries.groupBy { it.getAttributeNS(android, "name") }
        for ((name, process) in processes) {
            val matches = declared[name].orEmpty()
            assertEquals("$source $name declarations", 1, matches.size)
            val entry = matches.single()
            assertEquals("$source $name process", process, entry.getAttributeNS(android, "process"))
            assertEquals("$source $name exported", "false", entry.getAttributeNS(android, "exported"))
        }
    }

    // 只接受现有的字面量表。遇到无法识别的声明即失败，避免漏读动态条目。
    private fun verifyPacks(script: String) {
        val code = script.replace(Regex("""//[^\r\n]*|/\*[\s\S]*?\*/"""), "")
        val block = Regex("""(?ms)^val\s+bundledEngineRuntimePacks\s*=\s*linkedMapOf\((.*?)^\)""")
            .findAll(code).single().groupValues[1]
        val row = Regex(""""(\w+)"\s+to\s+listOf\(([^)]+)\),?""")
        val actual = mutableMapOf<String, List<String>>()
        for (line in block.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
            val (id, values) = requireNotNull(row.matchEntire(line)) {
                "Unexpected bundledEngineRuntimePacks entry in app/build.gradle.kts: $line"
            }.destructured
            val files = values.split(',').map { it.trim().removeSurrounding("\"") }
            assertNull("Duplicate runtime pack $id", actual.put(id, files))
        }
        assertEquals("app/build.gradle.kts bundledEngineRuntimePacks", libraries, actual)
    }
}
