package com.example.cryptoapp.Bing

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Singleton data repository for Bing daily wallpaper, responsible for:
 * - Fetching 14 days of metadata (idx=0 and idx=7, deduplicated by startdate)
 * - Prioritizing today's UHD (native landscape 4K; portrait cropped/enlarged to 2160×3840)
 * - Slowly prefetching the remaining 13 days and cleaning caches older than 14 days
 * - Sampled decoding for Home/gallery/detail so large 4K images do not exhaust memory
 * - Saving through BingWallpaperSaver, with deduplication and replacement callbacks
 *
 * Threading model (within the application-level singleton):
 * - prefetchExecutor: single MIN_PRIORITY thread for 13-day download and cleanup
 * - ioExecutor: single thread for portrait generation and MediaStore saving
 * - decodeExecutor: two fixed threads for sampled decoding
 * Download today's UHD asynchronously through OkHttp enqueue, independent of the prefetch thread.
 */
class BingWallpaperRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    val cacheDir: File = File(context.filesDir, "bing_wallpaper").apply { mkdirs() }

    // First launch and large downloads need longer timeouts; 4K originals (8–15 MB) easily
    // fail with the default 10-second read timeout, a major cause of missing first-launch wallpaper.
    /** Device screen height/width aspect ratio; e.g. 19.5:9 ≈ 2.1667. */
    private val screenAspect: Float = run {
        val dm = appContext.resources.displayMetrics
        maxOf(dm.widthPixels, dm.heightPixels).toFloat() / minOf(dm.widthPixels, dm.heightPixels)
    }
    private val httpClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val prefetchExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "bing-prefetch").apply { priority = Thread.MIN_PRIORITY } }
    private val ioExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "bing-io") }
    private val decodeExecutor: ExecutorService =
        Executors.newFixedThreadPool(2) { Thread(it, "bing-decode") }

    @Volatile private var inMemoryDays: List<BingWallpaperDay>? = null
    @Volatile private var prefetchListener: ((String) -> Unit)? = null
    private val fetchLock = Any()
    private val waitingForDays = ArrayList<(List<BingWallpaperDay>) -> Unit>()
    private val prefetchRunning = AtomicBoolean(false)
    private val downloadGuard = ConcurrentHashMap.newKeySet<String>()
    private data class PreviewKey(val path: String, val modified: Long, val length: Long, val maxDim: Int)
    // LruCache serializes access from both decode workers. Bound the retained pixels by bytes,
    // not by count (one screen-sized bitmap can be much larger than a gallery thumbnail).
    private val previewCache = object : LruCache<PreviewKey, Bitmap>(
        minOf(24 * 1024L, Runtime.getRuntime().maxMemory() / 16 / 1024).coerceAtLeast(1024).toInt()
    ) {
        override fun sizeOf(key: PreviewKey, value: Bitmap): Int =
            ((value.allocationByteCount.toLong() + 1023) / 1024).toInt()
    }

    companion object {
        /** Minimum plausible 4K JPEG byte count; smaller files are considered incomplete or corrupt. */
        private const val MIN_UHD_BYTES = 200_000L
        private const val DIAG_TAG = "BingDiag"
        @Volatile private var instance: BingWallpaperRepository? = null
        @JvmStatic fun get(context: Context): BingWallpaperRepository {
            return instance ?: synchronized(this) {
                instance ?: BingWallpaperRepository(context.applicationContext).also { instance = it }
            }
        }
    }

    // ------------------------------------------------------------------ public API

    /** Today's cached record if the landscape UHD file exists; otherwise null. */
    fun todayCached(): BingWallpaperDay? {
        val days = inMemoryDays ?: return null
        return days.firstOrNull()
    }

    /** In-memory 14-day list, or null before fetching. */
    fun allDays(): List<BingWallpaperDay>? = inMemoryDays

    /** Single-flight metadata fetch for 14 days; callback on main thread. Return existing memory results immediately. */
    fun fetchDays(onReady: (List<BingWallpaperDay>) -> Unit) {
        val start = synchronized(fetchLock) {
            inMemoryDays?.let { days -> mainHandler.post { onReady(days) }; return }
            waitingForDays.add(onReady)
            waitingForDays.size == 1
        }
        if (!start) return
        prefetchExecutor.execute {
            // Background prefetch may have populated the cache while this request was queued.
            val days = inMemoryDays ?: runCatching { fetchDaysBlocking() }.getOrNull()
            val callbacks = synchronized(fetchLock) {
                if (days != null) inMemoryDays = days
                waitingForDays.toList().also { waitingForDays.clear() }
            }
            callbacks.forEach { callback -> mainHandler.post { callback(days.orEmpty()) } }
        }
    }

    /**
     * Ensure today's UHD is cached: download missing landscape 4K, generate portrait if required, then callback on main thread.
     * Regardless of orientation, mirror the downloaded landscape UHD to legacy wallpaper.jpg/.date for immediate first-frame display.
     */
    fun ensureTodayUhd(onReady: (BingWallpaperDay) -> Unit, onError: (Exception) -> Unit) {
        val request = BingUrls.request(BingUrls.api(0, 1))
        httpClient.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                // OkHttp callback thread: switch to the main thread before notifying callers to avoid UI access in onError off-thread.
                mainHandler.post { onError(e) }
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    try {
                        if (!response.isSuccessful || response.body == null) throw IOException("HTTP ${response.code}")
                        val image = JSONObject(response.body!!.string())
                            .getJSONArray("images").getJSONObject(0)
                        val day = parseDay(image)
                        // Download on the OkHttp callback thread, never block main: first launch without a cache
                        // must download a 3.5 MB+ 4K original; synchronously downloading after posting to main on a slow network
                        // would freeze the UI or cause an ANR and leave the first wallpaper missing.
                        onTodayReady(day, onReady, onError)
                    } catch (e: Exception) {
                        mainHandler.post { onError(e) }
                    }
                }
            }
        })
    }

    /** Slow background prefetch of 14 days of landscape UHD, removing caches older than 14 days; idempotent. */
    fun startBackgroundPrefetch() {
        if (!prefetchRunning.compareAndSet(false, true)) return
        prefetchExecutor.execute {
            try {
                val days = fetchDaysBlocking()
                inMemoryDays = days
                if (days.isNotEmpty()) pruneOlderThan(days.first().startDate, 14)
                for (day in days) {
                    val file = day.landscapeUhdFile(cacheDir)
                    if (!file.exists() && downloadGuard.add(day.startDate)) {
                        try {
                            downloadFile(day.landscapeUhdUrl, file)
                        } catch (ignored: Exception) { } finally {
                            downloadGuard.remove(day.startDate)
                        }
                        try { Thread.sleep(1500) } catch (ignored: InterruptedException) { return@execute }
                    }
                    if (file.exists()) mainHandler.post { prefetchListener?.invoke(day.startDate) }
                }
            } catch (ignored: Exception) { } finally {
                prefetchRunning.set(false)
            }
        }
    }

    /** Gallery listener receives the startDate on main when landscape UHD for that date is cached. */
    fun setPrefetchListener(listener: ((String) -> Unit)?) { prefetchListener = listener }

    /** Find the record for a date. */
    fun cachedDay(startDate: String): BingWallpaperDay? {
        return inMemoryDays?.firstOrNull { it.startDate == startDate }
    }

    /** Ensure portrait 4K has been generated; callback on main (null indicates failure). */
    fun ensurePortrait(day: BingWallpaperDay, onReady: (File?) -> Unit) {
        ioExecutor.execute {
            // Always use generatePortrait, which verifies the cached aspect ratio and rebuilds obsolete 9:16 caches
            // instead of displaying them partially on full-screen portrait devices.
            val generated = generatePortrait(day)
            mainHandler.post { onReady(generated) }
        }
    }

    /** Sampled decode on a worker, callback on main; optionally provide an LRU cache key. */
    fun decodePreviewAsync(day: BingWallpaperDay, file: File, maxDim: Int, onReady: (Bitmap?) -> Unit) {
        decodeExecutor.execute {
            val key = PreviewKey(file.absolutePath, file.lastModified(), file.length(), maxDim)
            val cached = previewCache.get(key)
            if (cached != null) { mainHandler.post { onReady(cached) }; return@execute }
            val bitmap = decodeSampled(file, maxDim)
            if (bitmap != null) previewCache.put(key, bitmap)
            mainHandler.post { onReady(bitmap) }
        }
    }

    /** Synchronous sampled decoding. */
    fun decodeSampled(file: File, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Save UHD for a date and orientation. Call onDuplicate on main when already saved, so the caller can decide:
     * - Manual save: show a replace dialog; replace with force=true or do nothing on cancellation.
     * - Automatic save: skip silently by doing nothing in onDuplicate.
     */
    fun saveDayWithDedup(day: BingWallpaperDay, orientation: Orientation,
                         onDuplicate: () -> Unit, onResult: (SaveResult) -> Unit) {
        ioExecutor.execute {
            val source = when (orientation) {
                Orientation.LANDSCAPE -> day.landscapeUhdFile(cacheDir)
                Orientation.PORTRAIT -> generatePortrait(day)
            }
            if (source == null || !source.exists()) {
                mainHandler.post { onResult(SaveResult.FAILED) }
                return@execute
            }
            if (BingWallpaperSaver.isMarkedSaved(appContext, day, orientation)) {
                mainHandler.post { onDuplicate() }
                return@execute
            }
            val existing = BingWallpaperSaver.findExisting(appContext, day, orientation)
            if (existing != null) {
                mainHandler.post { onDuplicate() }
                return@execute
            }
            val result = BingWallpaperSaver.write(appContext, day, orientation, source, force = false)
            if (result == SaveResult.SAVED) {
                BingWallpaperSaver.markSaved(appContext, day, orientation, saved = true)
            }
            mainHandler.post { onResult(result) }
        }
    }

    /** Save a date and orientation, allowing forced replacement of an existing version. */
    fun saveDayForce(day: BingWallpaperDay, orientation: Orientation, onResult: (SaveResult) -> Unit) {
        ioExecutor.execute {
            val source = when (orientation) {
                Orientation.LANDSCAPE -> day.landscapeUhdFile(cacheDir)
                Orientation.PORTRAIT -> generatePortrait(day)
            }
            if (source == null || !source.exists()) {
                mainHandler.post { onResult(SaveResult.FAILED) }
                return@execute
            }
            val result = BingWallpaperSaver.write(appContext, day, orientation, source, force = true)
            if (result == SaveResult.SAVED) {
                BingWallpaperSaver.markSaved(appContext, day, orientation, saved = true)
            }
            mainHandler.post { onResult(result) }
        }
    }

    /** Automatically save today's image without duplicates; skip if marked saved or present in MediaStore. */
    fun autoSaveToday(includePortrait: Boolean, onResult: (SaveResult) -> Unit) {
        ensureTodayUhd({ day ->
            saveDayWithDedup(day, Orientation.LANDSCAPE, onDuplicate = { /* Skip silently */ },
                onResult = { onResult(it) })
            if (includePortrait) {
                saveDayWithDedup(day, Orientation.PORTRAIT, onDuplicate = { /* Skip silently */ },
                    onResult = { })
            }
        }, onError = { onResult(SaveResult.FAILED) })
    }

    // ------------------------------------------------------------------ internals

    private fun parseDay(image: JSONObject): BingWallpaperDay {
        val startDate = image.getString("startdate")
        val path = image.getString("url")
        return BingWallpaperDay(
            startDate,
            image.optString("title"),
            image.optString("copyright"),
            image.optString("copyrightlink"),
            BingUrls.landscapeUhd(path),
            BingUrls.absolute(path),
            BingUrls.portraitPreview(path)
        )
    }

    private fun fetchDaysBlocking(): List<BingWallpaperDay> {
        val map = LinkedHashMap<String, BingWallpaperDay>()
        for (idx in intArrayOf(0, 7)) {
            val json = httpGetJson(BingUrls.api(idx, 8))
            val images = json.getJSONArray("images")
            for (i in 0 until images.length()) {
                val image = images.getJSONObject(i)
                val startDate = image.getString("startdate")
                if (map.containsKey(startDate)) continue   // Deduplicate dates overlapping idx=7.
                map[startDate] = parseDay(image)
            }
        }
        return map.values.toList()
    }

    private fun httpGetJson(url: String): JSONObject {
        val call = httpClient.newCall(BingUrls.request(url))
        call.execute().use { response ->
            if (!response.isSuccessful || response.body == null) throw IOException("HTTP ${response.code}")
            return JSONObject(response.body!!.string())
        }
    }

    /** Poll until a file exists and reaches the minimum valid size (another concurrent task is writing it). */
    private fun waitForFile(file: File, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (file.exists() && file.length() >= MIN_UHD_BYTES) return true
            try {
                Thread.sleep(200)
            } catch (ignored: InterruptedException) {
                return false
            }
        }
        return file.exists() && file.length() >= MIN_UHD_BYTES
    }

    /**
     * Stream to disk and retry at most twice. Reading 8–15 MB 4K originals via bytes() consumes memory
     * and triggers read timeouts; stream directly to disk, deleting incomplete output before retrying.
     * Return whether successful; handle exceptions internally so callers do not need try/catch.
     */
    private fun downloadFile(url: String, target: File): Boolean {
        for (attempt in 1..3) {
            try {
                val call = httpClient.newCall(BingUrls.request(url))
                call.execute().use { response ->
                    if (!response.isSuccessful || response.body == null) throw IOException("HTTP ${response.code}")
                    val body = response.body!!
                    val expected = body.contentLength()
                    val written = body.byteStream().use { input ->
                        FileOutputStream(target).use { output -> input.copyTo(output) }
                    }
                    Log.d(DIAG_TAG, "download: expected=$expected written=$written len=${target.length()}")
                    // byteStream().copyTo may not throw when a truncated transfer ends with a clean EOF,
                    // leaving an incomplete file. Compare actual bytes with Content-Length and fail on mismatch.
                    // This caused partially displayed images that looked only half downloaded.
                    if (expected >= 0 && written != expected) {
                        throw IOException("truncated: $written/$expected bytes")
                    }
                    if (written <= 0) throw IOException("empty body")
                }
                if (target.length() > 0) return true
                target.delete()
            } catch (e: Exception) {
                target.delete()
            }
            if (attempt < 3) {
                try { Thread.sleep(800) } catch (ignored: InterruptedException) { return false }
            }
        }
        return false
    }

    private fun onTodayReady(day: BingWallpaperDay, onReady: (BingWallpaperDay) -> Unit, onError: (Exception) -> Unit) {
        val file = day.landscapeUhdFile(cacheDir)
        // If an existing file is too small, treat it as an invalid truncated download from an earlier version and retry.
        val validFile = file.exists() && file.length() >= MIN_UHD_BYTES
        if (!validFile) {
            if (downloadGuard.add(day.startDate)) {
                var ok = false
                try {
                    if (file.exists()) file.delete()
                    ok = downloadFile(day.landscapeUhdUrl, file)
                } finally {
                    downloadGuard.remove(day.startDate)
                }
                if (!ok) {
                    // Report download failures via onError instead of silently returning so callers can retry.
                    mainHandler.post { onError(IOException(L10n.text(R.string.l10n_uhd_download_failed))) }
                    return
                }
            } else {
                // If background prefetch/auto-save is downloading the same date, reuse the file when the lock holder finishes.
                // Silently returning here would prevent onReady from firing, even if the first-screen image is already cached.
                if (!waitForFile(file, 60_000)) {
                    mainHandler.post { onError(IOException(L10n.text(R.string.l10n_timed_out_waiting_for_uhd_wallpaper))) }
                    return
                }
            }
        }
        if (!file.exists() || file.length() < MIN_UHD_BYTES) {
            mainHandler.post { onError(IOException(L10n.text(R.string.l10n_uhd_file_missing_or_corrupted))) }
            return
        }
        // Mirror to the legacy image so showCachedWallpaper() can display it immediately.
        copyFile(file, File(cacheDir, "wallpaper.jpg"))
        writeText(File(cacheDir, "wallpaper.date"), day.startDate)
        // For portrait devices or portrait saving, generate portrait before the callback so both files are available in onReady.
        if (isPortraitScreen() || wantsPortraitSave()) {
            ensurePortrait(day) { mainHandler.post { onReady(day) } }
        } else {
            mainHandler.post { onReady(day) }
        }
    }

    private fun isPortraitScreen(): Boolean {
        return appContext.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_PORTRAIT
    }

    private fun wantsPortraitSave(): Boolean {
        return appContext.getSharedPreferences("config", Context.MODE_PRIVATE)
            .getBoolean("bing_save_portrait", false)
    }

    /**
     * Portrait 4K generation: center-crop landscape UHD using the actual device aspect ratio (e.g. 19.5:9 ≈ 2.17),
     * then enlarge to that ratio. With a 3840×2160 source, a portrait target height is width × aspect;
     * crop the central region first and enlarge as needed. Decode a single region to limit memory use.
     */
    fun generatePortrait(day: BingWallpaperDay): File? {
        val src = day.landscapeUhdFile(cacheDir)
        val out = day.portraitUhdFile(cacheDir)
        if (!src.exists()) return null
        val targetAspect = screenAspect.coerceIn(0.8f, 3.0f)
        // Reuse cache only if its ratio already matches the screen; rebuild outdated 9:16 caches.
        if (out.exists() && isAspectMatch(out, targetAspect)) return out
        return try {
            val decoder = BitmapRegionDecoder.newInstance(src.absolutePath, false)
            val srcW = decoder.width
            val srcH = decoder.height
            // Portrait target aspect = screen height/width. Use the widest central crop that fits the original.
            // Target portrait width = height × aspect; if it exceeds the source width, use the full width and let centerCrop compensate.
            val cropW = minOf(srcW, (srcH * targetAspect).toInt())
            val cropH = srcH
            val offX = (srcW - cropW) / 2
            Log.d(DIAG_TAG, "genPortrait: src=${srcW}x${srcH} aspect=$targetAspect crop=${cropW}x${cropH}")
            val cropped = decoder.decodeRegion(
                Rect(offX, 0, offX + cropW, cropH),
                BitmapFactory.Options().apply { inSampleSize = 1 })
            decoder.recycle()
            if (cropped == null) return null
            // Output 1080 × (1080 × aspect), preserving the aspect ratio while scaling.
            val outH = 3840
            val outW = (outH * cropped.width / cropped.height.toFloat()).toInt()
            Log.d(DIAG_TAG, "genPortrait: out=${outW}x${outH}")
            val portrait = Bitmap.createScaledBitmap(cropped, outW, outH, true)
            if (cropped !== portrait) cropped.recycle()
            FileOutputStream(out).use { portrait.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            portrait.recycle()
            out
        } catch (e: Exception) {
            null
        }
    }

    /** Check whether the image aspect ratio approximates the target (within ±2%). */
    private fun isAspectMatch(file: File, targetAspect: Float): Boolean {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            val actual = bounds.outWidth.toFloat() / bounds.outHeight
            kotlin.math.abs(actual - targetAspect) / targetAspect < 0.02f
        } catch (e: Exception) {
            false
        }
    }

    /** Remove only dated app cache files older than keepDays; never delete saved MediaStore files. */
    fun pruneOlderThan(todayStart: String, keepDays: Int) {
        val today = try {
            LocalDate.parse(todayStart, DateTimeFormatter.BASIC_ISO_DATE)
        } catch (e: Exception) {
            return
        }
        val pattern = Regex("^(\\d{8})_(UHD|portrait)\\.jpg$")
        cacheDir.listFiles()?.forEach { file ->
            val match = pattern.find(file.name) ?: return@forEach
            val date = try {
                LocalDate.parse(match.groupValues[1], DateTimeFormatter.BASIC_ISO_DATE)
            } catch (e: Exception) {
                return@forEach
            }
            if (ChronoUnit.DAYS.between(date, today) > keepDays) file.delete()
        }
    }

    private fun copyFile(from: File, to: File) {
        try {
            from.inputStream().use { input -> FileOutputStream(to).use { input.copyTo(it) } }
        } catch (ignored: IOException) { }
    }

    private fun writeText(file: File, text: String) {
        try {
            FileOutputStream(file).use { it.write(text.toByteArray()) }
        } catch (ignored: IOException) { }
    }
}
