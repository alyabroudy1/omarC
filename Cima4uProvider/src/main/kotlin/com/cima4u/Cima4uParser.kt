package com.cima4u

import com.cloudstream.shared.parsing.CssSelector
import com.cloudstream.shared.parsing.EpisodeConfig
import com.cloudstream.shared.parsing.LoadPageConfig
import com.cloudstream.shared.parsing.MainPageConfig
import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.parsing.ParserInterface
import com.cloudstream.shared.parsing.WatchServerSelector
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Cima4u (cimaa4u.live) — custom Bootstrap theme.
 *
 * Verified live (2026-12-26):
 *  - Cards (category + search): a.show-card with href, img (title from img alt), img src poster.
 *  - Search: GET /search?s=<query>.
 *  - Film detail: h1.title, div.description, meta og:image, a[href*='release-year'] year,
 *    a[href*='/genre/'] genres, watch link a[href*='/watch/'].
 *  - Series page: a.epss season links (href contains /season/); season/episode pages list
 *    a.epss episode links (href contains /episode/).
 */
class Cima4uParser : NewBaseParser() {

    override val mainPageConfig = MainPageConfig(
        container = "a.show-card",
        title = CssSelector("img", "alt"),
        url = CssSelector("", "href"),
        poster = CssSelector("img", "src")
    )

    override val searchConfig = mainPageConfig

    override val loadPageConfig = LoadPageConfig(
        title = CssSelector("h1.title, h1", "text"),
        poster = CssSelector("meta[property='og:image']", "content"),
        plot = CssSelector("div.description", "text"),
        year = CssSelector("a[href*='release-year']", "text", regex = """(\d{4})"""),
        rating = CssSelector("", "text"),
        tags = CssSelector("a[href*='/genre/']", "text")
    )

    override val episodeConfig = EpisodeConfig(
        container = "a[href*='/episode/']",
        title = CssSelector("h3", "text"),
        url = CssSelector("", "href"),
        episode = CssSelector("h3", "text", regex = """(\d+)""")
    )

    override val watchServersSelectors = WatchServerSelector(
        url = CssSelector("", ""),
        id = CssSelector("", ""),
        title = CssSelector("", ""),
        iframe = CssSelector("", "")
    )

    override fun getSearchUrl(domain: String, query: String): String {
        return "$domain/search?s=$query"
    }

    override val supportsSearchPagination: Boolean
        get() = false

    override fun isSeries(title: String, url: String, element: Element?): Boolean {
        if (title.contains("فيلم") || title.contains("film", true) || title.contains("movie", true)) return false
        if (url.contains("/series/") || url.contains("/season/") || url.contains("/episode/")) return true
        if (element is Document) {
            if (element.select("a[href*='/season/']").isNotEmpty()) return true
            if (element.select("a[href*='/episode/']").isNotEmpty()) return true
        }
        if (title.contains("مسلسل") || title.contains("حلقة") || title.contains("موسم")) return true
        if (url.contains("%d9%85%d8%b3%d9%84%d8%b3%d9%84", ignoreCase = true)) return true
        return false
    }

    /**
     * Episode titles mix season ordinals and numbers ("... الحلقة 4 مترجمة"), so the
     * episode number is the LAST integer in the name.
     */
    override fun parseEpisodes(doc: Document, seasonNum: Int?): List<ParserInterface.ParsedEpisode> {
        return doc.select("a[href*='/episode/']").mapNotNull { el ->
            val href = el.attr("href")
            if (href.isBlank()) return@mapNotNull null
            val name = el.selectFirst("h3")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: el.text().trim().ifEmpty { "Episode" }
            val epNum = Regex("""(\d+)""").findAll(name).lastOrNull()?.value?.toIntOrNull() ?: 0
            ParserInterface.ParsedEpisode(
                url = href,
                name = name,
                season = seasonNum ?: 1,
                episode = epNum
            )
        }
    }

    override fun getPlayerPageUrl(doc: Document): String? {
        return doc.selectFirst("a[href*='/watch/']")?.attr("href")?.trim()?.takeIf { it.isNotBlank() }
    }

    /**
     * The watch page has no direct embed URLs — Cima4u.loadLinks implements the
     * AJAX resolve flow instead. Keep a defensive iframe scan for page-shape changes.
     */
    override fun extractWatchServersUrls(doc: Document): List<String> {
        return doc.select("iframe[src]").map { it.attr("src").trim() }
            .filter { it.startsWith("http") }
            .distinct()
    }
}
