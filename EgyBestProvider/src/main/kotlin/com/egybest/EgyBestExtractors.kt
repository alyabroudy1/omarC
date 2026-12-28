package com.egybest

import android.util.Log
import com.cloudstream.shared.service.ProviderHttpServiceHolder
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * EgyBest's own player: https://mycima-my.com/?edn_player=<token>
 *
 * Verified live (2026-12-26): the page is an ArtPlayer shell that carries the direct
 * file in `const videoUrl = "https://ednlink.cddn.space/watch/....mp4"`, plus quality
 * variants built client-side by replacing 'v.mp4' with '1080.mp4'/'720.mp4'/etc.
 * M3U8 sources are also supported by the same page (checked with `.includes('.m3u8')`).
 *
 * All HTTP goes through the shared ProviderHttpService so the CF session applies.
 */
class EdnPlayerExtractor : ExtractorApi() {
    override val name = "EgyBest"
    override val mainUrl = "https://mycima-my.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val http = ProviderHttpServiceHolder.getInstance()
        if (http == null) {
            Log.w("[EgyBest]", "ProviderHttpService not initialized")
            return
        }
        val effectiveReferer = referer?.takeIf { it.isNotBlank() } ?: "https://egybesttv.click/"
        val html = try {
            http.getDocument(
                url,
                headers = mapOf("Referer" to effectiveReferer),
                rewriteDomain = false
            )?.html()
        } catch (e: Exception) {
            Log.w("[EgyBest]", "httpService fetch failed: ${e.message}")
            null
        }
        if (html.isNullOrBlank()) {
            Log.w("[EgyBest]", "Empty player page for $url")
            return
        }

        val videoUrl = Regex("""videoUrl\s*=\s*["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)
            ?.replace("\\/", "/")
            ?.trim()
        if (videoUrl.isNullOrEmpty() || !videoUrl.startsWith("http")) {
            Log.w("[EgyBest]", "No videoUrl found in player page")
            return
        }

        val linkReferer = "https://egybesttv.click/"

        if (videoUrl.contains(".m3u8", ignoreCase = true)) {
            for (link in com.lagradost.cloudstream3.utils.M3u8Helper.generateM3u8(
                source = name,
                streamUrl = videoUrl,
                referer = linkReferer,
                name = name
            )) {
                callback(link)
            }
        } else {
            callback(
                newExtractorLink(
                    source = name,
                    name = name,
                    url = videoUrl,
                    type = ExtractorLinkType.VIDEO
                ) {
                    this.referer = linkReferer
                }
            )
            // Quality variants — mirrors the page's own `videoUrl.replace('v.mp4', '<q>.mp4')` logic
            if (videoUrl.contains("v.mp4")) {
                for (quality in listOf("1080", "720", "480", "360")) {
                    val variant = videoUrl.replace("v.mp4", "${quality}.mp4")
                    if (variant != videoUrl) {
                        callback(
                            newExtractorLink(
                                source = name,
                                name = "$name ${quality}p",
                                url = variant,
                                type = ExtractorLinkType.VIDEO
                            ) {
                                this.referer = linkReferer
                                this.quality = getQualityFromName(quality)
                            }
                        )
                    }
                }
            }
        }
    }
}
