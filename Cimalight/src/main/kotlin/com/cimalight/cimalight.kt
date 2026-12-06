package com.cimalight
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import com.cloudstream.shared.provider.BaseProvider
import com.cloudstream.shared.parsing.NewBaseParser
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class CimaLightProvider : BaseProvider() {

    override val providerName get() = "CimaLight"
    override val baseDomain get() = "e.cimalight.co"
    override val githubConfigUrl get() = ""
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override fun getParser(): NewBaseParser {
        return CimaLightParser()
    }

    override val userAgent = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Mobile Safari/537.36"

    override val mainPage = mainPageOf(
        "$mainUrl/" to "الرئيسية",
        "$mainUrl/movies.php" to "أحدث الأفلام",
        "$mainUrl/episodes.php" to "أحدث الحلقات",
        "$mainUrl/all-series.php" to "أحدث المسلسلات"
    )

    private suspend fun getDocOrSolve(url: String): Document? {
        // Use the shared HTTP/Cloudflare service instead of maintaining a second
        // CookieManager/solver stack. The old custom solver pinned the `Host` header
        // to r.cimalight.co even after the site moved to e.cimalight.co.
        return httpService.getDocument(url, rewriteDomain = true)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = getDocOrSolve(request.data) ?: return newHomePageResponse(emptyList())
        val homePageList = ArrayList<HomePageList>()
        val addedSectionNames = mutableSetOf<String>()

        val featured = document.select("ul[id*=pm-carousel_featured] > li, div.sSlide.feat li.block-post")
        if (featured.isNotEmpty()) {
            val items = featured.mapNotNull { it.toSearchResult() }
            if (items.isNotEmpty()) {
                homePageList.add(HomePageList("أعمال مميزة", items))
                addedSectionNames.add("أعمال مميزة")
            }
        }

        for (head in document.select("div.pm-section-head, h2.pm-section-title")) {
            val title = head.selectFirst("h2 a")?.text()?.trim()
                ?: head.selectFirst("h2")?.text()?.trim()
                ?: head.text().trim()

            if (title.isEmpty() || title.contains("جديد الموقع") || title.contains("أحدث الأفلام") || addedSectionNames.contains(title)) {
                continue
            }

            var parent = head.parent()
            var items = parent?.select("ul[class*='pm-ul-'] > li, div.block-series")?.mapNotNull { it.toSearchResult() }

            if (items.isNullOrEmpty() && parent != null) {
                parent = parent.parent()
                items = parent?.select("ul[class*='pm-ul-'] > li, div.block-series")?.mapNotNull { it.toSearchResult() }
            }

            if (!items.isNullOrEmpty()) {
                homePageList.add(HomePageList(title, items))
                addedSectionNames.add(title)
            }
        }

        if (!addedSectionNames.contains("مسلسلات مميزة")) {
            val sidebarSeries = document.select("div.block-series").mapNotNull { it.toSearchResult() }
            if (sidebarSeries.isNotEmpty()) {
                homePageList.add(HomePageList("مسلسلات مميزة", sidebarSeries))
            }
        }

        return newHomePageResponse(homePageList)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val linkElement = this.selectFirst("a:not(.pm-watch-later-add)") ?: return null
        val href = fixUrl(linkElement.attr("href"))

        val title = this.selectFirst("h3 a")?.text()?.trim()
            ?: this.selectFirst("div.title")?.text()?.trim()
            ?: linkElement.attr("title").trim()

        if (title.isEmpty() || href.contains("#")) return null

        val posterUrl = this.selectFirst("img")?.attr("src")
            ?: this.selectFirst("div[style*=background-image]")?.attr("style")?.substringAfter("url('")?.substringBefore("')")

        val isTvSeries = href.contains("/episode/") || href.contains("/series/") || title.contains("مسلسل") || this.selectFirst("span.ep, div.ribbon") != null

        return if (isTvSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = fixUrlNull(posterUrl)
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = fixUrlNull(posterUrl)
            }
        }
    }

    override suspend fun searchNormal(query: String): List<SearchResponse> {
        val url = "$mainUrl/search.php?keywords=$query"
        val document = getDocOrSolve(url) ?: return emptyList()
        return document.select("ul#pm-grid li").mapNotNull {
            it.toSearchResult()
        }
    }

    override suspend fun searchLazy(query: String): List<SearchResponse> {
        return searchNormal(query)
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = getDocOrSolve(url) ?: return null

        val title = document.selectFirst("h1[itemprop=name]")?.text()?.trim() ?: return null
        val poster = fixUrlNull(document.selectFirst("div.video-bibplayer-poster")?.attr("style")?.substringAfter("url(")?.substringBefore(")"))
        val description = document.selectFirst("div[itemprop=description] p")?.text()?.trim()
        val isTvSeries = document.select("div.SeasonsBox").isNotEmpty() || title.contains("مسلسل")

        if (isTvSeries) {
            val episodes = ArrayList<Episode>()
            val seasonElements = document.select("div.SeasonsEpisodesMain div.tabcontent")

            if (seasonElements.isNotEmpty()) {
                for (seasonElement in seasonElements) {
                    val seasonId = seasonElement.attr("id")
                    val seasonName = document.selectFirst("button[onclick*='$seasonId']")?.text()?.trim()
                    val seasonNum = seasonName?.filter { it.isDigit() }?.toIntOrNull() ?: 1

                    for (epElement in seasonElement.select("ul a")) {
                        val epHref = fixUrl(epElement.attr("href"))
                        val epName = epElement.text().trim()
                        val epNum = epName.filter { it.isDigit() }.toIntOrNull()

                        episodes.add(
                            newEpisode(epHref) {
                                this.name = epName
                                this.season = seasonNum
                                this.episode = epNum
                                this.posterUrl = poster
                            }
                        )
                    }
                }
            } else {
                episodes.add(newEpisode(url) {
                    this.name = "الحلقة المحددة"
                    this.posterUrl = poster
                })
            }

            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes.reversed()) {
                this.posterUrl = poster
                this.plot = description
            }
        } else {
            return newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = description
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val detailDoc = getDocOrSolve(data) ?: return false

        val candidates = linkedSetOf<String>()
        candidates += getParser().extractWatchServersUrls(detailDoc)

        // Melody sites keep a player URL in their inline pm_video_data object. It is
        // usually empty, but when present it is the most direct source.
        Regex("""embed_url\s*:\s*["']([^"']+)["']""")
            .find(detailDoc.html())
            ?.groupValues
            ?.getOrNull(1)
            ?.takeIf { it.startsWith("http") }
            ?.let { candidates += it }

        detailDoc.select("video[src], video source[src], iframe[src]").forEach { element ->
            val src = element.attr("abs:src").ifBlank { element.attr("src") }
            if (src.startsWith("http")) candidates += src
        }

        // `a.xtgo` is the play-button overlay on this theme, but on the current domain
        // it points at an ad network instead of a video. Never hand that to ExoPlayer.
        val videoUrls = candidates.filterNot { url ->
            listOf("elif.news", "wherewindsmeetgame.com", "doubleclick.net", "googlesyndication.com")
                .any { url.contains(it, ignoreCase = true) }
        }

        var found = false
        for (url in videoUrls) {
            if (loadExtractor(url, data, subtitleCallback, callback)) found = true
        }
        return found
    }
}
