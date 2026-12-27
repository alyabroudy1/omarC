package com.cloudstream.shared.queue

import com.cloudstream.shared.cloudflare.CfBlockType
import com.cloudstream.shared.domain.DomainAuthority
import com.cloudstream.shared.logging.ProviderLogger
import com.cloudstream.shared.logging.ProviderLogger.TAG_QUEUE
import com.cloudstream.shared.session.SessionProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI

/**
 * Request queue with leader-follower pattern and domain-isolation safety.
 *
 * Key guarantees:
 * 1. Concurrent requests targeting the same effective host share a single leader and at most
 *    one Cloudflare solve.
 * 2. [onDomainRedirect] (which mutates the provider's global `mainUrl` and syncs to the remote
 *    worker) ONLY fires when the caller explicitly opted into domain-change detection
 *    (`allowDomainUpdate = true`, i.e. `getMainPage` / `search`), and only if the target passes
 *    [DomainManager.isValidProviderDomain]. An old archived episode redirecting to a sibling
 *    mirror (`faslhds.cam/episodes/ep1` -> `fasel-hds.care/episodes/ep1`) never hijacks `mainUrl`.
 * 3. When a request already produced an authoritative post-redirect `finalUrl` (e.g. `302` to
 *    `fasel-hds.care` or a newly migrated domain), `allowRewrite = false` is passed to
 *    [solveCfOnBlock] so the solver targets the real challenging host instead of rewriting back.
 * 4. Followers always execute their own `request.action()`, preserving custom headers, `POST`
 *    bodies, and `rewriteDomain = false` semantics while `rewriteDomain = true` actions naturally
 *    pick up any updated active domain.
 */
class RequestQueue(
    private val executeRequest: suspend (String, Map<String, String>) -> RequestResult,
    private val solveCfOnBlock: suspend (
        url: String,
        allowedDomains: Set<String>,
        allowRewrite: Boolean,
        promoteDomainOnSuccess: Boolean,
    ) -> RequestResult,
    private val onDomainRedirect: suspend (String, String) -> Unit = { _, _ -> },
    private val getCurrentDomain: () -> String = { "" }
) {
    /** Backwards-compatible 2-arg CF solver constructor. */
    constructor(
        executeRequest: suspend (String, Map<String, String>) -> RequestResult,
        solveCfAndRequest: suspend (String, Set<String>) -> RequestResult,
        onDomainRedirect: suspend (String, String) -> Unit = { _, _ -> },
        getCurrentDomain: () -> String = { "" }
    ) : this(
        executeRequest = executeRequest,
        solveCfOnBlock = { url, allowed, _, _ -> solveCfAndRequest(url, allowed) },
        onDomainRedirect = onDomainRedirect,
        getCurrentDomain = getCurrentDomain,
    )

    private val mutex = Mutex()

    data class QueuedRequest(
        val url: String,
        val deferred: CompletableDeferred<RequestResult>,
        val rewriteToActive: Boolean,
        val allowDomainUpdate: Boolean,
        val action: suspend () -> RequestResult
    )

    private val pendingRequests = mutableMapOf<String, MutableList<QueuedRequest>>()

    /**
     * Queue a domain-rewritable GET request.
     */
    suspend fun enqueue(
        url: String,
        headers: Map<String, String> = emptyMap(),
        allowDomainUpdate: Boolean = false,
    ): RequestResult {
        return enqueueInternal(
            url = url,
            rewriteToActive = true,
            allowDomainUpdate = allowDomainUpdate,
        ) { executeRequest(url, headers) }
    }

    /**
     * Queue a generic action (e.g. `rewriteDomain = false` GET or POST) associated with [url].
     */
    suspend fun enqueueAction(
        url: String,
        allowDomainUpdate: Boolean = false,
        action: suspend () -> RequestResult,
    ): RequestResult {
        return enqueueInternal(
            url = url,
            rewriteToActive = false,
            allowDomainUpdate = allowDomainUpdate,
            action = action,
        )
    }

    private suspend fun enqueueInternal(
        url: String,
        rewriteToActive: Boolean,
        allowDomainUpdate: Boolean,
        action: suspend () -> RequestResult,
    ): RequestResult {
        val active = getCurrentDomain()
        val groupDomain = if (rewriteToActive && active.isNotBlank()) {
            SessionProvider.extractRegistrableDomain(active).ifBlank { extractDomain(url) }
        } else {
            SessionProvider.extractRegistrableDomain(url).ifBlank { extractDomain(url) }
        }
        val deferred = CompletableDeferred<RequestResult>()
        val request = QueuedRequest(
            url = url,
            deferred = deferred,
            rewriteToActive = rewriteToActive,
            allowDomainUpdate = allowDomainUpdate,
            action = action,
        )

        val isLeader = mutex.withLock {
            val queue = pendingRequests.getOrPut(groupDomain) { mutableListOf() }
            queue.add(request)
            queue.size == 1
        }

        if (isLeader) {
            ProviderLogger.d(TAG_QUEUE, "enqueue", "Request is LEADER", "domain" to groupDomain, "url" to url.take(80))
            executeAsLeader(groupDomain, request)
        } else {
            ProviderLogger.d(TAG_QUEUE, "enqueue", "Request is FOLLOWER", "domain" to groupDomain, "url" to url.take(80))
        }

        return deferred.await()
    }

    private suspend fun executeAsLeader(groupDomain: String, leader: QueuedRequest) {
        val result = try {
            leader.action()
        } catch (t: Throwable) {
            RequestResult.failure(t)
        }

        when {
            result.success -> {
                val effectiveStartDomain = if (leader.rewriteToActive && getCurrentDomain().isNotBlank()) {
                    getCurrentDomain().removePrefix("www.")
                } else {
                    extractDomain(leader.url)
                }
                val finalDomain = result.finalUrl?.let { extractDomain(it) }
                if (finalDomain != null && finalDomain.isNotBlank() && finalDomain != effectiveStartDomain) {
                    val finalUrl = result.finalUrl
                    if (finalUrl != null) SessionProvider.registerRedirectTarget(finalUrl)
                    if (leader.allowDomainUpdate && finalUrl != null && DomainAuthority.canPromoteToPrimaryDomain(finalUrl)) {
                        ProviderLogger.i(TAG_QUEUE, "executeAsLeader", "Leader detected main domain redirect",
                            "from" to effectiveStartDomain, "to" to finalDomain)
                        onDomainRedirect(effectiveStartDomain, finalDomain)
                    } else {
                        ProviderLogger.d(TAG_QUEUE, "executeAsLeader",
                            "Sub-page or non-promotable redirect (keeping primary domain)",
                            "from" to effectiveStartDomain, "to" to finalDomain)
                    }
                }

                ProviderLogger.i(TAG_QUEUE, "executeAsLeader", "Leader SUCCESS", "domain" to groupDomain)
                leader.deferred.complete(result)
                runFollowersParallel(groupDomain)
            }
            result.isCloudflareBlocked -> {
                ProviderLogger.i(TAG_QUEUE, "executeAsLeader", "Leader CF BLOCKED - solving", "domain" to groupDomain)

                val hasAuthoritativeFinalUrl = !result.finalUrl.isNullOrBlank()
                val solveUrl = result.finalUrl?.takeIf { it.isNotBlank() } ?: leader.url

                val requestDomain = if (leader.rewriteToActive && getCurrentDomain().isNotBlank()) {
                    getCurrentDomain().removePrefix("www.")
                } else {
                    extractDomain(leader.url)
                }
                val finalDomain = extractDomain(solveUrl)

                if (requestDomain != finalDomain && finalDomain.isNotBlank()) {
                    ProviderLogger.i(TAG_QUEUE, "executeAsLeader", "Cross-domain challenge target detected",
                        "from" to requestDomain, "to" to finalDomain, "promoteOnSuccess" to leader.allowDomainUpdate)
                }

                val allowedDomains = buildSet {
                    SessionProvider.extractRegistrableDomain(leader.url).takeIf { it.isNotBlank() }?.let { add(it) }
                    SessionProvider.extractRegistrableDomain(requestDomain).takeIf { it.isNotBlank() }?.let { add(it) }
                    SessionProvider.extractRegistrableDomain(finalDomain).takeIf { it.isNotBlank() }?.let { add(it) }
                }

                val allowRewrite = leader.rewriteToActive && !hasAuthoritativeFinalUrl
                val cfResult = solveCfOnBlock(solveUrl, allowedDomains, allowRewrite, leader.allowDomainUpdate)

                if (cfResult.success) {
                    val contentUrl = cfResult.finalUrl
                    val contentDomain = contentUrl?.let { extractDomain(it) }
                    if (!contentDomain.isNullOrBlank() && contentUrl != null && DomainAuthority.canPromoteToPrimaryDomain(contentUrl)) {
                        SessionProvider.registerRedirectTarget(contentUrl)
                        if (leader.allowDomainUpdate && contentDomain != requestDomain) {
                            ProviderLogger.i(TAG_QUEUE, "executeAsLeader", "Post-CF main domain update",
                                "from" to requestDomain, "to" to contentDomain)
                            onDomainRedirect(requestDomain, contentDomain)
                        }
                    }

                    if (cfResult.html != null) {
                        ProviderLogger.i(TAG_QUEUE, "executeAsLeader", "CF solved, using WebView HTML directly")
                        leader.deferred.complete(cfResult)
                    } else {
                        ProviderLogger.i(TAG_QUEUE, "executeAsLeader", "CF solved but no HTML, retrying via HTTP")
                        val retryResult = leader.action()
                        leader.deferred.complete(retryResult)
                    }
                    verifyAndRunFollowers(groupDomain, leader, cfResult)
                } else {
                    ProviderLogger.w(TAG_QUEUE, "executeAsLeader", "CF solve failed")
                    leader.deferred.complete(cfResult)
                    failAllFollowers(groupDomain, "CF solve failed")
                }
            }
            else -> {
                ProviderLogger.w(TAG_QUEUE, "executeAsLeader", "Leader FAILED",
                    "domain" to groupDomain, "error" to result.error?.message)
                leader.deferred.complete(result)
                failAllFollowers(groupDomain, result.error?.message ?: "Leader request failed")
            }
        }
    }

    private suspend fun verifyAndRunFollowers(
        groupDomain: String,
        leader: QueuedRequest,
        leaderResult: RequestResult? = null
    ) {
        val allFollowers = mutex.withLock {
            pendingRequests.remove(groupDomain)?.drop(1) ?: emptyList()
        }

        if (allFollowers.isEmpty()) return

        val activeDomain = getCurrentDomain()
        val effectiveLeaderUrl = if (leader.rewriteToActive) {
            rewriteFollowerUrl(leader.url, activeDomain)
        } else {
            leader.url
        }

        val followers = if (leaderResult != null && leaderResult.success && leaderResult.html != null) {
            val (sameUrlFollowers, distinctFollowers) = allFollowers.partition { follower ->
                val effectiveFollowerUrl = if (follower.rewriteToActive) {
                    rewriteFollowerUrl(follower.url, activeDomain)
                } else {
                    follower.url
                }
                effectiveFollowerUrl == effectiveLeaderUrl || effectiveFollowerUrl == leaderResult.finalUrl
            }
            if (sameUrlFollowers.isNotEmpty()) {
                ProviderLogger.i(TAG_QUEUE, "verifyAndRunFollowers",
                    "Completing identical-URL followers from leader CF result",
                    "count" to sameUrlFollowers.size)
                sameUrlFollowers.forEach { it.deferred.complete(leaderResult) }
            }
            distinctFollowers
        } else {
            allFollowers
        }

        if (followers.isEmpty()) return

        val verifier = followers.first()
        ProviderLogger.d(TAG_QUEUE, "verifyAndRunFollowers", "Verifying cookies", "url" to verifier.url.take(80))

        val verifyResult = try {
            verifier.action()
        } catch (t: Throwable) {
            RequestResult.failure(t)
        }

        if (verifyResult.success) {
            ProviderLogger.i(TAG_QUEUE, "verifyAndRunFollowers", "Verification SUCCESS", "domain" to groupDomain)
            verifier.deferred.complete(verifyResult)

            coroutineScope {
                followers.drop(1).forEach { request ->
                    launch {
                        val res = try { request.action() } catch (t: Throwable) { RequestResult.failure(t) }
                        request.deferred.complete(res)
                    }
                }
            }
        } else {
            ProviderLogger.w(TAG_QUEUE, "verifyAndRunFollowers", "Verification FAILED - retrying CF", "domain" to groupDomain)
            val hasFinal = !verifyResult.finalUrl.isNullOrBlank()
            val retrySolveUrl = verifyResult.finalUrl?.takeIf { it.isNotBlank() } ?: verifier.url
            val cfResult = solveCfOnBlock(
                retrySolveUrl,
                emptySet(),
                verifier.rewriteToActive && !hasFinal,
                verifier.allowDomainUpdate,
            )
            if (cfResult.success) {
                ProviderLogger.i(TAG_QUEUE, "verifyAndRunFollowers", "CF re-solve SUCCESS after verify fail")
                verifier.deferred.complete(cfResult)

                coroutineScope {
                    followers.drop(1).forEach { request ->
                        launch {
                            val res = try { request.action() } catch (t: Throwable) { RequestResult.failure(t) }
                            request.deferred.complete(res)
                        }
                    }
                }
            } else {
                ProviderLogger.w(TAG_QUEUE, "verifyAndRunFollowers", "CF re-solve FAILED")
                followers.forEach { request ->
                    request.deferred.complete(RequestResult.failure("CF re-solve failed"))
                }
            }
        }
    }

    private suspend fun runFollowersParallel(groupDomain: String) {
        val followers = mutex.withLock {
            pendingRequests.remove(groupDomain)?.drop(1) ?: emptyList()
        }

        if (followers.isEmpty()) return

        ProviderLogger.d(TAG_QUEUE, "runFollowersParallel", "Running followers",
            "count" to followers.size, "domain" to groupDomain,
            "activeDomain" to getCurrentDomain())

        coroutineScope {
            followers.forEach { request ->
                launch {
                    val result = try {
                        request.action()
                    } catch (t: Throwable) {
                        RequestResult.failure(t)
                    }
                    request.deferred.complete(result)
                }
            }
        }
    }

    private suspend fun failAllFollowers(groupDomain: String, reason: String) {
        mutex.withLock {
            val followers = pendingRequests[groupDomain]?.drop(1) ?: emptyList()
            if (followers.isNotEmpty()) {
                ProviderLogger.w(TAG_QUEUE, "failAllFollowers", "Failing followers", "count" to followers.size, "reason" to reason)
            }
            followers.forEach { request ->
                request.deferred.complete(RequestResult.failure(reason))
            }
            pendingRequests.remove(groupDomain)
        }
    }

    private fun rewriteFollowerUrl(url: String, currentDomain: String): String {
        if (currentDomain.isBlank()) return url
        val urlDomain = extractDomain(url)
        return if (urlDomain.isNotBlank() && urlDomain != currentDomain) {
            try {
                val host = URI(url).host
                if (host != null) url.replaceFirst(host, currentDomain) else url.replaceFirst(urlDomain, currentDomain)
            } catch (_: Exception) {
                url.replaceFirst(urlDomain, currentDomain)
            }
        } else url
    }

    private fun extractDomain(url: String): String {
        return try {
            URI(url).host?.lowercase()?.removePrefix("www.") ?: ""
        } catch (_: Exception) {
            url.lowercase().removePrefix("www.")
        }
    }
}

/**
 * Result of a queued request.
 */
data class RequestResult(
    val success: Boolean,
    val html: String?,
    val responseCode: Int,
    val finalUrl: String?,
    val error: Throwable? = null,
    val isCloudflareBlocked: Boolean = false,
    val cfBlockType: CfBlockType = CfBlockType.NONE
) {
    companion object {
        fun success(html: String, code: Int = 200, finalUrl: String) = RequestResult(
            success = true,
            html = html,
            responseCode = code,
            finalUrl = finalUrl
        )

        fun cloudflareBlocked(
            code: Int = 403,
            finalUrl: String? = null,
            html: String? = null,
            cfBlockType: CfBlockType = CfBlockType.ACTIVE_CHALLENGE
        ) = RequestResult(
            success = false,
            html = html,
            responseCode = code,
            finalUrl = finalUrl,
            isCloudflareBlocked = true,
            cfBlockType = cfBlockType
        )

        fun failure(reason: String, code: Int = -1) = RequestResult(
            success = false,
            html = null,
            responseCode = code,
            finalUrl = null,
            error = Exception(reason)
        )

        fun failure(error: Throwable, code: Int = -1) = RequestResult(
            success = false,
            html = null,
            responseCode = code,
            finalUrl = null,
            error = error
        )
    }
}
