package com.example.cryptoapp.Browser

import android.webkit.CookieManager
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.RejectedExecutionException
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Matcher
import java.util.regex.Pattern
import org.json.JSONObject
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody

/**
 * Forward FFmpeg local HTTP requests to OkHttp HTTPS requests.
 *
 * Maintained FFmpegKit 8.1.7 full does not include TLS, but all audio/video encoding features remain available.
 * This short-lived proxy binds to 127.0.0.1 and delegates network requests, cookies, Range and certificate validation
 * to OkHttp, rewriting HLS segment, key and nested playlist URLs.
 */
class LocalMediaProxy @Throws(IOException::class) constructor(
    client: OkHttpClient,
    userAgent: String,
    cookies: String,
    referer: String,
    requestHeaders: String = ""
) : Closeable {
    @Throws(IOException::class)
    constructor(client: OkHttpClient, userAgent: String, cookies: String, referer: String) :
        this(client, userAgent, cookies, referer, "")

    private val client: OkHttpClient
    private val prefetchClient: OkHttpClient
    private val userAgent: String
    private val cookies: String
    private val referer: String
    private val capturedHeaders = ConcurrentHashMap<String, String>()
    private val server: ServerSocket
    private val workers = ThreadPoolExecutor(MAX_PROXY_CONNECTIONS, MAX_PROXY_CONNECTIONS,
        0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(16))
    private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val tokens = ConcurrentHashMap<String, String>()
    private val urls = ConcurrentHashMap<String, String>()
    @Volatile private var credentialRoot: HttpUrl? = null
    private val prefetchWorkers = ThreadPoolExecutor(PREFETCH_AHEAD, PREFETCH_AHEAD,
        0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(PREFETCH_AHEAD))
    private val prefetchLock = Any()
    private val calls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    private val prefetched = BoundedPrefetchCache<String, PrefetchedResponse>(PREFETCH_AHEAD)
    private val segmentPositions = ConcurrentHashMap<String, SegmentPosition>()
    private val playlistSegments = LinkedHashMap<String, List<String>>(16, 0.75f, true)
    private val playlistStates = ConcurrentHashMap<String, PlaylistState>()
    /** Do not prefetch segments already delivered to FFmpeg again when a live playlist refreshes. */
    private val consumedSegments: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile
    private var closed = false

    init {
        // OkHttp allows only five concurrent requests per host by default, limiting eight-way prefetch.
        // Use a separate dispatcher while retaining the connection pool, timeouts and certificates, allowing more media requests.
        val mediaDispatcher = Dispatcher()
        mediaDispatcher.maxRequests = 16
        mediaDispatcher.maxRequestsPerHost = 12
        this.client = client.newBuilder().dispatcher(mediaDispatcher).addNetworkInterceptor(CredentialScope.interceptor).build()
        // Prefetching is only an optimization and must not block FFmpeg. Sites may leave individual connections hanging,
        // so prefetch uses a short independent call timeout; on failure use ordinary streaming for the current segment.
        this.prefetchClient = this.client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
        this.userAgent = userAgent ?: ""
        this.cookies = cookies ?: ""
        this.referer = referer ?: ""
        parseCapturedHeaders(requestHeaders)
        server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        workers.execute { acceptLoop() }
    }

    @Synchronized
    fun urlFor(remoteUrl: String): String {
        val parsed = requireNotNull(remoteUrl.toHttpUrlOrNull())
        if (credentialRoot == null) credentialRoot = parsed
        return urlFor(parsed.toString(), null)
    }

    private fun urlFor(remoteUrl: String, fallbackHint: String?): String {
        val token = urls.computeIfAbsent(remoteUrl) {
            UUID.randomUUID().toString().also { tokens[it] = remoteUrl }
        }
        // FFmpeg HLS demuxer checks segment extensions. Preserve a safe type suffix in proxy paths,
        // or encoded tokens are treated as extensionless segments and rejected by allowed_segment_extensions.
        return "http://127.0.0.1:" + server.localPort + "/media/" + token +
            "/" + safeFileHint(remoteUrl, fallbackHint)
    }

    private fun acceptLoop() {
        while (!closed) {
            try {
                val socket = server.accept()
                socket.soTimeout = 10_000
                sockets.add(socket)
                if (closed) {
                    sockets.remove(socket)
                    socket.close()
                    return
                }
                try {
                    workers.execute { try { handle(socket) } finally { sockets.remove(socket) } }
                } catch (rejected: RejectedExecutionException) {
                    sockets.remove(socket)
                    socket.close()
                }
            } catch (error: IOException) {
                if (!closed) close()
                return
            }
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.use {
                BufferedInputStream(socket.inputStream).use { rawInput ->
                    BufferedOutputStream(socket.outputStream).use { output ->
                        val reader = BufferedReader(InputStreamReader(rawInput, StandardCharsets.US_ASCII))
                        val requestLine = readBoundedLine(reader)
                        if (requestLine == null) return
                        val requestParts = requestLine.split(" ", limit = 3)
                        if (requestParts.size < 2 || (requestParts[0] != "GET" && requestParts[0] != "HEAD")) {
                            writeSimple(output, 405, "Method Not Allowed")
                            return
                        }
                        var range = ""
                        var line: String?
                        var headerBytes = requestLine.length
                        while (readBoundedLine(reader).also { line = it } != null && line!!.isNotEmpty()) {
                            headerBytes += line!!.length + 2
                            if (headerBytes > 32_768) throw IOException("Headers too large")
                            val colon = line!!.indexOf(':')
                            if (colon > 0 && "range".equals(line!!.substring(0, colon).trim(), ignoreCase = true)) {
                                range = line!!.substring(colon + 1).trim()
                            }
                        }
                        // FFmpeg sends Range: bytes=0- for seekable inputs, meaning read from the first byte to the end.
                        // Normalize it to a full request: (1) prefetch cache can hit and prefetch work is not wasted;
                        // (2) upstream receives no Range, avoiding certain CDNs rejecting it with a 4xx status such as 471.
                        if ("bytes=0-".equals(range, ignoreCase = true)) range = ""
                        val remoteUrl = decodePath(requestParts[1])
                        if (remoteUrl == null) {
                            writeSimple(output, 400, "Bad Request")
                            return
                        }
                        val head = requestParts[0] == "HEAD"
                        if (!head && range.isEmpty()) {
                            val cached = awaitPrefetch(remoteUrl)
                            if (cached != null) {
                                relay(cached, output)
                                markSegmentConsumed(remoteUrl)
                                scheduleAfter(remoteUrl)
                                return
                            }
                        }
                        var call = client.newCall(buildRequest(remoteUrl, head, range, false))
                        calls.add(call)
                        try {
                            var response = call.execute()
                            try {
                                if (!head && range.isNotEmpty()
                                    && (response.code == 400 || response.code == 403 || response.code == 416
                                    || response.code == 471)) {
                                    // FFmpeg sends Range: bytes=0- by default; some CDNs reject Range requests for m3u8 playlists.
                                    // Playlists are small, so retrying with a full request has little cost.
                                    response.close()
                                    val fallback = client.newCall(buildRequest(remoteUrl, head, "", false))
                                    calls.add(fallback)
                                    try {
                                        response = fallback.execute()
                                    } finally {
                                        calls.remove(fallback)
                                    }
                                }
                                if (!response.isSuccessful && capturedHeaders.isNotEmpty()
                                    && (response.code == 400 || response.code == 403 || response.code == 471)) {
                                    // Some video CDNs validate segment request characteristics; captured Origin/sec-fetch-* headers from m3u8
                                    // may be rejected (often 471). Retry once with a clean UA/Cookie/Referer request.
                                    response.close()
                                    val cleanRetry = client.newCall(buildRequest(remoteUrl, head, range, true))
                                    calls.add(cleanRetry)
                                    try {
                                        response = cleanRetry.execute()
                                    } finally {
                                        calls.remove(cleanRetry)
                                    }
                                }
                                if (!response.isSuccessful) {
                                    Log.w(TAG, "upstream HTTP " + response.code)
                                }
                                relay(response, output, head, remoteUrl)
                                if (!head && response.isSuccessful) markSegmentConsumed(remoteUrl)
                            } finally {
                                response.close()
                            }
                        } finally {
                            calls.remove(call)
                        }
                        if (!head && range.isEmpty()) scheduleAfter(remoteUrl)
                    }
                }
            }
        } catch (ignored: Exception) {
            // FFmpeg cancellation, pause or disconnection can raise IOException; avoid unnecessary log noise.
        }
    }

    private fun relay(response: Response, output: OutputStream, head: Boolean, playlistStateKey: String) {
        val body = response.body
        var contentType = response.header("Content-Type") ?: "application/octet-stream"
        val playlist = response.isSuccessful && isPlaylist(response.request.url, contentType)
        var rewritten: ByteArray? = null
        if (!head && playlist && body != null) {
            val source = ByteArrayOutputStream()
            try {
                body.byteStream().use { input ->
                    com.example.cryptoapp.Utils.BoundedIo.copy(input, source, MAX_PLAYLIST_BYTES.toLong())
                }
            } catch (error: IOException) {
                writeSimple(output, 502, "Invalid or oversized playlist")
                return
            }
            rewritten = rewritePlaylist(source.toString("UTF-8"), response.request.url, playlistStateKey)
                .toByteArray(StandardCharsets.UTF_8)
            contentType = "application/vnd.apple.mpegurl"
        }
        val length = if (rewritten != null) rewritten.size.toLong()
            else if (body == null) 0 else body.contentLength()
        writeAscii(output, "HTTP/1.1 " + response.code + " " + response.message + "\r\n")
        writeAscii(output, "Content-Type: " + contentType + "\r\n")
        if (length >= 0) writeAscii(output, "Content-Length: " + length + "\r\n")
        copyHeader(response, output, "Accept-Ranges")
        copyHeader(response, output, "Content-Range")
        writeAscii(output, "Connection: close\r\n\r\n")
        if (head || body == null) {
            output.flush()
            return
        }
        if (rewritten != null) {
            output.write(rewritten)
        } else {
            body.byteStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (!closed) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    output.write(buffer, 0, count)
                }
            }
        }
        output.flush()
    }

    private fun rewritePlaylist(source: String, baseUrl: HttpUrl, playlistStateKey: String): String {
        val result = StringBuilder(source.length + 256)
        // Preserve Java split(regex, -1) semantics: retain trailing blank lines and original playlist line count.
        val lines = Pattern.compile("\\r?\\n").split(source, -1)
        val mediaSegments = ArrayList<String>()
        var nextUriIsPlaylist = false
        var hasCompleteSegments = false
        var hasEndList = false
        for (line in lines) {
            var rewritten = line
            if (line.startsWith("#")) {
                if (line.startsWith("#EXTINF")) hasCompleteSegments = true
                if (line.startsWith("#EXT-X-ENDLIST")) hasEndList = true
                val matcher = HLS_URI.matcher(line)
                val buffer = StringBuffer()
                while (matcher.find()) {
                    val resolved = resolve(baseUrl, matcher.group(1), hintForTag(line))
                    matcher.appendReplacement(buffer, "URI=\\\"" + Matcher.quoteReplacement(resolved) + "\\\"")
                }
                matcher.appendTail(buffer)
                rewritten = buffer.toString()
                nextUriIsPlaylist = line.startsWith("#EXT-X-STREAM-INF")
            } else if (line.trim().isNotEmpty()) {
                // HLS URLs frequently hide actual types in query parameters. If extensionless URIs are all labeled .bin,
                // FFmpeg can reject them before reading any bytes, leaving progress at zero.
                val remote = baseUrl.resolve(line.trim())
                if (!nextUriIsPlaylist && remote != null) mediaSegments.add(remote.toString())
                rewritten = resolve(baseUrl, line.trim(),
                    if (nextUriIsPlaylist) "playlist.m3u8" else "segment.ts")
                nextUriIsPlaylist = false
            }
            result.append(rewritten).append('\n')
        }
        // Do not finalize immediately on a playlist without ENDLIST. Some VOD sites first return 30–60 seconds
        // and then append segments. Ending the first snapshot yields a successful but truncated video.
        // Allow playlist refresh until the server explicitly ends it or the same tail segment remains stable for a while.
        if (hasCompleteSegments && !hasEndList
            && shouldCloseStablePlaylist(playlistStateKey, mediaSegments)) {
            result.append("#EXT-X-ENDLIST\n")
        }
        registerSegments(playlistStateKey, mediaSegments)
        return result.toString()
    }

    private fun shouldCloseStablePlaylist(playlistStateKey: String, mediaSegments: List<String>): Boolean {
        if (mediaSegments.isEmpty()) return false
        val lastSegment = segmentIdentity(mediaSegments[mediaSegments.size - 1])
        val state = playlistStates.computeIfAbsent(playlistStateKey) { PlaylistState() }
        return state.observe(lastSegment, mediaSegments.size, System.nanoTime())
    }

    /** CDNs often refresh only authentication query parameters; compare stable segment paths to detect playlist growth. */
    private fun segmentIdentity(value: String): String {
        val parsed = value.toHttpUrlOrNull()
        return parsed?.encodedPath ?: value
    }

    /** Keep the current snapshot per playlist instead of retaining each superseded live playlist. */
    private fun registerSegments(playlistKey: String, segments: List<String>) {
        synchronized(prefetchLock) {
            if (closed) return
            val immutable = java.util.Collections.unmodifiableList(ArrayList(segments))
            val retired = ArrayList<List<String>>()
            playlistSegments.put(playlistKey, immutable)?.let(retired::add)
            // A session may encounter many rotating signed playlist URLs or variants. Bound the
            // number of tracked snapshots; evicted segments can still be requested via their proxy tokens.
            while (playlistSegments.size > MAX_TRACKED_PLAYLISTS) {
                val iterator = playlistSegments.entries.iterator()
                retired.add(iterator.next().value)
                iterator.remove()
            }
            retired.forEach { previous ->
                previous.forEach { url ->
                    val position = segmentPositions[url]
                    if (position != null && position.segments === previous) segmentPositions.remove(url, position)
                }
            }
            for (index in immutable.indices) {
                segmentPositions[immutable[index]] = SegmentPosition(immutable, index)
            }
            // Keep consumed markers only for current playlist URLs; expired signatures must not retain old snapshots.
            consumedSegments.retainAll(segmentPositions.keys)
            retired.forEach { previous ->
                previous.forEach { url ->
                    if (!segmentPositions.containsKey(url)) prefetched.discard(url)
                }
            }
            scheduleWindow(immutable, 0)
        }
    }

    private fun scheduleAfter(remoteUrl: String) {
        synchronized(prefetchLock) {
            val position = segmentPositions[remoteUrl]
            if (position != null) scheduleWindow(position.segments, position.index + 1)
        }
    }

    private fun scheduleWindow(segments: List<String>, start: Int) {
        val end = minOf(segments.size, start + PREFETCH_AHEAD)
        for (index in maxOf(0, start) until end) {
            if (closed) break
            val url = segments[index]
            if (consumedSegments.contains(url)) continue
            // All playlists share one cache budget. If it is full, ordinary streaming takes over.
            prefetched.offer(url, prefetchWorkers) { fetchForPrefetch(url) }
        }
    }

    private fun awaitPrefetch(remoteUrl: String): PrefetchedResponse? {
        val future = prefetched.get(remoteUrl) ?: return null
        return try {
            future.get()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (ignored: Exception) {
            prefetched.discard(remoteUrl, future)
            null
        }
    }

    private fun markSegmentConsumed(remoteUrl: String) {
        synchronized(prefetchLock) {
            if (segmentPositions.containsKey(remoteUrl)) consumedSegments.add(remoteUrl)
            // Do not release an in-flight cache slot before its worker exits.
            prefetched.discard(remoteUrl)
        }
    }

    private fun fetchForPrefetch(remoteUrl: String): PrefetchedResponse {
        val call = prefetchClient.newCall(buildRequest(remoteUrl, false, "", false))
        calls.add(call)
        try {
            call.execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) {
                    throw IOException("HLS prefetch HTTP " + response.code)
                }
                val declaredLength = body.contentLength()
                if (declaredLength > MAX_PREFETCH_SEGMENT_BYTES) {
                    throw IOException("HLS segment is too large to prefetch")
                }
                val bytes = ByteArrayOutputStream(if (declaredLength > 0) declaredLength.toInt() else 64 * 1024)
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0
                    while (!closed) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > MAX_PREFETCH_SEGMENT_BYTES) {
                            throw IOException("HLS segment exceeded prefetch limit")
                        }
                        bytes.write(buffer, 0, count)
                    }
                }
                if (closed || (declaredLength >= 0 && bytes.size().toLong() != declaredLength))
                    throw IOException("Incomplete HLS prefetch")
                return PrefetchedResponse(response.code, response.message,
                    response.header("Content-Type") ?: "application/octet-stream",
                    response.header("Accept-Ranges"), response.header("Content-Range"), bytes.toByteArray())
            }
        } finally {
            calls.remove(call)
        }
    }

    private fun buildRequest(remoteUrl: String, head: Boolean, range: String, skipCapturedHeaders: Boolean): Request {
        val destination = requireNotNull(remoteUrl.toHttpUrlOrNull())
        val request = CredentialScope.scope(Request.Builder().url(destination), destination)
        if (head) request.head()
        val root = credentialRoot
        val scoped = root != null && CredentialScope.sameOrigin(root, destination)
        if (scoped && !skipCapturedHeaders) {
            for ((key, value) in capturedHeaders) {
                if (key.equals("Referer", true)) continue
                val safe = if (key.equals("Origin", true)) CredentialScope.origin(value) else value
                if (safe != null) request.header(key, safe)
            }
            val captured = capturedHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
            CredentialScope.referer(captured ?: referer, destination)?.let { request.header("Referer", it) }
        }
        if (userAgent.isNotEmpty()) request.header("User-Agent", userAgent)
        if (scoped && cookies.isNotEmpty()) {
            val destinationCookies = if (destination == root) cookies
                else runCatching { CookieManager.getInstance().getCookie(destination.toString()) }.getOrNull().orEmpty()
            if (destinationCookies.isNotEmpty()) request.header("Cookie", destinationCookies)
        }
        if (range.isNotEmpty()) request.header("Range", range)
        return request.build()
    }

    /**
     * Reuse safe headers from actual WebView playlist playback. OkHttp or dedicated fields manage Host, Cookie and Range,
     * preventing forged connection-level headers; Origin, client hints and Fetch Metadata are needed by some video CDNs.
     */
    private fun parseCapturedHeaders(serialized: String?) {
        if (serialized.isNullOrEmpty()) return
        try {
            val headers = JSONObject(serialized)
            val names = headers.keys()
            while (names.hasNext()) {
                val name = names.next()
                val lower = name.lowercase(Locale.ROOT)
                val allowed = "accept" == lower || "accept-language" == lower
                    || "origin" == lower || lower.startsWith("sec-fetch-")
                    || lower.startsWith("sec-ch-ua") || "x-requested-with" == lower
                    || "purpose" == lower || "dpr" == lower
                    || "width" == lower || "viewport-width" == lower
                    || "save-data" == lower || "referer" == lower
                val value = headers.optString(name, "")
                if (allowed && value.isNotEmpty() && value.indexOf('\r') < 0 && value.indexOf('\n') < 0) {
                    capturedHeaders[name] = value
                }
            }
        } catch (ignored: Exception) { }
    }

    private fun relay(response: PrefetchedResponse, output: OutputStream) {
        writeAscii(output, "HTTP/1.1 " + response.code + " " + response.message + "\r\n")
        writeAscii(output, "Content-Type: " + response.contentType + "\r\n")
        writeAscii(output, "Content-Length: " + response.body.size + "\r\n")
        if (response.acceptRanges != null) writeAscii(output, "Accept-Ranges: " + response.acceptRanges + "\r\n")
        if (response.contentRange != null) writeAscii(output, "Content-Range: " + response.contentRange + "\r\n")
        writeAscii(output, "Connection: close\r\n\r\n")
        output.write(response.body)
        output.flush()
    }

    private class SegmentPosition(val segments: List<String>, val index: Int)

    private class PlaylistState {
        private var lastSegment = ""
        private var largestSegmentCount = 0
        private var observations = 0
        private var lastGrowthNanos = 0L

        @Synchronized
        fun observe(currentLastSegment: String, segmentCount: Int, nowNanos: Long): Boolean {
            observations++
            val grew = currentLastSegment != lastSegment || segmentCount > largestSegmentCount
            if (grew) {
                lastSegment = currentLastSegment
                largestSegmentCount = maxOf(largestSegmentCount, segmentCount)
                lastGrowthNanos = nowNanos
                return false
            }
            // Observe at least three times to avoid mistaking an occasional cached CDN response for the video's end.
            return observations >= 3 && lastGrowthNanos > 0
                && nowNanos - lastGrowthNanos >= PLAYLIST_STABLE_NANOS
        }
    }

    private class PrefetchedResponse(
        val code: Int,
        val message: String,
        val contentType: String,
        val acceptRanges: String?,
        val contentRange: String?,
        val body: ByteArray
    )

    private fun hintForTag(line: String): String {
        if (line.startsWith("#EXT-X-MEDIA") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF")) {
            return "playlist.m3u8"
        }
        if (line.startsWith("#EXT-X-KEY") || line.startsWith("#EXT-X-SESSION-KEY")) return "key.key"
        if (line.startsWith("#EXT-X-MAP")) return "init.mp4"
        if (line.startsWith("#EXT-X-PART") || line.startsWith("#EXT-X-PRELOAD-HINT")) return "fragment.m4s"
        return "resource.bin"
    }

    private fun resolve(baseUrl: HttpUrl, value: String, fallbackHint: String?): String {
        val resolved = baseUrl.resolve(value)
        if (resolved != null) return urlFor(resolved.toString(), fallbackHint)
        // Never pass file:, content: or other non-HTTP URIs directly to FFmpeg. Even with relaxed HLS suffix policy,
        // subresources must use the local proxy so malicious playlists cannot access app or system files.
        return "http://127.0.0.1:" + server.localPort + "/invalid/" +
            (fallbackHint ?: "resource.bin")
    }

    private fun isPlaylist(url: HttpUrl, type: String): Boolean =
        url.encodedPath.lowercase(Locale.ROOT).endsWith(".m3u8")
            || type.lowercase(Locale.ROOT).contains("mpegurl")

    private fun decodePath(path: String): String? {
        if (!path.startsWith("/media/")) return null
        val token = path.removePrefix("/media/").substringBefore('/')
        return tokens[token]
    }

    private fun readBoundedLine(reader: BufferedReader): String? {
        val line = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch == -1) return if (line.isEmpty()) null else line.toString()
            if (ch == 10) return line.toString().removeSuffix("\r")
            if (line.length >= 8192) throw IOException("Header line too large")
            line.append(ch.toChar())
        }
    }

    /** Expose only generic filename hints, never the remote path or authorization parameters in local proxy URLs. */
    private fun safeFileHint(remoteUrl: String, fallbackHint: String?): String {
        val parsed = remoteUrl.toHttpUrlOrNull() ?: return fallbackHint ?: "resource.bin"
        val path = parsed.encodedPath.lowercase(Locale.ROOT)
        val slash = path.lastIndexOf('/')
        val name = if (slash >= 0) path.substring(slash + 1) else path
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.length - 1) return fallbackHint ?: "resource.bin"
        val extension = name.substring(dot + 1).replace(Regex("[^a-z0-9]"), "")
        if (extension.isEmpty() || extension.length > 10) return fallbackHint ?: "resource.bin"
        if ("m3u8" == extension) return "playlist.m3u8"
        if ("ts" == extension || "m2ts" == extension) return "segment." + extension
        if ("m4s" == extension || "cmfv" == extension || "cmfa" == extension) return "fragment." + extension
        return "resource." + extension
    }

    private fun copyHeader(response: Response, output: OutputStream, name: String) {
        val value = response.header(name)
        if (value != null) writeAscii(output, name + ": " + value + "\r\n")
    }

    private fun writeSimple(output: OutputStream, code: Int, message: String) {
        val body = message.toByteArray(StandardCharsets.UTF_8)
        writeAscii(output, "HTTP/1.1 " + code + " " + message + "\r\nContent-Length: "
            + body.size + "\r\nConnection: close\r\n\r\n")
        output.write(body)
        output.flush()
    }

    private fun writeAscii(output: OutputStream, value: String) {
        output.write(value.toByteArray(StandardCharsets.US_ASCII))
    }

    override fun close() {
        if (closed) return
        closed = true
        for (call in calls) call.cancel()
        calls.clear()
        for (socket in sockets) runCatching { socket.close() }
        sockets.clear()
        tokens.clear()
        urls.clear()
        synchronized(prefetchLock) {
            prefetched.close()
            segmentPositions.clear()
            playlistSegments.clear()
            playlistStates.clear()
            consumedSegments.clear()
        }
        try {
            server.close()
        } catch (ignored: IOException) { }
        prefetchWorkers.shutdownNow()
        workers.shutdownNow()
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.shutdownNow()
    }

    companion object {
        private const val TAG = "ToolboxMediaProxy"
        private val HLS_URI = Pattern.compile("URI=\\\"([^\\\"]+)\\\"")
        /**
         * HLS segments must be delivered to FFmpeg in playlist order, but network downloads can run ahead concurrently.
         * 4-way prefetch covers typical mobile latency without exhausting memory and connections by submitting the full playlist.
         */
        private const val PREFETCH_AHEAD = 8
        /** Match the OkHttp media dispatcher to prevent abnormal pages exhausting app threads with concurrent connections. */
        private const val MAX_PROXY_CONNECTIONS = 16
        private const val MAX_PREFETCH_SEGMENT_BYTES = 4 * 1024 * 1024
        private const val MAX_PLAYLIST_BYTES = 4 * 1024 * 1024
        private const val MAX_TRACKED_PLAYLISTS = 16
        /** For pseudo-live VOD, treat a snapshot as complete only after its final segment has been stable for at least 30 seconds. */
        private const val PLAYLIST_STABLE_NANOS = 30_000_000_000L
    }
}
