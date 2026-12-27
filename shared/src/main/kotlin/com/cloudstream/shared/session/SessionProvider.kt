package com.cloudstream.shared.session

import com.cloudstream.shared.cookie.ZoneCookieJar
import com.cloudstream.shared.domain.DomainAuthority
import com.cloudstream.shared.logging.ProviderLogger
import java.util.concurrent.ConcurrentHashMap

/**
 * Facade over [DomainAuthority] and [ZoneCookieJar] providing a single source of truth
 * for active session cookies, User-Agent, and provenance-based brand trust.
 *
 * Delegates all domain normalization, provenance checks, and `eTLD+1` cookie isolation
 * to [DomainAuthority] and [ZoneCookieJar] — zero ad-hoc string heuristics.
 */
object SessionProvider {
    private const val TAG = "SessionProvider"

    @Volatile
    private var currentSession: SessionState? = null

    /** Same-registrable-domain subdomain aliases that share cookies with the primary domain */
    private val domainAliases: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val cookieJar = ZoneCookieJar()
    private val domainAuthority = DomainAuthority()

    fun initialize(session: SessionState) {
        ProviderLogger.d(TAG, "initialize", "Session initialized",
            "domain" to session.domain,
            "hasCookies" to session.cookies.isNotEmpty(),
            "uaHash" to session.userAgent.hashCode())
        currentSession = session
        syncPrimarySession(session)
    }

    private fun syncPrimarySession(session: SessionState) {
        domainAuthority.setPrimaryDomain(session.domain)
        val ts = if (session.cookieTimestamp > 0L) session.cookieTimestamp else System.currentTimeMillis()
        cookieJar.put(session.domain, session.cookies, replace = true, timestampMs = ts)
    }

    fun cleanHost(domainOrUrl: String): String = DomainAuthority.normalizeHost(domainOrUrl)

    fun extractRegistrableDomain(domainOrUrl: String): String =
        DomainAuthority.registrableDomain(domainOrUrl)

    fun areSameRegistrableDomain(domain1: String, domain2: String): Boolean =
        DomainAuthority.sameCookieZone(domain1, domain2)

    fun extractBaseDomain(domain: String): String = DomainAuthority.baseLabel(domain)

    fun areDomainsRelated(domain1: String, domain2: String): Boolean {
        val base1 = extractBaseDomain(domain1)
        val base2 = extractBaseDomain(domain2)
        return base1.isNotEmpty() && base1 == base2
    }

    /** Register a configured domain (fallbackDomain, trustedDomains, remote JSON). */
    fun addTrustedBrandDomain(domainOrUrl: String) {
        domainAuthority.registerConfiguredDomain(domainOrUrl)
    }

    /** Register a catalog-linked content host discovered in an authenticated provider document. */
    fun registerCatalogLinkedUrl(url: String) {
        domainAuthority.registerCatalogLinkedUrl(url)
    }

    /** Register a validated redirect target from an authorized provider host. */
    fun registerRedirectTarget(targetUrlOrHost: String) {
        domainAuthority.registerRedirectTarget(targetUrlOrHost)
    }

    /** Deterministic provenance-based brand trust (used by WebView redirect guards). */
    fun isSameProviderBrand(domain1: String, domain2: String): Boolean =
        domainAuthority.isAuthorizedBrandPair(domain1, domain2)

    fun storeHostCookies(
        domainOrUrl: String,
        cookies: Map<String, String>,
        replace: Boolean = false,
    ) {
        if (cookies.isEmpty()) return
        domainAuthority.registerRedirectTarget(domainOrUrl)
        cookieJar.put(domainOrUrl, cookies, replace = replace)
    }

    fun invalidateHostCookies(domainOrUrl: String) {
        cookieJar.invalidate(domainOrUrl)
    }

    fun getHostCookieAgeMs(domainOrUrl: String): Long? {
        val session = currentSession
        if (session != null && areSameRegistrableDomain(domainOrUrl, session.domain)) {
            if (!session.isExpired() && session.cookies.isNotEmpty() && session.cookieTimestamp > 0L) {
                return System.currentTimeMillis() - session.cookieTimestamp
            }
        }
        return cookieJar.ageMs(domainOrUrl)
    }

    fun addDomainAlias(aliasDomain: String) {
        val cleanAlias = cleanHost(aliasDomain)
        if (cleanAlias.isBlank()) return
        domainAuthority.registerConfiguredDomain(cleanAlias)

        val mainDomain = currentSession?.domain ?: return
        if (cleanAlias == cleanHost(mainDomain)) return
        if (!areSameRegistrableDomain(cleanAlias, mainDomain)) return

        domainAliases.add(cleanAlias)
    }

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
        return cookieJar.get(reqReg)
    }

    fun getCookiesForUrl(url: String): Map<String, String> = getCookiesForDomain(url)

    fun buildCookieHeaderForUrl(url: String): String? {
        val cookies = getCookiesForUrl(url)
        if (cookies.isEmpty()) return null
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun getDomainAliases(): Set<String> = domainAliases.toSet()

    fun clearDomainAliases() {
        domainAliases.clear()
    }

    fun update(session: SessionState) {
        currentSession = session
        syncPrimarySession(session)
    }

    fun getSession(): SessionState? = currentSession

    fun getUserAgent(): String {
        return currentSession?.userAgent ?: com.cloudstream.shared.provider.UNIFIED_USER_AGENT
    }

    fun getCookies(): Map<String, String> = currentSession?.cookies ?: emptyMap()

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
        currentSession = null
        domainAliases.clear()
        cookieJar.clear()
        domainAuthority.clear()
    }
}
