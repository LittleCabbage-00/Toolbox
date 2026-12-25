package com.example.cryptoapp.Browser

import com.example.cryptoapp.L10n

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.example.cryptoapp.Activities.BrowserDownloadsActivity
import com.example.cryptoapp.R
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern
import org.json.JSONObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * OkHttp foreground download service with notification progress, pause, Range resume and cancellation; incomplete files remain hidden.
 * Single-task model: start new downloads only after the current one ends to avoid memory and bandwidth contention.
 */
class BrowserDownloadService : Service() {
    private val lock = Any()
    private var task: DownloadTask? = null
    private var activeCall: Call? = null
    private var activeSession: FFmpegSession? = null
    private var activeProxy: LocalMediaProxy? = null
    private var activeImportThread: Thread? = null
    private lateinit var store: BrowserDownloadStore
    /** Latest startId delivered to onStartCommand; prevents an older task from stopping a newly started task. */
    @Volatile
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL_ID, L10n.text(R.string.l10n_web_file_downloads), NotificationManager.IMPORTANCE_LOW)
        channel.setDescription(L10n.text(R.string.l10n_shows_web_download_progress_and_controls))
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        store = BrowserDownloadStore(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val action = intent?.action
        if (ACTION_START == action) {
            // Every startForegroundService() must confirm foreground state promptly, even with an active task;
            // returning before startForeground() can allow some ROMs to kill the process after a timeout.
            startForeground(NOTIFICATION_ID,
                buildNotification(L10n.text(R.string.l10n_preparing_download), 0, true, false))
            startNewTask(intent!!)
        } else {
            val current = task
            if (current == null) {
                stopSelfResult(startId)
            } else if (intent == null) {
                // START_NOT_STICKY normally prevents redelivery; keep the current task if a system still provides a null Intent.
                Log.w(TAG, "ignore null service intent while task is active")
            } else if (!matchesTask(intent)) {
                // Control actions from stale notifications must not stop the active download service.
                Log.w(TAG, "ignore stale control action=" + action)
            } else if (ACTION_PAUSE == action) {
                pauseTask()
            } else if (ACTION_RESUME == action) {
                resumeTask()
            } else if (ACTION_CANCEL == action) {
                cancelTask()
            }
        }
        return START_NOT_STICKY
    }

    private fun startNewTask(intent: Intent) {
        synchronized(lock) {
            val existing = task
            if (existing != null && !existing.finished) {
                deleteValidatedWebImage(value(intent, EXTRA_LOCAL_SOURCE_PATH))
                notifyMessage(L10n.text(R.string.l10n_a_file_is_already_downloading_finish_or_cancel_the_c))
                // Restore actual task progress so the foreground-confirmation notification does not stay on "Preparing".
                updateNotification(buildNotification(
                    (if (existing.paused) L10n.text(R.string.l10n_paused_434) else L10n.text(R.string.l10n_downloading_435)) + displayName(existing),
                    progress(existing), existing.total <= 0, existing.paused))
                return
            }
            task = DownloadTask(
                intent.getLongExtra(EXTRA_DOWNLOAD_ID, System.currentTimeMillis()),
                value(intent, EXTRA_URL), value(intent, EXTRA_USER_AGENT),
                value(intent, EXTRA_COOKIES), value(intent, EXTRA_DISPOSITION), value(intent, EXTRA_MIME),
                value(intent, EXTRA_FILE_NAME), value(intent, EXTRA_RESOLVED_MIME),
                intent.getBooleanExtra(EXTRA_AUTO_CONVERT, false), value(intent, EXTRA_OUTPUT_FORMAT),
                value(intent, EXTRA_REFERER), value(intent, EXTRA_LOCAL_SOURCE_PATH),
                value(intent, EXTRA_REQUEST_HEADERS),
                intent.getStringArrayExtra(EXTRA_FALLBACK_URLS))
            val started = task!!
            Log.i(TAG, "start id=" + started.id + " source=" + safeEndpoint(started.url))
            updateRecord(started, BrowserDownloadStore.STATUS_DOWNLOADING, "", "")
            startForeground(NOTIFICATION_ID, buildNotification(L10n.text(R.string.l10n_preparing_download_436), 0, false, false))
            if (started.autoConvert) startFfmpegTask(started)
            else if (started.localSourcePath.isNotEmpty()) startLocalImport(started)
            else startRequest(started)
        }
    }

    /** Add extracted WebView blob/data images to shared download records and write to Download/Toolbox. */
    private fun startLocalImport(target: DownloadTask) {
        target.paused = false
        activeImportThread = Thread(Runnable {
            val source = validatedWebImage(target.localSourcePath)
            if (source == null || !source.isFile()) {
                synchronized(lock) { if (target == task) failTask(target, L10n.text(R.string.l10n_temporary_web_image_is_no_longer_available)) }
                return@Runnable
            }
            try {
                target.total = source.length()
                if (target.contentUri == null && target.partialFile == null) createDestination(target)
                FileInputStream(source).use { input ->
                    var skipped = 0L
                    while (skipped < target.downloaded) {
                        val count = input.skip(target.downloaded - skipped)
                        if (count <= 0) break
                        skipped += count
                    }
                    openOutput(target, target.downloaded > 0).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var lastUpdate = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (target.paused || target.cancelled || target != task) return@Runnable
                            output.write(buffer, 0, count)
                            target.downloaded += count
                            val now = System.currentTimeMillis()
                            if (now - lastUpdate >= 300) {
                                lastUpdate = now
                                updateProgress(target)
                            }
                        }
                        output.flush()
                    }
                }
                synchronized(lock) {
                    if (!target.paused && !target.cancelled && target == task) completeTask(target)
                }
                source.delete()
            } catch (error: Exception) {
                synchronized(lock) {
                    if (!target.paused && !target.cancelled && target == task) {
                        failTask(target, error.localizedMessage ?: L10n.text(R.string.l10n_unable_to_save_web_image))
                    }
                }
            } finally {
                activeImportThread = null
            }
        }, "web-image-import")
        activeImportThread!!.start()
    }

    /** FFmpeg reads detected remote media directly, including m3u8 playlists with many segments. */
    private fun startFfmpegTask(target: DownloadTask) {
        target.paused = false
        target.downloaded = 0
        target.total = -1
        if (target.conversionFile != null && target.conversionFile!!.exists()) {
            // Resuming after pause remuxes from the start of the playlist; first remove incomplete temporary output.
            target.conversionFile!!.delete()
        }
        val output: File = try {
            File.createTempFile("toolbox-sniff-", "." + target.outputFormat, cacheDir)
        } catch (error: IOException) {
            failTask(target, L10n.text(R.string.l10n_cannot_create_conversion_cache_file))
            return
        }
        target.conversionFile = output
        updateRecord(target, BrowserDownloadStore.STATUS_DOWNLOADING, "", L10n.text(R.string.l10n_ffmpeg_downloading_and_converting))
        updateNotification(buildNotification(L10n.text(R.string.l10n_ffmpeg_downloading_and_converting_441) + displayName(target), 0, true, false))
        try {
            closeActiveProxy()
            activeProxy = LocalMediaProxy(CLIENT, target.userAgent, target.cookies,
                target.referer, target.requestHeaders)
            val proxyInput = activeProxy!!.urlFor(target.url)
            activeSession = FFmpegKit.executeAsync(
                mediaCommand(target, output, proxyInput),
                { session ->
                    synchronized(lock) {
                        closeActiveProxy()
                        if (target.paused || target.cancelled || target != task || session != activeSession) {
                            output.delete()
                        } else if (!ReturnCode.isSuccess(session.returnCode)) {
                            val log = session.output
                            val detail = if (log.isNullOrEmpty()) L10n.text(R.string.l10n_ffmpeg_returned_no_error_details) else tail(log, 3000)
                            // On failure, log the complete URL and forwarded headers to diagnose expired CDN signatures or altered requests.
                            Log.e(TAG, "FFmpeg failed, returnCode=" + session.returnCode
                                + " url=" + target.url
                                + " referer=" + target.referer
                                + " headers=" + (if (target.requestHeaders.isEmpty()) "(empty)" else target.requestHeaders)
                                + "\n" + sanitizeLog(detail))
                            if (target.fallbackUrls.isNotEmpty()) {
                                // If a CDN rejects the source (often HLS segments), fall back to ready direct media already captured from the page.
                                // Download directly through OkHttp with existing Referer/signature retries instead of remuxing through FFmpeg.
                                output.delete()
                                target.url = target.fallbackUrls[0]
                                Log.w(TAG, "HLS failed, fallback to direct url=" + safeEndpoint(target.url))
                                updateRecord(target, BrowserDownloadStore.STATUS_DOWNLOADING, "",
                                    L10n.text(R.string.l10n_hls_download_failed_switching_to_direct_media_downlo))
                                startRequest(target)
                            } else {
                                failTask(target, describeFfmpegFailure(detail))
                            }
                        } else {
                            try {
                                createDestination(target)
                                FileInputStream(output).use { input ->
                                    openOutput(target, false).use { saved ->
                                        val buffer = ByteArray(64 * 1024)
                                        while (true) {
                                            val count = input.read(buffer)
                                            if (count == -1) break
                                            saved.write(buffer, 0, count)
                                        }
                                    }
                                }
                                target.downloaded = output.length()
                                target.total = output.length()
                                completeTask(target)
                            } catch (error: Exception) {
                                failTask(target, error.localizedMessage ?: L10n.text(R.string.l10n_unable_to_save_converted_file))
                            } finally {
                                output.delete()
                            }
                        }
                    }
                },
                { _ -> },
                { statistics ->
                    if (!target.paused && !target.cancelled) {
                        val seconds = maxOf(0L, (statistics.time / 1000.0).toLong())
                        updateNotification(
                            buildNotification(L10n.text(R.string.l10n_processed) + seconds + L10n.text(R.string.l10n_seconds) + displayName(target), 0, true, false))
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - target.lastConversionRecordUpdate >= 1_500L) {
                            target.lastConversionRecordUpdate = now
                            // FFmpeg writes into the app cache without a reliable remote byte total; report temporary MP4 size in real time
                            // to show that decryption and remuxing are producing output rather than misleadingly staying at 0 B.
                            target.downloaded = output.length()
                            updateRecord(target, BrowserDownloadStore.STATUS_DOWNLOADING, "",
                                L10n.text(R.string.l10n_processed_media_for) + seconds + L10n.text(R.string.l10n_seconds_decrypting_and_merging))
                        }
                    }
                })
        } catch (error: Throwable) {
            // Native library loading or command initialization errors must not crash the browser process.
            closeActiveProxy()
            failTask(target, L10n.text(R.string.l10n_ffmpeg_initialization_failed) + (error.localizedMessage ?: error.javaClass.simpleName))
        }
    }

    private fun mediaCommand(target: DownloadTask, output: File, inputUrl: String): String {
        val command = StringBuilder("-y ")
        // The local OkHttp proxy handles HTTPS, cookies, Referer and Range; FFmpeg reads loopback HTTP only.
        // Some sites disguise AES keys as .ts; FFmpeg 8 then applies stricter HLS segment extension checks.
        // All playlist URIs are rewritten and constrained to LocalMediaProxy, so that check can be relaxed safely.
        if (isHlsUrl(target.url)) {
            // Even if a site marks on-demand playlists as live, start at the first segment. FFmpeg's default -3
            // starts three segments from the live edge, yielding a playable but incomplete MP4 without its beginning.
            command.append("-allowed_extensions ALL -allowed_segment_extensions ALL -extension_picky 0 -live_start_index 0 ")
        }
        command.append("-i ").append(quote(inputUrl)).append(' ')
        when (target.outputFormat) {
            "mkv" -> command.append("-map 0 -c copy ")
            "mp3" -> command.append("-vn -c:a libmp3lame -q:a 2 ")
            "m4a" -> command.append("-vn -c:a aac -b:a 192k ")
            "flac" -> command.append("-vn -c:a flac ")
            else -> command.append("-map 0 -c copy -bsf:a aac_adtstoasc -movflags +faststart ")
        }
        return command.append(quote(output.absolutePath)).toString()
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun tail(value: String, length: Int): String =
        if (value.length <= length) value else value.substring(value.length - length)

    private fun isHlsUrl(value: String): Boolean {
        val lower = value.lowercase(Locale.ROOT)
        val query = lower.indexOf('?')
        return (if (query < 0) lower else lower.substring(0, query)).endsWith(".m3u8")
    }

    /** Display full download errors but redact local proxy tokens to avoid indirectly leaking the original authenticated URL. */
    private fun sanitizeLog(value: String): String =
        value.replace(Regex("http://127\\.0\\.0\\.1:\\d+/media/[A-Za-z0-9_-]+"), L10n.text(R.string.l10n_local_media_proxy))

    /** Translate common CDN HTTP 4xx errors into understandable messages rather than only showing internal FFmpeg logs. */
    private fun describeFfmpegFailure(detail: String): String {
        val matcher = Pattern.compile("HTTP error (\\d{3})").matcher(detail)
        return if (matcher.find()) {
            L10n.text(R.string.l10n_video_source_returned_http) + matcher.group(1) + L10n.text(R.string.l10n_the_url_may_have_expired_or_required_headers_may_be) + sanitizeLog(detail)
        } else {
            L10n.text(R.string.l10n_ffmpeg_download_or_conversion_failed) + sanitizeLog(detail)
        }
    }

    private fun startRequest(target: DownloadTask) {
        val builder = Request.Builder().url(target.url)
        if (target.userAgent.isNotEmpty()) builder.header("User-Agent", target.userAgent)
        if (target.headerRetryStep < 2 && target.cookies.isNotEmpty()) builder.header("Cookie", target.cookies)
        // If the page displays an image but direct requests return 403 or a placeholder, the CDN likely requires the page Referer.
        if (target.headerRetryStep == 0 && target.referer.isNotEmpty()) builder.header("Referer", target.referer)
        if (target.resolvedMime != null && target.resolvedMime!!.startsWith("image/")) {
            builder.header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
        }
        applyCapturedHeaders(builder, target)
        if (target.downloaded > 0) builder.header("Range", "bytes=" + target.downloaded + "-")
        target.paused = false
        activeCall = CLIENT.newCall(builder.build())
        activeCall!!.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                synchronized(lock) {
                    if (target.paused || target.cancelled || target != task) return
                    failTask(target, error.localizedMessage ?: L10n.text(R.string.l10n_network_connection_failed))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (shouldRetryWithoutPageContext(target, response)) {
                    response.close()
                    target.headerRetryStep++
                    Log.w(TAG, "retry id=" + target.id + " step=" + target.headerRetryStep
                        + " http=" + response.code + " source=" + safeEndpoint(target.url))
                    updateRecord(target, BrowserDownloadStore.STATUS_DOWNLOADING, "",
                        if (target.headerRetryStep == 1) L10n.text(R.string.l10n_image_server_rejected_page_origin_retrying_without_r)
                        else L10n.text(R.string.l10n_retrying_with_clean_direct_url))
                    startRequest(target)
                    return
                }
                handleResponse(target, response)
            }
        })
    }

    private fun applyCapturedHeaders(request: Request.Builder, target: DownloadTask) {
        if (target.requestHeaders.isEmpty()) return
        try {
            val headers = JSONObject(target.requestHeaders)
            val names = headers.keys()
            while (names.hasNext()) {
                val name = names.next()
                val lower = name.lowercase(Locale.ROOT)
                val basic = "accept" == lower || "accept-language" == lower
                    || "referer" == lower
                val pageContext = "origin" == lower || lower.startsWith("sec-fetch-")
                    || "x-requested-with" == lower || "purpose" == lower
                    || "dpr" == lower || "width" == lower
                    || "viewport-width" == lower || "save-data" == lower
                if (!(basic || (target.headerRetryStep == 0 && pageContext))) continue
                val value = headers.optString(name, "")
                if (value.isNotEmpty() && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
                    request.header(name, value)
                }
            }
        } catch (ignored: Exception) { }
    }

    private fun shouldRetryWithoutPageContext(target: DownloadTask, response: Response): Boolean {
        if (target.downloaded > 0 || target.headerRetryStep >= 2) return false
        val code = response.code
        if (code == 401 || code == 403) return true
        val expected = target.resolvedMime ?: ""
        val actual = (response.header("Content-Type") ?: "").lowercase(Locale.ROOT)
        // Some image hosts disguise HTML error pages as successful HTTP 200 responses; do not save them as corrupt images.
        return expected.startsWith("image/") && actual.startsWith("text/html")
    }

    private fun handleResponse(target: DownloadTask, response: Response) {
        response.use {
            if (!response.isSuccessful) throw IOException(L10n.text(R.string.l10n_server_returned_http) + response.code)
            val body = response.body
            if (body == null) throw IOException(L10n.text(R.string.l10n_server_returned_no_file_content))
            val resumed = target.downloaded > 0 && response.code == 206
            if (target.downloaded > 0 && !resumed) {
                // If the server ignores Range, overwrite from the beginning rather than appending a full response to a partial file.
                target.downloaded = 0
            }
            if (target.contentUri == null && target.partialFile == null) {
                val info = BrowserDownloadResolver.resolve(
                    response.request.url.toString(),
                    response.header("Content-Disposition", target.contentDisposition),
                    response.header("Content-Type", target.mimeType))
                target.fileName = info.fileName
                target.resolvedMime = info.mimeType
                createDestination(target)
                updateRecord(target, BrowserDownloadStore.STATUS_DOWNLOADING, "", "")
            }
            val remaining = body.contentLength()
            target.total = if (remaining > 0) target.downloaded + remaining else -1
            body.byteStream().use { input ->
                openOutput(target, resumed).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var lastUpdate = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        if (target.paused || target.cancelled) return
                        output.write(buffer, 0, count)
                        target.downloaded += count
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate >= 500) {
                            lastUpdate = now
                            updateProgress(target)
                        }
                    }
                    output.flush()
                }
            }
            synchronized(lock) {
                if (!target.paused && !target.cancelled && target == task) completeTask(target)
            }
        }
    }

    private fun pauseTask() {
        synchronized(lock) {
            val current = task ?: return
            if (current.finished || current.paused) return
            current.paused = true
            activeCall?.cancel()
            activeSession?.cancel()
            closeActiveProxy()
            updateRecord(current, BrowserDownloadStore.STATUS_PAUSED, "", "")
            updateNotification(buildNotification(L10n.text(R.string.l10n_paused_434) + displayName(current), progress(current), true, true))
        }
    }

    private fun resumeTask() {
        synchronized(lock) {
            val current = task ?: return
            if (current.finished || !current.paused) return
            updateRecord(current, BrowserDownloadStore.STATUS_DOWNLOADING, "", "")
            updateNotification(buildNotification(L10n.text(R.string.l10n_resuming) + displayName(current), progress(current), false, false))
            if (current.autoConvert) startFfmpegTask(current)
            else if (current.localSourcePath.isNotEmpty()) startLocalImport(current)
            else startRequest(current)
        }
    }

    private fun cancelTask() {
        synchronized(lock) {
            val current = task ?: return
            current.cancelled = true
            activeCall?.cancel()
            activeSession?.cancel()
            activeImportThread?.interrupt()
            closeActiveProxy()
            deletePartial(current)
            current.finished = true
            updateRecord(current, BrowserDownloadStore.STATUS_CANCELLED, "", "")
            updateNotification(NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download_24).setContentTitle(L10n.text(R.string.l10n_download_cancelled))
                .setContentText(displayName(current)).setAutoCancel(true).build())
            stopServiceAfterTask()
        }
    }

    private fun completeTask(target: DownloadTask) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val ready = ContentValues()
            ready.put(MediaStore.Downloads.IS_PENDING, 0)
            contentResolver.update(target.contentUri!!, ready, null, null)
        } else if (target.partialFile != null && target.finalFile != null
            && !target.partialFile!!.renameTo(target.finalFile!!)) {
            throw IOException(L10n.text(R.string.l10n_unable_to_rename_file))
        }
        target.finished = true
        Log.i(TAG, "completed id=" + target.id + " source=" + safeEndpoint(target.url)
            + " bytes=" + target.downloaded)
        val localUri: String
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            localUri = target.contentUri.toString()
        } else {
            localUri = FileProvider.getUriForFile(this, packageName + ".files", target.finalFile!!).toString()
        }
        updateRecord(target, BrowserDownloadStore.STATUS_COMPLETED, localUri, "")
        val done = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_24)
            .setContentTitle(L10n.text(R.string.l10n_download_complete))
            .setContentText("Download/Toolbox/" + displayName(target))
            .setContentIntent(downloadsIntent())
            .setAutoCancel(true)
        updateNotification(done.build())
        stopServiceAfterTask()
    }

    private fun failTask(target: DownloadTask, reason: String) {
        Log.e(TAG, "failed id=" + target.id + " source=" + safeEndpoint(target.url) + " reason=" + reason)
        closeActiveProxy()
        deletePartial(target)
        target.finished = true
        updateRecord(target, BrowserDownloadStore.STATUS_FAILED, "", reason)
        val failed = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_24)
            .setContentTitle(L10n.text(R.string.l10n_download_failed))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
        updateNotification(failed.build())
        stopServiceAfterTask()
    }

    /**
     * Stop the service only after processing the most recent start command. If a newer command has arrived,
     * stopSelfResult keeps the service alive so an old task completion does not terminate a new download.
     */
    private fun stopServiceAfterTask() {
        stopForeground(false)
        stopSelfResult(latestStartId)
    }

    private fun safeEndpoint(value: String): String = try {
        val uri = Uri.parse(value)
        uri.scheme + "://" + (uri.host ?: "local")
    } catch (ignored: Exception) {
        "unknown"
    }

    private fun createDestination(target: DownloadTask) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues()
            values.put(MediaStore.Downloads.DISPLAY_NAME, target.fileName)
            values.put(MediaStore.Downloads.MIME_TYPE, target.resolvedMime)
            values.put(MediaStore.Downloads.RELATIVE_PATH, RELATIVE_DIRECTORY)
            values.put(MediaStore.Downloads.IS_PENDING, 1)
            target.contentUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (target.contentUri == null) throw IOException(L10n.text(R.string.l10n_cannot_create_file_in_system_download_directory))
        } else {
            val directory = File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "Toolbox")
            if (!directory.exists() && !directory.mkdirs()) throw IOException(L10n.text(R.string.l10n_cannot_create_download_toolbox_folder))
            target.finalFile = uniqueFile(directory, target.fileName)
            target.fileName = target.finalFile!!.name
            target.partialFile = File(directory, target.fileName + ".part")
        }
    }

    private fun openOutput(target: DownloadTask, append: Boolean): OutputStream {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val output = contentResolver.openOutputStream(target.contentUri!!, if (append) "wa" else "w")
            if (output == null) throw IOException(L10n.text(R.string.l10n_cannot_open_download_file))
            return output
        }
        return FileOutputStream(target.partialFile, append)
    }

    private fun deletePartial(target: DownloadTask) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && target.contentUri != null) {
            contentResolver.delete(target.contentUri!!, null, null)
        } else if (target.partialFile != null && target.partialFile!!.exists()) {
            target.partialFile!!.delete()
        }
        if (target.conversionFile != null && target.conversionFile!!.exists()) {
            target.conversionFile!!.delete()
        }
        deleteValidatedWebImage(target.localSourcePath)
    }

    private fun validatedWebImage(path: String?): File? {
        if (path.isNullOrEmpty()) return null
        return try {
            val file = File(path).canonicalFile
            val cache = cacheDir.canonicalFile
            if (file.parentFile != cache || !file.name.startsWith("toolbox-web-image-")) null
            else file
        } catch (ignored: IOException) {
            null
        }
    }

    private fun deleteValidatedWebImage(path: String?) {
        val file = validatedWebImage(path)
        if (file != null && file.exists()) {
            file.delete()
        }
    }

    private fun updateProgress(target: DownloadTask) {
        val percent = progress(target)
        updateRecord(target, BrowserDownloadStore.STATUS_DOWNLOADING, "", "")
        val text = if (target.total > 0) "$percent% · " + displayName(target)
            else L10n.text(R.string.l10n_downloading_435) + displayName(target)
        updateNotification(buildNotification(text, percent, target.total <= 0, false))
    }

    private fun buildNotification(text: String, percent: Int, indeterminate: Boolean, paused: Boolean): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_24)
            .setContentTitle(L10n.text(R.string.l10n_toolbox_web_downloads))
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(downloadsIntent())
            .setProgress(100, percent, indeterminate)
            .addAction(if (paused) R.drawable.ic_play_24 else R.drawable.ic_pause_24,
                if (paused) L10n.text(R.string.l10n_resume) else L10n.text(R.string.l10n_pause),
                serviceIntent(if (paused) ACTION_RESUME else ACTION_PAUSE, 1))
            .addAction(R.drawable.ic_stop_24, L10n.text(R.string.l10n_cancel), serviceIntent(ACTION_CANCEL, 2))
        return builder.build()
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, BrowserDownloadService::class.java).setAction(action)
        return PendingIntent.getService(this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun downloadsIntent(): PendingIntent {
        val intent = Intent(this, BrowserDownloadsActivity::class.java)
        return PendingIntent.getActivity(this, 3, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun updateNotification(notification: Notification) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    private fun notifyMessage(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID + 1,
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download_24).setContentTitle(L10n.text(R.string.l10n_toolbox_web_downloads))
                .setContentText(text).setAutoCancel(true).build())
    }

    private fun progress(target: DownloadTask): Int =
        if (target.total > 0) (target.downloaded * 100 / target.total).toInt().coerceAtMost(100) else 0

    private fun displayName(target: DownloadTask): String = target.fileName

    private fun value(intent: Intent, key: String): String = intent.getStringExtra(key) ?: ""

    private fun matchesTask(intent: Intent): Boolean {
        val requested = intent.getLongExtra(EXTRA_DOWNLOAD_ID, task!!.id)
        return requested == task!!.id
    }

    private fun updateRecord(target: DownloadTask, status: String, localUri: String, error: String) {
        val now = System.currentTimeMillis()
        store.upsert(BrowserDownloadStore.DownloadRecord(
            target.id, displayName(target), target.url,
            if (target.resolvedMime.isNullOrEmpty()) "application/octet-stream" else target.resolvedMime!!,
            status, target.downloaded, target.total, localUri, error, target.createdAt, now))
        sendBroadcast(Intent(ACTION_DOWNLOAD_UPDATED).setPackage(packageName))
    }

    private fun uniqueFile(directory: File, original: String): File {
        var target = File(directory, original)
        if (!target.exists() && !File(directory, original + ".part").exists()) return target
        val dot = original.lastIndexOf('.')
        val base = if (dot > 0) original.substring(0, dot) else original
        val extension = if (dot > 0) original.substring(dot) else ""
        for (index in 1 until 10_000) {
            target = File(directory, base + " (" + index + ")" + extension)
            if (!target.exists() && !File(target.path + ".part").exists()) return target
        }
        return File(directory, base + "_" + System.currentTimeMillis() + extension)
    }

    override fun onDestroy() {
        activeCall?.cancel()
        activeSession?.cancel()
        activeImportThread?.interrupt()
        closeActiveProxy()
        synchronized(lock) {
            val current = task
            if (current != null && !current.finished && !current.cancelled) {
                updateRecord(current, BrowserDownloadStore.STATUS_FAILED, "", L10n.text(R.string.l10n_download_service_stopped))
            }
        }
        super.onDestroy()
    }

    private fun closeActiveProxy() {
        if (activeProxy == null) return
        activeProxy!!.close()
        activeProxy = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Current download task state; service thread owns fields and volatile enables cross-thread reads. */
    private class DownloadTask(
        id: Long,
        initialUrl: String,
        val userAgent: String,
        val cookies: String,
        val contentDisposition: String,
        val mimeType: String,
        fileName: String,
        initialResolvedMime: String?,
        val autoConvert: Boolean,
        outputFormat: String,
        val referer: String,
        val localSourcePath: String,
        val requestHeaders: String,
        fallbackUrls: Array<String>?
    ) {
        val id: Long = id
        val createdAt = System.currentTimeMillis()
        // Mutable because fallback from failed HLS to a direct URL replaces it.
        var url: String = initialUrl
        @Volatile
        var paused = false
        @Volatile
        var cancelled = false
        var finished = false
        var downloaded = 0L
        var total = -1L
        var fileName: String = if (fileName.isEmpty()) L10n.text(R.string.l10n_web_file) else fileName
        var resolvedMime: String? = initialResolvedMime
        var contentUri: Uri? = null
        var finalFile: File? = null
        var partialFile: File? = null
        var conversionFile: File? = null
        @Volatile
        var lastConversionRecordUpdate = 0L
        val outputFormat: String = if (outputFormat.isEmpty()) "mp4" else outputFormat
        val fallbackUrls: Array<String> = fallbackUrls ?: arrayOf()
        var headerRetryStep = 0
    }

    companion object {
        const val ACTION_START = "com.example.cryptoapp.download.START"
        const val ACTION_PAUSE = "com.example.cryptoapp.download.PAUSE"
        const val ACTION_RESUME = "com.example.cryptoapp.download.RESUME"
        const val ACTION_CANCEL = "com.example.cryptoapp.download.CANCEL"
        const val ACTION_DOWNLOAD_UPDATED = "com.example.cryptoapp.download.UPDATED"
        const val EXTRA_DOWNLOAD_ID = "download_id"
        const val EXTRA_URL = "url"
        const val EXTRA_USER_AGENT = "user_agent"
        const val EXTRA_COOKIES = "cookies"
        const val EXTRA_DISPOSITION = "content_disposition"
        const val EXTRA_MIME = "mime_type"
        const val EXTRA_FILE_NAME = "file_name"
        const val EXTRA_RESOLVED_MIME = "resolved_mime"
        const val EXTRA_AUTO_CONVERT = "auto_convert"
        const val EXTRA_OUTPUT_FORMAT = "output_format"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_LOCAL_SOURCE_PATH = "local_source_path"
        const val EXTRA_REQUEST_HEADERS = "request_headers"
        /** Ready direct-media URL candidates for fallback if the current resource (usually HLS) fails. */
        const val EXTRA_FALLBACK_URLS = "fallback_urls"

        private const val CHANNEL_ID = "browser_downloads"
        private const val TAG = "ToolboxDownload"
        private const val NOTIFICATION_ID = 3107
        private val RELATIVE_DIRECTORY = Environment.DIRECTORY_DOWNLOADS + "/Toolbox"
        private val CLIENT = OkHttpClient.Builder()
            .followRedirects(true).followSslRedirects(true).build()
    }
}
