package com.cloudstream.shared.network

import com.cloudstream.shared.domain.DomainAuthority
import okhttp3.Interceptor
import okhttp3.Response

/**
 * OkHttp network interceptor enforcing per-hop cookie & header isolation across HTTP redirects:
 * 1. Strips any inherited `Cookie` header on every hop so a `301`/`302`/`307`/`308` redirect
 *    from Domain A to Domain B never leaks Domain A's `cf_clearance` onto Domain B.
 * 2. Attaches cookies strictly for the current hop's host (`hopReq.url.host`).
 * 3. Enforces a single case-insensitive `User-Agent` header (preventing duplicate
 *    `"User-Agent"` + `"user-agent"` headers on the wire).
 * 4. Keeps `Referer` aligned when redirecting away from the initial origin zone.
 */
class PerHopHttpInterceptor(
    initialOriginHost: String?,
    private val userAgent: String,
    private val callerExplicitCookie: String? = null,
    private val cookiesForHost: (String) -> Map<String, String>,
) : Interceptor {

    private val cleanInitial: String = initialOriginHost?.let { DomainAuthority.normalizeHost(it) }.orEmpty()

    override fun intercept(chain: Interceptor.Chain): Response {
        val hopReq = chain.request()
        val hopHost = hopReq.url.host
        val sameZoneAsInitial = cleanInitial.isNotBlank() &&
            DomainAuthority.sameCookieZone(hopHost, cleanInitial)

        val cookieHeader = if (sameZoneAsInitial && !callerExplicitCookie.isNullOrBlank()) {
            callerExplicitCookie
        } else {
            val map = cookiesForHost(hopHost)
            if (map.isNotEmpty()) map.entries.joinToString("; ") { "${it.key}=${it.value}" } else null
        }

        val rebuilt = hopReq.newBuilder().apply {
            removeHeader("Cookie")
            if (!cookieHeader.isNullOrBlank()) {
                header("Cookie", cookieHeader)
            }
            if (userAgent.isNotBlank()) {
                header("User-Agent", userAgent)
            }
            if (!sameZoneAsInitial && cleanInitial.isNotBlank()) {
                val prevRef = hopReq.header("Referer").orEmpty()
                if (prevRef.isNotBlank() && DomainAuthority.sameCookieZone(prevRef, cleanInitial)) {
                    header("Referer", "https://$hopHost/")
                }
            }
        }.build()

        return chain.proceed(rebuilt)
    }
}
