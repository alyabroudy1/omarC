package com.fushaar

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.JsUnpacker
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * MP4Plus serves a plain jwplayer setup block with direct MP4 sources.
 * All HTTP goes through the shared ProviderHttpService so the CF session applies.
 */
class FushaarMp4PlusExtractor : ExtractorApi() {
    override val name = "MP4Plus"
    override val mainUrl = "https://mp4plus.org"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val html = fetchPage(url, referer) ?: return
        val text = html.replace("\\/", "/")
        val labelRegex = Regex("""label\s*:\s*["']([^"']+)["']""")
        val sourceRegex = Regex("""\{[^{}]*?file\s*:\s*["']([^"']+)["'][^{}]*?\}""", RegexOption.DOT_MATCHES_ALL)
        val sources = sourceRegex.findAll(text).mapNotNull { match ->
            val file = match.groupValues[1].replace("\\/", "/")
            val label = labelRegex.find(match.value)?.groupValues?.get(1).orEmpty()
            if (file.startsWith("http")) file to label else null
        }.toList().ifEmpty {
            Regex("""https?://[^"'\s<>]+\.(?:m3u8|mp4)[^"'\s<>]*""")
                .findAll(text)
                .map { it.value to "" }
                .toList()
        }
        emitSources(name, sources, referer ?: "$mainUrl/", callback)
    }

    private suspend fun fetchPage(url: String, referer: String?): String? {
        val http = ProviderHttpServiceHolder.getInstance()
        if (http == null) {
            Log.w("[MP4Plus]", "ProviderHttpService not initialized")
            return null
        }
        return try {
            http.getDocument(
                url,
                headers = buildMap { referer?.let { put("Referer", it) } },
                rewriteDomain = false
            )?.html()
        } catch (e: Exception) {
            Log.w("[MP4Plus]", "httpService fetch failed: ${e.message}")
            null
        }
    }
}

/**
 * VidSpeed hides its jwplayer setup inside a packed eval() script.
 * All HTTP goes through the shared ProviderHttpService so the CF session applies.
 */
class FushaarVidSpeedExtractor : ExtractorApi() {
    override val name = "VidSpeed"
    override val mainUrl = "https://vidspeeds.org"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val http = ProviderHttpServiceHolder.getInstance()
        if (http == null) {
            Log.w("[VidSpeed]", "ProviderHttpService not initialized")
            return
        }
        val html = try {
            http.getDocument(
                url,
                headers = buildMap { referer?.let { put("Referer", it) } },
                rewriteDomain = false
            )?.html()
        } catch (e: Exception) {
            Log.w("[VidSpeed]", "httpService fetch failed: ${e.message}")
            null
        } ?: return

        val normalized = html.replace("\\/", "/")
        val packedRegex = Regex(
            """eval\(function\(p,a,c,k,e,d\).+?split\(\s*['"]\|['"]\s*\)\s*\)\s*\)""",
            RegexOption.DOT_MATCHES_ALL
        )
        val candidates = buildList {
            add(normalized)
            for (packed in packedRegex.findAll(normalized)) {
                JsUnpacker(packed.value).unpack()?.replace("\\/", "/")?.let { add(it) }
            }
        }
        val fileRegex = Regex("""file\s*:\s*["'](https?://[^"']+\.m3u8[^"']*)["']""")
        val sources = candidates
            .flatMap { text -> fileRegex.findAll(text).map { it.groupValues[1] to "" }.toList() }
            .distinctBy { it.first }
        emitSources(name, sources, referer ?: "$mainUrl/", callback)
    }
}

private suspend fun emitSources(
    name: String,
    sources: List<Pair<String, String>>,
    referer: String,
    callback: (ExtractorLink) -> Unit
) {
    for ((linkUrl, label) in sources.distinctBy { it.first }) {
        val type = if (linkUrl.contains(".m3u8", ignoreCase = true)) {
            ExtractorLinkType.M3U8
        } else {
            ExtractorLinkType.VIDEO
        }
        callback(
            newExtractorLink(
                source = name,
                name = if (label.isNotBlank()) "$name $label" else name,
                url = linkUrl,
                type = type
            ) {
                this.referer = referer
                if (label.isNotBlank()) this.quality = getQualityFromName(label)
            }
        )
    }
}
