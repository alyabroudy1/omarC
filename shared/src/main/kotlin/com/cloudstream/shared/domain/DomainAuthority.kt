package com.cloudstream.shared.domain

import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure domain-policy and provenance registry for a provider's HTTP/WebView stack.
 *
 * Replaces ad-hoc string heuristics (fuzzy spelling / consonant matching) with explicit
 * provenance tracking:
 * 1. **Cookie Zone Scope ([sameCookieZone])**: Strict RFC 6265 / Cloudflare `eTLD+1` boundary.
 *    Subdomains of the same registrable domain share `cf_clearance`; distinct registrable domains
 *    never share `cf_clearance`.
 * 2. **Provenance-Based Brand Trust ([isAuthorizedBrandPair])**: Domains are trusted as siblings
 *    of the active provider only when registered through an explicit authority edge:
 *    - Configured origin (`fallbackDomain`, `trustedDomains`, remote config)
 *    - Catalog links parsed out of an authenticated provider document (e.g. old-domain episodes
 *      like `fasel-hds.care/episodes/...` linked from `faslhds.cam`)
 *    - Validated HTTP / meta-refresh redirects from an already-authorized host
 * 3. **Primary Domain Promotion Policy ([canPromoteToPrimaryDomain])**: Prevents third-party
 *    embed hosts (`vidspeeds.org`, `uqload.*`, `scdns.io`, etc.), challenge hosts, or `/embed-`
 *    player paths from ever overwriting the provider's primary `mainUrl` or remote config JSON.
 */
class DomainAuthority {

    private val authorizedZones: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var primaryDomain: String = ""

    fun setPrimaryDomain(hostOrUrl: String) {
        val clean = normalizeHost(hostOrUrl)
        if (clean.isBlank()) return
        primaryDomain = clean
        val reg = registrableDomain(clean)
        if (reg.isNotBlank()) authorizedZones.add(reg)
    }

    fun getPrimaryDomain(): String = primaryDomain

    /** Register a domain from explicit provider configuration (fallback, trustedDomains, remote JSON). */
    fun registerConfiguredDomain(hostOrUrl: String) {
        val reg = registrableDomain(hostOrUrl)
        if (reg.isNotBlank() && isEligibleContentDomain(reg)) {
            authorizedZones.add(reg)
        }
    }

    /**
     * Register a host discovered inside an authenticated provider catalog/detail HTML page
     * (e.g. an episode link `https://fasel-hds.care/episodes/ep1` parsed from `faslhds.cam`).
     * Automatically ignores third-party embed/CDN/ad hosts so they never enter brand trust.
     */
    fun registerCatalogLinkedUrl(url: String) {
        if (!canPromoteToPrimaryDomain(url)) return
        val reg = registrableDomain(url)
        if (reg.isNotBlank()) {
            authorizedZones.add(reg)
        }
    }

    /** Register provenance for a redirect target from an already-authorized provider host. */
    fun registerRedirectTarget(targetUrlOrHost: String) {
        if (!canPromoteToPrimaryDomain(targetUrlOrHost)) return
        val reg = registrableDomain(targetUrlOrHost)
        if (reg.isNotBlank()) {
            authorizedZones.add(reg)
        }
    }

    /**
     * Deterministic brand-trust check (zero fuzzy string heuristics):
     * True iff both hosts share the same registrable domain, share the exact same base label,
     * or are both explicitly registered in this provider's provenance graph.
     */
    fun isAuthorizedBrandPair(hostOrUrl1: String, hostOrUrl2: String): Boolean {
        val reg1 = registrableDomain(hostOrUrl1)
        val reg2 = registrableDomain(hostOrUrl2)
        if (reg1.isEmpty() || reg2.isEmpty()) return false
        if (reg1 == reg2) return true

        val base1 = baseLabel(reg1)
        val base2 = baseLabel(reg2)
        if (base1.isNotEmpty() && base1 == base2 && isEligibleContentDomain(reg1) && isEligibleContentDomain(reg2)) {
            return true
        }

        val primaryReg = registrableDomain(primaryDomain)
        val d1Known = reg1 == primaryReg || reg1 in authorizedZones
        val d2Known = reg2 == primaryReg || reg2 in authorizedZones
        return d1Known && d2Known
    }

    fun getAuthorizedZones(): Set<String> = authorizedZones.toSet()

    fun clear() {
        primaryDomain = ""
        authorizedZones.clear()
    }

    companion object {
        private val MULTI_PART_TLDS = setOf(
            "co.uk", "co.jp", "co.kr", "co.nz", "co.za",
            "com.au", "com.br", "com.mx", "com.sg", "com.hk",
            "org.uk", "net.uk", "gov.uk", "ac.uk",
            "or.jp", "ne.jp", "go.jp", "ac.jp"
        )

        /**
         * Third-party video embed hosts, CDNs, ad networks, and infra hosts that must NEVER
         * be promoted to a provider's primary `mainUrl` or trusted as a provider mirror.
         */
        private val NON_PROVIDER_HOST_LABELS = setOf(
            "cloudflare", "vidspeeds", "vidspeed", "uqload", "dood", "doodstream",
            "streamwish", "filemoon", "vidhide", "earnvids", "savefiles", "megamax",
            "govid", "scdns", "vidbm", "voe", "mixdrop", "mp4upload", "ok", "vk",
            "dailymotion", "youtube", "youtu", "google", "googlesyndication",
            "doubleclick", "popads", "tmdb", "themoviedb", "imgur", "wp"
        )

        private val EMBED_ONLY_PATH_MARKERS = listOf(
            "/embed-", "/embed/", "/e/", "/v/", "/d/"
        )

        fun normalizeHost(hostOrUrl: String): String {
            val trimmed = hostOrUrl.trim()
            if (trimmed.isEmpty()) return ""
            val host = if (trimmed.contains("://")) {
                try { URI(trimmed).host } catch (_: Exception) { null }
                    ?: trimmed.substringAfter("://").substringBefore("/").substringBefore("?")
            } else {
                trimmed.substringBefore("/").substringBefore("?")
            }
            return host.substringBefore(":").lowercase().removePrefix("www.").trim('.')
        }

        fun registrableDomain(hostOrUrl: String): String {
            val host = normalizeHost(hostOrUrl)
            if (host.isEmpty()) return ""
            val parts = host.split(".").filter { it.isNotBlank() }
            return when {
                parts.size >= 3 && parts.takeLast(2).joinToString(".") in MULTI_PART_TLDS ->
                    parts.takeLast(3).joinToString(".")
                parts.size >= 2 ->
                    parts.takeLast(2).joinToString(".")
                else -> host
            }
        }

        fun baseLabel(hostOrUrl: String): String {
            val reg = registrableDomain(hostOrUrl)
            if (reg.isEmpty()) return ""
            return reg.substringBefore(".")
        }

        fun sameCookieZone(hostOrUrl1: String, hostOrUrl2: String): Boolean {
            val r1 = registrableDomain(hostOrUrl1)
            val r2 = registrableDomain(hostOrUrl2)
            return r1.isNotEmpty() && r1 == r2
        }

        fun isEligibleContentDomain(hostOrUrl: String): Boolean {
            val host = normalizeHost(hostOrUrl)
            if (!DomainManager.isValidProviderDomain(host)) return false
            val label = baseLabel(host)
            if (label in NON_PROVIDER_HOST_LABELS) return false
            return true
        }

        /**
         * Returns true iff [urlOrHost] is a legitimate provider site domain suitable for primary
         * domain promotion or mirror registration (not Cloudflare, not a third-party video host,
         * and not an `/embed-` player URL).
         */
        fun canPromoteToPrimaryDomain(urlOrHost: String): Boolean {
            if (!isEligibleContentDomain(urlOrHost)) return false
            if (urlOrHost.contains("://")) {
                val path = try { URI(urlOrHost).rawPath?.lowercase().orEmpty() } catch (_: Exception) { "" }
                if (EMBED_ONLY_PATH_MARKERS.any { path.startsWith(it) || path.contains(it) }) {
                    return false
                }
            }
            return true
        }
    }
}
