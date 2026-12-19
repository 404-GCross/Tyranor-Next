package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.ResolvedEngineSettings

/** 仅消费已选定的内核或版本。在此之前由原启动流程完成设置合并、指纹识别和回退。 */
internal open class BuiltinEngineAdapter(
    val engine: EngineType,
    private val defaultPlan: BuiltinLaunchPlan,
    private val variants: Map<String, BuiltinLaunchPlan> = emptyMap(),
) {
    fun resolve(version: String? = null): BuiltinLaunchPlan =
        version?.let(variants::get) ?: defaultPlan

    val plans = (variants.values + defaultPlan).distinct()

    /** 分发前副作用钩子：运行库包准备成功且真正构建 Intent 之前触发，默认无操作。 */
    open fun beforeDispatch(context: Context, game: ScanGame, path: String, settings: ResolvedEngineSettings) = Unit
}

/** 固定入口的内置宿主。参数写入只使用本次请求，不保留 Context 或游戏状态。 */
internal open class FixedHostAdapter(
    engine: EngineType,
    plan: BuiltinLaunchPlan,
    private val write: (Intent, String, ScanGame, ResolvedEngineSettings) -> Intent,
) : BuiltinEngineAdapter(engine, plan) {
    fun buildIntent(context: Context, path: String, game: ScanGame, settings: ResolvedEngineSettings): Intent =
        write(Intent(context, resolve().activity), path, game, settings)
}
