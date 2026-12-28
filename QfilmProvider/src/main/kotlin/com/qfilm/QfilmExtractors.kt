package com.qfilm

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
 * MP4Plus serves a plain jwplayer setup block with direct MP4 sources.
 */
class Mp4PlusExtractor : ExtractorApi() {
    override val name = "MP4Plus"
    override val mainUrl = "https://mp4plus.org"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val http = ProviderHttpServiceHolder.getInstance() ?: return
        val html = http.getDocument(
            url,
            headers = mapOf("Referer" to (referer ?: "$mainUrl/")),
            rewriteDomain = false
        )?.html()?.replace("\\/", "/") ?: return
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

        emitSources(name, sources, referer ?: "$mainUrl/", callback)
    }
}

/**
 * VidSpeed hides its jwplayer setup inside a packed eval() script.
 */
class VidSpeedExtractor : ExtractorApi() {
    override val name = "VidSpeed"
    override val mainUrl = "https://vidspeeds.org"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val http = ProviderHttpServiceHolder.getInstance() ?: return
        val html = http.getDocument(
            url,
            headers = mapOf("Referer" to (referer ?: "$mainUrl/")),
            rewriteDomain = false
        )?.html()?.replace("\\/", "/") ?: return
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
                    name = name,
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
