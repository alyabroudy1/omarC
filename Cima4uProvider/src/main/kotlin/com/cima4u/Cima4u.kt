package com.cima4u

import com.cloudstream.shared.parsing.NewBaseParser
import com.cloudstream.shared.parsing.ParserInterface
import com.cloudstream.shared.provider.BaseProvider
import com.lagradost.api.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Cima4u (cimaa4u.live).
 *
 * Watch flow (verified live 2026-12-26, all through ProviderHttpService):
 *  1. Detail page (/film/|/series/|/season/|/episode/) links to /watch/<slug>.
 *  2. The watch page embeds `watchResolveKey`, `csrfToken` and server buttons
 *     (button.btn-server[data-token]) — no direct embed URLs in the HTML.
 *  3. Each server is resolved with POST /watch/resolve (form-encoded:
 *     key/token/human_signal + X-CSRF-TOKEN header; Laravel session cookies from
 *     the same httpService session make the CSRF check pass).
 *  4. The response {ok:true, url:"/m/<hash>"} is a thin wrapper page whose iframe
 *     points at the real embed host (vinovo.to, vidmoly, uqload, voe, ...).
 *  5. Standard extractors run on the embed; sniffer is the last resort (the watch
 *     page auto-plays its first server in a WebView, so sniffing it works too).
 */
class Cima4u : BaseProvider() {
    override var name = "سيما فور يو"
    override val baseDomain get() = "cimaa4u.live"
    override val providerName get() = "Cima4u"
    override val githubConfigUrl get() = "https://raw.githubusercontent.com/alyabroudy1/omarC/main/configs/cima4u.json"
    override val paginationFormat get() = "?page=%d"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    override val mainPage = mainPageOf(
        "/category/%D8%A7%D9%81%D9%84%D8%A7%D9%85-%D8%A7%D8%AC%D9%86%D8%A8%D9%8A" to "افلام اجنبي",
        "/category/%D8%A7%D9%81%D9%84%D8%A7%D9%85-%D8%B9%D8%B1%D8%A8%D9%8A" to "افلام عربي",
        "/category/%D8%A7%D9%81%D9%84%D8%A7%D9%85-%D9%87%D9%86%D8%AF%D9%8A" to "افلام هندي",
        "/category/%D8%A7%D9%81%D9%84%D8%A7%D9%85-%D8%A7%D9%86%D9%85%D9%8A" to "افلام انمي",
        "/category/%D8%A7%D9%81%D9%84%D8%A7%D9%85-%D8%A7%D8%B3%D9%8A%D9%88%D9%8A%D8%A9" to "افلام اسيوي",
        "/category/%D8%A7%D9%81%D9%84%D8%A7%D9%85-%D8%AA%D8%B1%D9%83%D9%8A%D8%A9" to "افلام تركية",
        "/category/%D9%85%D8%B3%D9%84%D8%B3%D9%84%D8%A7%D8%AA-%D8%A7%D8%AC%D9%86%D8%A8%D9%8A" to "مسلسلات اجنبي",
        "/category/%D9%85%D8%B3%D9%84%D8%B3%D9%84%D8%A7%D8%AA-%D8%B9%D8%B1%D8%A8%D9%8A" to "مسلسلات عربية",
        "/category/%D9%85%D8%B3%D9%84%D8%B3%D9%84%D8%A7%D8%AA-%D8%A7%D9%86%D9%85%D9%8A" to "مسلسلات انمي",
        "/category/%D9%85%D8%B3%D9%84%D8%B3%D9%84%D8%A7%D8%AA-%D8%AA%D8%B1%D9%83%D9%8A%D8%A9" to "مسلسلات تركية",
        "/category/%D9%85%D8%B3%D9%84%D8%B3%D9%84%D8%A7%D8%AA-%D9%85%D8%AF%D8%A8%D9%84%D8%AC%D8%A9" to "مسلسلات مدبلجة"
    )

    override fun getParser(): NewBaseParser = Cima4uParser()

    /**
     * Series pages (/series/<slug>) only list season links (a.epss -> /season/<slug>);
     * fetch each season page and collect its episode links.
     */
    override suspend fun fetchExtraEpisodes(
        doc: org.jsoup.nodes.Document,
        url: String,
        data: ParserInterface.ParsedLoadData
    ): List<ParserInterface.ParsedEpisode> {
        if (!data.episodes.isNullOrEmpty()) return data.episodes!!

        val seasonLinks = doc.select("a[href*='/season/']")
        if (seasonLinks.isEmpty()) return data.episodes ?: emptyList()

        val methodTag = "$providerName.fetchExtraEpisodes"
        val episodes = mutableListOf<ParserInterface.ParsedEpisode>()
        for ((index, season) in seasonLinks.withIndex()) {
            val seasonUrl = season.attr("abs:href").ifBlank { season.attr("href") }
            if (seasonUrl.isBlank()) continue
            try {
                val seasonDoc = httpService.getDocument(seasonUrl, rewriteDomain = true) ?: continue
                val seasonNum = index + 1
                val parsed = getParser().parseEpisodes(seasonDoc, seasonNum)
                Log.d(methodTag, "Season $seasonNum (${seasonUrl.take(60)}): ${parsed.size} episodes")
                episodes.addAll(parsed)
            } catch (e: Exception) {
                Log.w(methodTag, "Failed to fetch season page: ${e.message}")
            }
        }

        return if (episodes.isNotEmpty()) episodes.distinctBy { it.url } else data.episodes ?: emptyList()
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val methodTag = "$providerName.loadLinks"
        Log.i(methodTag, "START data='$data'")

        return try {
            httpService.ensureInitialized()

            // Step 1: detail page -> watch page
            val detailDoc = httpService.getDocument(data, rewriteDomain = true, allowCached = true)
                ?: return super.loadLinks(data, isCasting, subtitleCallback, callback)
            val playHref = getParser().getPlayerPageUrl(detailDoc)
            val watchUrl = when {
                !playHref.isNullOrBlank() && playHref.startsWith("http") -> playHref
                !playHref.isNullOrBlank() -> "$mainUrl/${playHref.trimStart('/')}"
                else -> data
            }
            Log.d(methodTag, "Watch page: $watchUrl")

            // Step 2: watch page -> resolve key + CSRF + server tokens
            val watchDoc = httpService.getDocument(watchUrl, rewriteDomain = true)
            if (watchDoc == null) {
                Log.e(methodTag, "Failed to fetch watch page")
                return false
            }
            val watchHtml = watchDoc.html()
            val resolveKey = Regex("""watchResolveKey\s*=\s*"([^"]+)"""").find(watchHtml)?.groupValues?.get(1)
            val csrfToken = Regex("""csrfToken\s*=\s*"([^"]+)"""").find(watchHtml)?.groupValues?.get(1)
            val servers = watchDoc.select("button.btn-server[data-token]").map { btn ->
                val label = btn.selectFirst("span")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: btn.selectFirst("img")?.attr("title")?.takeIf { it.isNotBlank() }
                    ?: "Server"
                btn.attr("data-token").trim() to label
            }.filter { it.first.isNotEmpty() }

            if (resolveKey == null || servers.isEmpty()) {
                Log.w(methodTag, "No resolve key ($resolveKey) or servers (${servers.size}) — sniffer fallback")
                return awaitSnifferResult(watchUrl, watchUrl, subtitleCallback, callback, SNIFFER_TIMEOUT_MS)
            }
            Log.d(methodTag, "key=$resolveKey csrf=${csrfToken != null} servers=${servers.size}")

            // Step 3: resolve every server, unwrap /m/ page, run extractors (with 1.5s grace window after first link)
            val embedReferer = "${mainUrl.trimEnd('/')}/"
            val anyLinksFound = java.util.concurrent.atomic.AtomicBoolean(false)
            val firstLinkFound = kotlinx.coroutines.CompletableDeferred<Unit>()
            try {
                coroutineScope {
                    val jobs = servers.map { (token, label) ->
                        launch {
                            try {
                                val embed = resolveServerEmbed(resolveKey, token, csrfToken, watchUrl, methodTag)
                                    ?: return@launch
                                Log.d(methodTag, "Resolved [$label]: ${embed.take(80)}")
                                val links = collectExtractorLinks(embed, embedReferer, subtitleCallback, timeoutMs = 8000L)
                                if (links.isNotEmpty()) {
                                    Log.i(methodTag, "[$label] ${links.size} link(s)")
                                    if (anyLinksFound.compareAndSet(false, true)) {
                                        firstLinkFound.complete(Unit)
                                    }
                                    links.forEach(callback)
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(methodTag, "[$label] failed: ${e.message}")
                            }
                        }
                    }
                    val graceWatcher = launch {
                        firstLinkFound.await()
                        kotlinx.coroutines.delay(1_500L)
                        jobs.forEach { if (it.isActive) it.cancel() }
                    }
                    jobs.forEach { it.join() }
                    graceWatcher.cancel()
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (!anyLinksFound.get()) throw kotlinx.coroutines.CancellationException("Outer cancelled")
            }

            if (anyLinksFound.get()) return true

            // Step 4: sniffer fallback — the watch page auto-plays its first server in a WebView
            Log.w(methodTag, "No extractor links — sniffer fallback on watch page")
            awaitSnifferResult(watchUrl, watchUrl, subtitleCallback, callback, SNIFFER_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.e(methodTag, "Error: ${e.message}")
            e.printStackTrace()
            false
        }
    }

    /**
     * POST /watch/resolve (form-encoded, session + CSRF from the same httpService
     * session) -> fetch the returned /m/<hash> wrapper -> extract the real iframe URL.
     */
    private suspend fun resolveServerEmbed(
        resolveKey: String,
        token: String,
        csrfToken: String?,
        watchUrl: String,
        methodTag: String
    ): String? {
        val headers = buildMap {
            put("Accept", "application/json")
            put("X-Requested-With", "XMLHttpRequest")
            csrfToken?.let { put("X-CSRF-TOKEN", it) }
        }
        val result = httpService.postDebug(
            "$mainUrl/watch/resolve",
            mapOf("key" to resolveKey, "token" to token, "human_signal" to ""),
            referer = watchUrl,
            headers = headers,
            rewriteDomain = true
        )
        if (!result.success || result.html.isNullOrBlank()) {
            Log.w(methodTag, "resolve failed: code=${result.responseCode}")
            return null
        }
        val json = try {
            JSONObject(result.html)
        } catch (_: Exception) {
            Log.w(methodTag, "resolve response is not JSON: ${result.html.take(80)}")
            return null
        }
        if (!json.optBoolean("ok", false)) return null
        val mPath = json.optString("url").replace("\\/", "/").trim()
        if (mPath.isBlank()) return null
        val mUrl = if (mPath.startsWith("http")) mPath else "$mainUrl/${mPath.trimStart('/')}"

        val mDoc = httpService.getDocument(mUrl, rewriteDomain = true) ?: return null
        val embed = mDoc.selectFirst("iframe[src]")?.attr("src")?.trim()?.takeIf { it.startsWith("http") }
        if (embed == null) {
            Log.w(methodTag, "No iframe in /m/ wrapper: ${mUrl.take(60)}")
        }
        return embed
    }

    companion object {
        private const val SNIFFER_TIMEOUT_MS = 60_000L
    }
}
