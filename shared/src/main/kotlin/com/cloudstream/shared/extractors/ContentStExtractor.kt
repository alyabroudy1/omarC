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
import java.security.MessageDigest

/**
 * MySeed / content.st embed extractor.
 *
 * Verified live 2026-12-28:
 *  1. Embed HTML contains `<script type="application/json" id="pcfg">` with a
 *     `plan` object, `pk`, `pe` and `id`.
 *  2. `pd` = lowercase SHA-256 hex of `JSON.stringify(plan)` (the exact compact
 *     JSON object as present in the page).
 *  3. POST JSON `{"bc":"","pd":...,"pk":...,"pe":...}` to `/x/k/<id>` with
 *     Referer/Origin set to the embed and a mobile UA returns
 *     `{"ok":true,"src":"https://cdn.content.st/...m3u8"}`.
 */
class ContentStExtractor(
    override val mainUrl: String = "https://content.st",
    override val name: String = "MySeed"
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

        val pcfgScript = doc.getElementById("pcfg")
            ?: doc.selectFirst("script[type='application/json']")
        val pcfgRaw = pcfgScript?.let { it.data().ifBlank { it.html() } }?.trim().orEmpty()
        if (pcfgRaw.isEmpty()) {
            Log.w(tag, "No pcfg JSON in $embedUrl")
            return
        }

        val cfg = try {
            JSONObject(pcfgRaw)
        } catch (e: Exception) {
            Log.w(tag, "Invalid pcfg JSON: ${e.message}")
            return
        }

        val id = cfg.optString("id").trim()
        if (id.isEmpty()) {
            Log.w(tag, "Missing pcfg id")
            return
        }

        // Prefer the exact JSON text of the plan object: JS JSON.stringify preserves
        // source key order, and reserializing through a map could alter it.
        val planRaw = extractRawJsonProperty(pcfgRaw, "plan")
            ?: cfg.optJSONObject("plan")?.toString()
            ?: cfg.opt("plan")?.toString()
        val pk = cfg.optString("pk").trim()
        val pe = cfg.opt("pe")
        if (planRaw == null || pk.isEmpty() || pe == null) {
            Log.w(tag, "Missing plan/pk/pe in pcfg")
            return
        }

        val pd = sha256Hex(planRaw)
        val payload = JSONObject()
            .put("bc", "")
            .put("pd", pd)
            .put("pk", pk)
            .put("pe", pe)
            .toString()

        val postUrl = "$origin/x/k/$id"
        val result = try {
            http.postJsonDebug(
                postUrl,
                payload,
                referer = embedUrl,
                headers = mapOf(
                    "Accept" to "application/json",
                    "Origin" to origin,
                    "User-Agent" to MOBILE_UA
                ),
                rewriteDomain = false
            )
        } catch (e: Exception) {
            Log.w(tag, "Stream request failed: ${e.message}")
            null
        }
        if (result == null || !result.success || result.html.isNullOrBlank()) {
            Log.w(tag, "Stream request failed (code=${result?.responseCode})")
            return
        }

        val src = try {
            val json = JSONObject(result.html)
            if (json.has("ok") && !json.optBoolean("ok")) {
                Log.w(tag, "API returned not ok: ${result.html.take(120)}")
                return
            }
            json.optString("src").trim()
        } catch (e: Exception) {
            Log.w(tag, "Invalid stream response: ${result.html.take(120)}")
            return
        }
        if (src.isBlank()) return

        val streamUrl = when {
            src.startsWith("//") -> "https:$src"
            src.startsWith("http") -> src
            src.startsWith("/") -> "$origin$src"
            else -> "$origin/$src"
        }
        val isHls = streamUrl.contains(".m3u8", ignoreCase = true)
        Log.d(tag, "Resolved stream: ${streamUrl.take(100)}")
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = streamUrl,
                type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = "$origin/"
                this.quality = Qualities.Unknown.value
            }
        )
    }

    /**
     * Return the exact raw JSON value for a top-level key, preserving key order and
     * escaping. Only handles object/array values; scalars are left to JSONObject.
     */
    private fun extractRawJsonProperty(json: String, key: String): String? {
        val keyPattern = Regex(""""${Regex.escape(key)}"\s*:""")
        val match = keyPattern.find(json) ?: return null
        var i = match.range.last + 1
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length) return null
        val open = json[i]
        if (open != '{' && open != '[') return null
        val close = if (open == '{') '}' else ']'
        val start = i
        var depth = 0
        var inString = false
        var escaped = false
        while (i < json.length) {
            val c = json[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) return json.substring(start, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
