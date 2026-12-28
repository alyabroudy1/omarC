package com.cloudstream.shared.extractors

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * Hotcima (vids.hotcima.com) embed extractor.
 *
 * Verified live 2026-12-28:
 *  - Embed page `/embed-<id>.html` exposes a direct MP4 URL in
 *    `<video id="video" data-src="/v/m/<ticket>">` (and `<noscript><video src="/v/<ticket>">`).
 *  - Resolving `/v/m/<ticket>` against the embed origin serves `video/mp4` (HTTP 206).
 *
 * This is the default/first server on Qfilm watch pages and was the missing piece
 * in Qfilm playback. All requests go through ProviderHttpService with
 * `rewriteDomain = false` so the embed host is never rewritten to the provider domain.
 */
class HotcimaExtractor(
    override val mainUrl: String = "https://vids.hotcima.com",
    override val name: String = "Hotcima"
) : ExtractorApi() {
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val tag = "[$name]"
        val http = ProviderHttpServiceHolder.getInstance()
        if (http == null) {
            Log.w(tag, "ProviderHttpService not initialized")
            return
        }

        var embedUrl = url.trim()
        if (embedUrl.startsWith("//")) embedUrl = "https:$embedUrl"
        if (!embedUrl.startsWith("http")) return

        val origin = try {
            val uri = java.net.URI(embedUrl)
            "${uri.scheme}://${uri.rawAuthority}"
        } catch (_: Exception) {
            mainUrl.trimEnd('/')
        }

        val doc = try {
            http.getDocument(
                embedUrl,
                headers = buildMap {
                    referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                },
                rewriteDomain = false
            )
        } catch (e: Exception) {
            Log.w(tag, "Embed fetch failed: ${e.message}")
            null
        }
        if (doc == null) {
            Log.w(tag, "Empty embed page for $embedUrl")
            return
        }

        val rawSrc = doc.selectFirst("video[data-src]")?.attr("data-src")?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("video[src]")?.attr("src")?.trim()?.takeIf { it.isNotBlank() }
            ?: Regex("""<video[^>]+(?:data-src|src)=["']([^"']+)["']""")
                .find(doc.html())
                ?.groupValues
                ?.get(1)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        if (rawSrc.isNullOrBlank()) {
            Log.w(tag, "No video source in $embedUrl")
            return
        }

        val streamUrl = when {
            rawSrc.startsWith("http://") || rawSrc.startsWith("https://") -> rawSrc
            rawSrc.startsWith("//") -> "https:$rawSrc"
            rawSrc.startsWith("/") -> "$origin/${rawSrc.trimStart('/')}"
            else -> "$origin/$rawSrc"
        }
        val type = if (streamUrl.contains(".m3u8", ignoreCase = true)) {
            ExtractorLinkType.M3U8
        } else {
            ExtractorLinkType.VIDEO
        }
        Log.d(tag, "Resolved stream: ${streamUrl.take(100)}")
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = streamUrl,
                type = type
            ) {
                this.referer = "$origin/"
                this.quality = Qualities.Unknown.value
            }
        )
    }
}
