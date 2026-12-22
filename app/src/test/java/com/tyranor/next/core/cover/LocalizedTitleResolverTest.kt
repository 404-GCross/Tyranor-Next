package com.tyranor.next.core.cover

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleLanguage.*
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.testHttpRoundTrip
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.testing.AuthAndCoverTestStubsRule
import com.tyranor.next.testing.InMemoryPreferencesContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalizedTitleResolverTest {
    @get:Rule val stubs = AuthAndCoverTestStubsRule()
    @get:Rule val folder = TemporaryFolder()
    private val game = ScanGame("サノバウィッチ", "content://games/witch", EngineType.ONS, "0.txt")
    private val bgm = AppSettingsStore.COVER_SOURCE_BANGUMI
    private val nm = AppSettingsStore.COVER_SOURCE_NEXTMOE

    private fun context(vararg sources: String) = InMemoryPreferencesContext(filesDirProvider = { folder.root }).also { ctx ->
        AppSettingsStore.setGameTitleLanguage(ctx, SIMPLIFIED)
        AppSettingsStore.setCoverScraperSourceOrder(ctx, sources.toList())
        AppSettingsStore.DEFAULT_COVER_SCRAPER_SOURCES.forEach {
            AppSettingsStore.setCoverScraperSourceEnabled(ctx, it, it in sources)
        }
    }

    private fun bangumi(chinese: String) = HttpJsonResult(200, JSONObject().put("list", JSONArray().apply {
        for ((id, name) in listOf(11 to "サノバウィッチ 2", 12 to game.title)) {
            put(JSONObject().put("type", 4).put("id", id).put("name", name).put("name_cn", chinese)
                .put("images", JSONObject().put("large", "https://example.org/$id.jpg")))
        }
    }))

    private fun work() = JSONObject("""{"id":"53","display_name":"サノバウィッチ","olang":"ja",
        "latin":"Sanoba Witch", "localized":{"en":{"value":"Sabbat of the Witch"},
        "zh-Hans":{"value":"魔女的夜宴"},"zh-Hant":{"value":"机器翻译","is_machine":true}}}""")

    @Test fun nameOnlyHonorsDisabledSourcesAndDoesNotBindOrDownload() = runBlocking {
        val ctx = context(nm)
        var calls = 0
        NextMoeCoverService.testHttpRoundTrip = { url, _ ->
            assertTrue(url.contains("include=refs,titles"))
            calls++
            HttpJsonResult(200, JSONObject().put("items", JSONArray().put(work())))
        }
        var downloads = 0
        CoverImageCache.testDownloadResult = { downloads++; null }
        val original = game.copy(coverUri = "existing", coverSource = "custom")
        val result = CoverScraperService.scrapeLibraryCovers(ctx, listOf(original), ScrapeMode.MISSING_TITLES)
        val updated = result.games.single()
        assertEquals(1, calls)
        assertEquals(0, downloads)
        assertEquals(1, result.titleCount)
        assertEquals(0, result.updatedCount)
        assertEquals(original, updated.copy(titles = original.titles))
        assertEquals(setOf(ENGLISH, JAPANESE, SIMPLIFIED, LATIN), updated.titles.localized.keys)
        CoverScraperService.scrapeLibraryCovers(ctx, listOf(updated), ScrapeMode.MISSING_TITLES)
        assertEquals(1, calls)
    }

    @Test fun continueForMissingLanguageWithoutRedownloadingOrRebinding() = runBlocking {
        val ctx = context(bgm, nm)
        val calls = mutableListOf<String>()
        testHttpRoundTrip = { _, _, _, _ -> calls += bgm; bangumi("") }
        NextMoeCoverService.testHttpRoundTrip = { _, _ ->
            calls += nm
            HttpJsonResult(200, JSONObject().put("items", JSONArray().put(work())))
        }
        val downloads = mutableListOf<String>()
        CoverImageCache.testDownloadResult = { downloads += it; "file:///cover.jpg" }
        val result = CoverScraperService.scrapeLibraryCovers(ctx, listOf(game))
        assertEquals(listOf(bgm, nm), calls)
        assertEquals(listOf("https://example.org/12.jpg"), downloads)
        val updated = result.games.single()
        assertEquals("12", updated.bangumiId)
        assertNull(updated.nextmoeId)
        assertEquals(bgm, updated.titles.localized[JAPANESE]?.source)
        assertEquals(nm, updated.titles.localized[SIMPLIFIED]?.source)
        assertEquals(1, result.titleCount)
        assertEquals(1, result.updatedCount)
    }

    @Test fun firstEnabledTranslationWinsAndRefreshRespectsManualName() = runBlocking {
        val ctx = context(bgm, nm)
        var nmCalls = 0
        NextMoeCoverService.testHttpRoundTrip = { _, _ -> nmCalls++; HttpJsonResult(500, null) }
        testHttpRoundTrip = { _, _, _, _ -> bangumi("刮削名") }
        val edited = game.copy(titles = GameTitles(localized = mapOf(SIMPLIFIED to GameLocalizedTitle("old", "自定义"))))
        val refreshed = CoverScraperService.scrapeLibraryCovers(ctx, listOf(edited), ScrapeMode.REFRESH_TITLES).games.single()
        assertEquals(0, nmCalls)
        assertEquals("自定义", refreshed.titles.localized[SIMPLIFIED]?.value)
        assertEquals("刮削名", refreshed.titles.localized[SIMPLIFIED]?.scraped)
        assertEquals(refreshed.titles, mergeScrapedCover(refreshed, game, edited).titles)
        assertEquals(game.titles, mergeScrapedCover(game.copy(title = "Other"), game, refreshed).titles)
        assertEquals(refreshed.titles, mergeScrapedCover(game.copy(coverUri = "custom"), game, refreshed).titles)
    }

    @Test fun vndbPrefersOfficialAndSeparatesEnglishFromLatin() {
        val values = LocalizedTitleResolver.vndb(JSONArray("""[
            {"lang":"ja","title":"サノバウィッチ","latin":"Sanoba Witch"},
            {"lang":"en","title":"Sabbat of the Witch"},
            {"lang":"zh-Hant","title":"繁體"},
            {"lang":"zh-Hans","title":"旧名"},
            {"lang":"zh-Hans","title":"魔女的夜宴","official":true}]"""))
        assertEquals(5, values.size)
        assertEquals("魔女的夜宴", values[SIMPLIFIED])
        assertEquals("Sanoba Witch", values[LATIN])
        assertEquals("Sabbat of the Witch", values[ENGLISH])
        assertTrue(LocalizedTitleResolver.steam("月姫", SIMPLIFIED, "月姫").isEmpty())
    }

    @Test fun conflictingRefAndAmbiguousSearchCannotSupplyNames() = runBlocking {
        val ctx = context(nm)
        NextMoeCoverService.testHttpRoundTrip = { url, _ ->
            val hits = JSONArray()
            if (url.contains("q=")) hits.put(work().put("refs", JSONArray().put(
                JSONObject().put("source", "vndb").put("external_id", "v99"),
            )))
            HttpJsonResult(200, JSONObject().put("items", hits))
        }
        val bound = game.copy(vndbId = "v17")
        val result = CoverScraperService.scrapeLibraryCovers(ctx, listOf(bound), ScrapeMode.MISSING_TITLES)
        assertEquals(listOf(bound), result.games)
        val a = NextMoeCoverService.parseWork(work())
        val b = a.copy(id = "54", nextmoeId = "54")
        assertNull(LocalizedTitleResolver.match(game, listOf(a, b)))
        assertEquals(b, LocalizedTitleResolver.match(game.copy(nextmoeId = "54"), listOf(a, b)))
    }

    @Test fun selectedTitleAndCoverSurviveAnUnsuccessfulRefresh() = runBlocking {
        val ctx = context(bgm)
        val original = game.copy(coverUri = "custom", titles = GameTitles(
            language = ENGLISH, localized = mapOf(ENGLISH to GameLocalizedTitle("Old English")),
        ))
        var calls = 0
        testHttpRoundTrip = { _, _, _, _ -> calls++; HttpJsonResult(503, null) }
        val skipped = CoverScraperService.scrapeLibraryCovers(ctx, listOf(original), ScrapeMode.MISSING_TITLES)
        assertEquals(1, skipped.skippedCount)
        assertEquals(0, calls)
        val failed = CoverScraperService.scrapeLibraryCovers(ctx, listOf(original), ScrapeMode.REFRESH_TITLES)
        assertEquals(1, calls)
        assertEquals(1, failed.failedCount)
        assertEquals(original, failed.games.single())
    }

    @Test fun steamReadsLocalizedDetailsByMatchedAppIdAndNoImageForNameOnly() = runBlocking {
        val ctx = context(AppSettingsStore.COVER_SOURCE_STEAM)
        val urls = mutableListOf<String>()
        testHttpRoundTrip = { url, _, _, _ ->
            urls += url
            HttpJsonResult(200, if ("storesearch" in url) {
                JSONObject().put("items", JSONArray().put(JSONObject().put("id", 111).put("name", game.title)))
            } else JSONObject("""{"111":{"data":{"name":"魔女的夜宴"}}}"""))
        }
        val updated = CoverScraperService.scrapeLibraryCovers(ctx, listOf(game), ScrapeMode.MISSING_TITLES).games.single()
        assertEquals("魔女的夜宴", updated.titles.localized[SIMPLIFIED]?.value)
        assertEquals(2, urls.size)
        assertTrue(urls.last().contains("appids=111&l=schinese"))
        assertNull(updated.coverUri)
    }

    @Test fun hikariTranslationNeedsMoreThanHanCharacters() {
        val data = JSONObject("""{"origin_lang":"ja","origin_title":"サノバウィッチ","en_title":"Sabbat of the Witch","trans_title":"魔女的夜宴"}""")
        assertEquals(setOf(JAPANESE, ENGLISH, SIMPLIFIED), LocalizedTitleResolver.hikari(data).keys)
        assertNull(LocalizedTitleResolver.hikari(data.put("origin_title", "月姫"))[SIMPLIFIED])
    }
}
