package com.example.cryptoapp.Browser

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import java.net.URI
import java.util.LinkedHashMap
import java.util.Locale

/**
 * Group HLS playlists and many media segments captured by WebView into usable resources.
 * Show one entry per stream; prefer master/index.m3u8 so FFmpeg merges all segments in playlist order.
 */
class MediaResourceAggregator private constructor() {
    companion object {
        private val GENERIC_NAMES = HashSet<String>()
        private val QUALITY_NAMES = HashSet<String>()

        init {
            GENERIC_NAMES.addAll(listOf("master", "index", "playlist", "manifest", "media",
                "video", "stream", "chunklist", "prog_index", "live"))
            QUALITY_NAMES.addAll(listOf("144", "240", "360", "480", "540", "576", "720",
                "1080", "1440", "2160", "4320", "144p", "240p", "360p", "480p", "540p",
                "576p", "720p", "1080p", "1440p", "2160p", "4320p"))
        }

        // Precompile regex: streamKey is called on each media request and detection pass. Creating a new
        // Regex(...) each time repeats native Pattern.compile and object allocation, a major source of logged
        // GC pressure and UI stutter. Shared companion constants avoid recurring allocation.
        private val VARIANT_SUFFIX =
            Regex("(?i)(?:[-_](?:144|240|360|480|540|576|720|1080|1440|2160|4320)p?)$")
        private val DIGITS_ONLY = Regex("\\d{9,}")
        private val UUID_LIKE = Regex("(?i)[0-9a-f]{8}-[0-9a-f-]{27,}")
        private val RANDOM_TOKEN = Regex("(?i)[a-z0-9_-]+")

        @JvmStatic
        fun aggregate(source: Collection<String>): List<Resource> {
            val hlsGroups = LinkedHashMap<String, HlsGroup>()
            val direct = LinkedHashMap<String, Resource>()
            for (url in source) {
                if (url.isNullOrBlank()) continue
                val isManifest = isHlsManifest(url)
                if (isManifest || isHlsSegment(url)) {
                    val key = streamKey(url)
                    val group = hlsGroups.getOrPut(key) { HlsGroup() }
                    if (isManifest) group.addManifest(url)
                    else group.segments.add(url)
                } else {
                    direct.putIfAbsent(url, Resource(url, false, 0, 0, L10n.textOr(R.string.l10n_media_file, "Media file")))
                }
            }

            val result = ArrayList<Resource>()
            for (group in hlsGroups.values) {
                val manifest = group.bestManifest
                if (manifest != null) {
                    result.add(Resource(manifest, true, group.segments.size, group.manifestCount,
                        L10n.textOr(R.string.l10n_hls_video_stream, "HLS video stream")))
                } else if (group.segments.isNotEmpty()) {
                    // Group even without a captured playlist so hundreds of segments do not overwhelm the interface.
                    result.add(Resource(null, true, group.segments.size, 0,
                        L10n.textOr(R.string.l10n_hls_segment_group_waiting_for_playlist, "HLS segment group (waiting for playlist)")))
                }
            }
            result.sortWith { a, b ->
                val ha = if (a.hls) 0 else 1
                val hb = if (b.hls) 0 else 1
                if (ha != hb) ha - hb
                else {
                    val ra = if (a.isReady()) 0 else 1
                    val rb = if (b.isReady()) 0 else 1
                    if (ra != rb) ra - rb
                    else b.segmentCount - a.segmentCount
                }
            }
            result.addAll(direct.values)
            return result
        }

        @JvmStatic
        fun isHlsManifest(url: String): Boolean {
            val path = cleanPath(url)
            return path.endsWith(".m3u8") || path.contains(".m3u8/")
        }

        @JvmStatic
        fun isHlsSegment(url: String): Boolean {
            val path = cleanPath(url)
            return path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".cmfv")
                || path.endsWith(".cmfa") || path.endsWith(".m2ts")
        }

        private fun cleanPath(url: String): String = try {
            val path = URI(url).path
            path?.lowercase(Locale.ROOT) ?: ""
        } catch (ignored: Exception) {
            val query = url.indexOf('?')
            (if (query >= 0) url.substring(0, query) else url).lowercase(Locale.ROOT)
        }

        /**
         * Create a stable stream identifier for the playback session by finding a content ID near the end of the path, skipping quality, timestamps,
         * temporary CDN tokens and generic master/index names so refreshed signatures or new segments do not create entries.
         */
        @JvmStatic
        fun streamKey(url: String): String {
            return try {
                val uri = URI(url)
                val authority = (uri.scheme ?: "").lowercase(Locale.ROOT) + "://" +
                    (uri.authority ?: "").lowercase(Locale.ROOT)
                val path = uri.path ?: ""
                val raw = path.split("/")
                val parts = ArrayList<String>()
                for (part in raw) if (part.isNotEmpty()) parts.add(part)
                if (parts.isEmpty()) return authority

                val file = parts[parts.size - 1]
                var stem = stripExtension(file).lowercase(Locale.ROOT)
                if (isHlsManifest(url)) {
                    stem = stripVariant(stem)
                    if (isStableIdentity(stem)) return authority + "|media:" + stem
                }

                // Use segments' content directory; for generic playlists, search parent directories for a stable content ID.
                for (index in parts.size - 2 downTo 0) {
                    val candidate = parts[index].lowercase(Locale.ROOT)
                    if (isStableIdentity(candidate)) return authority + "|media:" + candidate
                }
                authority + "|path:" + (if (parts.size > 1) parts[parts.size - 2] else stem)
            } catch (ignored: Exception) {
                // Substring lookup is faster than regex splitting and is a fallback that needs no regex compilation.
                val clean = url.substringBefore('?')
                val slash = clean.lastIndexOf('/')
                if (slash > 0) clean.substring(0, slash) else clean
            }
        }

        private fun stripExtension(value: String): String {
            val dot = value.lastIndexOf('.')
            return if (dot > 0) value.substring(0, dot) else value
        }

        private fun stripVariant(value: String): String =
            value.replaceFirst(VARIANT_SUFFIX, "")

        private fun isStableIdentity(value: String): Boolean {
            if (value.length < 2 || GENERIC_NAMES.contains(value) || QUALITY_NAMES.contains(value)) return false
            if (value.matches(DIGITS_ONLY)) return false // Timestamp or expiry time.
            if (value.matches(UUID_LIKE)) return false
            // Long random strings are typically CDN authentication tokens; ordinary slugs with meaningful separators are unaffected.
            return value.length < 20 || !value.matches(RANDOM_TOKEN)
        }

        private fun manifestScore(url: String): Int {
            val path = cleanPath(url)
            var score = 0
            if (path.contains("master")) score += 1000
            if (path.contains("index")) score += 500
            if (path.contains("playlist")) score += 300
            // Prefer the higher-level playlist when otherwise equal, since it usually includes all qualities and audio tracks.
            score -= path.split("/").size * 5
            return score
        }
    }

    private class HlsGroup {
        val segments = ArrayList<String>()
        var bestManifest: String? = null
        var bestScore = Int.MIN_VALUE
        var manifestCount = 0

        fun addManifest(url: String) {
            manifestCount++
            val score = manifestScore(url)
            // On ties, choose the most recently captured URL to avoid stale CDN signatures.
            if (bestManifest == null || score >= bestScore) {
                bestManifest = url
                bestScore = score
            }
        }
    }

    class Resource(
        @JvmField val url: String?,
        @JvmField val hls: Boolean,
        @JvmField val segmentCount: Int,
        @JvmField val manifestCount: Int,
        @JvmField val typeLabel: String
    ) {
        fun isReady(): Boolean = !url.isNullOrEmpty()
    }
}
