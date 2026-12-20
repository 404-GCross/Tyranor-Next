package com.tyranor.next.core.engine.builtin

import com.core.fvp.FvpActivity
import com.core.fvp.FvpLaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType

internal val fvpAdapter = FixedHostAdapter(
    EngineType.FVP,
    BuiltinLaunchPlan(FvpActivity::class.java, NativeRuntimePack.PACK_FVP),
) { _, game, path, settings, intent ->
    FvpLaunchContract.write(
        intent = intent,
        path = path,
        rootUri = game.uri,
        launchTarget = game.launchTarget,
        nls = settings.fvpNls,
        systemFont = settings.fvpSystemFont,
        textHidpi = settings.fvpTextHidpi,
        fontPath = settings.fvpFont,
    )
}
