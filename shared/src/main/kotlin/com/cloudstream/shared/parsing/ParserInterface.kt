package com.cloudstream.shared.parsing

import com.lagradost.cloudstream3.TvType
import org.jsoup.nodes.Document

/**
 * Interface for all provider parsers.
 * Decouples parsing logic from network logic.
 */
interface ParserInterface {
    
    data class ParsedItem(
        val title: String,
        val url: String,
        val posterUrl: String?,
        val isMovie: Boolean,
        val tags: List<String> = emptyList()
    )

    /**
     * Complete load page data.
     */
    data class ParsedLoadData(
        val title: String,
        val url: String,
        val posterUrl: String,
        val plot: String?,
        val year: Int?,
        val type: TvType,
        val tags: List<String> = emptyList(),
        /** Watch URL for movies (critical for loadLinks) */
        val watchUrl: String? = null,
        /** Pre-parsed episodes for series */
        val episodes: List<ParsedEpisode>? = null,
        /** CSRF token for AJAX requests */
        val csrfToken: String? = null,
        /** URL of the parent series if this is an episode page */
        val parentSeriesUrl: String? = null
    ) {
        val isMovie: Boolean get() = type == TvType.Movie
    }

    data class ParsedEpisode(
        val url: String,
        val name: String,
        val season: Int,
        val episode: Int,
        val posterUrl: String? = null
    )

    // Basic Parsing
    fun parseMainPage(doc: Document): List<ParsedItem>
    fun parseSearch(doc: Document): List<ParsedItem>
    fun getSearchUrl(domain: String, query: String): String = "$domain/?s=$query"

    /** Pagination URL format for search results (same pattern as [com.cloudstream.shared.provider.BaseProvider.paginationFormat]). */
    val searchPaginationFormat: String? get() = null

    /**
     * Whether this parser supports paging search results past page 1. Defaults to true when
     * [searchPaginationFormat] is set. [com.cloudstream.shared.provider.BaseProvider] also
     * auto-detects support when the 3-arg [getSearchUrl] returns a different URL for page 2
     * (including the built-in WordPress shape), so overriding this is only needed when the
     * URL builder cannot express the difference.
     */
    val supportsSearchPagination: Boolean get() = searchPaginationFormat != null

    /**
     * Paged search URL. Default: page 1 reuses [getSearchUrl]; page>1 appends
     * [searchPaginationFormat] (e.g. "&page=%d") if the parser opted in.
     *
     * WordPress search is handled automatically because its page segment precedes
     * the query string (`<domain>/page/<N>/?s=<query>`), which a suffix format cannot
     * express. Parsers with another shape can still override this method directly.
     */
    fun getSearchUrl(domain: String, query: String, page: Int): String {
        val base = getSearchUrl(domain, query)
        if (page <= 1) return base
        searchPaginationFormat?.let { return "$base${it.format(page)}" }

        val root = domain.trimEnd('/')
        if (base == "$root/?s=$query") {
            return "$root/page/$page/?s=$query"
        }
        return base
    }

    /**
     * Whether a next search-results page exists, based on the fetched document.
     * Default null ("no opinion") — [com.cloudstream.shared.provider.BaseProvider] falls back to
     * paging until an empty page is returned (mirroring getMainPage's behavior) when a parser
     * opts into [supportsSearchPagination] but doesn't provide a precise selector here.
     */
    fun hasNextSearchPage(document: Document?): Boolean? = null

    /** @deprecated Use parseLoadPageData instead */
    fun parseLoadPage(doc: Document, url: String): ParsedLoadData?
    
    /** Full load page parsing with watchUrl and episodes */
    fun parseLoadPageData(doc: Document, url: String): ParsedLoadData? = parseLoadPage(doc, url)
    fun parseEpisodes(doc: Document, seasonNum: Int?): List<ParsedEpisode>
    fun extractWatchServersUrls(doc: Document): List<String>
    
    /**
     * Extract the player/watch page URL from the detail page.
     * Returns null if no player page link exists.
     */
    fun getPlayerPageUrl(doc: Document): String? = null

    /**
     * Some sites (EgyDead) expose the watch page as a POST form on the detail page
     * (`<input name="View" value="1">`) instead of a link. Returning the form fields
     * lets [com.cloudstream.shared.provider.BaseProvider.loadLinks] submit the form
     * and parse the resulting document.
     */
    fun getPlayerPagePostData(doc: Document): Map<String, String>? = null
    
    /**
     * Build server selectors for clicking buttons before video sniffing.
     * This is used by providers that require clicking server buttons (like Laroza's WatchList)
     * before the video player loads.
     * 
     * @param doc The watch page document
     * @param urls The extracted server URLs to match against selectors
     * @return List of selectors corresponding to each URL, null if no selector needed for that URL
     */
    fun buildServerSelectors(doc: Document, urls: List<String>): List<com.cloudstream.shared.extractors.SnifferSelector?> {
        return urls.map { null } // Default: no selectors
    }
    
    // Helpers
    fun resolveServerLink(serverUrl: String): String? = null
}
