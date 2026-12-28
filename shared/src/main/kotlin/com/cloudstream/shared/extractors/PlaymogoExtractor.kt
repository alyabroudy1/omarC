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
 * Playmogo / DoodStream-family embed extractor.
 *
 * The embed page sets JS cookies and exposes a `/pass_md5/<path>/<token>` endpoint.
 * GET that endpoint (same host, session cookies + referer) returns a base URL prefix;
 * the final MP4 is `prefix + <10 random alnum chars>?token=<token>&expiry=<ms>`.
 *
 * Live verification 2026-12-28 returned a valid video/mp4 for the generated URL.
 * Requests go through ProviderHttpService so Cloudflare on playmogo.com can be solved
 * with a host-scoped cookie jar instead of the provider's primary session.
 */
class PlaymogoExtractor(
    override val mainUrl: String = "https://playmogo.com",
    override val name: String = "DoodStream"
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
        val html = doc.html()
        val passPath = Regex("""/pass_md5/[^'"\s<>]+""").find(html)?.value
        if (passPath.isNullOrBlank()) {
            Log.w(tag, "No pass_md5 path in $embedUrl")
            return
        }
        val token = Regex("""token=([A-Za-z0-9]+)&expiry""").find(html)?.groupValues?.get(1)
            ?.takeIf { it.isNotBlank() }
            ?: passPath.trimEnd('/').substringAfterLast('/')
        if (token.isBlank()) {
            Log.w(tag, "No token for pass_md5")
            return
        }

        val passUrl = if (passPath.startsWith("http")) passPath else "$origin$passPath"
        val prefix = try {
            http.getDocument(
                passUrl,
                headers = mapOf(
                    "Referer" to embedUrl,
                    "Accept" to "*/*"
                ),
                rewriteDomain = false
            )?.body()?.text()?.trim()
        } catch (e: Exception) {
            Log.w(tag, "pass_md5 fetch failed: ${e.message}")
            null
        }
        if (prefix.isNullOrBlank() || !prefix.startsWith("http")) {
            Log.w(tag, "Invalid pass_md5 prefix: ${prefix?.take(80)}")
            return
        }

        val expiry = System.currentTimeMillis()
        val random = randomAlnum(10)
        val streamUrl = "$prefix$random?token=$token&expiry=$expiry"
        Log.d(tag, "Resolved stream: ${streamUrl.take(100)}")
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = streamUrl,
                type = ExtractorLinkType.VIDEO
            ) {
                this.referer = embedUrl
                this.quality = Qualities.Unknown.value
            }
        )
    }

    private fun randomAlnum(length: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return buildString(length) {
            for (i in 0 until length) append(chars[Random.nextInt(chars.length)])
        }
    }

    private object Random {
        private val rnd = java.util.Random()
        fun nextInt(bound: Int): Int = rnd.nextInt(bound)
    }
}
