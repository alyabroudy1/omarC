package com.cloudstream.shared.session

import com.cloudstream.shared.queue.RequestQueue
import com.cloudstream.shared.queue.RequestResult
import com.cloudstream.shared.service.ProviderHttpService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end JVM simulation suite for `omarC/shared` ([SessionProvider], [RequestQueue], and
 * [ProviderHttpService.attachPerHopSessionInterceptor]) covering domain migrations, mixed-domain
 * episodes (`faslhds.cam` + `fasel-hds.care/episodes/...`), cross-domain `302` cookie isolation,
 * brand redirect trust, and Cloudflare denylist protection.
 */
class CrossDomainCfSimulationTest {

    private class MiniExchange(
        val requestMethod: String,
        val requestURI: URI,
        private val reqHeaders: Map<String, List<String>>,
    ) {
        val responseHeaders = LinkedHashMap<String, String>()
        var statusCode: Int = 200
        var responseBytes: ByteArray = ByteArray(0)

        fun header(name: String): String = reqHeaders[name.lowercase()]?.firstOrNull().orEmpty()
        fun headers(name: String): List<String> = reqHeaders[name.lowercase()].orEmpty()

        fun respond(code: Int, body: String = "", headers: Map<String, String> = emptyMap()) {
            statusCode = code
            responseHeaders.putAll(headers)
            responseBytes = body.toByteArray(Charsets.UTF_8)
        }
    }

    private class MiniHttpServer(private val dispatch: (MiniExchange) -> Unit) {
        private val serverSocket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val pool: ExecutorService = Executors.newCachedThreadPool()
        val port: Int = serverSocket.localPort

        init {
            pool.execute {
                while (running.get()) {
                    val sock = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    pool.execute { handleClient(sock) }
                }
            }
        }

        private fun readLineCrLf(ins: InputStream): String? {
            val buf = ByteArrayOutputStream()
            var sawAny = false
            while (true) {
                val b = ins.read()
                if (b == -1) return if (sawAny) buf.toString("UTF-8") else null
                sawAny = true
                if (b == '\n'.code) {
                    val arr = buf.toByteArray()
                    val len = if (arr.isNotEmpty() && arr[arr.size - 1] == '\r'.code.toByte()) arr.size - 1 else arr.size
                    return String(arr, 0, len, Charsets.UTF_8)
                }
                buf.write(b)
            }
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                s.soTimeout = 5_000
                val ins = BufferedInputStream(s.getInputStream())
                val outs = BufferedOutputStream(s.getOutputStream())
                val reqLine = readLineCrLf(ins) ?: return
                val parts = reqLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                val rawTarget = parts[1]

                val headers = HashMap<String, MutableList<String>>()
                while (true) {
                    val line = readLineCrLf(ins) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val k = line.substring(0, idx).trim().lowercase()
                        val v = line.substring(idx + 1).trim()
                        headers.getOrPut(k) { mutableListOf() }.add(v)
                    }
                }
                val contentLen = headers["content-length"]?.firstOrNull()?.toIntOrNull() ?: 0
                var remaining = contentLen
                val drain = ByteArray(1024)
                while (remaining > 0) {
                    val n = ins.read(drain, 0, minOf(drain.size, remaining))
                    if (n <= 0) break
                    remaining -= n
                }

                val ex = MiniExchange(method, URI.create(rawTarget), headers)
                try {
                    dispatch(ex)
                } catch (t: Throwable) {
                    ex.respond(500, "ERR: ${t.message}")
                }

                val reason = when (ex.statusCode) {
                    200 -> "OK"
                    302 -> "Found"
                    403 -> "Forbidden"
                    404 -> "Not Found"
                    else -> "Status"
                }
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(ex.statusCode).append(' ').append(reason).append("\r\n")
                ex.responseHeaders.forEach { (k, v) ->
                    sb.append(k).append(": ").append(v).append("\r\n")
                }
                sb.append("Content-Length: ").append(ex.responseBytes.size).append("\r\n")
                sb.append("Connection: close\r\n\r\n")
                outs.write(sb.toString().toByteArray(Charsets.UTF_8))
                if (ex.responseBytes.isNotEmpty()) {
                    outs.write(ex.responseBytes)
                }
                outs.flush()
            }
        }

        fun stop() {
            running.set(false)
            try { serverSocket.close() } catch (_: Throwable) {}
            pool.shutdownNow()
        }
    }

    private lateinit var server: MiniHttpServer
    private var port: Int = 0

    @Volatile
    private var handler: (MiniExchange) -> Unit = {}

    private val loopbackDns = Dns {
        listOf(InetAddress.getByName("127.0.0.1"))
    }

    @Before
    fun setUp() {
        SessionProvider.clear()
        server = MiniHttpServer { ex -> handler(ex) }
        port = server.port
    }

    @After
    fun tearDown() {
        server.stop()
        SessionProvider.clear()
    }

    @Test
    fun `case 1 - same-zone subdomains share cf_clearance while cross-zone mirror hosts isolate cookies`() {
        val primary = SessionState(
            userAgent = "TestUA/1.0",
            cookies = mapOf("cf_clearance" to "CAM_PRIMARY"),
            domain = "faslhds.cam",
            cookieTimestamp = System.currentTimeMillis(),
            fromWebView = true,
        )
        SessionProvider.initialize(primary)

        // www. and subdomains on same registrable domain share primary cf_clearance
        assertEquals("CAM_PRIMARY", SessionProvider.getCookiesForDomain("www.faslhds.cam")["cf_clearance"])
        assertEquals("CAM_PRIMARY", SessionProvider.getCookiesForDomain("web318.faslhds.cam")["cf_clearance"])

        // Different registrable domains (sibling mirror OR CDN) NEVER receive faslhds.cam's cf_clearance
        assertTrue(SessionProvider.getCookiesForDomain("fasel-hds.care").isEmpty())
        assertTrue(SessionProvider.getCookiesForDomain("faselhds.biz").isEmpty())
        assertTrue(SessionProvider.getCookiesForDomain("c.scdns.io").isEmpty())

        // Solving secondary mirror fasel-hds.care stores its own CARE_SECONDARY without touching faslhds.cam!
        SessionProvider.storeHostCookies("https://www.fasel-hds.care/episodes/ep1", mapOf("cf_clearance" to "CARE_SECONDARY"), replace = true)
        assertEquals("CARE_SECONDARY", SessionProvider.getCookiesForDomain("fasel-hds.care")["cf_clearance"])
        assertEquals("CARE_SECONDARY", SessionProvider.getCookiesForUrl("https://www.fasel-hds.care/video_player?player_token=xyz")["cf_clearance"])
        assertEquals("CAM_PRIMARY", SessionProvider.getCookiesForDomain("faslhds.cam")["cf_clearance"])
        assertTrue(SessionProvider.getCookiesForUrl("https://c.scdns.io/stream/v1/hls/master.m3u8").isEmpty())
    }

    @Test
    fun `case 2 - provenance-based brand trust allows catalog-linked mirrors while blocking embeds and ads`() {
        SessionProvider.initialize(SessionState.initial("faslhds.cam", "TestUA/1.0"))

        // Before provenance is registered, unrelated hosts are NOT trusted by string guessing
        assertFalse(SessionProvider.isSameProviderBrand("faslhds.cam", "fasel-hds.care"))

        // Once the provider's own catalog HTML links an old-domain episode URL, provenance authorizes it!
        SessionProvider.registerCatalogLinkedUrl("https://fasel-hds.care/episodes/ep1")
        assertTrue(SessionProvider.isSameProviderBrand("faslhds.cam", "fasel-hds.care"))
        assertTrue(SessionProvider.isSameProviderBrand("web312x.faselhdx.xyz", "web318x.faselhdx.xyz"))

        // Explicit brand registration across completely different names (e.g. arabseed.show -> asd.pics)
        SessionProvider.addDomainAlias("arabseed.show")
        SessionProvider.addTrustedBrandDomain("asd.pics")
        assertTrue(SessionProvider.isSameProviderBrand("arabseed.show", "asd.pics"))
        // Adding cross-zone alias must NOT add it to same-zone cookie-mirroring aliases
        assertFalse("arabseed.show" in SessionProvider.getDomainAliases())

        // Third-party embed hosts (vidspeeds.org, uqload, scdns.io) and /embed- paths are NEVER
        // accepted as provider mirrors or primary domain promotions!
        SessionProvider.registerCatalogLinkedUrl("https://vidspeeds.org/embed-abc123.html")
        assertFalse(SessionProvider.isSameProviderBrand("faslhds.cam", "vidspeeds.org"))
        assertFalse(com.cloudstream.shared.domain.DomainAuthority.canPromoteToPrimaryDomain("https://vidspeeds.org/"))
        assertFalse(com.cloudstream.shared.domain.DomainAuthority.canPromoteToPrimaryDomain("https://challenges.cloudflare.com/"))
        assertFalse(com.cloudstream.shared.domain.DomainAuthority.canPromoteToPrimaryDomain("https://faslhds.cam/embed-xyz.html"))
        assertTrue(com.cloudstream.shared.domain.DomainAuthority.canPromoteToPrimaryDomain("https://faslhds.cam/all-movies"))
        assertFalse(SessionProvider.isSameProviderBrand("faslhds.cam", "doubleclick.net"))
        assertFalse(SessionProvider.isSameProviderBrand("faslhds.cam", "popads.net"))
        assertFalse(SessionProvider.isSameProviderBrand("faslhds.cam", "c.scdns.io"))
    }

    @Test
    fun `case 3 - 302 episode redirect from faslhds_cam to fasel-hds_care isolates cookies per hop and preserves mainUrl`() = runBlocking {
        val activeDomain = AtomicReference("faslhds.cam")
        val leakedPrimaryCookie = AtomicInteger(0)
        val duplicateUaHeaders = AtomicInteger(0)
        val secondarySolves = AtomicInteger(0)

        SessionProvider.initialize(
            SessionState(
                userAgent = "MobileWebViewUA/131.0",
                cookies = mapOf("cf_clearance" to "CAM_VALID"),
                domain = "faslhds.cam",
                cookieTimestamp = System.currentTimeMillis(),
                fromWebView = true,
            )
        )

        handler = { ex ->
            val host = SessionProvider.cleanHost(ex.header("Host"))
            val cookie = ex.header("Cookie")
            val uas = ex.headers("User-Agent")
            if (uas.size != 1 || uas.first() != "MobileWebViewUA/131.0") {
                duplicateUaHeaders.incrementAndGet()
            }
            val path = ex.requestURI.path

            when (host) {
                "faslhds.cam" -> {
                    if (path == "/home") {
                        if (cookie.contains("cf_clearance=CAM_VALID")) ex.respond(200, "HOME_OK")
                        else ex.respond(403, "Just a moment...", mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
                    } else {
                        // Old episode 302-redirects to archive mirror fasel-hds.care!
                        ex.respond(302, "", mapOf("Location" to "http://fasel-hds.care:$port$path"))
                    }
                }
                "fasel-hds.care" -> {
                    if (cookie.contains("CAM_VALID")) {
                        leakedPrimaryCookie.incrementAndGet()
                        ex.respond(403, "Cross-zone cookie leak!", mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
                    } else if (cookie.contains("cf_clearance=CARE_VALID") && ex.header("Referer") == "https://fasel-hds.care/") {
                        ex.respond(200, "EPISODE_OK:$path")
                    } else {
                        ex.respond(403, "Just a moment...", mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
                    }
                }
                else -> ex.respond(404, "Unknown host")
            }
        }

        fun executePerHop(rawUrl: String, rewrite: Boolean): RequestResult {
            val targetUrl = if (rewrite) {
                val h = URI(rawUrl).host
                if (h != null && SessionProvider.cleanHost(h) != activeDomain.get()) {
                    SessionProvider.addTrustedBrandDomain(h)
                    rawUrl.replaceFirst(h, activeDomain.get())
                } else rawUrl
            } else rawUrl

            val originHost = URI(targetUrl).host
            val clientBuilder = OkHttpClient.Builder()
                .dns(loopbackDns)
                .followRedirects(true)
            ProviderHttpService.attachPerHopSessionInterceptor(
                builder = clientBuilder,
                initialOriginHost = originHost,
                userAgent = SessionProvider.getUserAgent(),
                cookiesForHost = { hopHost -> SessionProvider.getCookiesForDomain(hopHost) },
            )
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "DesktopCallerUA/1.0") // Must be cleanly replaced without duplicating!
                .header("Referer", "https://$originHost/")
                .build()

            clientBuilder.build().newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val finalUrl = resp.request.url.toString()
                return if (resp.code == 403 && resp.header("cf-mitigated") != null) {
                    RequestResult.cloudflareBlocked(resp.code, finalUrl, body)
                } else if (resp.code in 200..299) {
                    RequestResult.success(body, resp.code, finalUrl)
                } else {
                    RequestResult.failure("HTTP ${resp.code}", resp.code)
                }
            }
        }

        val queue = RequestQueue(
            executeRequest = { u, _ -> executePerHop(u, rewrite = true) },
            solveCfOnBlock = { solveUrl, allowedDomains, allowRewrite, promoteDomain ->
                // Must NEVER rewrite post-redirect solveUrl back to faslhds.cam, and must NEVER promote episode mirror!
                assertFalse("Post-redirect episode CF solve must not rewrite back to mainUrl", allowRewrite)
                assertFalse("Episode load (allowDomainUpdate=false) must not promote mirror to mainUrl", promoteDomain)
                assertTrue("allowedDomains must include fasel-hds.care", "fasel-hds.care" in allowedDomains)
                val solveHost = SessionProvider.cleanHost(solveUrl)
                assertEquals("fasel-hds.care", solveHost)

                secondarySolves.incrementAndGet()
                SessionProvider.storeHostCookies(solveHost, mapOf("cf_clearance" to "CARE_VALID"), replace = true)
                executePerHop(solveUrl, rewrite = false)
            },
            onDomainRedirect = { _, newDomain -> activeDomain.set(newDomain) },
            getCurrentDomain = { activeDomain.get() },
        )

        // 1. Episode 1 (HTML had old fasel-hds.care link -> rewritten to faslhds.cam -> 302 back to fasel-hds.care)
        val ep1 = queue.enqueue("http://fasel-hds.care:$port/episodes/ep1", allowDomainUpdate = false)
        assertTrue(ep1.success)
        assertEquals("EPISODE_OK:/episodes/ep1", ep1.html)
        assertEquals(0, leakedPrimaryCookie.get())
        assertEquals(0, duplicateUaHeaders.get())
        assertEquals(1, secondarySolves.get())
        // Global mainUrl must remain faslhds.cam!
        assertEquals("faslhds.cam", activeDomain.get())

        // 2. Episode 2 succeeds immediately on the 302 hop using CARE_VALID with ZERO new solves!
        val ep2 = queue.enqueue("http://fasel-hds.care:$port/episodes/ep2", allowDomainUpdate = false)
        assertTrue(ep2.success)
        assertEquals("EPISODE_OK:/episodes/ep2", ep2.html)
        assertEquals(1, secondarySolves.get())

        // 3. Main domain /home still works with its untouched CAM_VALID cookie!
        val home = queue.enqueue("http://faslhds.cam:$port/home", allowDomainUpdate = true)
        assertTrue(home.success)
        assertEquals("HOME_OK", home.html)
        assertEquals("faslhds.cam", activeDomain.get())
    }

    @Test
    fun `case 4 - full domain migration on Home with 6 parallel categories solves once and promotes new mainUrl`() = runBlocking {
        val activeDomain = AtomicReference("faselhds.biz")
        val primarySolves = AtomicInteger(0)

        SessionProvider.initialize(SessionState.initial("faselhds.biz", "MobileWebViewUA/131.0"))

        handler = { ex ->
            val host = SessionProvider.cleanHost(ex.header("Host"))
            val cookie = ex.header("Cookie")
            val path = ex.requestURI.path
            when (host) {
                "faselhds.biz" -> {
                    // Old domain migrated permanently to faslhds.cam!
                    ex.respond(302, "", mapOf("Location" to "http://faslhds.cam:$port$path"))
                }
                "faslhds.cam" -> {
                    if (cookie.contains("cf_clearance=NEW_MAIN_TOKEN")) {
                        ex.respond(200, "CAT_OK:$path")
                    } else {
                        ex.respond(403, "Just a moment...", mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge"))
                    }
                }
                else -> ex.respond(404)
            }
        }

        fun executePerHop(rawUrl: String): RequestResult {
            val h = URI(rawUrl).host
            val targetUrl = if (h != null && SessionProvider.cleanHost(h) != activeDomain.get()) {
                rawUrl.replaceFirst(h, activeDomain.get())
            } else rawUrl
            val originHost = URI(targetUrl).host

            val clientBuilder = OkHttpClient.Builder().dns(loopbackDns).followRedirects(true)
            ProviderHttpService.attachPerHopSessionInterceptor(
                builder = clientBuilder,
                initialOriginHost = originHost,
                userAgent = SessionProvider.getUserAgent(),
                cookiesForHost = { hopHost -> SessionProvider.getCookiesForDomain(hopHost) },
            )
            val req = Request.Builder().url(targetUrl).build()
            clientBuilder.build().newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val finalUrl = resp.request.url.toString()
                return if (resp.code == 403) RequestResult.cloudflareBlocked(403, finalUrl, body)
                else RequestResult.success(body, resp.code, finalUrl)
            }
        }

        val queue = RequestQueue(
            executeRequest = { u, _ -> executePerHop(u) },
            solveCfOnBlock = { solveUrl, _, allowRewrite, promoteDomain ->
                assertFalse("Must solve post-302 migrated domain directly, not rewrite back to faselhds.biz", allowRewrite)
                assertTrue("Home migration (allowDomainUpdate=true) must promote new domain", promoteDomain)
                delay(100) // Hold leader while all 5 follower categories queue up
                primarySolves.incrementAndGet()
                val newHost = SessionProvider.cleanHost(solveUrl)
                activeDomain.set(newHost)
                SessionProvider.update(
                    SessionState(
                        userAgent = "MobileWebViewUA/131.0",
                        cookies = mapOf("cf_clearance" to "NEW_MAIN_TOKEN"),
                        domain = newHost,
                        cookieTimestamp = System.currentTimeMillis(),
                        fromWebView = true,
                    )
                )
                executePerHop(solveUrl)
            },
            onDomainRedirect = { _, newDomain -> activeDomain.set(newDomain) },
            getCurrentDomain = { activeDomain.get() },
        )

        val categories = listOf("/all-movies", "/series", "/recent_series", "/anime", "/top_imdb", "/dubbed")
        val results = categories.map { cat ->
            async(Dispatchers.IO) {
                queue.enqueue("http://faselhds.biz:$port$cat", allowDomainUpdate = true)
            }
        }.awaitAll()

        results.forEachIndexed { idx, res ->
            assertTrue(res.success)
            assertEquals("CAT_OK:${categories[idx]}", res.html)
        }
        assertEquals("Expected strictly 1 CF solve across 6 parallel migrated Home categories", 1, primarySolves.get())
        assertEquals("faslhds.cam", activeDomain.get())
        assertTrue(SessionProvider.isSameProviderBrand("faselhds.biz", "faslhds.cam"))
    }

    @Test
    fun `case 5 - enqueueAction followers preserve rewriteDomain=false and custom headers without hijacking`() = runBlocking {
        SessionProvider.initialize(SessionState.initial("faslhds.cam", "MobileWebViewUA/131.0"))

        val queue = RequestQueue(
            executeRequest = { u, _ ->
                // Should NEVER be called for enqueueAction followers!
                RequestResult.failure("Unexpected rewrite execution for $u")
            },
            solveCfOnBlock = { _, _, _, _ -> RequestResult.failure("No CF expected") },
            getCurrentDomain = { "faslhds.cam" },
        )

        val results = (1..4).map { idx ->
            async(Dispatchers.IO) {
                val url = "http://fasel-hds.care:$port/direct/ep$idx"
                queue.enqueueAction(url, allowDomainUpdate = false) {
                    delay(40)
                    RequestResult.success("DIRECT_CARE_$idx", 200, url)
                }
            }
        }.awaitAll()

        results.forEachIndexed { i, r ->
            assertTrue("Follower #${i + 1} failed: ${r.error?.message}", r.success)
            assertEquals("DIRECT_CARE_${i + 1}", r.html)
        }
    }
}
