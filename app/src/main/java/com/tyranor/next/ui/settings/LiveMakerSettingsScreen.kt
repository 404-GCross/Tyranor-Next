package com.tyranor.next.ui.settings

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.ExternalEngineLauncher
import com.tyranor.next.core.engine.external.ExternalEngineUpdate
import com.tyranor.next.core.engine.external.ExternalEngineUpdateChecker
import com.tyranor.next.core.engine.external.LiveMakerExternalEngineModule
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.LiveMakerSettings
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.PageTextColor
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.NoRippleTextButton
import com.tyranor.next.ui.common.TopBarIcon
import com.tyranor.next.ui.common.motion.ExpandVisibility
import com.tyranor.next.ui.common.motion.PressSquishDefaults
import com.tyranor.next.ui.common.motion.pressSquish
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.notice.AppNotice
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun LiveMakerSettingsScreen() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(EngineSettingsStore.loadLiveMaker(context)) }
    var moduleReady by remember {
        mutableStateOf(ExternalEngineLauncher.checkInstallation(context, LiveMakerExternalEngineModule) == null)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        moduleReady = ExternalEngineLauncher.checkInstallation(context, LiveMakerExternalEngineModule) == null
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val moduleUpdate by produceState<ExternalEngineUpdate?>(null, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = ExternalEngineUpdateChecker.check(context, LiveMakerExternalEngineModule)
        }
    }

    MiuixSettingsTheme {
        Scaffold(
            modifier = Modifier.skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = stringResource(R.string.engine_settings_livemaker_title),
                    background = Color.Transparent,
                    contentColor = PageTextColor,
                    trailing = {
                        TopBarIcon(
                            painterResource(R.drawable.ic_save),
                            stringResource(R.string.engine_settings_save_content_description),
                            MiuixTheme.colorScheme.primary,
                        ) {
                            EngineSettingsStore.saveLiveMaker(context, settings)
                            AppNotice.makeText(
                                context,
                                R.string.engine_settings_saved,
                                Toast.LENGTH_SHORT,
                                kind = AppNotice.Kind.Success,
                            ).show()
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(top = padding.calculateTopPadding()),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Box(Modifier.staggeredEntrance(0)) {
                        EngineCard(stringResource(R.string.engine_settings_livemaker_card)) {
                            ExternalHostStatusRow(installed = moduleReady, update = moduleUpdate)
                            ExpandVisibility(!moduleReady || moduleUpdate != null) {
                                val actionLabel = if (moduleUpdate != null) {
                                    R.string.engine_module_download_latest
                                } else {
                                    R.string.engine_settings_impacto_module_get
                                }
                                NoRippleTextButton(
                                    text = stringResource(actionLabel),
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                    onClick = {
                                        val opened = moduleUpdate?.let {
                                            ExternalEngineLauncher.openInstallPage(context, it.releasesUrl)
                                        } ?: ExternalEngineLauncher.openInstallPage(context, LiveMakerExternalEngineModule)
                                        if (!opened) {
                                            AppNotice.makeText(
                                                context,
                                                R.string.engine_open_download_failed,
                                                Toast.LENGTH_SHORT,
                                                kind = AppNotice.Kind.Failure,
                                            ).show()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                item {
                    Box(Modifier.staggeredEntrance(1)) {
                        EngineCard(stringResource(R.string.engine_settings_livemaker_runtime)) {
                            LiveMakerSettingsRows(settings) { settings = it }
                            Text(
                                stringResource(R.string.external_livemaker_settings_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 全局页与单游戏页共用；[global] 非空表示单游戏覆盖模式。 */
@Composable
internal fun LiveMakerSettingsRows(
    settings: LiveMakerSettings,
    global: LiveMakerSettings? = null,
    onChange: (LiveMakerSettings) -> Unit,
) {
    val isOverride = global != null
    val followDefault = stringResource(R.string.engine_settings_livemaker_follow_default)
    val percentOptions = (LiveMakerSettings.PERCENT step 10).map { it.toString() to "$it%" }

    @Composable
    fun PercentRow(@StringRes label: Int, value: Int?, globalValue: Int?, onSet: (Int?) -> Unit) {
        val title = stringResource(label)
        if (isOverride) {
            OverrideChoice(
                title,
                percentOptions.toMap(),
                globalValue?.toString().orEmpty(),
                value?.toString(),
                emptyLabel = followDefault,
            ) { onSet(it?.toIntOrNull()) }
        } else {
            val withFollow = listOf("" to followDefault) + percentOptions
            DropdownRow(title, withFollow, value?.toString().orEmpty()) { onSet(it.toIntOrNull()) }
        }
    }

    PercentRow(R.string.engine_settings_livemaker_text_speed, settings.textSpeed, global?.textSpeed) {
        onChange(settings.copy(textSpeed = it))
    }
    PercentRow(R.string.engine_settings_livemaker_bgm_volume, settings.bgmVolume, global?.bgmVolume) {
        onChange(settings.copy(bgmVolume = it))
    }
    PercentRow(R.string.engine_settings_livemaker_se_volume, settings.seVolume, global?.seVolume) {
        onChange(settings.copy(seVolume = it))
    }

    val followGlobalAndDefault = stringResource(R.string.engine_settings_follow_global_with_value, followDefault)
    val followGlobal = stringResource(R.string.engine_settings_follow_global)
    val restoreGlobal = stringResource(R.string.engine_settings_restore_follow_global)
    val restoreDefault = stringResource(R.string.engine_settings_livemaker_restore_follow_default)

    @Composable
    fun ToggleRow(
        @StringRes label: Int,
        value: Boolean?,
        globalValue: Boolean?,
        engineDefault: Boolean,
        onSet: (Boolean?) -> Unit,
    ) {
        OverrideSwitch(
            label = stringResource(label),
            global = globalValue ?: engineDefault,
            override = value,
            followSummary = when {
                !isOverride -> followDefault
                globalValue == null -> followGlobalAndDefault
                else -> followGlobal
            },
            restoreText = if (isOverride) restoreGlobal else restoreDefault,
            modifier = Modifier.pressSquish(scale = PressSquishDefaults.RowScale),
            onSet = onSet,
        )
    }

    ToggleRow(R.string.engine_settings_livemaker_screen_effects, settings.screenEffects, global?.screenEffects, true) {
        onChange(settings.copy(screenEffects = it))
    }
    ToggleRow(R.string.engine_settings_livemaker_menu_button, settings.menuButton, global?.menuButton, true) {
        onChange(settings.copy(menuButton = it))
    }
}
