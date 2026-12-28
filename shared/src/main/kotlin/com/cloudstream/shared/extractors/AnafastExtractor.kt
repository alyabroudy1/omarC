package com.cloudstream.shared.extractors

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.JsUnpacker
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * Anafast (anafast.org) embed extractor.
 *
 * Verified live 2026-12-28: `/embed-<id>.html` embeds a jwplayer setup block with a
 * direct `sources: [{file:"https://...master.m3u8?..."}]` entry (an eval-packed
 * variant also appears on some mirrors, so unpack when needed).
 */
class AnafastExtractor(
    override val mainUrl: String = "https://anafast.org",
    override val name: String = "Anafast"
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
        val html = try {
            http.getDocument(
                url,
                headers = buildMap {
                    referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                },
                rewriteDomain = false
            )?.html()?.replace("\\/", "/")
        } catch (e: Exception) {
            Log.w(tag, "httpService fetch failed: ${e.message}")
            null
        }
        if (html.isNullOrBlank()) {
            Log.w(tag, "Empty player page for $url")
            return
        }

        val candidates = buildList {
            add(html)
            val packedRegex = Regex(
                """eval\(function\(p,a,c,k,e,d\).+?split\(\s*['"]\|['"]\s*\)\s*\)\s*\)""",
                RegexOption.DOT_MATCHES_ALL
            )
            for (packed in packedRegex.findAll(html)) {
                JsUnpacker(packed.value).unpack()?.replace("\\/", "/")?.let { add(it) }
            }
        }
        val fileRegex = Regex("""file\s*:\s*["'](https?://[^"']+\.(?:m3u8|mp4)[^"']*)["']""")
        val streamUrls = candidates
            .flatMap { text -> fileRegex.findAll(text).map { it.groupValues[1] }.toList() }
            .distinct()
        if (streamUrls.isEmpty()) {
            Log.w(tag, "No stream URL found in $url")
            return
        }

        val linkReferer = referer?.takeIf { it.isNotBlank() } ?: "$mainUrl/"
        for (streamUrl in streamUrls) {
            if (streamUrl.contains(".m3u8", ignoreCase = true)) {
                for (link in M3u8Helper.generateM3u8(
                    source = name,
                    streamUrl = streamUrl,
                    referer = linkReferer,
                    name = name
                )) {
                    callback(link)
                }
            } else {
                callback(
                    newExtractorLink(
                        source = name,
                        name = name,
                        url = streamUrl,
                        type = ExtractorLinkType.VIDEO
                    ) {
                        this.referer = linkReferer
                        this.quality = Qualities.Unknown.value
                    }
                )
            }
        }
    }
}
