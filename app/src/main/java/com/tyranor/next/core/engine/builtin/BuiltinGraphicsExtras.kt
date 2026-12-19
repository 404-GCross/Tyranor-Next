package com.tyranor.next.core.engine.builtin

import android.content.Intent
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy
import com.tyranor.next.core.engine.graphics.putGraphicsExtras
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsSettings
import com.tyranor.next.core.settings.ResolvedEngineSettings

/** 内置宿主与旧启动分支共用的滤镜 extras 写入，编码口径由 [GraphicsLaunchPolicy] 单点决定。 */
internal fun Intent.putBuiltinGraphicsSettings(settings: GraphicsSettings, capability: GraphicsCapabilities) {
    putGraphicsExtras(GraphicsLaunchPolicy.extras(settings, capability))
}

/**
 * 内置滤镜宿主的滤镜下发：设置取哪一族、能力按哪一族算，都由
 * [GraphicsLaunchPolicy.launchedExtras] 单点决定，避免「ONS 分支误用 siglusGraphics」
 * 这类接线错误只能靠真机才发现。无内置滤镜宿主的引擎不下发（由各自分支已有逻辑决定）。
 */
internal fun Intent.putBuiltinLaunchedGraphicsSettings(engine: EngineType, settings: ResolvedEngineSettings) {
    val extras = GraphicsLaunchPolicy.launchedExtras(
        engine, settings.siglusGraphics, settings.onsGraphics,
    ) ?: return
    putGraphicsExtras(extras)
}
