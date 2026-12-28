package com.cloudstream.shared.provider

import com.lagradost.api.Log
import com.lagradost.cloudstream3.*
import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.parsing.ParserInterface
import org.jsoup.nodes.Document
import com.cloudstream.shared.service.CloudflareBlockedSearchException
import com.cloudstream.shared.service.LazySearchConfig
import com.cloudstream.shared.service.LazySearchConfig.LAZY_SEARCH_PREFIX
import com.cloudstream.shared.service.ProviderHttpService
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.cloudstream.shared.android.ActivityProvider
import com.cloudstream.shared.android.PluginContext
import com.cloudstream.shared.webview.VideoUrlClassifier
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

abstract class BaseProvider : MainAPI() {
    abstract val providerName: String
    abstract val baseDomain: String
    abstract val githubConfigUrl: String

    override var name: String = providerName
    override var mainUrl: String
        get() = httpService.mainUrl
        set(value) {}
    override var lang: String = "ar"
    override val hasMainPage: Boolean = true
    override val hasDownloadSupport: Boolean = true
    override val supportedTypes: Set<TvType> = setOf(TvType.TvSeries, TvType.Movie)

    /**
     * Indicates this provider supports lazy search (skip CF WebView during global search).
     * When true, SearchViewModel will try [searchLazy] first and show a "tap to search"
     * placeholder if CF is detected, instead of opening a WebView immediately.
     */
    open val supportsLazySearch: Boolean = true

    /**
     * Gate on search participation entirely. Providers that only make sense to browse
     * (e.g. live football streams keyed to today's fixtures) should set this to false —
     * both search entry points below return empty results immediately, before any network
     * call or lazy placeholder is considered.
     */
    open val supportsSearch: Boolean = true

    /** Custom User-Agent override (null = use system mobile UA) */
    open val userAgent: String? = null

    /**
     * Prefer IPv6 DNS resolution to bypass cgNAT blocks.
     * Only safe if the provider's STREAM CDN has AAAA records — see [ProviderConfig.preferIpv6].
     */
    open val preferIpv6: Boolean = false

    /**
     * Force IPv4 DNS resolution — for sites that mint IP-pinned stream tokens while their media
     * CDN is IPv4-only (see [ProviderConfig.preferIpv4]).
     */
    open val preferIpv4: Boolean = false

    /** Pagination URL format for main page (null = no pagination, e.g. "page/%d/") */
    open val paginationFormat: String? = null

    /**
     * HTTP timeout in ms for this provider, or null to keep CloudStream's client defaults (~10 s).
     *
     * Override only for a site that is genuinely slow: a higher ceiling also delays real failures.
     * See [ProviderConfig.requestTimeoutMs].
     */
    open val requestTimeoutMs: Long? = null

    protected abstract fun getParser(): NewBaseParser

    /**
     * Fingerprints of already-returned search pages, keyed by query. Used to stop paging
     * when a site ignores the page parameter and returns the same result set again.
     */
    private val searchPageFingerprints = ConcurrentHashMap<String, MutableMap<Int, String>>()


    protected val httpService by lazy {
        val context = PluginContext.context
            ?: throw RuntimeException("PluginContext not initialized. Call PluginContext.init(context) in your Plugin.load() before registerMainAPI().")

        val service = ProviderHttpService.create(
            context = context,
            config = ProviderConfig(
                name = name,
                fallbackDomain = baseDomain,
                githubConfigUrl = githubConfigUrl,
                syncWorkerUrl = getSyncWorkerUrl(),
                skipHeadless = true,
                userAgent = userAgent,
                preferIpv6 = preferIpv6,
                preferIpv4 = preferIpv4,
                requestTimeoutMs = requestTimeoutMs,
            ),
            parser = getParser(),
            activityProvider = { ActivityProvider.currentActivity }
        )

        ProviderHttpServiceHolder.initialize(service)

        service
    }

    open fun getSyncWorkerUrl(): String = "https://omarstreamcloud.alyabroudy1.workers.dev"

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val methodTag = "$providerName.getMainPage"
        Log.i(methodTag, "START page=$page, data=${request.data}, name=${request.name}")

        try {
            httpService.ensureInitialized()
            
            val items = mutableListOf<HomePageList>()
            
            val urlPath = request.data
            val sectionName = request.name
            Log.d(methodTag, "Fetching category: '$sectionName' -> '$urlPath'")
            
            val fullUrl = if (urlPath.startsWith("http")) urlPath else "$mainUrl$urlPath"
            val fmt = paginationFormat
            val pageUrl = if (page > 1 && fmt != null) "${fullUrl}${fmt.format(page)}" else fullUrl
            Log.d(methodTag, "Fetching URL: $pageUrl")
            
            val doc = httpService.getDocument(pageUrl, checkDomainChange = true, rewriteDomain = true)
            
            if (doc != null) {
                Log.d(methodTag, "Document fetched successfully. Parsing...")
                val parsedItems = getParser().parseMainPage(doc)
                Log.d(methodTag, "Parsed ${parsedItems.size} items for '$sectionName'")
                
                if (parsedItems.isNotEmpty()) {
                    httpService.authorizeCatalogUrls(parsedItems.map { it.url })
                     val searchResponses = parsedItems.map { item ->
                        val type = if (item.isMovie) TvType.Movie else TvType.TvSeries
                        newMovieSearchResponse(item.title, item.url, type) {
                            this.posterUrl = item.posterUrl
                            this.posterHeaders = httpService.getImageHeadersForUrl(item.posterUrl)
                            
                        }
                    }
                    Log.d(methodTag, "Mapped ${searchResponses.size} items to SearchResponse")
                    items.add(HomePageList(sectionName, searchResponses))
                } else {
                    Log.w(methodTag, "No items found for category '$sectionName'")
                }
            } else {
                Log.e(methodTag, "Failed to fetch document for '$pageUrl'")
            }

            Log.i(methodTag, "END. Returning ${items.size} sections.")
            return newHomePageResponse(items)

        } catch (e: Exception) {
            Log.e(methodTag, "Error in getMainPage: ${e.message}")
            e.printStackTrace()
            return null
        }
    }

    /** Legacy pageless entry point — delegates to the paged overload at page 1. */
    open suspend fun searchNormal(query: String): List<SearchResponse> = searchNormal(query, 1).items

    open suspend fun searchNormal(query: String, page: Int): SearchResponseList {
        val methodTag = "$providerName.searchNormal"
        try {
            httpService.ensureInitialized()
            val encoded = java.net.URLEncoder.encode(query, "UTF-8")
            val parser = getParser()
            val url = parser.getSearchUrl(mainUrl, encoded, page)
            Log.d(methodTag, "Fetching search URL (page=$page): $url")

            val doc = httpService.getDocument(url, checkDomainChange = true, rewriteDomain = true)
            if (doc == null) {
                Log.e(methodTag, "Failed to fetch search document")
                return newSearchResponseList(emptyList(), false)
            }

            val items = parser.parseSearch(doc)
            Log.d(methodTag, "Parsed ${items.size} search items")
            // hasNextSearchPage may return null ("no opinion"); fall back to paging until an
            // empty page (mirrors getMainPage's behavior). Only applies when the parser returned
            // null — an explicit false from the parser is never overridden by the fallback.
            // Repetition/redirect guards keep sites that ignore the page parameter from paging
            // forever (or from treating a homepage redirect as page N).
            val repeatedPage = isRepeatedSearchPage(query, page, items)
            val redirectedAway = searchRedirectedAway(url, doc, page)
            val hasNext = if (repeatedPage || redirectedAway) {
                Log.d(methodTag, "Stopping search paging (page=$page, repeated=$repeatedPage, redirected=$redirectedAway)")
                false
            } else {
                parser.hasNextSearchPage(doc)
                    ?: (supportsPagedSearch(parser, encoded) && items.isNotEmpty())
            }

            val results = items.map { item ->
                newMovieSearchResponse(item.title, item.url, if (item.isMovie) TvType.Movie else TvType.TvSeries) {
                    this.posterUrl = item.posterUrl
                    this.posterHeaders = httpService.getImageHeadersForUrl(item.posterUrl)
                }
            }
            return newSearchResponseList(results, hasNext)
        } catch (e: Exception) {
            Log.e(methodTag, "Error in searchNormal: ${e.message}")
            e.printStackTrace()
            return newSearchResponseList(emptyList(), false)
        }
    }

    /**
     * A parser can opt into paging explicitly via [ParserInterface.supportsSearchPagination],
     * or implicitly by returning a different URL for page 2 (e.g. the automatic WordPress
     * `/page/N/?s=` shape).
     */
    private fun supportsPagedSearch(parser: ParserInterface, encodedQuery: String): Boolean {
        if (parser.supportsSearchPagination) return true
        return parser.getSearchUrl(mainUrl, encodedQuery, 2) !=
            parser.getSearchUrl(mainUrl, encodedQuery, 1)
    }

    /**
     * Record this page's result fingerprint. Returns true when an earlier page in the
     * same query already had exactly the same URLs (the site ignored the page parameter).
     */
    private fun isRepeatedSearchPage(
        query: String,
        page: Int,
        items: List<ParserInterface.ParsedItem>
    ): Boolean {
        val fingerprint = items.joinToString("\u001F") { it.url }
        synchronized(searchPageFingerprints) {
            val pages = searchPageFingerprints.getOrPut(query) { mutableMapOf() }
            if (page <= 1) {
                pages.clear()
                pages[1] = fingerprint
                return false
            }
            val repeated = pages.values.any { it == fingerprint }
            pages[page] = fingerprint
            if (pages.size > 12) {
                pages.keys.minOrNull()?.let { pages.remove(it) }
            }
            return repeated
        }
    }

    /**
     * A page past the first one that lost its query string and landed on a different path
     * (usually the homepage after "page N doesn't exist") must not keep the chain alive.
     */
    private fun searchRedirectedAway(requestedUrl: String, doc: Document, page: Int): Boolean {
        if (page <= 1) return false
        val actual = doc.location()
        if (actual.isBlank()) return false
        val requestedQuery = requestedUrl.substringAfter('?', "")
        val actualQuery = actual.substringAfter('?', "")
        if (requestedQuery.isBlank() || actualQuery.isNotBlank()) return false
        return requestedUrl.substringBefore('?').trimEnd('/') !=
            actual.substringBefore('?').trimEnd('/')
    }

    /** Legacy pageless entry point — delegates to the paged overload at page 1. */
    override suspend fun search(query: String): List<SearchResponse> = search(query, 1).items

    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (!supportsSearch) return newSearchResponseList(emptyList(), false)

        val bypassLazy = query.startsWith("LAZY_BYPASS:")
        val realQuery = if (bypassLazy) query.removePrefix("LAZY_BYPASS:") else query

        val methodTag = "$providerName.search"
        Log.i(methodTag, "START query='$realQuery', page=$page, bypassLazy=$bypassLazy")

        // ── Lazy search path: only for page 1 — if the app supports it AND this provider opts in ──
        if (!bypassLazy && page <= 1 && supportsLazySearch && LazySearchConfig.appSupportsLazySearch) {
            try {
                val results = searchLazy(realQuery, page)
                Log.d(methodTag, "Lazy search succeeded with ${results.items.size} items")
                return results
            } catch (e: CloudflareBlockedSearchException) {
                // App supports lazy search → return a placeholder instead of opening WebView.
                // Interim stagger: real, non-blocked providers' results arrive first in the app's
                // arrival-ordered row list (app-side partitioning is the durable fix — see plan).
                Log.i(methodTag, "CF blocked — returning lazy placeholder for '$name'")
                delay(LazySearchConfig.PLACEHOLDER_DELAY_MS)
                val placeholderType = supportedTypes.firstOrNull() ?: TvType.Movie
                return newSearchResponseList(
                    listOf(
                        newMovieSearchResponse(
                            "🔍 $name",  // 🔍 ProviderName
                            "${LAZY_SEARCH_PREFIX}$name",
                            placeholderType
                        ) {
                            this.posterUrl = "https://raw.githubusercontent.com/alyabroudy1/omarC/main/assets/lazy_search_poster.png"
                        }
                    ),
                    false
                )
            } catch (e: Exception) {
                Log.e(methodTag, "Lazy search failed (non-CF): ${e.message}")
                // Fall through to normal search
            }
        }

        // ── Normal search path: full CF WebView fallback (old app, lazy failed, or page > 1) ──
        return searchNormal(realQuery, page)
    }

    /**
     * Lazy search: attempts HTTP search WITHOUT Cloudflare WebView fallback.
     * If CF blocks the request, throws [CloudflareBlockedSearchException]
     * so the caller (SearchViewModel) can show a placeholder instead.
     *
     * The full [search] method (with CF solve) is called later if the user taps the placeholder.
     */
    open suspend fun searchLazy(query: String): List<SearchResponse> = searchLazy(query, 1).items

    open suspend fun searchLazy(query: String, page: Int): SearchResponseList {
        val methodTag = "$providerName.searchLazy"
        Log.i(methodTag, "START query='$query', page=$page")

        httpService.ensureInitialized()
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val parser = getParser()
        val url = parser.getSearchUrl(mainUrl, encoded, page)
        Log.d(methodTag, "Fetching search URL (no CF fallback): $url")

        // This throws CloudflareBlockedSearchException if CF is detected
        val doc = httpService.getDocumentNoFallback(url, checkDomainChange = true, rewriteDomain = true)
        if (doc == null) {
            Log.e(methodTag, "Failed to fetch search document (no CF)")
            return newSearchResponseList(emptyList(), false)
        }

        val items = parser.parseSearch(doc)
        Log.d(methodTag, "Parsed ${items.size} search items")
        // hasNextSearchPage may return null ("no opinion"); fall back to paging until an
        // empty page (mirrors getMainPage's behavior). Only applies when the parser returned
        // null — an explicit false from the parser is never overridden by the fallback.
        val repeatedPage = isRepeatedSearchPage(query, page, items)
        val redirectedAway = searchRedirectedAway(url, doc, page)
        val hasNext = if (repeatedPage || redirectedAway) {
            Log.d(methodTag, "Stopping search paging (page=$page, repeated=$repeatedPage, redirected=$redirectedAway)")
            false
        } else {
            parser.hasNextSearchPage(doc)
                ?: (supportsPagedSearch(parser, encoded) && items.isNotEmpty())
        }

        val results = items.map { item ->
            newMovieSearchResponse(item.title, item.url, if (item.isMovie) TvType.Movie else TvType.TvSeries) {
                this.posterUrl = item.posterUrl
                this.posterHeaders = httpService.getImageHeaders()
            }
        }
        return newSearchResponseList(results, hasNext)
    }

    /**
     * Hook for providers that need to fetch extra episodes (e.g., AJAX season loading).
     * Called during load() for series. Override to add episodes from other seasons.
     */
    open suspend fun fetchExtraEpisodes(
        doc: Document, url: String, data: ParserInterface.ParsedLoadData
    ): List<ParserInterface.ParsedEpisode> = data.episodes ?: emptyList()

    /**
     * Hook for providers to customize season display names.
     * Default: "Season N". Override for localized names.
     */
    open fun getSeasonName(seasonNum: Int): String = "Season $seasonNum"

    /**
     * Hook for providers that need to resolve server URLs before extraction.
     * Called for each URL in the loadLinks loop. Override to handle virtual URLs
     * (e.g., lazy AJAX resolution). Return null to skip the URL.
     */
    open suspend fun resolveServerUrl(url: String, referer: String): String? {
        if (url.contains("govid.live/play/")) {
            try {
                val resp = app.get(url, referer = referer).text
                val doc = org.jsoup.Jsoup.parse(resp, url)
                for (iframe in doc.select("iframe[src], iframe[data-src]")) {
                    val src = iframe.attr("abs:src").ifBlank { iframe.attr("abs:data-src") }
                        .ifBlank { iframe.attr("src") }.ifBlank { iframe.attr("data-src") }.trim()
                    if (src.isBlank()) continue
                    val lower = src.lowercase()
                    if (lower.contains("about:blank") || lower.contains("mycima.help") || lower.contains("help") || lower.contains("advert")) continue
                    if (src.startsWith("http://") || src.startsWith("https://")) {
                        Log.d("BaseProvider", "Resolved govid.live/play/ landing to embed: $src")
                        return src
                    }
                }
            } catch (e: Exception) {
                Log.w("BaseProvider", "Failed to resolve govid landing: ${e.message}")
            }
        }
        return url
    }

    /**
     * Expand one server URL into zero or more concrete player/embed URLs.
     *
     * Most providers only need the single-URL [resolveServerUrl] hook. This variant exists
     * for players that fan out into several mirrors (e.g. MegaMax/Inertia iframes). Keeping
     * the expansion here means BaseProvider can still run every resolved mirror through the
     * normal extractor/sniffer phases.
     */
    open suspend fun resolveServerUrls(url: String, referer: String): List<String> {
        val resolved = resolveServerUrl(url, referer)
        return if (resolved.isNullOrBlank()) emptyList() else listOf(resolved)
    }

    override suspend fun load(url: String): LoadResponse? {
        val methodTag = "$providerName.load"
        Log.i(methodTag, "START url='$url'")
        
        try {
            httpService.ensureInitialized()
            
            // Check if URL domain differs from main domain (subdomain case)
            // e.g., mainUrl=https://laroza.cfd/ but url=https://qq.laroza.cfd/vid-...
            
            val doc = httpService.getDocument(url, rewriteDomain = true)
            if (doc == null) {
                Log.e(methodTag, "Failed to fetch load document")
                return null
            }

            var actualDoc = doc
            var actualUrl = url
            
            // Check for Meta-Refresh Redirect (Client-side redirect)
            val metaResolved = resolveMetaRefresh(actualDoc, actualUrl, methodTag)
            actualDoc = metaResolved.first
            actualUrl = metaResolved.second
            
            var data = getParser().parseLoadPageData(actualDoc, actualUrl)
            
            if (data == null) {
                Log.e(methodTag, "Failed to parse load data")
                return null
            }
            
            // Refactored Fallback: Swap entire 'data' context if this is an episode pointing to a parent series
            data = resolveParentSeries(data, methodTag)
            
            // Fetch extra episodes via provider hook (e.g., AJAX seasons)
            val allEpisodes = fetchExtraEpisodes(actualDoc, actualUrl, data)
                .distinctBy { "${it.season}:${it.episode}" }
                .sortedWith(compareBy({ it.season }, { it.episode }))
            httpService.authorizeCatalogUrls(
                buildList {
                    add(data.url)
                    data.watchUrl?.let { add(it) }
                    allEpisodes.forEach { add(it.url) }
                }
            )
            
            // Ultimate Fallback: If it's a series but we have 0 episodes, treat as a Movie to show the Play button
            val finalType = if (data.type == TvType.TvSeries && allEpisodes.isEmpty()) {
                Log.d(methodTag, "Fallback: Series has 0 episodes, treating as Movie to ensure playability.")
                TvType.Movie
            } else {
                data.type
            }

            Log.d(methodTag, "Parsed load data: title='${data.title}', type=$finalType, episodes=${allEpisodes.size}")
            
            return if (finalType == TvType.Movie) {
                val movieDataUrl = data.watchUrl ?: data.url
                newMovieLoadResponse(data.title, data.url, TvType.Movie, movieDataUrl) {
                    this.posterUrl = data.posterUrl
                    this.posterHeaders = httpService.getImageHeadersForUrl(data.posterUrl)
                    this.plot = data.plot
                    this.tags = data.tags
                    this.year = data.year
                }
            } else {
                val episodeList = allEpisodes.map { ep ->
                    newEpisode(ep.url) {
                        this.name = ep.name
                        this.season = ep.season
                        this.episode = ep.episode
                    }
                }
                
                val seasonNames = episodeList.mapNotNull { it.season }.distinct().sorted()
                    .map { SeasonData(it, getSeasonName(it)) }
                
                newTvSeriesLoadResponse(data.title, data.url, TvType.TvSeries, episodeList) {
                    this.posterUrl = data.posterUrl
                    this.posterHeaders = httpService.getImageHeadersForUrl(data.posterUrl)
                    this.plot = data.plot
                    this.tags = data.tags
                    this.year = data.year
                    if (seasonNames.isNotEmpty()) this.seasonNames = seasonNames
                }
            }
        } catch (e: Exception) {
            Log.e(methodTag, "Error in load: ${e.message}")
            e.printStackTrace()
            return null
        }
    }

    private fun handleDomainDifference(url: String, methodTag: String) {
        try {
            val urlDomain = java.net.URL(url).host
            val mainDomain = java.net.URL(mainUrl).host

            if (urlDomain != mainDomain) {
                Log.d(
                    methodTag,
                    "Detected different domain in load URL: urlDomain=$urlDomain, mainDomain=$mainDomain"
                )

                // Check if related and add as alias
                if (com.cloudstream.shared.session.SessionProvider.areDomainsRelated(
                        urlDomain,
                        mainDomain
                    )
                ) {
                    com.cloudstream.shared.session.SessionProvider.addDomainAlias(urlDomain)
                    val baseDomain =
                        com.cloudstream.shared.session.SessionProvider.extractBaseDomain(urlDomain)
                    Log.i(
                        methodTag,
                        "Added domain alias for load URL domain: alias=$urlDomain, baseDomain=$baseDomain"
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(methodTag, "Failed to parse URL domains for alias check: ${e.message}")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val methodTag = "$providerName.loadLinks"
        Log.i(methodTag, "START data='$data'")
        
        try {
            httpService.ensureInitialized()
            
            // Step 1: Fetch detail page.
            // load() just fetched this same URL to build the page the user tapped play on, so reuse
            // it rather than paying a second round trip (and, on TLS-blocked domains, a second
            // Chrome-TLS WebView fetch). Bounded to seconds — see ProviderHttpService.CachedPage.
            val detailDoc = httpService.getDocument(data, rewriteDomain = true, allowCached = true)
            if (detailDoc == null) {
                Log.e(methodTag, "Failed to fetch loadLinks document")
                return false
            }
            
            // Step 2: Ask parser for watch page URL or a POST form to submit.
            val watchPageUrl = getParser().getPlayerPageUrl(detailDoc)
            val watchPostData = getParser().getPlayerPagePostData(detailDoc)

            // Step 3: If the site uses a POST watch form, submit it; otherwise follow
            // the watch link; otherwise use the detail page as-is.
            var actualWatchUrl: String? = null
            val targetDoc = if (!watchPostData.isNullOrEmpty()) {
                actualWatchUrl = data
                Log.d(methodTag, "Submitting watch form at $data ($watchPostData)")
                httpService.post(
                    data,
                    watchPostData,
                    referer = data,
                    rewriteDomain = true
                ) ?: detailDoc
            } else if (!watchPageUrl.isNullOrBlank()) {
                actualWatchUrl = if (watchPageUrl.startsWith("http")) {
                    watchPageUrl
                } else {
                    "$mainUrl/$watchPageUrl".replace("//", "/").replace("https:/", "https://")
                }
                Log.d(methodTag, "Following watch page: $actualWatchUrl")
                httpService.getDocument(actualWatchUrl, rewriteDomain = true) ?: detailDoc
            } else {
                Log.d(methodTag, "No watch page found, using detail page")
                detailDoc
            }
            
            // Step 4: Extract player URLs and server selectors from the target page
            val urls = getParser().extractWatchServersUrls(targetDoc)
            Log.d(methodTag, "Extracted ${urls.size} player URLs")
            
            if (urls.isEmpty()) {
                Log.w(methodTag, "No player URLs found")
                // Keep the page the parser rejected. "0 servers" has two very different causes —
                // stale selectors, or the fetch landing on something that is not the watch page at all
                // (an interstitial, a cookie wall, the detail page) — and they are indistinguishable
                // from the log alone. ArabSeed hit this on 2026-07-30 with a successful 71 ms fetch and
                // `servers=0, qualities=0`, and there was no way to tell which.
                try {
                    val html = targetDoc.html()
                    val ctx = ActivityProvider.currentActivity
                    if (ctx != null) {
                        val dir = ctx.externalCacheDir ?: ctx.cacheDir
                        dir.mkdirs()
                        val file = java.io.File(dir, "noservers_${providerName}.html")
                        file.writeText(html)
                        Log.w(methodTag, "📄 NO-SERVERS DUMP: ${file.absolutePath} " +
                            "(${html.length} chars, from ${targetDoc.location()})")
                    }
                } catch (e: Exception) {
                    Log.w(methodTag, "No-servers dump failed: ${e.message}")
                }
                return false
            }
            
            // Step 5: Extract server selectors from parser (provider-specific)
            val serverSelectors = getParser().buildServerSelectors(targetDoc, urls)
            val selectorCount = serverSelectors.count { it != null }
            Log.d(methodTag, "Extracted $selectorCount/${serverSelectors.size} server selectors from parser")
            
            // Build referer from watch page domain
            val watchUrlForReferer = actualWatchUrl ?: data
            val referer = try {
                val uri = java.net.URI(watchUrlForReferer)
                "${uri.scheme}://${uri.host}/"
            } catch (e: Exception) {
                "https://$baseDomain/"
            }
            
            Log.d(methodTag, "Using referer: $referer")
            
            // ========================================
            // PHASE 1: Resolve ALL lazy URLs in parallel (AJAX, fast)
            // ========================================
            Log.i(methodTag, "PHASE 1: Resolving ${urls.size} URLs in parallel...")
            
            // Triple: (originalUrl, resolvedUrl, index). One server can expand into
            // several URLs (e.g. a MegaMax iframe with multiple mirrors); they all keep
            // the original index so the matching server selector still applies.
            val resolvedServers: List<Triple<String, String, Int>> = coroutineScope {
                urls.mapIndexed { index, url ->
                    async {
                        try {
                            val resolvedList = resolveServerUrls(url, referer)
                                .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                                .distinct()
                            if (resolvedList.isEmpty()) {
                                Log.d(methodTag, "PHASE 1: resolveServerUrls returned empty [$index], skipping: $url")
                            } else {
                                resolvedList.forEach { resolved ->
                                    if (resolved != url) {
                                        Log.d(methodTag, "PHASE 1: Resolved [$index]: $url -> ${resolved.take(80)}")
                                    }
                                }
                            }
                            resolvedList.map { resolved -> Triple(url, resolved, index) }
                        } catch (e: Exception) {
                            Log.w(methodTag, "PHASE 1: Exception resolving [$index]: ${e.message}")
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }
            
            Log.i(methodTag, "PHASE 1 complete: ${resolvedServers.size}/${urls.size} URLs resolved")
            
            if (resolvedServers.isEmpty()) {
                Log.w(methodTag, "PHASE 1: No URLs could be resolved")
                return false
            }
            
            // ========================================
            // PHASE 2: Run extractors on ALL resolved URLs in parallel, streaming results as they arrive.
            // Once the first playable link arrives, wait a short 1.5s grace window for additional
            // quality/mirror links, then cancel slow/dead straggler hosts instead of stalling 8s.
            // ========================================
            Log.i(methodTag, "PHASE 2: Trying standard extractors on ${resolvedServers.size} URLs in parallel...")

            val anyLinksFound = java.util.concurrent.atomic.AtomicBoolean(false)
            val phase2Scope = kotlinx.coroutines.CompletableDeferred<Unit>()
            try {
                coroutineScope {
                    val jobs = resolvedServers.map { (_, resolvedUrl, serverIndex) ->
                        launch {
                            try {
                                val links = collectExtractorLinks(resolvedUrl, referer, subtitleCallback, timeoutMs = 8000L)
                                if (links.isNotEmpty()) {
                                    Log.i(methodTag, "PHASE 2: Extractor found ${links.size} links for [$serverIndex]: ${resolvedUrl.take(60)}")
                                    if (anyLinksFound.compareAndSet(false, true)) {
                                        phase2Scope.complete(Unit)
                                    }
                                }
                                links.forEach { link ->
                                    Log.d(methodTag, "PHASE 2: Delivering link: ${link.name} | ${link.url.take(80)}")
                                    callback(link)
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(methodTag, "PHASE 2: Exception for [$serverIndex]: ${e.message}")
                            }
                        }
                    }
                    // Wait until either all jobs finish OR first link + 1.5s grace window elapses
                    val graceWatcher = launch {
                        phase2Scope.await()
                        delay(1_500L)
                        val alive = jobs.count { it.isActive }
                        if (alive > 0) {
                            Log.i(methodTag, "PHASE 2: Cancelling $alive slow straggler extractor(s) after 1.5s grace window")
                            jobs.forEach { if (it.isActive) it.cancel() }
                        }
                    }
                    jobs.forEach { it.join() }
                    graceWatcher.cancel()
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (!anyLinksFound.get()) throw kotlinx.coroutines.CancellationException("Outer cancelled")
            }
            
            if (anyLinksFound.get()) {
                Log.i(methodTag, "PHASE 2 complete: Links delivered incrementally as extractors completed")
                return true
            }
            
            Log.w(methodTag, "PHASE 2: No standard extractors succeeded for any URL")
            
            // ========================================
            // PHASE 4: Sniffer fallback — try servers one-by-one until one works
            // ========================================
            Log.i(methodTag, "PHASE 4: Sniffer fallback — trying ${resolvedServers.size} servers sequentially...")
            
            for ((attempt, server) in resolvedServers.withIndex()) {
                val (_, resolvedUrl, serverIndex) = server
                // Stop rather than racing through the rest once the outer budget is gone. Every
                // sniff after cancellation returns instantly, so the loop used to "try" the
                // remaining servers in the same millisecond and log a timeout for each — noise that
                // hides the real problem, which is always an earlier server having eaten the budget.
                if (!currentCoroutineContext().isActive) {
                    Log.w(methodTag, "PHASE 4: outer budget expired after $attempt server(s) — " +
                        "abandoning the remaining ${resolvedServers.size - attempt} instead of " +
                        "pretending to try them")
                    break
                }
                val selector = serverSelectors.getOrNull(serverIndex)
                if (selector != null) {
                    Log.d(methodTag, "PHASE 4: Using selector for sniffer: ${selector.query}")
                }
                
                Log.d(methodTag, "PHASE 4: Sniffing [$serverIndex]: ${resolvedUrl.take(80)}")
                
                val snifferResult = awaitSnifferResult(
                    resolvedUrl, 
                    referer, 
                    subtitleCallback, 
                    callback, 
                    timeoutMs = com.cloudstream.shared.webview.VideoSnifferEngine.SNIFFER_PLAYER_TIMEOUT_MS,
                    selector = selector
                )
                
                if (snifferResult) {
                    Log.i(methodTag, "PHASE 4: SUCCESS via sniffer [$serverIndex]: ${resolvedUrl.take(80)}")
                    return true
                }
                
                Log.w(methodTag, "PHASE 4: Sniffer failed for [$serverIndex]")
            }
            
            Log.w(methodTag, "END - No videos found from ${urls.size} URLs (all 4 phases exhausted)")
            return false
        } catch (e: Exception) {
            Log.e(methodTag, "Error in loadLinks: ${e.message}")
            e.printStackTrace()
            return false
        }
    }
    
    /**
     * Collects ALL extractor links for a URL without calling the final callback.
     * Used in Phase 2 to gather links from all servers before delivering them.
     * Returns all found links (may be empty if no extractor matches).
     */
    protected suspend fun collectExtractorLinks(
        targetUrl: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        timeoutMs: Long
    ): List<ExtractorLink> {
        Log.d("BaseProvider", "collectExtractorLinks starting for URL: $targetUrl")

        // Always bind this provider's active ProviderHttpService inside this ClassLoader before
        // running local extractors so cookies, UA, and session belong to the active provider.
        ProviderHttpServiceHolder.initialize(httpService)

        val collected = java.util.concurrent.CopyOnWriteArrayList<ExtractorLink>()
        
        try {
            withTimeoutOrNull(timeoutMs) {
                // Step A: Resolve against THIS plugin's own ClassLoader-local registry first,
                // completely immune to cross-plugin global extractorApis load-order collisions.
                val localOutcome = com.cloudstream.shared.extractors.PluginExtractorRegistry.load(
                    url = targetUrl,
                    referer = referer,
                    subtitleCallback = subtitleCallback,
                    callback = { link -> collected.add(link) }
                )

                // Step B: Fall back to CloudStream's host-global loadExtractor ONLY when no
                // local extractor claimed the host (e.g. CloudStream's 200+ built-in extractors).
                if (localOutcome == com.cloudstream.shared.extractors.PluginExtractorRegistry.MatchOutcome.NO_MATCH) {
                    loadExtractor(targetUrl, referer, subtitleCallback) { link ->
                        collected.add(link)
                    }
                }

                // Step C: Validated direct-media fallback — runs ONLY after extractors emitted
                // 0 links, so registered extractors are never shadowed, and verifies actual media
                // content so HTML download landing pages ending in ".mp4" are never emitted.
                if (collected.isEmpty()) {
                    probeValidatedDirectMediaLinks(targetUrl, referer).forEach { link ->
                        collected.add(link)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("$providerName.collectExtractorLinks", "Exception: ${e.message}")
        }
        
        Log.d("BaseProvider", "collectExtractorLinks finished. Found ${collected.size} links")
        return collected.toList()
    }

    /**
     * Validates and constructs direct media links (`.m3u8`, `.mp4`, `.mkv`) only when no
     * registered [com.lagradost.cloudstream3.utils.ExtractorApi] handled [targetUrl].
     *
     * - `.m3u8` is parsed via [com.lagradost.cloudstream3.utils.M3u8Helper.generateM3u8], which
     *   fetches and validates the HLS playlist (HTML pages yield 0 links).
     * - `.mp4` / `.mkv` performs a 1-byte `Range: bytes=0-0` header probe and rejects non-2xx
     *   responses or `text/html` landing pages.
     */
    private suspend fun probeValidatedDirectMediaLinks(
        targetUrl: String,
        referer: String
    ): List<ExtractorLink> {
        val cleanPath = targetUrl.substringBefore('?').substringBefore('#').lowercase()
        if (!cleanPath.endsWith(".mp4") && !cleanPath.endsWith(".m3u8") && !cleanPath.endsWith(".mkv")) {
            return emptyList()
        }

        return try {
            if (cleanPath.endsWith(".m3u8")) {
                com.lagradost.cloudstream3.utils.M3u8Helper.generateM3u8(
                    source = name,
                    streamUrl = targetUrl,
                    referer = referer,
                    name = "$name Direct"
                )
            } else {
                val isRealMedia = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    httpService.getRaw(
                        url = targetUrl,
                        headers = mapOf(
                            "Referer" to referer,
                            "Range" to "bytes=0-0"
                        ),
                        useSession = false
                    ).use { resp ->
                        val ct = resp.header("Content-Type").orEmpty()
                        (resp.code in 200..206) && !ct.contains("text/html", ignoreCase = true)
                    }
                }
                if (!isRealMedia) {
                    Log.w("$providerName.directMedia", "Rejected non-video/HTML direct URL: ${targetUrl.take(80)}")
                    emptyList()
                } else {
                    listOf(
                        com.lagradost.cloudstream3.utils.newExtractorLink(
                            source = name,
                            name = "$name Direct",
                            url = targetUrl,
                            type = com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                        ) {
                            this.referer = referer
                        }
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("$providerName.directMedia", "Direct media probe failed for ${targetUrl.take(80)}: ${e.message}")
            emptyList()
        }
    }
    
    /**
     * Uses SnifferExtractor (WebView) to sniff video when standard extractors fail.
     * Returns true if a video was found.
     * 
     * @param selector Optional selector to click a server button before sniffing
     */
    protected suspend fun awaitSnifferResult(
        targetUrl: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        timeoutMs: Long,
        selector: com.cloudstream.shared.extractors.SnifferSelector? = null
    ): Boolean {
        Log.d("$providerName.awaitSnifferResult", "=== START === target=${targetUrl.take(80)}, hasSelector=${selector != null}")
        
        return try {
            withTimeoutOrNull(timeoutMs) {
                val deferred = kotlinx.coroutines.CompletableDeferred<Boolean>()
                var found = false
                
                // Create sniffer URL with optional selector
                val sniffUrl = com.cloudstream.shared.extractors.SnifferExtractor.createSnifferUrl(
                    targetUrl, 
                    referer,
                    selector,
                    // Keep the provider identity on the final ExtractorLink. Core resolves
                    // ExtractorLink.source back to a MainAPI to apply per-provider playback hooks.
                    source = name
                )
                Log.d("$providerName.awaitSnifferResult", "Sniffer URL: $sniffUrl")
                
                // Dispatch SnifferExtractor through this plugin's local registry first (falling
                // back to global loadExtractor if needed) so sniffing runs in this ClassLoader.
                val handleSniffedLink: (ExtractorLink) -> Unit = { link ->
                    Log.i("$providerName.awaitSnifferResult", "CALLBACK FIRED! URL=${link.url.take(80)}")
                    val isAudioChunk = link.url.contains("audio", ignoreCase = true) && link.url.contains(".mp4", ignoreCase = true)
                    val isPlayableCapture = VideoUrlClassifier.isPlayableCapture(link.url)
                    if (!found && !isAudioChunk && isPlayableCapture) {
                        found = true
                        callback(link)
                        deferred.complete(true)
                    } else if (isAudioChunk) {
                        Log.w("$providerName.awaitSnifferResult", "Rejected AUDIO fragment from sniffer: ${link.url.take(80)}")
                    } else if (!isPlayableCapture) {
                        Log.w("$providerName.awaitSnifferResult", "Rejected non-playable URL from sniffer: ${link.url.take(80)}")
                    }
                }
                val sniffOutcome = com.cloudstream.shared.extractors.PluginExtractorRegistry.load(
                    sniffUrl,
                    referer,
                    subtitleCallback,
                    handleSniffedLink
                )
                if (sniffOutcome == com.cloudstream.shared.extractors.PluginExtractorRegistry.MatchOutcome.NO_MATCH) {
                    loadExtractor(sniffUrl, referer, subtitleCallback, handleSniffedLink)
                }
                
                // loadExtractor returned — if callback never fired (user cancelled, error, no video),
                // complete deferred so we don't hang for 3 hours
                if (!found) {
                    Log.w("$providerName.awaitSnifferResult", "loadExtractor returned without callback — completing as cancelled")
                    deferred.complete(false)
                }
                val result = deferred.await()
                Log.d("$providerName.awaitSnifferResult", "=== END === result=$result")
                result
            } ?: false
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // Distinguish our own deadline from the caller's. When an outer budget (CloudStream wraps
            // loadLinks in 120s) expires, every remaining server used to report "No video found
            // within 10800000ms" — a 3-hour timeout it never came close to spending — which reads as
            // "we tried and the server was dead" when nothing was tried at all.
            if (!currentCoroutineContext().isActive) {
                Log.e("$providerName.awaitSnifferResult",
                    "ABORTED by the outer loadLinks budget — this server was never really tried " +
                        "(own timeout ${timeoutMs}ms was not reached)")
            } else {
                Log.e("$providerName.awaitSnifferResult", "TIMEOUT! No video found within ${timeoutMs}ms")
            }
            false
        } catch (e: Exception) {
            Log.e("$providerName.awaitSnifferResult", "EXCEPTION: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    /**
     * Resolves meta-refresh redirects during load(), e.g., <meta http-equiv="Refresh" content="0;URL=...">
     * Returns the pair of (Document, Url). If no redirect, returns the original pair.
     */
    protected open suspend fun resolveMetaRefresh(doc: Document, url: String, methodTag: String): Pair<Document, String> {
        val refreshMeta = doc.selectFirst("meta[http-equiv=Refresh]")
        if (refreshMeta != null) {
            val content = refreshMeta.attr("content")
            val newUrlMatch = Regex("URL=(.+)", RegexOption.IGNORE_CASE).find(content)
            val newUrl = newUrlMatch?.groupValues?.get(1)

            if (!newUrl.isNullOrBlank()) {
                Log.d(methodTag, "Found Meta-Refresh to: $newUrl")
                val newDoc = httpService.getDocument(newUrl, rewriteDomain = true)
                if (newDoc != null) {
                    Log.d(methodTag, "Swapped to Meta-Refresh document.")
                    return Pair(newDoc, newUrl)
                }
            }
        }
        return Pair(doc, url)
    }

    /**
     * Resolves parent series context during load() if the current document is just an episode
     * but links to a parent URL for the full series graph.
     */
    protected open suspend fun resolveParentSeries(data: ParserInterface.ParsedLoadData, methodTag: String): ParserInterface.ParsedLoadData {
        if (!data.isMovie && data.episodes.isNullOrEmpty() && !data.parentSeriesUrl.isNullOrBlank()) {
            val parentUrl = data.parentSeriesUrl!!
            try {
                val parentDoc = httpService.getDocument(parentUrl, rewriteDomain = true)
                if (parentDoc != null) {
                    val parentData = getParser().parseLoadPageData(parentDoc, parentUrl)
                    if (parentData != null) {
                        Log.d(methodTag, "Swapped entire load context to parent series: $parentUrl")
                        return parentData
                    }
                } else {
                    Log.e(methodTag, "Failed to fetch parent series document: $parentUrl")
                }
            } catch (e: Exception) {
                Log.e(methodTag, "Failed to fetch parent series: $parentUrl")
                e.printStackTrace()
            }
        }
        return data
    }
}