package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.net.Uri
import android.util.Log
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.putLaunchedGraphicsPolicyExtras
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.settings.EngineSettingsStore
import com.yuri.onscripter.ONScripter
import java.io.File

private const val TAG = "EngineLauncher" // 沿用旧内联分支日志标签

/**
 * ONScripter 宿主：参数构造只计算路径与命令行，不写文件系统；
 * 存档目录创建留在分发前钩子，失败只记日志并继续下发 `--save-dir`。
 */
internal val onsAdapter = FixedHostAdapter(
    EngineType.ONS,
    BuiltinLaunchPlan(ONScripter::class.java, NativeRuntimePack.PACK_IJK, packOptional = true),
    beforeDispatchAction = { context, _, path, settings ->
        val ons = settings.ons
        val saveDir = resolveOnsSaveDir(context, path, ons)
        val saveDirReady = saveDir.isDirectory ||
            saveDir.mkdirs() ||
            (!ons.scopedSaveDir && EngineLauncher.createSafDirectoryForStoragePath(context, saveDir.absolutePath))
        if (!saveDirReady) {
            Log.w(TAG, "ONS save dir not created before launch, still passing --save-dir")
        }
        Log.i(TAG, "ONS launch scopedSaveDir=${ons.scopedSaveDir} ready=$saveDirReady")
    },
    write = { context, game, path, settings, intent ->
        val ons = settings.ons
        val saveDir = resolveOnsSaveDir(context, path, ons)
        intent.putStringArrayListExtra(LaunchContract.GAME_ARGS, buildOnsArgs(path, ons, saveDir))
        intent.putExtra(LaunchContract.GAME_URI, Uri.fromFile(File(path)).toString())
        intent.putExtra(LaunchContract.PATH, path)
        intent.putExtra(LaunchContract.GAME_PATH, path)
        intent.putExtra(LaunchContract.ROOT_URI, game.uri)
        intent.putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
        intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_ONS)
        intent.putExtra(LaunchContract.IGNORE_CUTOUT, ons.ignoreCutout)
        intent.putLaunchedGraphicsPolicyExtras(game.engine, settings.siglusGraphics, settings.onsGraphics)
        intent
    },
)

/** 存档目录解析与旧内联分支一致：独立存档走外部目录（不可用回退 filesDir），否则游戏根 `save/`。 */
private fun resolveOnsSaveDir(context: Context, path: String, ons: EngineSettingsStore.Ons): File =
    if (ons.scopedSaveDir) {
        val external = context.getExternalFilesDir(null) ?: context.filesDir
        File(File(external, "save"), File(path).name)
    } else {
        File(path, "save")
    }

/** 纯参数构造：顺序与旧内联 ONS 分支逐项一致，不触碰文件系统。 */
internal fun buildOnsArgs(
    path: String,
    ons: EngineSettingsStore.Ons,
    saveDir: File,
): ArrayList<String> {
    val args = ArrayList<String>()
    args.add("--root")
    args.add(path)
    args.add("--font")
    args.add(if (path.endsWith("/")) "${path}default.ttf" else "$path/default.ttf")
    args.add(if (ons.stretchFull) "--fullscreen2" else "--fullscreen")
    if (ons.disableVideo) args.add("--no-video")
    args.add("--enc:" + EngineSettingsStore.normalizeEncoding(ons.encoding))
    args.add("--save-dir")
    args.add(saveDir.absolutePath)
    if (ons.sharpness) {
        args.add("--sharpness")
        args.add(safeSharpnessValue(ons.sharpnessValue))
    }
    return args
}

/** 与 OnsSettings.safeSharpness 一致：只接受 0.1~10.0 的数字，否则回退 "2"。 */
internal fun safeSharpnessValue(value: String): String {
    val v = value.trim()
    if (v.isEmpty()) return "2"
    val parsed = v.toDoubleOrNull() ?: return "2"
    if (parsed.isNaN() || parsed.isInfinite()) return "2"
    if (parsed < 0.1 || parsed > 10.0) return "2"
    return v
}
