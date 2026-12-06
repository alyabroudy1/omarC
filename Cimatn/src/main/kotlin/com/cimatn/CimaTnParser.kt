package com.cimatn

import com.cloudstream.shared.parsing.CssSelector
import com.cloudstream.shared.parsing.EpisodeConfig
import com.cloudstream.shared.parsing.LoadPageConfig
import com.cloudstream.shared.parsing.MainPageConfig
import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.parsing.ParserInterface
import com.cloudstream.shared.parsing.WatchServerSelector
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class CimaTnParser : NewBaseParser() {

    override fun getSearchUrl(domain: String, query: String): String {
        return "$domain/search?q=$query"
    }

    // Blogger search supports an index offset rather than a page number.
    override fun getSearchUrl(domain: String, query: String, page: Int): String {
        if (page <= 1) return getSearchUrl(domain, query)
        return "$domain/search?q=$query&max-results=10&start=${(page - 1) * 10}"
    }

    override val supportsSearchPagination: Boolean get() = true

    override fun hasNextSearchPage(document: Document?): Boolean {
        val next = document?.selectFirst("#blog-pager a.blog-pager-older-link, #btn-grad-more")
            ?.attr("href")
            ?.trim()
        return !next.isNullOrBlank() && next != "#"
    }

    // Current theme (2026): cards are `#holder > div.Small-Box > a.card`, with the
    // title repeated in `h3.title` and the year in `ul.liList`. The old `a.itempost`
    // selector still appears in old snapshots but no longer exists on the live site.
    override val mainPageConfig = MainPageConfig(
        container = "#holder div.Small-Box",
        title = CssSelector(query = "h3.title, a.card", attr = "text"),
        url = CssSelector(query = "a.card", attr = "href"),
        poster = CssSelector(query = "img", attr = "src")
    )

    override val searchConfig = MainPageConfig(
        container = "#holder div.Small-Box",
        title = CssSelector(query = "h3.title, a.card", attr = "text"),
        url = CssSelector(query = "a.card", attr = "href"),
        poster = CssSelector(query = "img", attr = "src")
    )

    override val loadPageConfig = LoadPageConfig(
        title = CssSelector(query = "h1.PostTitle", attr = "text"),
        poster = CssSelector(query = "#poster img", attr = "src"),
        plot = CssSelector(query = ".StoryArea, .SingleContent", attr = "text"),
        tags = CssSelector(query = ".RightTaxContent a", attr = "text"),
        year = CssSelector(query = ".RightTaxContent .fa-calendar", attr = "text", regex = "(\\d{4})"),
        seriesIndicator = CssSelector(query = "section.allepcont, section.allseasonss", attr = "text")
    )

    override val episodeConfig = EpisodeConfig(
        container = ".allepcont .row a, section.allepcont .row a",
        title = CssSelector(query = "h2", attr = "text"),
        url = CssSelector(query = "", attr = "href"),
        episode = CssSelector(query = "", attr = "text", regex = "(\\d+)")
    )

    override val watchServersSelectors = WatchServerSelector(
        url = CssSelector(query = "video source", attr = "src"),
        iframe = CssSelector(query = "iframe", attr = "src")
    )

    override fun isSeries(title: String, url: String, element: Element?): Boolean {
        // Titles are the most reliable signal in the current theme: movie posts start
        // with "فيلم" and series posts with "مسلسل" (or an episode title).
        if (title.contains("فيلم") || title.contains("film", ignoreCase = true) ||
            title.contains("movie", ignoreCase = true)
        ) return false
        if (title.contains("مسلسل") || title.contains("حلقة") || title.contains("موسم")) return true

        return url.contains("/series/") || url.contains("/مسلسل-") ||
                url.contains("serie-") || url.contains("-serie")
    }

    override fun getPlayerPageUrl(doc: Document): String? {
        return null
    }
}
