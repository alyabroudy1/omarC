package com.fushaar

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
 * Fushaar (fushaar.autos) — WordPress "cima" theme.
 *
 * Verified live (2026-12-26):
 *  - Home / category / search cards: a wrapping img.cima-card, or article[aria-label="post"] > a.
 *    Title comes from img.cima-card alt, poster from img.cima-card src, url from the anchor href.
 *  - Home pagination: /page/N/. Category pagination: /category/<slug>/page/N/.
 *  - Search: GET /?s=<query> (page 1 only; /page/2/?s= returns 404).
 *  - Detail: title in main > article > ul:first-child img alt (with <title> fallback),
 *    poster in meta og:image, plot in ul#details li p, year in a[href*='release-year'].
 *  - Watch link: <detail-url>//watch/ (double slash; normalized to /watch/).
 *  - Watch page: ul#watch li[data-index] holds each server/embed URL directly; an iframe
 *    preview is also present.
 */
class FushaarParser : NewBaseParser() {

    override val mainPageConfig = MainPageConfig(
        container = "a:has(img.cima-card), article[aria-label='post'] > a",
        title = CssSelector("img.cima-card", "alt"),
        url = CssSelector("", "href"),
        poster = CssSelector("img.cima-card", "data-src, src")
    )

    override val searchConfig = mainPageConfig

    // The home page repeats the same cards across hero/top/new grids.
    override fun parseMainPage(doc: Document): List<ParserInterface.ParsedItem> {
        return super.parseMainPage(doc).distinctBy { it.url }
    }

    override fun parseSearch(doc: Document): List<ParserInterface.ParsedItem> {
        return super.parseSearch(doc).distinctBy { it.url }
    }

    override val loadPageConfig = LoadPageConfig(
        title = CssSelector("main > article > ul:first-child img", "alt"),
        poster = CssSelector("meta[property='og:image']", "content"),
        plot = CssSelector("ul#details li p", "text"),
        year = CssSelector("a[href*='release-year']", "text", regex = """(\d{4})"""),
        rating = CssSelector("", "text"),
        tags = CssSelector("main > article ul:first-child li a[href*='/category/']", "text")
    )

    override val episodeConfig = EpisodeConfig(
        container = "main a[href*='/episode/']",
        title = CssSelector("", "text"),
        url = CssSelector("", "href"),
        episode = CssSelector("", "text", regex = """(\d+)""")
    )

    override val watchServersSelectors = WatchServerSelector(
        url = CssSelector("ul#watch li[data-index]", "data-index"),
        id = CssSelector("", ""),
        title = CssSelector("", ""),
        iframe = CssSelector("ul#watch iframe[src], iframe[src]", "src")
    )

    override fun getSearchUrl(domain: String, query: String): String {
        return "$domain/?s=$query"
    }

    // Fushaar search has no working page 2 (/page/2/?s= returns a 404 page).
    override val supportsSearchPagination: Boolean
        get() = false

    override fun getSearchUrl(domain: String, query: String, page: Int): String {
        return getSearchUrl(domain, query)
    }

    override fun isSeries(title: String, url: String, element: Element?): Boolean {
        if (title.contains("فيلم") || title.contains("film", true) || title.contains("movie", true)) return false
        if (element is Document && element.select(episodeConfig.container).isNotEmpty()) return true
        if (url.contains("series") || url.contains("%d9%85%d8%b3%d9%84%d8%b3%d9%84", ignoreCase = true)) return true
        if (title.contains("مسلسل")) return true
        return false
    }

    override fun getPlayerPageUrl(doc: Document): String? {
        val href = doc.selectFirst("main > article a[href*='watch/'], a[href*='//watch/'], a[href*='/watch/']")
            ?.attr("href")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return href.replace("//watch/", "/watch/")
    }

    override fun extractWatchServersUrls(doc: Document): List<String> {
        val embedUrls = mutableListOf<String>()
        val downloadUrls = mutableListOf<String>()
        val voeDownloadRegex = Regex("""^(https?://(?:www\.)?voe\.[a-z0-9.-]+)/([A-Za-z0-9]+)/download/?$""", RegexOption.IGNORE_CASE)

        fun classifyAndAdd(raw: String) {
            val value = raw.trim()
            if (!value.startsWith("http://") && !value.startsWith("https://")) return

            // Fushaar frequently lists Voe only as `https://voe.sx/<id>/download` without a
            // separate `/e/<id>` entry; convert it to the canonical embed URL so VoeExtractor runs.
            voeDownloadRegex.matchEntire(value)?.let { m ->
                embedUrls.add("${m.groupValues[1]}/e/${m.groupValues[2]}")
                return
            }

            val lower = value.lowercase()
            val isDownloadPage = lower.endsWith("/download") ||
                lower.contains("/dl/") ||
                Regex("""https?://[^/]+/d/[a-z0-9]+""").matches(lower)
            if (isDownloadPage) {
                downloadUrls.add(value)
            } else {
                embedUrls.add(value)
            }
        }

        doc.select("ul#watch li[data-index]").forEach { li ->
            classifyAndAdd(li.attr("data-index"))
        }

        doc.select("ul#watch iframe[src], iframe[src]").forEach { iframe ->
            classifyAndAdd(iframe.attr("src"))
        }

        return (if (embedUrls.isNotEmpty()) embedUrls else downloadUrls).distinct()
    }
}
