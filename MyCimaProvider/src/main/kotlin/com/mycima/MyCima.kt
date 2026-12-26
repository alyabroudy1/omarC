package com.mycima

import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.provider.BaseProvider
import com.cloudstream.shared.service.CloudflareBlockedSearchException
import com.lagradost.api.Log
import com.lagradost.cloudstream3.*
import com.cloudstream.shared.parsing.ParserInterface
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import java.net.URLEncoder

class MyCima : BaseProvider() {
    override val baseDomain get() = "mycima.boo"
    override val providerName get() = "MyCima"
    override val githubConfigUrl get() = "https://raw.githubusercontent.com/alyabroudy1/omarC/main/configs/mycima.json"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime, TvType.AsianDrama)

    override val mainPage = mainPageOf(
        "/" to "احدث الاضافات",
        "/movies/" to "الافلام",
        "/series/" to "المسلسلات",
        "/category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d9%86%d9%85%d9%8a/" to "افلام انمي",
        "/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d9%86%d9%85%d9%8a/" to "مسلسلات انمي"
    )

    override fun getParser(): NewBaseParser = MyCimaParser()

    /**
     * MyCima's search is a POST form to /filtering/ (field "keywords"). The GET
     * /filtering/?keywords=... endpoint is blocked by Cloudflare, while the POST
     * returns the full result list (no pagination). If the first POST hits a CF
     * challenge, prime the session through getDocument() and retry once.
     */
    private suspend fun searchPost(query: String, page: Int, throwOnBlocked: Boolean, allowWebView: Boolean): List<SearchResponse> {
        if (page > 1) return emptyList()

        val searchUrl = "$mainUrl/filtering/"
        val form = mapOf("keywords" to query)
        var result = httpService.postDebug(searchUrl, form, referer = "$mainUrl/", rewriteDomain = true)
        if (result.isCloudflareBlocked || !result.success) {
            Log.d("MyCima", "Search POST blocked/failed (cf=${result.isCloudflareBlocked}, code=${result.responseCode}), priming session")
            if (allowWebView) {
                httpService.getDocument(mainUrl, rewriteDomain = true)
            } else {
                httpService.getDocumentNoFallback(mainUrl, rewriteDomain = true)
            }
            result = httpService.postDebug(searchUrl, form, referer = "$mainUrl/", rewriteDomain = true)
        }

        val blocked = result.isCloudflareBlocked ||
            result.responseCode == 403 || result.responseCode == 429 || result.responseCode == 503
        if (blocked) {
            if (throwOnBlocked) throw CloudflareBlockedSearchException(providerName, mainUrl)
            return emptyList()
        }

        val html = result.html
        if (!result.success || html.isNullOrBlank()) return emptyList()

        val doc = Jsoup.parse(html, result.finalUrl ?: mainUrl)
        val parser = getParser()
        val items = parser.parseSearch(doc)
        Log.d("MyCima", "Search POST parsed ${items.size} items for '$query'")

        return items.map { item ->
            newMovieSearchResponse(item.title, item.url, if (item.isMovie) TvType.Movie else TvType.TvSeries) {
                this.posterUrl = item.posterUrl
                this.posterHeaders = httpService.getImageHeadersForUrl(item.posterUrl)
            }
        }
    }

    override suspend fun searchNormal(query: String): List<SearchResponse> = searchNormal(query, 1).items

    override suspend fun searchNormal(query: String, page: Int): SearchResponseList {
        return try {
            httpService.ensureInitialized()
            newSearchResponseList(searchPost(query, page, throwOnBlocked = false, allowWebView = true), false)
        } catch (e: Exception) {
            Log.e("MyCima", "searchNormal error: ${e.message}")
            newSearchResponseList(emptyList(), false)
        }
    }

    override suspend fun searchLazy(query: String): List<SearchResponse> = searchLazy(query, 1).items

    override suspend fun searchLazy(query: String, page: Int): SearchResponseList {
        httpService.ensureInitialized()
        return try {
            newSearchResponseList(searchPost(query, page, throwOnBlocked = true, allowWebView = false), false)
        } catch (e: CloudflareBlockedSearchException) {
            throw e
        } catch (e: Exception) {
            Log.e("MyCima", "searchLazy error: ${e.message}")
            newSearchResponseList(emptyList(), false)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val response = super.getMainPage(page, request) ?: return null
        val newItems = response.items.map { homePageList ->
            val modifiedList = homePageList.list.map { item ->
                // MyCima URL structure now contains مسلسل for TV series and فيلم for movies
                val isSeries = item.url.contains("مسلسل") || item.url.contains("%d9%85%d8%b3%d9%84%d8%b3%d9%84", ignoreCase = true)
                
                if (isSeries && item is MovieSearchResponse) {
                    newTvSeriesSearchResponse(item.name, item.url, TvType.TvSeries) {
                        this.posterUrl = item.posterUrl
                        this.year = item.year
                        this.posterHeaders = item.posterHeaders
                    }
                } else if (!isSeries && item is TvSeriesSearchResponse) {
                    newMovieSearchResponse(item.name, item.url, TvType.Movie) {
                        this.posterUrl = item.posterUrl
                        this.year = item.year
                        this.posterHeaders = item.posterHeaders
                    }
                } else item
            }
            homePageList.copy(list = modifiedList)
        }
        return response.copy(items = newItems)
    }



    override suspend fun fetchExtraEpisodes(
        doc: org.jsoup.nodes.Document,
        url: String,
        data: ParserInterface.ParsedLoadData
    ): List<ParserInterface.ParsedEpisode> {
        val seasonsEl = doc.select(".SeasonsList ul li a")
        if (seasonsEl.isEmpty()) return data.episodes ?: emptyList()
        
        val postId = doc.selectFirst("input[name=post_id], meta[name=post_id]")?.attr("value")?.ifEmpty {
            doc.selectFirst("meta[name=post_id]")?.attr("content")
        }?.ifEmpty {
            doc.selectFirst("[data-postid]")?.attr("data-postid")
        } ?: Regex("""post_id\s*[:=]\s*['"]?(\d+)""").find(doc.html())?.groupValues?.get(1)

        if (postId == null) return data.episodes ?: emptyList()

        val episodes = mutableListOf<ParserInterface.ParsedEpisode>()
        seasonsEl.forEach { seasonAnchor ->
            val seasonLabel = seasonAnchor.text()
            val seasonNum = Regex("الموسم (\\d+)").find(seasonLabel)?.groupValues?.get(1)?.toIntOrNull() 
                            ?: Regex("(\\d+)").find(seasonLabel)?.groupValues?.get(1)?.toIntOrNull() 
                            ?: 1
                            
            val dataSeason = seasonAnchor.attr("data-season")
            if (dataSeason.isBlank()) return@forEach

            try {
                val ajaxUrl = "$mainUrl/wp-content/themes/mycima/Ajaxt/Single/Episodes.php"
                val seasonHtml = httpService.postText(ajaxUrl, mapOf("season" to dataSeason, "post_id" to postId), referer = url)
                
                if (seasonHtml != null) {
                    val seasonDoc = Jsoup.parse(seasonHtml)
                    seasonDoc.select("a").forEach { epEl ->
                        val epUrl = epEl.attr("href")
                        val epTitle = epEl.selectFirst("episodetitle")?.text()?.trim() ?: "Episode"
                        val epNum = Regex("الحلقة (\\d+)").find(epTitle)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                        
                        episodes.add(
                            ParserInterface.ParsedEpisode(
                                url = epUrl,
                                name = epTitle,
                                season = seasonNum,
                                episode = epNum
                            )
                        )
                    }
                }
            } catch (e: Exception) {}
        }
        
        return if (episodes.isNotEmpty()) episodes else (data.episodes ?: emptyList())
    }

}
