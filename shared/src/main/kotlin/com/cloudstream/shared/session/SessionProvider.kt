package com.cloudstream.shared.session

import com.cloudstream.shared.logging.ProviderLogger
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * SINGLE SOURCE OF TRUTH for all session data across the provider.
 *
 * Separates two distinct concepts that previously got conflated during domain migrations:
 * 1. **Cookie Zone Scope ([areSameRegistrableDomain])**:
 *    Cloudflare binds `cf_clearance` to a registrable domain (e.g. `*.faselhdx.xyz` or
 *    `*.faslhds.cam`). Subdomains share the primary [SessionState.cookies], while sibling/archive
 *    mirror domains on a different registrable domain (e.g. `fasel-hds.care`) keep their own
 *    isolated cookie jar in [hostCookies] so neither domain overwrites or leaks `cf_clearance`
 *    onto the other.
 * 2. **Provider Brand Trust ([isSameProviderBrand] / [trustedBrandDomains])**:
 *    Tracks sibling and historical domains belonging to the same provider (even across TLD or
 *    spelling changes like `faslhds.cam` <-> `fasel-hds.care` or `arabseed.show` <-> `asd.pics`)
 *    so WebView sniffers allow legitimate same-provider player redirects silently.
 */
object SessionProvider {
    private const val TAG = "SessionProvider"

    private data class HostCookieJar(
        val cookies: Map<String, String>,
        val updatedAtMs: Long,
    )

    @Volatile
    private var currentSession: SessionState? = null

    /** Same-registrable-domain subdomain aliases that share cookies with the primary domain */
    private val domainAliases: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Per-registrable-domain isolated cookie jars (for secondary/archive mirror hosts) */
    private val hostCookies = ConcurrentHashMap<String, HostCookieJar>()

    /** Registrable domains known to belong to the active provider brand */
    private val trustedBrandDomains: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Multi-part TLDs that need 3 labels for the registrable domain */
    private val MULTI_PART_TLDS = setOf(
        "co.uk", "co.jp", "co.kr", "co.nz", "co.za",
        "com.au", "com.br", "com.mx", "com.sg", "com.hk",
        "org.uk", "net.uk", "gov.uk", "ac.uk",
        "or.jp", "ne.jp", "go.jp", "ac.jp"
    )

    /**
     * Initialize the session provider with a session state.
     * Called by ProviderHttpService after CF challenge is solved or loaded from disk.
     */
    fun initialize(session: SessionState) {
        ProviderLogger.d(TAG, "initialize", "Session initialized",
            "domain" to session.domain,
            "hasCookies" to session.cookies.isNotEmpty(),
            "uaHash" to session.userAgent.hashCode())
        currentSession = session
        syncPrimarySessionToHostJar(session)
    }

    private fun syncPrimarySessionToHostJar(session: SessionState) {
        val reg = extractRegistrableDomain(session.domain)
        if (reg.isNotBlank()) {
            trustedBrandDomains.add(reg)
            if (session.cookies.isNotEmpty()) {
                val ts = if (session.cookieTimestamp > 0L) session.cookieTimestamp else System.currentTimeMillis()
                hostCookies[reg] = HostCookieJar(session.cookies.toMap(), ts)
            } else {
                hostCookies.remove(reg)
            }
        }
    }

    /** Normalize a URL or host down to lowercase host without `www.` or port. */
    fun cleanHost(domainOrUrl: String): String {
        val trimmed = domainOrUrl.trim()
        if (trimmed.isEmpty()) return ""
        val host = if (trimmed.contains("://")) {
            try { URI(trimmed).host } catch (_: Exception) { null }
                ?: trimmed.substringAfter("://").substringBefore("/").substringBefore("?")
        } else {
            trimmed.substringBefore("/").substringBefore("?")
        }
        return host.substringBefore(":").lowercase().removePrefix("www.").trim('.')
    }

    /**
     * Extract registrable domain (eTLD+1) from a host or URL.
     * Examples:
     * - "web318x.faselhdx.xyz" -> "faselhdx.xyz"
     * - "https://www.faslhds.cam/movies" -> "faslhds.cam"
     * - "fasel-hds.care" -> "fasel-hds.care"
     * - "a.b.example.co.uk" -> "example.co.uk"
     */
    fun extractRegistrableDomain(domainOrUrl: String): String {
        val host = cleanHost(domainOrUrl)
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

    /**
     * True iff [domain1] and [domain2] share the exact same registrable domain (Cloudflare zone).
     * Examples:
     * - "web312x.faselhdx.xyz" & "web318x.faselhdx.xyz" -> true
     * - "www.faslhds.cam" & "faslhds.cam" -> true
     * - "faslhds.cam" & "fasel-hds.care" -> false
     * - "faselhds.biz" & "faselhds.xyz" -> false
     */
    fun areSameRegistrableDomain(domain1: String, domain2: String): Boolean {
        val r1 = extractRegistrableDomain(domain1)
        val r2 = extractRegistrableDomain(domain2)
        return r1.isNotEmpty() && r1 == r2
    }

    /**
     * Extract base brand label from full domain (strips subdomains and TLD).
     * Examples:
     * - "qq.laroza.cfd" -> "laroza"
     * - "www.example.com" -> "example"
     * - "example.co.uk" -> "example"
     */
    fun extractBaseDomain(domain: String): String {
        val reg = extractRegistrableDomain(domain)
        if (reg.isEmpty()) return ""
        return reg.substringBefore(".")
    }

    /**
     * Check if two domains share the exact same base label (ignoring TLD).
     */
    fun areDomainsRelated(domain1: String, domain2: String): Boolean {
        val base1 = extractBaseDomain(domain1)
        val base2 = extractBaseDomain(domain2)
        val related = base1 == base2 && base1.isNotEmpty()

        ProviderLogger.d(TAG, "areDomainsRelated", "Domain comparison",
            "domain1" to domain1,
            "domain2" to domain2,
            "base1" to base1,
            "base2" to base2,
            "related" to related)

        return related
    }

    /**
     * Register a domain as belonging to the active provider brand (without mixing its cookies
     * into another registrable domain's `cf_clearance`).
     */
    fun addTrustedBrandDomain(domainOrUrl: String) {
        val reg = extractRegistrableDomain(domainOrUrl)
        if (reg.isNotBlank()) {
            trustedBrandDomains.add(reg)
        }
    }

    /**
     * True when [domain1] and [domain2] belong to the same provider brand — used by WebView
     * redirect guards so legitimate sibling/migrated domains (e.g. `faslhds.cam` <-> `fasel-hds.care`,
     * or `arabseed.show` <-> `asd.pics` once registered) never trigger cross-domain ad block dialogs.
     */
    fun isSameProviderBrand(domain1: String, domain2: String): Boolean {
        val reg1 = extractRegistrableDomain(domain1)
        val reg2 = extractRegistrableDomain(domain2)
        if (reg1.isEmpty() || reg2.isEmpty()) return false
        if (reg1 == reg2) return true

        val stem1 = extractBaseDomain(reg1).replace("-", "")
        val stem2 = extractBaseDomain(reg2).replace("-", "")
        if (stem1.isNotEmpty() && stem1 == stem2) return true

        // Handle minor vowel/plural/suffix brand mutations (e.g. "fasel-hd", "faselhds", "faslhds", "faselhdx")
        if (stem1.length >= 6 && stem2.length >= 6) {
            if (abs(stem1.length - stem2.length) <= 1 && isEditDistanceAtMostOne(stem1, stem2)) return true
            val skel1 = brandConsonantSkeleton(stem1)
            val skel2 = brandConsonantSkeleton(stem2)
            if (skel1.length >= 4 && skel1 == skel2) return true
        }

        val mainReg = currentSession?.domain?.let { extractRegistrableDomain(it) }.orEmpty()
        val d1Trusted = reg1 == mainReg || reg1 in trustedBrandDomains
        val d2Trusted = reg2 == mainReg || reg2 in trustedBrandDomains
        return d1Trusted && d2Trusted
    }

    private fun brandConsonantSkeleton(stem: String): String {
        val noVowels = buildString(stem.length) {
            for (ch in stem.lowercase()) {
                if (ch !in "aeiou-") append(ch)
            }
        }
        return if (noVowels.length > 4) noVowels.trimEnd('s', 'x') else noVowels
    }

    private fun isEditDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        if (abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++
                j++
            } else {
                if (++edits > 1) return false
                when {
                    a.length > b.length -> i++
                    b.length > a.length -> j++
                    else -> {
                        i++
                        j++
                    }
                }
            }
        }
        if (i < a.length || j < b.length) edits++
        return edits <= 1
    }

    /**
     * Store or merge cookies for a specific host/URL in its own registrable-domain cookie jar.
     * Does NOT overwrite the primary [SessionState] if [domainOrUrl] is a secondary mirror domain.
     */
    fun storeHostCookies(
        domainOrUrl: String,
        cookies: Map<String, String>,
        replace: Boolean = false,
    ) {
        if (cookies.isEmpty()) return
        val reg = extractRegistrableDomain(domainOrUrl)
        if (reg.isBlank()) return
        trustedBrandDomains.add(reg)
        val base = if (replace) emptyMap() else getValidHostCookies(reg)
        hostCookies[reg] = HostCookieJar(base + cookies, System.currentTimeMillis())
        ProviderLogger.d(TAG, "storeHostCookies", "Stored host-scoped cookies",
            "registrableDomain" to reg,
            "count" to (base.size + cookies.size),
            "replace" to replace)
    }

    /** Evict cached cookies for a specific secondary host/URL without touching other domains. */
    fun invalidateHostCookies(domainOrUrl: String) {
        val reg = extractRegistrableDomain(domainOrUrl)
        if (reg.isNotBlank()) {
            hostCookies.remove(reg)
        }
    }

    /** Age in ms of valid cookies for [domainOrUrl], or null if none / expired. */
    fun getHostCookieAgeMs(domainOrUrl: String): Long? {
        val reg = extractRegistrableDomain(domainOrUrl)
        if (reg.isBlank()) return null
        val session = currentSession
        if (session != null && areSameRegistrableDomain(reg, session.domain)) {
            if (!session.isExpired() && session.cookies.isNotEmpty() && session.cookieTimestamp > 0L) {
                return System.currentTimeMillis() - session.cookieTimestamp
            }
        }
        val entry = hostCookies[reg] ?: return null
        val age = System.currentTimeMillis() - entry.updatedAtMs
        return if (age <= SessionState.COOKIE_TTL_MS && entry.cookies.isNotEmpty()) age else null
    }

    private fun getValidHostCookies(registrableDomain: String): Map<String, String> {
        val entry = hostCookies[registrableDomain] ?: return emptyMap()
        if (System.currentTimeMillis() - entry.updatedAtMs > SessionState.COOKIE_TTL_MS) {
            hostCookies.remove(registrableDomain)
            return emptyMap()
        }
        return entry.cookies
    }

    /**
     * Add a domain alias.
     * - Always registers [aliasDomain] as a trusted brand domain (for WebView redirect trust).
     * - Only adds to [domainAliases] (cookie mirroring) when [aliasDomain] shares the same
     *   registrable domain as `currentSession.domain` so `cf_clearance` is never injected onto
     *   an unrelated Cloudflare zone.
     */
    fun addDomainAlias(aliasDomain: String) {
        val cleanAlias = cleanHost(aliasDomain)
        if (cleanAlias.isBlank()) return
        addTrustedBrandDomain(cleanAlias)

        val mainDomain = currentSession?.domain
        if (mainDomain == null) {
            ProviderLogger.w(TAG, "addDomainAlias", "No main domain, registered brand trust only",
                "alias" to cleanAlias)
            return
        }
        if (cleanAlias == cleanHost(mainDomain)) return

        if (!areSameRegistrableDomain(cleanAlias, mainDomain)) {
            ProviderLogger.d(TAG, "addDomainAlias",
                "Different registrable domain — added to trusted brands without cross-zone cookie sharing",
                "alias" to cleanAlias,
                "main" to mainDomain)
            return
        }

        if (domainAliases.add(cleanAlias)) {
            ProviderLogger.i(TAG, "addDomainAlias", "Added same-zone subdomain alias",
                "alias" to cleanAlias,
                "main" to mainDomain,
                "totalAliases" to domainAliases.size)
        }
    }

    /**
     * Get cookies strictly valid for [domain] (host or URL):
     * - Same registrable domain as primary session -> primary session cookies.
     * - Secondary mirror registrable domain -> its own isolated [hostCookies] entry (if solved).
     * - Unrelated third-party host -> emptyMap().
     */
    fun getCookiesForDomain(domain: String): Map<String, String> {
        val reqReg = extractRegistrableDomain(domain)
        if (reqReg.isBlank()) return emptyMap()

        val session = currentSession
        if (session != null && areSameRegistrableDomain(reqReg, session.domain)) {
            val cleanReq = cleanHost(domain)
            if (cleanReq != cleanHost(session.domain)) {
                domainAliases.add(cleanReq)
            }
            if (!session.isExpired() && session.cookies.isNotEmpty()) {
                return session.cookies
            }
        }

        val isolated = getValidHostCookies(reqReg)
        if (isolated.isNotEmpty()) {
            ProviderLogger.d(TAG, "getCookiesForDomain", "Returning isolated host cookies",
                "requestDomain" to domain,
                "registrableDomain" to reqReg,
                "cookieCount" to isolated.size)
            return isolated
        }

        return emptyMap()
    }

    fun getCookiesForUrl(url: String): Map<String, String> = getCookiesForDomain(url)

    fun buildCookieHeaderForUrl(url: String): String? {
        val cookies = getCookiesForUrl(url)
        if (cookies.isEmpty()) return null
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** Get all same-zone subdomain aliases. */
    fun getDomainAliases(): Set<String> = domainAliases.toSet()

    /** Clear all subdomain aliases. */
    fun clearDomainAliases() {
        val count = domainAliases.size
        domainAliases.clear()
        ProviderLogger.d(TAG, "clearDomainAliases", "Cleared all aliases", "count" to count)
    }

    /** Update the current primary session with new data. */
    fun update(session: SessionState) {
        ProviderLogger.d(TAG, "update", "Session updated",
            "domain" to session.domain,
            "hasCookies" to session.cookies.isNotEmpty())
        currentSession = session
        syncPrimarySessionToHostJar(session)
    }

    fun getSession(): SessionState? = currentSession

    fun getUserAgent(): String {
        return currentSession?.userAgent ?: run {
            ProviderLogger.w(TAG, "getUserAgent", "No session, using default UA")
            com.cloudstream.shared.provider.UNIFIED_USER_AGENT
        }
    }

    fun getCookies(): Map<String, String> {
        return currentSession?.cookies ?: emptyMap()
    }

    fun buildCookieHeader(): String? {
        val cookies = currentSession?.cookies
        if (cookies.isNullOrEmpty()) return null
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun getDomain(): String? = currentSession?.domain

    fun hasValidSession(): Boolean {
        val session = currentSession
        return session != null && session.cookies.isNotEmpty() && !session.isExpired()
    }

    fun clear() {
        ProviderLogger.d(TAG, "clear", "Session cleared")
        currentSession = null
        domainAliases.clear()
        hostCookies.clear()
        trustedBrandDomains.clear()
    }
}
