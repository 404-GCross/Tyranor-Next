package com.tyranor.next.core.settings

import org.json.JSONException
import org.json.JSONObject

/**
 * LiveMaker（olivemaker3）外置宿主设置，协议见 `docs/LiveMaker宿主启动协议.md`。
 *
 * 所有字段默认均为 null，表示「不下发」，由宿主沿用默认/剧本原值；
 * 只有在 TYN 中显式配置过的项才写入 `SETTINGS_JSON`。单游戏覆盖场景下 null 同时表示跟随全局。
 *
 * 速度与音量均为 0..100；速度数值越大越快（100 为立即显示）。
 */
data class LiveMakerSettings(
    val textSpeed: Int? = null,
    val bgmVolume: Int? = null,
    val seVolume: Int? = null,
    val screenEffects: Boolean? = null,
    val menuButton: Boolean? = null,
) {
    fun withFallback(fallback: LiveMakerSettings): LiveMakerSettings = LiveMakerSettings(
        textSpeed = textSpeed ?: fallback.textSpeed,
        bgmVolume = bgmVolume ?: fallback.bgmVolume,
        seVolume = seVolume ?: fallback.seVolume,
        screenEffects = screenEffects ?: fallback.screenEffects,
        menuButton = menuButton ?: fallback.menuButton,
    )

    /** null 字段不写入键（`JSONObject.put` 对 null 值即删键）。 */
    fun toJson(): JSONObject = JSONObject()
        .put("textSpeed", textSpeed?.coerceIn(PERCENT))
        .put("bgmVolume", bgmVolume?.coerceIn(PERCENT))
        .put("seVolume", seVolume?.coerceIn(PERCENT))
        .put("screenEffects", screenEffects)
        .put("menuButton", menuButton)

    companion object {
        internal val PERCENT = 0..100

        val Defaults = LiveMakerSettings()

        internal fun fromStoredJson(raw: String?): LiveMakerSettings = try {
            fromJson(raw?.let(::JSONObject))
        } catch (_: JSONException) {
            LiveMakerSettings()
        }

        internal fun fromJson(json: JSONObject?): LiveMakerSettings {
            if (json == null) return LiveMakerSettings()
            fun percent(key: String): Int? = (json.opt(key) as? Int)?.coerceIn(PERCENT)
            return LiveMakerSettings(
                textSpeed = percent("textSpeed"),
                bgmVolume = percent("bgmVolume"),
                seVolume = percent("seVolume"),
                screenEffects = json.opt("screenEffects") as? Boolean,
                menuButton = json.opt("menuButton") as? Boolean,
            )
        }
    }
}
