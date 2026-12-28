package com.movizland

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
 * Movizland (movz.land) — WordPress "shahid" theme.
 *
 * Verified live (2026-12-26):
 *  - Category/archive cards: article.archive-card with data-title / data-url / data-image.
 *  - Search (GET /?s=): article.search-card with a href + img (title from img alt).
 *  - Detail: h1, meta og:image poster, .video-description plot, .video-play a -> "<detail>/watch/".
 *  - Watch page: .server-card[data-src] embeds (hgcloud, vidmoly, bysesukior, voe,
 *    abyssplayer, mp4plus, anafast, vidoba, uqload) + #videoPlayer iframe data-src.
 *  - Episode pages: .episodes-grid a.episode-card (aria-label "الحلقة N"),
 *    .mita-single-seasons-grid a[href*='/series/'] season links.
 */
class MovizlandParser : NewBaseParser() {

    override val mainPageConfig = MainPageConfig(
        container = "article.archive-card",
        title = CssSelector("", "data-title"),
        url = CssSelector("", "data-url, href"),
        poster = CssSelector("", "data-image")
    )

    override val searchConfig = MainPageConfig(
        container = "article.search-card",
        title = CssSelector("img", "alt"),
        url = CssSelector("a", "href"),
        poster = CssSelector("img", "src")
    )

    override val loadPageConfig = LoadPageConfig(
        title = CssSelector("h1", "text"),
        poster = CssSelector("meta[property='og:image']", "content"),
        plot = CssSelector("div.video-description", "text"),
        year = CssSelector("h1", "text", regex = """(\d{4})"""),
        rating = CssSelector("", "text"),
        tags = CssSelector("", "text")
    )

    override val episodeConfig = EpisodeConfig(
        container = ".episodes-grid a.episode-card",
        title = CssSelector("", "aria-label"),
        url = CssSelector("", "href"),
        episode = CssSelector("", "aria-label", regex = """(\d+)""")
    )

    override val watchServersSelectors = WatchServerSelector(
        url = CssSelector("", ""),
        id = CssSelector("", ""),
        title = CssSelector("", ""),
        iframe = CssSelector("", "")
    )

    override fun getSearchUrl(domain: String, query: String): String {
        return "$domain/?s=$query"
    }

    override fun isSeries(title: String, url: String, element: Element?): Boolean {
        if (title.contains("فيلم") || title.contains("film", true)) return false
        if (url.contains("/series/")) return true
        if (element is Document) {
            if (element.select(".episodes-grid a.episode-card").isNotEmpty()) return true
            if (element.select(".mita-single-seasons-grid a[href*='/series/']").isNotEmpty()) return true
        }
        if (title.contains("مسلسل") || title.contains("انمى") || title.contains("انمي") ||
            title.contains("حلقة") || title.contains("موسم")
        ) return true
        if (url.contains("%d9%85%d8%b3%d9%84%d8%b3%d9%84", ignoreCase = true)) return true
        return false
    }

    override fun parseEpisodes(doc: Document, seasonNum: Int?): List<ParserInterface.ParsedEpisode> {
        return doc.select(".episodes-grid a.episode-card").mapNotNull { el ->
            val href = el.attr("href")
            if (href.isBlank()) return@mapNotNull null
            val name = el.attr("aria-label").trim().ifEmpty { el.text().trim() }.ifEmpty { "Episode" }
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
        return doc.selectFirst(".video-play a[href]")?.attr("href")?.trim()
            ?.takeIf { it.startsWith("http") }
            ?.replace("//watch/", "/watch/")
    }

    override fun extractWatchServersUrls(doc: Document): List<String> {
        val urls = mutableListOf<String>()

        doc.select(".server-card[data-src]").forEach { card ->
            val src = card.attr("data-src").trim()
            if (src.startsWith("http")) urls.add(src)
        }

        doc.select("iframe[src], iframe[data-src]").forEach { iframe ->
            val src = iframe.attr("src").ifBlank { iframe.attr("data-src") }.trim()
            if (src.startsWith("http")) urls.add(src)
        }

        return urls.distinct()
    }
}
