package com.tyranor.next.core.game.model

import java.util.Locale
import org.json.JSONObject

/** Only the five concrete languages can own a translation. null is an unset preference. */
enum class GameTitleLanguage(val code: String) {
    ORIGINAL("original"), APP("app"), SIMPLIFIED("zh-Hans"), TRADITIONAL("zh-Hant"),
    JAPANESE("ja"), ENGLISH("en"), LATIN("latin");

    companion object {
        val translations = entries.filterNot { it == ORIGINAL || it == APP }
        fun parse(code: String?) = entries.firstOrNull { it.code == code }

        fun forLocale(locale: Locale): GameTitleLanguage = when (locale.language) {
            "ja" -> JAPANESE
            "en" -> ENGLISH
            "zh" -> if (locale.script == "Hant" || (locale.script != "Hans" && locale.country in setOf("TW", "MO", "HK"))) {
                TRADITIONAL
            } else SIMPLIFIED
            else -> ORIGINAL
        }
    }
}

data class GameLocalizedTitle(
    val scraped: String? = null,
    val manual: String? = null,
    val source: String? = null,
    val migrated: Boolean = false,
) {
    val value: String? get() = manual ?: scraped
}

/** Never replace ScanGame.title with a display string: it is also used for matching and launches. */
data class GameTitles(
    val custom: String? = null,
    val language: GameTitleLanguage? = null,
    val legacy: String? = null,
    val localized: Map<GameTitleLanguage, GameLocalizedTitle> = emptyMap(),
) {
    fun primary(original: String, preference: GameTitleLanguage?): String {
        custom?.let { return it }
        val target = language ?: preference
        // An explicit choice of Original differs from the pre-upgrade default.
        if (target == GameTitleLanguage.ORIGINAL) return original
        return localized[target]?.value ?: legacy ?: original
    }

    fun missing(preference: GameTitleLanguage?): Boolean {
        val target = language ?: preference ?: return false
        return target in GameTitleLanguage.translations && localized[target]?.value == null
    }

    /** A scan can disprove an earlier automatic classification. Never remove a player's own edit. */
    fun afterScan(original: String): GameTitles {
        if (legacy != original) return this
        return copy(legacy = null, localized = localized.mapValues { (_, row) ->
            if (row.migrated && row.manual == original) row.copy(manual = null, migrated = false) else row
        })
    }

    /** A spelling shared by several languages (e.g. English and Latin) is not evidence for any one. */
    fun withScraped(values: Map<GameTitleLanguage, GameLocalizedTitle>): GameTitles {
        if (values.isEmpty()) return this
        val merged = localized.toMutableMap()
        for ((key, incoming) in values) {
            val old = localized[key]
            if (incoming.scraped != null) {
                merged[key] = incoming.copy(manual = old?.manual, migrated = old?.migrated == true)
            }
        }
        if (legacy != null && merged.values.none { it.migrated }) {
            val match = merged.entries.singleOrNull { it.value.scraped == legacy }
            if (match != null && match.value.manual == null) {
                merged[match.key] = match.value.copy(manual = legacy, migrated = true)
            }
        }
        return copy(localized = merged)
    }

    val aliases: List<String> get() = buildList {
        custom?.let(::add)
        legacy?.let(::add)
        for (entry in localized.values) {
            entry.manual?.let(::add)
            entry.scraped?.let(::add)
        }
    }

    /** Same key in Room and the in-memory search fallback. A match cannot span two names. */
    fun searchKey(): String = aliases.joinToString("\u0001") { name ->
        val key = GameSortKeys.titleKey(name)
        if (key == name) key else "$name\u0001$key"
    }

    // Compact, append-only extension of the line based prefs mirror and activity extras.
    fun encode(): String = JSONObject().apply {
        put("custom", custom)
        put("language", language?.code)
        put("legacy", legacy)
        for ((lang, entry) in localized) {
            put(lang.code, JSONObject().put("auto", entry.scraped).put("manual", entry.manual)
                .put("source", entry.source).put("migrated", entry.migrated))
        }
    }.toString()

    companion object {
        val Empty = GameTitles()

        fun decode(text: String?): GameTitles {
            if (text.isNullOrEmpty()) return Empty
            fun JSONObject.field(key: String) = (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return Empty
            return GameTitles(
                custom = json.field("custom"),
                language = GameTitleLanguage.parse(json.field("language"))?.takeUnless { it == GameTitleLanguage.APP },
                legacy = json.field("legacy"),
                localized = buildMap {
                    for (lang in GameTitleLanguage.translations) {
                        val row = json.optJSONObject(lang.code) ?: continue
                        put(lang, GameLocalizedTitle(row.field("auto"), row.field("manual"), row.field("source"), row.optBoolean("migrated")))
                    }
                },
            )
        }
    }
}

/** Only changed manual fields cross the async edit boundary; newer downloads stay available for reset. */
data class GameTitleEdit(
    val language: GameTitleLanguage?,
    val custom: String?,
    val overrides: Map<GameTitleLanguage, String?>,
    val consumeLegacy: Boolean = false,
) {
    fun applyTo(game: ScanGame): ScanGame {
        val old = game.titles
        val names = old.localized.toMutableMap()
        for ((lang, manual) in overrides) {
            val next = (names[lang] ?: GameLocalizedTitle()).copy(manual = manual, migrated = false)
            if (next.value == null) names.remove(lang) else names[lang] = next
        }
        return game.copy(titles = GameTitles(custom, language, old.legacy.takeUnless { consumeLegacy }, names))
    }
}

fun ScanGame.displayTitle(preference: GameTitleLanguage?, hideTags: Boolean = false): String {
    val name = titles.primary(title, preference)
    return if (hideTags) GameTitleTags.stripAll(name).ifBlank { name } else name
}
