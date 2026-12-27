package com.cloudstream.shared.cookie

import com.cloudstream.shared.domain.DomainAuthority
import com.cloudstream.shared.session.SessionState
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe, RFC 6265 / Cloudflare `eTLD+1` zone-isolated cookie jar.
 *
 * Guarantees that:
 * - Subdomains sharing the same registrable domain (`www.faslhds.cam`, `web318.faslhds.cam`)
 *   share the same cookie zone.
 * - Distinct registrable domains (`faslhds.cam` vs `fasel-hds.care` vs `c.scdns.io`) are strictly
 *   isolated and never overwrite or leak `cf_clearance` onto each other.
 */
class ZoneCookieJar(
    private val ttlMs: Long = SessionState.COOKIE_TTL_MS,
) {
    private data class ZoneEntry(
        val cookies: Map<String, String>,
        val updatedAtMs: Long,
    )

    private val zones = ConcurrentHashMap<String, ZoneEntry>()

    fun put(
        hostOrUrl: String,
        cookies: Map<String, String>,
        replace: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val zone = DomainAuthority.registrableDomain(hostOrUrl)
        if (zone.isBlank()) return
        if (cookies.isEmpty()) {
            if (replace) zones.remove(zone)
            return
        }
        val merged = if (replace) cookies.toMap() else (get(zone) + cookies)
        zones[zone] = ZoneEntry(merged, timestampMs)
    }

    fun get(hostOrUrl: String): Map<String, String> {
        val zone = DomainAuthority.registrableDomain(hostOrUrl)
        if (zone.isBlank()) return emptyMap()
        val entry = zones[zone] ?: return emptyMap()
        if (System.currentTimeMillis() - entry.updatedAtMs > ttlMs) {
            zones.remove(zone)
            return emptyMap()
        }
        return entry.cookies
    }

    fun ageMs(hostOrUrl: String): Long? {
        val zone = DomainAuthority.registrableDomain(hostOrUrl)
        if (zone.isBlank()) return null
        val entry = zones[zone] ?: return null
        val age = System.currentTimeMillis() - entry.updatedAtMs
        return if (age <= ttlMs && entry.cookies.isNotEmpty()) age else null
    }

    fun invalidate(hostOrUrl: String) {
        val zone = DomainAuthority.registrableDomain(hostOrUrl)
        if (zone.isNotBlank()) zones.remove(zone)
    }

    fun clear() {
        zones.clear()
    }
}
