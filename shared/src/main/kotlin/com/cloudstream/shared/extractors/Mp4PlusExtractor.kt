package com.cloudstream.shared.extractors

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.JsUnpacker
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * MP4Plus (mp4plus.org) serves a plain jwplayer setup block with direct MP4/M3U8 sources.
 * Shared across Qfilm, Movizland, Fushaar, and other Arabic VOD providers.
 */
class Mp4PlusExtractor(
    override val mainUrl: String = "https://mp4plus.org",
    override val name: String = "MP4Plus"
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
                headers = mapOf("Referer" to (referer ?: "$mainUrl/")),
                rewriteDomain = false
            )?.html()?.replace("\\/", "/")
        } catch (e: Exception) {
            Log.w(tag, "httpService fetch failed: ${e.message}")
            null
        } ?: return

        val labelRegex = Regex("""label\s*:\s*["']([^"']+)["']""")
        val sourceRegex = Regex("""\{[^{}]*?file\s*:\s*["']([^"']+)["'][^{}]*?\}""", RegexOption.DOT_MATCHES_ALL)
        val sources = sourceRegex.findAll(html).mapNotNull { match ->
            val file = match.groupValues[1]
            val label = labelRegex.find(match.value)?.groupValues?.get(1).orEmpty()
            if (file.startsWith("http")) file to label else null
        }.toList().ifEmpty {
            Regex("""https?://[^"'\s<>]+\.(?:m3u8|mp4)[^"'\s<>]*""")
                .findAll(html)
                .map { it.value to "" }
                .toList()
        }

        emitDirectOrM3u8(name, sources, referer ?: "$mainUrl/", callback)
    }
}

/**
 * VidSpeed (vidspeeds.org) hides its jwplayer setup inside a packed eval() script.
 * Shared across Qfilm, Fushaar, and other Arabic VOD providers.
 */
class VidSpeedExtractor(
    override val mainUrl: String = "https://vidspeeds.org",
    override val name: String = "VidSpeed"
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
                headers = mapOf("Referer" to (referer ?: "$mainUrl/")),
                rewriteDomain = false
            )?.html()?.replace("\\/", "/")
        } catch (e: Exception) {
            Log.w(tag, "httpService fetch failed: ${e.message}")
            null
        } ?: return

        val packedRegex = Regex(
            """eval\(function\(p,a,c,k,e,d\).+?split\(\s*['"]\|['"]\s*\)\s*\)\s*\)""",
            RegexOption.DOT_MATCHES_ALL
        )
        val candidates = buildList {
            add(html)
            for (packed in packedRegex.findAll(html)) {
                JsUnpacker(packed.value).unpack()?.replace("\\/", "/")?.let { add(it) }
            }
        }
        val fileRegex = Regex("""file\s*:\s*["'](https?://[^"']+\.(?:m3u8|mp4)[^"']*)["']""")
        val sources = candidates
            .flatMap { text -> fileRegex.findAll(text).map { it.groupValues[1] to "" }.toList() }
            .distinctBy { it.first }

        emitDirectOrM3u8(name, sources, referer ?: "$mainUrl/", callback)
    }
}

private suspend fun emitDirectOrM3u8(
    name: String,
    sources: List<Pair<String, String>>,
    referer: String,
    callback: (ExtractorLink) -> Unit
) {
    for ((linkUrl, label) in sources.distinctBy { it.first }) {
        if (linkUrl.contains(".m3u8", ignoreCase = true)) {
            for (link in M3u8Helper.generateM3u8(
                source = name,
                streamUrl = linkUrl,
                referer = referer,
                name = name
            )) {
                callback(link)
            }
        } else {
            callback(
                newExtractorLink(
                    source = name,
                    name = if (label.isNotBlank()) "$name $label" else name,
                    url = linkUrl,
                    type = ExtractorLinkType.VIDEO
                ) {
                    this.referer = referer
                    if (label.isNotBlank()) this.quality = getQualityFromName(label)
                }
            )
        }
    }
}
