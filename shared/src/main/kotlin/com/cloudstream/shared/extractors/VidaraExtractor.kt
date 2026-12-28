package com.cloudstream.shared.extractors

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.M3u8Helper
import org.json.JSONObject

/**
 * Extractor for Vidara (vidaraa.cc) embeds.
 *
 * Page is a JS app; the stream comes from POST {host}/api/stream
 * with {"filecode":"<id from /e/<id>>"} which returns
 * {"streaming_url":"https://.../master.m3u8?token=...","subtitles":...}.
 */
class VidaraExtractor(
    val host: String = "vidaraa.cc",
    override val name: String = "Vidara"
) : ExtractorApi() {
    override val mainUrl: String get() = "https://$host"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val methodTag = "[$name] [getUrl]"
        try {
            val filecode = Regex("/(?:e|v|d)/([A-Za-z0-9]+)").find(url)?.groupValues?.get(1)
            if (filecode.isNullOrBlank()) {
                Log.w(methodTag, "No filecode in $url")
                return
            }

            val http = ProviderHttpServiceHolder.getInstance()
            if (http == null) {
                Log.w(methodTag, "ProviderHttpService not initialized")
                return
            }
            val body = JSONObject().put("filecode", filecode).toString()
            val responseBody = http.postJsonText(
                url = "$mainUrl/api/stream",
                json = body,
                referer = url,
                headers = mapOf("Accept" to "application/json"),
                rewriteDomain = false
            ).orEmpty()
            if (responseBody.isBlank()) return

            val streamingUrl = try {
                JSONObject(responseBody).optString("streaming_url")
            } catch (_: Exception) { "" }
            if (streamingUrl.isBlank()) {
                Log.w(methodTag, "No streaming_url for $filecode")
                return
            }

            Log.d(methodTag, "Streaming URL: ${streamingUrl.take(100)}")
            for (link in M3u8Helper.generateM3u8(
                source = name,
                streamUrl = streamingUrl,
                referer = "$mainUrl/",
                name = name
            )) {
                callback(link)
            }
        } catch (e: Exception) {
            Log.e(methodTag, "Error extracting Vidara: ${e.message}")
        }
    }
}
