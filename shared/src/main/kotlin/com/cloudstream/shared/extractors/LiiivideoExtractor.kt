package com.cloudstream.shared.extractors

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.JsUnpacker
import com.lagradost.cloudstream3.utils.newExtractorLink

class LiiivideoExtractor(
    override val mainUrl: String = "https://vipserver.liiivideo.com",
    override val name: String = "Liiivideo"
) : ExtractorApi() {
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val tag = "[$name]"
        Log.d(tag, "Fetching $url")

        val html = app.get(url, referer = referer ?: "$mainUrl/").text.replace("\\/", "/")

        var m3u8Url = findM3u8(html)
        if (m3u8Url == null) {
            val packedRegex = Regex(
                """eval\(function\(p,a,c,k,e,d\).+?split\(\s*['"]\|['"]\s*\)\s*\)\s*\)""",
                RegexOption.DOT_MATCHES_ALL
            )
            for (packed in packedRegex.findAll(html)) {
                val unpacked = JsUnpacker(packed.value).unpack()?.replace("\\/", "/") ?: continue
                m3u8Url = findM3u8(unpacked)
                if (m3u8Url != null) break
            }
        }

        if (m3u8Url == null) {
            Log.w(tag, "No M3U8 URL found in page")
            return
        }

        Log.d(tag, "Found M3U8: ${m3u8Url.take(80)}")
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = m3u8Url,
                type = ExtractorLinkType.M3U8
            ) {
                this.referer = referer ?: "$mainUrl/"
            }
        )
    }

    private fun findM3u8(text: String): String? {
        Regex("""file\s*:\s*["'](https?://[^"']+\.m3u8[^"']*)["']""")
            .find(text)?.groupValues?.get(1)?.let { return it }
        return Regex("""https?://[^"'\s<>]+\.m3u8[^"'\s<>]*""").find(text)?.value
    }
}
