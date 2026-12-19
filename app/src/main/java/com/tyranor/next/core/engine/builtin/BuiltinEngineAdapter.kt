package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.engine.EngineType

/** 仅消费已选定的内核或版本。在此之前由原启动流程完成设置合并、指纹识别和回退。 */
internal class BuiltinEngineAdapter(
    val engine: EngineType,
    private val defaultPlan: BuiltinLaunchPlan,
    private val variants: Map<String, BuiltinLaunchPlan> = emptyMap(),
) {
    fun resolve(version: String? = null): BuiltinLaunchPlan =
        version?.let(variants::get) ?: defaultPlan

    val plans = (variants.values + defaultPlan).distinct()
}
