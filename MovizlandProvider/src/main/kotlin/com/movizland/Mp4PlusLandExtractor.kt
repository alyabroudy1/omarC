package com.movizland

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * mp4plus.org serves a plain jwplayer setup block with direct MP4 sources
 * (seen on Movizland watch pages, verified live 2026-12-26).
 */
class Mp4PlusLandExtractor : ExtractorApi() {
    override val name = "MP4Plus"
    override val mainUrl = "https://mp4plus.org"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        // Route through the shared HTTP service so the CF session applies.
        val http = ProviderHttpServiceHolder.getInstance()
        if (http == null) {
            Log.w("[MP4Plus]", "ProviderHttpService not initialized")
            return
        }
        val html = try {
            http.getDocument(url, headers = buildMap {
                referer?.let { put("Referer", it) }
            })?.html()
        } catch (e: Exception) {
            Log.w("[MP4Plus]", "httpService fetch failed: ${e.message}")
            null
        }
        if (html.isNullOrBlank()) {
            Log.w("[MP4Plus]", "Empty player page for $url")
            return
        }
        val text = html.replace("\\/", "/")
        val labelRegex = Regex("""label\s*:\s*["']([^"']+)["']""")
        val sourceRegex = Regex("""\{[^{}]*?file\s*:\s*["']([^"']+)["'][^{}]*?\}""", RegexOption.DOT_MATCHES_ALL)
        val sources = sourceRegex.findAll(text).mapNotNull { match ->
            val file = match.groupValues[1]
            val label = labelRegex.find(match.value)?.groupValues?.get(1).orEmpty()
            if (file.startsWith("http")) file to label else null
        }.toList().ifEmpty {
            Regex("""https?://[^"'\s<>]+\.(?:m3u8|mp4)[^"'\s<>]*""")
                .findAll(text)
                .map { it.value to "" }
                .toList()
        }

        for ((linkUrl, label) in sources.distinctBy { it.first }) {
            if (linkUrl.contains(".m3u8", ignoreCase = true)) {
                for (link in M3u8Helper.generateM3u8(
                    source = name,
                    streamUrl = linkUrl,
                    referer = referer ?: "$mainUrl/",
                    name = name
                )) {
                    callback(link)
                }
            } else {
                callback(
                    newExtractorLink(
                        source = name,
                        name = name,
                        url = linkUrl,
                        type = ExtractorLinkType.VIDEO
                    ) {
                        this.referer = referer ?: "$mainUrl/"
                        if (label.isNotBlank()) this.quality = getQualityFromName(label)
                    }
                )
            }
        }
    }
}
