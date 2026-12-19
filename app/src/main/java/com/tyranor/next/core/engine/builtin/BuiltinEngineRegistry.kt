package com.tyranor.next.core.engine.builtin

import android.app.Activity
import com.akira.tyranoemu.remote.ArtemisActivityClean
import com.akira.tyranoemu.remote.Kirikiroid134
import com.akira.tyranoemu.remote.Kirikiroid139
import com.core.cmvs.CmvsActivity
import com.core.engine.ArtemisVersion
import com.core.ethornell.EthornellActivity
import com.core.games.FramebufferGameActivity
import com.core.krkrsdl3.Krkrsdl3Activity
import com.core.nativeplugin.NativeRuntimePack
import com.core.rpgmaker.RpgMakerActivity
import com.core.siglus.SiglusActivity
import com.core.tyrano.TyranoActivity
import com.core.xsys35.Xs35Activity
import com.core.xsys4.Xs4Activity
import com.core.xsys4.Xs4AuditActivity
import com.core.xsys4.Xs4ManualActivity
import com.ies_net.artemis.VideoViewActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import com.tyranor.runtime.systemnnn.PlayerActivity
import com.yuri.onscripter.ONScripter

/** 每个内置类型只能登记一次。迁移时将对应条目从 legacy 移入 migrated。 */
internal object BuiltinEngineRegistry {
    val migrated = index(listOf(fvpAdapter, senaAdapter))

    // 已迁移的启动路径无需解析旧宿主类和 Artemis 版本表。
    val legacy by lazy {
        index(
            listOf(
                BuiltinEngineAdapter(
                    EngineType.KIRIKIRI,
                    BuiltinLaunchPlan(Kirikiroid139::class.java),
                    mapOf(
                        EngineSettingsStore.KR_134 to BuiltinLaunchPlan(Kirikiroid134::class.java),
                        EngineSettingsStore.KERNEL_KRKRSDL3 to
                            BuiltinLaunchPlan(Krkrsdl3Activity::class.java, NativeRuntimePack.PACK_KRKRSDL3),
                    ),
                ),
                fixed(EngineType.ONS, ONScripter::class.java, NativeRuntimePack.PACK_IJK, optionalPack = true),
                artemis(),
                web(EngineType.TYRANO, "Tyrano"),
                web(EngineType.VN, "VN"),
                web(EngineType.WEB_OTHER, "WebOther"),
                web(EngineType.RPG_MV, "RPG", EngineSettingsStore.RPG_MV_V1, EngineSettingsStore.RPG_MV_V2),
                web(EngineType.RPG_MZ, "RMMZ", EngineSettingsStore.RPG_MZ_V2),
                fixed(EngineType.SIGLUS, SiglusActivity::class.java, NativeRuntimePack.PACK_SIGLUS),
                framebuffer(EngineType.REALLIVE, "reallive"),
                framebuffer(EngineType.AVG32, "avg32"),
                framebuffer(EngineType.UK2, "uk2"),
                fixed(EngineType.ETHORNELL, EthornellActivity::class.java, NativeRuntimePack.PACK_ETHORNELL),
                fixed(EngineType.CMVS, CmvsActivity::class.java, NativeRuntimePack.PACK_CMVS),
                fixed(EngineType.XSYS35, Xs35Activity::class.java, NativeRuntimePack.PACK_XSYSTEM),
                fixed(EngineType.XSYS4, Xs4Activity::class.java, NativeRuntimePack.PACK_XSYSTEM),
                fixed(EngineType.SYSTEMNNN, PlayerActivity::class.java, NativeRuntimePack.PACK_SYSTEMNNN),
            ),
        )
    }

    private val all by lazy { index(legacy.values + migrated.values) }

    internal fun <T : BuiltinEngineAdapter> index(adapters: Collection<T>): Map<EngineType, T> =
        buildMap {
            for (adapter in adapters) {
                check(put(adapter.engine, adapter) == null) { "Duplicate built-in engine: ${adapter.engine}" }
            }
        }

    fun resolve(engine: EngineType, version: String? = null): BuiltinLaunchPlan? =
        all[engine]?.resolve(version)

    /**
     * 内置引擎的运行库包依赖。KIRIKIRI 按生效内核选择变体（不能使用引擎版本），
     * 其余内置类型的依赖与版本无关；非内置类型返回空列表。
     */
    fun runtimePacks(engine: EngineType, settings: ResolvedEngineSettings): List<BuiltinRuntimePack> {
        val version = if (engine == EngineType.KIRIKIRI) settings.krKernel else null
        return listOfNotNull(resolve(engine, version)?.runtimePack)
    }

    private fun fixed(
        engine: EngineType,
        activity: Class<out Activity>,
        pack: String,
        optionalPack: Boolean = false,
    ) = BuiltinEngineAdapter(engine, BuiltinLaunchPlan(activity, pack, packOptional = optionalPack))

    private fun artemis(): BuiltinEngineAdapter {
        val variants = buildMap<String, BuiltinLaunchPlan> {
            for (version in ArtemisVersion.values()) {
                val activity = version.activityClass.asSubclass(Activity::class.java)
                val plan = BuiltinLaunchPlan(activity, NativeRuntimePack.PACK_IJK, packOptional = true)
                put(version.id, plan)
                put(version.legacyId, plan)
            }
            put(
                EngineSettingsStore.ART_KERNEL_CLEAN,
                BuiltinLaunchPlan(
                    ArtemisActivityClean::class.java,
                    NativeRuntimePack.PACK_IJK,
                    packOptional = true,
                ),
            )
        }
        return BuiltinEngineAdapter(EngineType.ARTEMIS, variants.getValue(ArtemisVersion.V1.id), variants)
    }

    private fun web(engine: EngineType, type: String, vararg dedicatedVersions: String) =
        BuiltinEngineAdapter(
            engine,
            BuiltinLaunchPlan(TyranoActivity::class.java, discriminator = type),
            dedicatedVersions.associateWith { BuiltinLaunchPlan(RpgMakerActivity::class.java, discriminator = type) },
        )

    private fun framebuffer(engine: EngineType, id: String) = BuiltinEngineAdapter(
        engine,
        BuiltinLaunchPlan(FramebufferGameActivity::class.java, NativeRuntimePack.PACK_SIGLUS, id),
    )

    enum class Role { GAME, AUDIT, MANUAL, VIDEO }

    data class Identity(val role: Role, val playtimeEngine: EngineType?)

    // 两个 Web 宿主均兼容旧 TYPE。其他共享宿主必须匹配自己的标签。
    private fun canonical(activity: Class<out Activity>): Class<out Activity> =
        if (activity == RpgMakerActivity::class.java) TyranoActivity::class.java else activity

    private val byActivity by lazy {
        buildMap<Pair<Class<out Activity>, String?>, EngineType> {
            for ((engine, adapter) in all) {
                for (plan in adapter.plans) {
                    val key = canonical(plan.activity) to plan.discriminator
                    val previous = put(key, engine)
                    check(previous == null || previous == engine) { "Ambiguous built-in host: $key" }
                }
            }
        }
    }

    /** 只对照静态身份。会话是否实际计时仍由宿主状态决定，包括 Sena 的启动失败。 */
    fun identify(activity: Class<out Activity>, discriminator: String? = null): Identity? = when (activity) {
        Xs4AuditActivity::class.java -> Identity(Role.AUDIT, null)
        Xs4ManualActivity::class.java -> Identity(Role.MANUAL, null)
        VideoViewActivity::class.java -> Identity(Role.VIDEO, EngineType.ARTEMIS)
        else -> {
            val host = canonical(activity)
            val engine = byActivity[host to discriminator] ?: byActivity[host to null]
            engine?.let { Identity(Role.GAME, it) }
        }
    }
}
