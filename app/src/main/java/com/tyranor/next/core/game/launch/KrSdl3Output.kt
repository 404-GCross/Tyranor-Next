package com.tyranor.next.core.game.launch

import com.tyranor.next.core.settings.EngineSettingsStore.RENDERER_OPENGL
import com.tyranor.next.core.settings.EngineSettingsStore.RENDERER_SOFTWARE
import com.tyranor.next.core.settings.EngineSettingsStore.RENDERER_VULKAN
import com.tyranor.next.core.settings.GraphicsNode
import com.tyranor.next.core.settings.GraphicsSettings

/** Select once before startup. Never feed Vulkan frames to the GLES stage bridge. */
internal data class KrSdl3Output(val renderer: String, val cas: Boolean = false) {
    companion object {
        fun resolve(request: String, graphics: GraphicsSettings): KrSdl3Output {
            val backend = request.trim().lowercase()
            if (backend == RENDERER_SOFTWARE || backend == "sw") return KrSdl3Output(RENDERER_SOFTWARE)
            if (backend != RENDERER_VULKAN || graphics.analyzer) {
                return KrSdl3Output(RENDERER_OPENGL)
            }
            val active = if (graphics.enabled) graphics.chain.filter { it.enabled } else emptyList()
            return when {
                active.isEmpty() -> KrSdl3Output(RENDERER_VULKAN)
                active.singleOrNull() == GraphicsNode("cas") -> KrSdl3Output(RENDERER_VULKAN, cas = true)
                else -> KrSdl3Output(RENDERER_OPENGL)
            }
        }
    }
}
