package com.tyranor.next.core.game.launch

import com.tyranor.next.core.settings.GraphicsNode
import com.tyranor.next.core.settings.GraphicsSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class KrSdl3OutputTest {
    private val direct = GraphicsSettings()
    private val cas = GraphicsSettings(enabled = true, chain = listOf(GraphicsNode("cas")))

    @Test fun defaultAndAliases() {
        for (value in listOf("", "gl", "GPU", "other")) {
            assertEquals(KrSdl3Output("opengl"), KrSdl3Output.resolve(value, direct))
        }
        assertEquals(KrSdl3Output("software"), KrSdl3Output.resolve(" sw ", cas))
    }

    @Test fun onlySupportedOutputUsesVulkan() {
        assertEquals(KrSdl3Output("vulkan"), KrSdl3Output.resolve("VULKAN", direct))
        assertEquals(KrSdl3Output("vulkan", true), KrSdl3Output.resolve("vulkan", cas))
        for (settings in listOf(cas.copy(analyzer = true), cas.copy(chain = cas.chain + cas.chain),
            cas.copy(chain = listOf(GraphicsNode("cas", casSharpness = 0.13))), direct.copy(enabled = true))) {
            assertEquals(KrSdl3Output("opengl"), KrSdl3Output.resolve("vulkan", settings))
        }
    }
}
