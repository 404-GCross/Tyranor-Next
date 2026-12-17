package com.tyranor.next.core.engine.external

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.settings.LiveMakerSettings
import java.io.File
import java.util.Locale

/**
 * LiveMaker（olivemaker3，VF 封包）外置 APK 引擎模块。
 *
 * 宿主为独立 APK（`com.tyranor.next.livemaker`），主 App 通过显式 Intent 与共享存储路径拉起，
 * 存档由宿主隔离保存在其应用内部私有目录（`filesDir/games/<GAME_KEY>/userdata/`）。
 * 启动协议集中在本文件和 [LiveMakerHostContract] 内。
 */
object LiveMakerExternalEngineModule : ExternalEngineModule {
    override val id: String = LiveMakerHostContract.ENGINE_ID
    override val engine: EngineType = EngineType.LIVEMAKER
    override val displayName: String = engine.displayName
    override val displayNameRes: Int = R.string.external_livemaker_module_name
    override val packageName: String = LiveMakerHostContract.PACKAGE
    override val action: String = LiveMakerHostContract.ACTION_RUN
    override val defaultAlias: String = "internal.livemaker"
    override val supportedAliases: Set<String> = setOf("external.livemaker")

    override val updateSource = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-Livemaker3", "v")
    override val installUrl: String = "${updateSource.releasesUrl}/latest/download/Tyranor-Next-LiveMaker.apk"
    override val minimumVersionCode: Long = LiveMakerHostContract.MINIMUM_VERSION_CODE
    override val requiresGameDirectoryPath: Boolean = true

    override fun prepareForLaunch(
        context: Context,
        request: ExternalEngineLaunchRequest,
    ): ExternalEngineLaunchResult? = validateGameDirectoryForLaunch(request.gameDirectoryPath)

    internal fun validateGameDirectoryForLaunch(rawPath: String): ExternalEngineLaunchResult? {
        val folder = normalizeGameDirectory(rawPath)
        if (folder.isBlank() || !isValidGameDirectory(folder)) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = displayName,
            )
        }
        val canonicalDir = resolveCanonicalGameDirectory(folder)
        if (canonicalDir == null || !isValidGameDirectory(canonicalDir) || !File(canonicalDir).isDirectory) {
            return ExternalEngineLaunchResult.failure(
                ExternalEngineErrorCode.INVALID_GAME_PATH,
                engineName = displayName,
            )
        }
        return null
    }

    override fun buildLaunchIntent(context: Context, request: ExternalEngineLaunchRequest): Intent {
        val spec = buildLaunchIntentSpec(request, AppLocaleController.engineUiLanguageTag(context))
        return Intent(spec.action)
            .setComponent(ComponentName(spec.packageName, spec.launchActivity))
            .apply {
                spec.extras.forEach { (key, value) ->
                    if (value is Int) putExtra(key, value) else putExtra(key, value as String)
                }
            }
    }

    internal data class LaunchIntentSpec(
        val action: String,
        val packageName: String,
        val launchActivity: String,
        val extras: Map<String, Any>,
    )

    internal fun buildLaunchIntentSpec(
        request: ExternalEngineLaunchRequest,
        locale: String,
        resolved: LiveMakerSettings = request.resolvedSettings?.livemaker ?: LiveMakerSettings.Defaults,
    ): LaunchIntentSpec {
        val canonicalDir = canonicalGameDirectory(normalizeGameDirectory(request.gameDirectoryPath))
        val settings = resolved.withFallback(LiveMakerSettings.Defaults)
        val extras = linkedMapOf<String, Any>(
            LiveMakerHostContract.EXTRA_PROTOCOL_VERSION to LiveMakerHostContract.PROTOCOL_VERSION,
            LiveMakerHostContract.EXTRA_ENGINE to id,
            LiveMakerHostContract.EXTRA_GAME_ID to request.game.uri.ifBlank { canonicalDir },
            LiveMakerHostContract.EXTRA_GAME_NAME to
                request.game.title.trim().take(LiveMakerHostContract.MAX_TITLE_LENGTH),
            LiveMakerHostContract.EXTRA_GAME_DIR to canonicalDir,
            LiveMakerHostContract.EXTRA_SETTINGS_JSON to settings.toJson().toString(),
            LiveMakerHostContract.EXTRA_LOCALE to locale,
        )
        return LaunchIntentSpec(
            action = action,
            packageName = packageName,
            launchActivity = LiveMakerHostContract.LAUNCH_ACTIVITY,
            extras = extras,
        )
    }

    internal fun isValidGameDirectory(folder: String): Boolean {
        if (folder.isEmpty() || folder == "/" || folder.any { it == '\u0000' || it.isISOControl() }) return false
        val isAbsoluteUnix = folder.startsWith('/')
        val isAbsoluteWindows = folder.length >= 3 &&
            folder[0].isLetter() &&
            folder[1] == ':' &&
            (folder[2] == '/' || folder[2] == '\\')
        if (!isAbsoluteUnix && !isAbsoluteWindows) return false
        val segments = folder.split('/', '\\')
        if (segments.any { it == "." || it == ".." }) return false
        val normalizedSegments = segments.filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
        for (i in 0 until normalizedSegments.size - 1) {
            if (normalizedSegments[i] == "android" &&
                (normalizedSegments[i + 1] == "data" || normalizedSegments[i + 1] == "obb")
            ) {
                return false
            }
        }
        return true
    }

    internal fun normalizeGameDirectory(raw: String): String {
        var normalized = raw
        val isWindowsRoot = normalized.length >= 3 &&
            normalized[0].isLetter() &&
            normalized[1] == ':' &&
            (normalized[2] == '/' || normalized[2] == '\\')
        while (normalized.length > 1 && (normalized.endsWith('/') || normalized.endsWith('\\'))) {
            if (isWindowsRoot && normalized.length == 3) break
            normalized = normalized.substring(0, normalized.length - 1)
        }
        return normalized
    }

    internal fun resolveCanonicalGameDirectory(folder: String): String? =
        runCatching { File(folder).canonicalFile.path }
            .map(::normalizeGameDirectory)
            .getOrNull()

    internal fun canonicalGameDirectory(folder: String): String =
        resolveCanonicalGameDirectory(folder) ?: folder
}

/** 宿主启动协议，字段语义见 `docs/LiveMaker宿主启动协议.md`。 */
internal object LiveMakerHostContract {
    const val ENGINE_ID = "livemaker"
    const val PACKAGE = "com.tyranor.next.livemaker"
    const val LAUNCH_ACTIVITY = "com.tyranor.next.livemaker.LiveMakerLaunchActivity"
    const val ACTION_RUN = "com.tyranor.next.livemaker.action.RUN"
    const val PROTOCOL_VERSION = 1
    const val MINIMUM_VERSION_CODE = 1L
    const val MAX_TITLE_LENGTH = 200

    const val EXTRA_PROTOCOL_VERSION = "com.tyranor.next.extra.PROTOCOL_VERSION"
    const val EXTRA_ENGINE = "com.tyranor.next.extra.ENGINE"
    const val EXTRA_GAME_ID = "com.tyranor.next.extra.GAME_ID"
    const val EXTRA_GAME_NAME = "com.tyranor.next.extra.GAME_NAME"
    const val EXTRA_GAME_DIR = "com.tyranor.next.extra.GAME_DIR"
    const val EXTRA_SETTINGS_JSON = "com.tyranor.next.extra.SETTINGS_JSON"
    const val EXTRA_LOCALE = "com.tyranor.next.extra.LOCALE"
}
