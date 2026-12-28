package com.cloudstream.shared.extractors

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject

/**
 * Vinovo (vinovo.to) embed extractor.
 *
 * Verified live 2026-12-28:
 *  1. GET /e/<code> exposes meta[name=token], meta[name=file_code] and video[data-base].
 *  2. POST form `token=<meta token>&recaptcha=` to /api/file/url/<code> with session
 *     cookies, Referer/Origin pointing at the embed and X-Requested-With returns
 *     `{"status":"ok","token":"<code>/<b64>/<expiry>"}` (empty recaptcha is accepted).
 *  3. Stream URL is `<data-base>/stream/<token>` (video/mp4).
 *
 * All requests go through ProviderHttpService so per-host cookies and Cloudflare
 * handling stay consistent with the rest of the shared extractors.
 */
class VinovoExtractor(
    override val mainUrl: String = "https://vinovo.to",
    override val name: String = "Vinovo"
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

        val pageToken = doc.selectFirst("meta[name=token]")?.attr("content")?.trim().orEmpty()
        val fileCode = doc.selectFirst("meta[name=file_code]")?.attr("content")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: Regex("""/(?:e|d)/([A-Za-z0-9]+)""").find(embedUrl)?.groupValues?.get(1).orEmpty()
        val dataBase = doc.selectFirst("video[data-base]")?.attr("data-base")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("[data-base]")?.attr("data-base")?.trim().orEmpty()

        if (pageToken.isBlank() || fileCode.isBlank() || dataBase.isBlank()) {
            Log.w(tag, "Missing token/file_code/data-base (token=${pageToken.isNotBlank()}, code=${fileCode.isNotBlank()}, base=${dataBase.isNotBlank()})")
            return
        }

        val apiUrl = "$origin/api/file/url/$fileCode"
        val result = try {
            http.postDebug(
                apiUrl,
                mapOf("token" to pageToken, "recaptcha" to ""),
                referer = embedUrl,
                headers = mapOf(
                    "Accept" to "application/json, text/javascript, */*; q=0.01",
                    "Origin" to origin,
                    "X-Requested-With" to "XMLHttpRequest"
                ),
                rewriteDomain = false
            )
        } catch (e: Exception) {
            Log.w(tag, "Token request failed: ${e.message}")
            null
        }
        if (result == null || !result.success || result.html.isNullOrBlank()) {
            Log.w(tag, "Token request failed (code=${result?.responseCode})")
            return
        }

        val playToken = try {
            val json = JSONObject(result.html)
            if (!json.optString("status").equals("ok", ignoreCase = true)) {
                Log.w(tag, "Vinovo API returned: ${result.html.take(120)}")
                return
            }
            json.optString("token").trim()
        } catch (e: Exception) {
            Log.w(tag, "Invalid token response: ${result.html.take(120)}")
            return
        }
        if (playToken.isBlank()) return

        val streamUrl = "${dataBase.trimEnd('/')}/stream/${playToken.trimStart('/')}"
        Log.d(tag, "Resolved stream: ${streamUrl.take(100)}")
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = streamUrl,
                type = ExtractorLinkType.VIDEO
            ) {
                this.referer = "$origin/"
                this.quality = Qualities.Unknown.value
            }
        )
    }
}
