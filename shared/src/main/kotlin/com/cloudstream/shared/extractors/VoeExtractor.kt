package com.cloudstream.shared.extractors

import android.util.Base64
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
 * Voe embed extractor (voe.sx and mirrors).
 *
 * Voe currently answers /e/<code> with a JS redirect page to a rotating mirror
 * (e.g. brittanytotalunder.com). The mirror page carries the payload in a
 * `<script type="application/json">["..."]</script>` blob encrypted with:
 *   ROT13 -> replace tokens with "_" -> strip "_" -> base64 (latin1)
 *   -> subtract 3 from every char code -> reverse -> base64 (utf-8) -> JSON
 * The JSON holds `source` (M3U8) and `direct_access_url` (MP4).
 *
 * All HTTP goes through ProviderHttpService so the embed host gets its own
 * cookie/CF session rather than the provider's primary zone.
 */
class VoeExtractor(
    override val mainUrl: String = "https://voe.sx",
    override val name: String = "Voe"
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

        var currentUrl = url.trim()
        if (currentUrl.startsWith("//")) currentUrl = "https:$currentUrl"
        if (!currentUrl.startsWith("http")) return

        var html = ""
        var finalUrl = currentUrl

        // Follow up to 3 JS/meta redirects (voe.sx -> rotating mirror).
        for (hop in 0..3) {
            finalUrl = currentUrl
            val doc = try {
                http.getDocument(
                    currentUrl,
                    headers = buildMap {
                        if (referer?.isNotBlank() == true && hop == 0) put("Referer", referer)
                    },
                    rewriteDomain = false
                )
            } catch (e: Exception) {
                Log.w(tag, "Fetch failed ($currentUrl): ${e.message}")
                null
            }
            if (doc == null) {
                Log.w(tag, "Empty embed page for $currentUrl")
                return
            }
            html = doc.html()
            val redirect = findJsRedirect(html)
            if (redirect.isNullOrBlank() || redirect == currentUrl) break
            currentUrl = resolveUrl(currentUrl, redirect) ?: break
        }

        val payload = extractEncryptedPayload(html)
        if (payload.isNullOrBlank()) {
            Log.w(tag, "Encrypted payload not found in $finalUrl")
            return
        }

        val decrypted = try {
            JSONObject(decryptVoePayload(payload))
        } catch (e: Exception) {
            Log.w(tag, "Payload decrypt failed: ${e.message}")
            return
        }

        val source = decrypted.optString("source").trim()
        val direct = decrypted.optString("direct_access_url").trim()
        val streamUrl = source.ifBlank { direct }
        if (streamUrl.isBlank()) {
            Log.w(tag, "No source/direct_access_url in payload")
            return
        }

        val origin = try {
            val uri = java.net.URI(finalUrl)
            "${uri.scheme}://${uri.rawAuthority}"
        } catch (_: Exception) {
            mainUrl.trimEnd('/')
        }

        val isHls = streamUrl.contains(".m3u8", ignoreCase = true) ||
            source.isNotBlank()
        Log.d(tag, "Resolved stream: ${streamUrl.take(100)}")
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = streamUrl,
                type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = finalUrl
                this.quality = Qualities.Unknown.value
                this.headers = mapOf("Referer" to finalUrl, "Origin" to origin)
            }
        )
    }

    private fun findJsRedirect(html: String): String? {
        val patterns = listOf(
            Regex("""window\.location\.href\s*=\s*['"]([^'"]+)['"]"""),
            Regex("""location\.href\s*=\s*['"]([^'"]+)['"]"""),
            Regex("""<meta[^>]+http-equiv=["']refresh["'][^>]+content=["'][^"']*url=([^"'>\s]+)""", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val value = p.find(html)?.groupValues?.get(1)?.trim()
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun extractEncryptedPayload(html: String): String? {
        val doc = org.jsoup.Jsoup.parse(html)
        for (script in doc.select("script[type='application/json'], script[type=\"application/json\"]")) {
            val raw = script.data().ifBlank { script.html() }.trim()
            if (raw.isEmpty()) continue
            val start = raw.indexOf("[\"")
            val end = raw.lastIndexOf("\"]")
            if (start >= 0 && end > start + 2) {
                return raw.substring(start + 2, end)
            }
            // Also accept a plain JSON string containing the payload.
            if (raw.startsWith("\"") && raw.endsWith("\"")) {
                val inner = raw.substring(1, raw.length - 1)
                if (inner.length > 32) return inner
            }
        }
        return null
    }

    private fun decryptVoePayload(encoded: String): String {
        var s = rot13(encoded)
        for (token in listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")) {
            s = s.replace(token, "_")
        }
        s = s.replace("_", "")
        val first = Base64.decode(s, Base64.DEFAULT)
        val shifted = first.toString(Charsets.ISO_8859_1)
            .map { (it.code - 3).toChar() }
            .joinToString("")
            .reversed()
        return String(Base64.decode(shifted, Base64.DEFAULT), Charsets.UTF_8)
    }

    private fun rot13(input: String): String = buildString(input.length) {
        for (c in input) {
            when (c) {
                in 'A'..'Z' -> append(((c.code - 'A'.code + 13) % 26 + 'A'.code).toChar())
                in 'a'..'z' -> append(((c.code - 'a'.code + 13) % 26 + 'a'.code).toChar())
                else -> append(c)
            }
        }
    }

    private fun resolveUrl(base: String, candidate: String): String? = try {
        java.net.URI(base).resolve(candidate).toString()
    } catch (_: Exception) {
        when {
            candidate.startsWith("//") -> "https:$candidate"
            candidate.startsWith("http") -> candidate
            else -> null
        }
    }
}
