package com.cloudstream.shared.extractors

import com.cloudstream.shared.service.ProviderHttpService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginExtractorArchitectureTest {

    @Test
    fun `matchIndices resolves in reverse registration priority and strips www`() {
        val mainUrls = listOf(
            "https://voe.sx",       // 0: shared base
            "https://ok.ru",        // 1: Odnoklassniki
            "https://voe.sx",       // 2: provider override registered later
            "sniff://"              // 3: sniffer custom scheme
        )

        // Reverse priority: index 2 before index 0
        assertEquals(listOf(2, 0), PluginExtractorRegistry.matchIndices(mainUrls, "https://www.voe.sx/e/abc123"))
        assertEquals(listOf(1), PluginExtractorRegistry.matchIndices(mainUrls, "https://www.ok.ru/videoembed/12345"))
        assertEquals(listOf(3), PluginExtractorRegistry.matchIndices(mainUrls, "sniff://aHR0cHM6Ly9leGFtcGxlLmNvbQ=="))
    }

    @Test
    fun `matchIndices enforces strict host boundaries and returns empty on unknown hosts`() {
        val mainUrls = listOf(
            "https://voe.sx",
            "https://mycima-my.com",
            "https://vidspeed.org:2096"
        )

        // Lookalike domains must NEVER match
        assertTrue(PluginExtractorRegistry.matchIndices(mainUrls, "https://voe.sxfake.com/e/abc").isEmpty())
        assertTrue(PluginExtractorRegistry.matchIndices(mainUrls, "https://mycima-my.com.evil.org/?edn_player=1").isEmpty())

        // Port-qualified mainUrl matches exact host:port
        assertEquals(listOf(2), PluginExtractorRegistry.matchIndices(mainUrls, "https://vidspeed.org:2096/embed-xyz.html"))

        // Unknown built-in host returns empty so BaseProvider falls back to CloudStream's global loadExtractor
        assertTrue(PluginExtractorRegistry.matchIndices(mainUrls, "https://dsvplay.com/e/9upb77k734cy").isEmpty())
    }

    @Test
    fun `sanitizeHeaderValue percent-encodes raw Unicode Referer without double-encoding existing percent escapes`() {
        val rawArabic = "https://cimaa4u.live/watch/فيلم-ghost-soldier-2026-مترجم"
        val sanitized = ProviderHttpService.sanitizeHeaderValue("Referer", rawArabic)
        assertEquals(
            "https://cimaa4u.live/watch/%D9%81%D9%8A%D9%84%D9%85-ghost-soldier-2026-%D9%85%D8%AA%D8%B1%D8%AC%D9%85",
            sanitized
        )

        // Already-encoded URLs must pass through byte-for-byte untouched (no %25D9 double-encoding)
        val secondPass = ProviderHttpService.sanitizeHeaderValue("Referer", sanitized)
        assertEquals(sanitized, secondPass)
    }
}
