package com.qfilm

import com.cloudstream.shared.parsing.CssSelector
import com.cloudstream.shared.parsing.EpisodeConfig
import com.cloudstream.shared.parsing.LoadPageConfig
import com.cloudstream.shared.parsing.MainPageConfig
import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.parsing.ParserInterface
import com.cloudstream.shared.parsing.WatchServerSelector
import com.lagradost.cloudstream3.TvType
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class QfilmParser : NewBaseParser() {

    override fun getSearchUrl(domain: String, query: String): String {
        return "$domain/browse.php?q=$query"
    }

    override val mainPageConfig = MainPageConfig(
        container = "div.q-film-card",
        title = CssSelector("h3.q-film-title", "title, text"),
        url = CssSelector("a.qf-title-link", "href"),
        poster = CssSelector("img", "src, data-src")
    )

    private val filmsetConfig = MainPageConfig(
        container = "a.filmset-card",
        title = CssSelector("h2.poster-title", "text"),
        url = CssSelector("", "href"),
        poster = CssSelector("img", "src, data-src"),
        isMovie = { _, _, _ -> false }
    )

    override val searchConfig = mainPageConfig

    override fun parseMainPage(doc: Document): List<ParserInterface.ParsedItem> {
        val movies = parseItems(doc, mainPageConfig)
        if (movies.isNotEmpty()) return movies
        return parseItems(doc, filmsetConfig)
    }

    override fun parseSearch(doc: Document): List<ParserInterface.ParsedItem> {
        val movies = parseItems(doc, searchConfig)
        val sets = parseItems(doc, filmsetConfig)
        if (sets.isEmpty()) return movies
        if (movies.isEmpty()) return sets
        return movies + sets
    }

    override val loadPageConfig = LoadPageConfig(
        title = CssSelector("h1", "text"),
        poster = CssSelector("meta[property='og:image']", "content"),
        plot = CssSelector("section.qf-story p", "text"),
        rating = CssSelector("", "text"),
        tags = CssSelector(".qf-trail a", "text"),
        year = CssSelector("", "text")
    )

    override val episodeConfig = EpisodeConfig(
        container = "div.qf-film",
        title = CssSelector("a.qf-title-link", "title, text"),
        url = CssSelector("a.qf-title-link", "href"),
        episode = CssSelector(".qf-order bdi", "text"),
        poster = CssSelector("img", "src, data-src")
    )

    override val watchServersSelectors = WatchServerSelector(
        url = CssSelector("a[href*='server=']", "href"),
        id = CssSelector("", ""),
        title = CssSelector("a[href*='server='] bdi", "text"),
        iframe = CssSelector("#screen-player iframe, .room-width iframe, iframe[src]", "src")
    )

    override fun isSeries(title: String, url: String, element: Element?): Boolean {
        if (url.contains("/movieseries")) return true
        if (url.contains("/movie/")) return false
        if (title.contains("سلسلة")) return true
        if (element is Document && element.select("main div.qf-film").isNotEmpty()) return true
        return false
    }

    override fun isEpisode(title: String, url: String, element: Element?): Boolean = false

    override fun parseLoadPage(doc: Document, url: String): ParserInterface.ParsedLoadData? {
        val graph = parseLdGraph(doc)
        val series = url.contains("/movieseries") ||
            (!url.contains("/movie/") && doc.select("main div.qf-film").isNotEmpty())
        val movieLd = graph.firstOrNull { it.optString("@type") == "Movie" }
        val collectionLd = graph.firstOrNull { it.optString("@type") == "CollectionPage" }
        val primary = movieLd ?: collectionLd

        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: primary?.optString("name")?.takeIf { it.isNotBlank() }
            ?: doc.title()

        val poster = doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
            ?: movieLd?.optString("image")?.takeIf { it.isNotBlank() }
            ?: ""

        val plot = doc.selectFirst("section.qf-story p")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: movieLd?.optString("description")?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (!series) {
                doc.selectFirst("meta[name='description']")?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
            } else null

        val year = movieLd?.optString("dateCreated")
            ?.let { Regex("(\\d{4})").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: Regex("(19|20)\\d{2}").find(title)?.value?.toIntOrNull()

        val tags = buildList {
            val genres = movieLd?.optJSONArray("genre")
            if (genres != null) {
                for (i in 0 until genres.length()) {
                    genres.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
            if (isEmpty()) {
                for ((index, link) in doc.select(".qf-trail a").withIndex()) {
                    if (index == 0) continue
                    link.text().trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
        }.distinct()

        val type = if (series) TvType.TvSeries else TvType.Movie
        val episodes = if (series) super.parseEpisodes(doc, null) else emptyList()

        return ParserInterface.ParsedLoadData(
            title = title,
            url = url,
            posterUrl = poster,
            plot = plot,
            year = year,
            type = type,
            tags = tags,
            episodes = episodes
        )
    }

    override fun getPlayerPageUrl(doc: Document): String? {
        val href = doc.selectFirst("a.qf-action.qf-primary[href*='/watch/movie/']")?.attr("href")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("a[href*='/watch/movie/']")?.attr("href")?.takeIf { it.isNotBlank() }
        return resolveUrl(doc, href)
    }

    override fun extractWatchServersUrls(doc: Document): List<String> {
        val urls = mutableListOf<String>()

        resolveUrl(doc, doc.selectFirst("#screen-player iframe[src], .room-width iframe[src]")?.attr("src"))
            ?.let { urls.add(it) }

        for (template in doc.select("template")) {
            val templateDoc = Jsoup.parse(template.html())
            for (iframe in templateDoc.select("iframe[src]")) {
                resolveUrl(doc, iframe.attr("src"))?.let { urls.add(it) }
            }
        }

        if (urls.isEmpty()) {
            for (iframe in doc.select("iframe[src]")) {
                resolveUrl(doc, iframe.attr("src"))?.let { urls.add(it) }
            }
        }

        return urls.distinct()
    }

    private fun resolveUrl(doc: Document, raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("http://") || value.startsWith("https://")) return value
        if (value.startsWith("//")) return "https:$value"
        if (!value.startsWith("/")) return null

        val origin = try {
            val location = doc.location()
            if (location.startsWith("http")) {
                val uri = java.net.URI(location)
                "${uri.scheme}://${uri.rawAuthority}"
            } else {
                "https://a.qfilm.tv"
            }
        } catch (_: Exception) {
            "https://a.qfilm.tv"
        }
        return "$origin/${value.trimStart('/')}"
    }

    private fun parseLdGraph(doc: Document): List<JSONObject> {
        val result = mutableListOf<JSONObject>()
        for (script in doc.select("script[type='application/ld+json']")) {
            val raw = script.data().ifBlank { script.html() }.trim()
            if (raw.isEmpty()) continue
            try {
                val root = JSONObject(raw)
                val graph = root.optJSONArray("@graph")
                if (graph != null) {
                    for (i in 0 until graph.length()) {
                        graph.optJSONObject(i)?.let { result.add(it) }
                    }
                } else {
                    result.add(root)
                }
            } catch (_: Exception) {
            }
        }
        return result
    }
}
