package com.tyranor.next.core.engine.builtin

import android.app.Activity
import com.core.nativeplugin.NativeRuntimePack

/** 只描述本次内置分发。discriminator 为共享宿主的 TYPE 或 GAMES_ENGINE。 */
internal data class BuiltinLaunchPlan(
    val activity: Class<out Activity>,
    val pack: String? = null,
    val discriminator: String? = null,
) {
    val optionalPack: Boolean get() = pack == NativeRuntimePack.PACK_IJK
}
