package com.cloudstream.shared.extractors

import com.lagradost.api.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.unshortenLinkSafe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ClassLoader-local extractor registry for an `omarC` plugin.
 *
 * Architectural rationale:
 * CloudStream loads each `.cs3` plugin in its own isolated `ClassLoader`, while
 * `Plugin.registerExtractorAPI(...)` appends into a single **host-global** `extractorApis` list.
 * When `loadExtractor()` runs, it iterates that global list in reverse and stops at the first
 * `mainUrl` match — meaning whichever plugin happened to load last wins **every** shared extractor
 * invocation across the entire app, running in a different plugin's ClassLoader (and potentially
 * an older un-updated plugin binary, or a different provider's `ProviderHttpService`).
 *
 * Registering through [registerPluginExtractor] records the extractor both in this plugin's own
 * [PluginExtractorRegistry] and in CloudStream's global list. [BaseProvider] resolves against its
 * own [PluginExtractorRegistry] **first** (same ClassLoader, exact compiled code, bound to the
 * active provider's `ProviderHttpService`), falling back to CloudStream's global `loadExtractor`
 * only for hosts not handled locally (e.g. CloudStream's 200+ built-in core extractors).
 */
object PluginExtractorRegistry {
    private const val TAG = "PluginExtractorRegistry"
    private val schemaStripRegex = Regex("""^(?:https?:)?//(?:www\.)?""", RegexOption.IGNORE_CASE)

    private val localExtractors = CopyOnWriteArrayList<ExtractorApi>()

    enum class MatchOutcome {
        /** No local extractor matched the URL's host/prefix. */
        NO_MATCH,
        /** A local extractor matched and ran, but emitted 0 links. */
        MATCHED_EMPTY,
        /** A local extractor matched and emitted at least 1 link. */
        MATCHED_WITH_LINKS,
    }

    fun register(extractor: ExtractorApi) {
        // Deduplicate by class + mainUrl within the same plugin reload so hot-reloads don't stack.
        localExtractors.removeAll {
            it.javaClass == extractor.javaClass &&
                it.mainUrl.equals(extractor.mainUrl, ignoreCase = true)
        }
        localExtractors.add(extractor)
    }

    internal fun clearForTests() {
        localExtractors.clear()
    }

    internal fun stripSchema(rawUrl: String): String =
        rawUrl.trim().lowercase().replace(schemaStripRegex, "").trimEnd('/')

    /**
     * Pure URL-to-mainUrl matching engine (reverse registration priority + strict host/scheme
     * boundary check so `voe.sx` matches `voe.sx/...` and `www.voe.sx/...` but never
     * `voe.sxfake.com`). Exposed internally for pure-JVM unit tests without `compileOnly` stubs.
     */
    internal fun matchIndices(registeredMainUrls: List<String>, targetUrl: String): List<Int> {
        val compareUrl = targetUrl.trim().lowercase().replace(schemaStripRegex, "")
        if (compareUrl.isEmpty()) return emptyList()

        val indices = mutableListOf<Int>()
        for (index in registeredMainUrls.lastIndex downTo 0) {
            val prefix = stripSchema(registeredMainUrls[index])
            if (prefix.isEmpty()) continue
            if (compareUrl.startsWith(prefix)) {
                val nextChar = compareUrl.getOrNull(prefix.length)
                val boundaryOk = prefix.endsWith("://") ||
                    nextChar == null || nextChar == '/' || nextChar == '?' || nextChar == '#' || nextChar == ':'
                if (boundaryOk) {
                    indices.add(index)
                }
            }
        }
        return indices
    }

    /**
     * Finds matching local extractors in reverse registration order (so plugin-specific extractors
     * registered after `registerSharedExtractors()` take priority).
     */
    internal fun findMatchingExtractors(targetUrl: String): List<ExtractorApi> {
        val snapshot = localExtractors.toList()
        return matchIndices(snapshot.map { it.mainUrl }, targetUrl).map { snapshot[it] }
    }

    suspend fun load(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): MatchOutcome {
        coroutineScope { ensureActive() }
        val currentUrl = try {
            unshortenLinkSafe(url)
        } catch (_: Throwable) {
            url
        }
        val matches = findMatchingExtractors(currentUrl)
        if (matches.isEmpty()) return MatchOutcome.NO_MATCH

        var emittedAny = false
        for (extractor in matches) {
            coroutineScope { ensureActive() }
            try {
                extractor.getUrl(currentUrl, referer, subtitleCallback) { link ->
                    emittedAny = true
                    callback(link)
                }
                if (emittedAny) return MatchOutcome.MATCHED_WITH_LINKS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Local extractor ${extractor.name} failed for ${currentUrl.take(80)}: ${e.message}")
            }
        }
        return MatchOutcome.MATCHED_EMPTY
    }
}

/**
 * Registers [extractor] in both this plugin's ClassLoader-local [PluginExtractorRegistry]
 * and CloudStream's host-global `extractorApis` list.
 */
fun Plugin.registerPluginExtractor(extractor: ExtractorApi) {
    PluginExtractorRegistry.register(extractor)
    registerExtractorAPI(extractor)
}
