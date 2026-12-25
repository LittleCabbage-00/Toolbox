package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Browser.LocalMediaProxy
import com.example.cryptoapp.Utils.FileUtil
import com.example.cryptoapp.databinding.ActivityMediaTranscodeBinding
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.util.concurrent.Executors
import okhttp3.OkHttpClient

/**
 * FFmpeg conversion tool. Copy SAF input into the app cache, then write converted output to the selected URI;
 * FFmpeg reads web m3u8/media URLs directly without loading the entire stream into memory first.
 */
class MediaTranscodeActivity : BaseActivity() {
    private lateinit var binding: ActivityMediaTranscodeBinding
    private var sourceUri: Uri? = null
    private var sourceUrl: String? = null
    private var referer: String? = null
    private var destinationUri: Uri? = null
    private var format = OutputFormat.MP4
    private var activeSession: FFmpegSession? = null
    private var activeProxy: LocalMediaProxy? = null
    private val ioWorker = Executors.newSingleThreadExecutor()

    private val openSource = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        sourceUri = uri; sourceUrl = null
        binding.sourceValue.text = FileUtil.uriToFileName(uri, this)
    }
    private val createOutput = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri ?: return@registerForActivityResult
        destinationUri = uri
        startConversion()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMediaTranscodeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        sourceUrl = intent.getStringExtra(EXTRA_SOURCE_URL)
        referer = intent.getStringExtra(EXTRA_REFERER)
        binding.sourceValue.text = sourceUrl ?: L10n.text(R.string.l10n_no_media_file_selected)
        configureFormats()
        binding.chooseSourceButton.setOnClickListener { openSource.launch(arrayOf("video/*", "audio/*", "application/vnd.apple.mpegurl", "*/*")) }
        binding.convertButton.setOnClickListener {
            if (sourceUri == null && sourceUrl.isNullOrBlank()) return@setOnClickListener message(L10n.text(R.string.l10n_select_a_file_or_pass_a_url_from_browser_resource_de))
            createOutput.launch("toolbox-${System.currentTimeMillis()}.${format.extension}")
        }
        binding.cancelButton.setOnClickListener {
            activeSession?.cancel()
            activeProxy?.close(); activeProxy = null
            setBusy(false)
            message(L10n.text(R.string.l10n_conversion_stop_requested))
        }
    }

    private fun configureFormats() {
        val formats = OutputFormat.values()
        binding.formatInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, formats.map { it.title }))
        binding.formatInput.setText(format.title, false)
        binding.formatInput.setOnItemClickListener { _, _, position, _ -> format = formats[position] }
    }

    private fun startConversion() {
        val outputUri = destinationUri ?: return
        setBusy(true)
        binding.logText.text = L10n.text(R.string.l10n_preparing_input)
        ioWorker.execute {
            val remoteUrl = sourceUrl
            val input = if (remoteUrl != null) runCatching {
                LocalMediaProxy(HTTP_CLIENT, "Mozilla/5.0 (Android) Toolbox/3.0", "", referer.orEmpty())
                    .also { activeProxy = it }.urlFor(remoteUrl)
            }.getOrNull() else copySourceToCache(sourceUri ?: return@execute)?.absolutePath
            if (input == null) {
                runOnUiThread { setBusy(false); message(L10n.text(R.string.l10n_unable_to_read_source_file)) }
                return@execute
            }
            val output = File.createTempFile("toolbox-media-", ".${format.extension}", cacheDir)
            val command = buildCommand(input, output.absolutePath)
            runOnUiThread { binding.logText.text = L10n.text(R.string.l10n_ffmpeg_command_started_output_format, format.title) }
            activeSession = FFmpegKit.executeAsync(command, { session ->
                activeProxy?.close(); activeProxy = null
                val converted = ReturnCode.isSuccess(session.returnCode)
                val saved = if (converted) runCatching {
                    contentResolver.openOutputStream(outputUri, "w")!!.use { target -> output.inputStream().use { it.copyTo(target) } }
                }.isSuccess else false
                output.delete()
                if (sourceUrl == null) File(input).delete()
                runOnUiThread {
                    setBusy(false)
                    binding.logText.text = if (saved) L10n.text(R.string.l10n_conversion_complete_file_saved) else
                        L10n.text(R.string.l10n_conversion_failed, session.failStackTrace.orEmpty(), session.output.orEmpty().takeLast(3000))
                    message(if (saved) L10n.text(R.string.l10n_conversion_complete) else L10n.text(R.string.l10n_conversion_or_saving_failed_check_the_log))
                }
            }, { log -> runOnUiThread { binding.logText.text = log.message.takeLast(3000) } }, { statistics ->
                runOnUiThread { binding.progressText.text = L10n.text(R.string.l10n_processed_seconds, statistics.time / 1000.0) }
            })
        }
    }

    private fun copySourceToCache(uri: Uri): File? = runCatching {
        File.createTempFile("toolbox-source-", ".media", cacheDir).also { file ->
            contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use(input::copyTo) }
        }
    }.getOrNull()

    private fun buildCommand(input: String, output: String): String {
        val codecs = when (format) {
            OutputFormat.MP4 -> "-map 0 -c copy -bsf:a aac_adtstoasc -movflags +faststart"
            OutputFormat.MKV -> "-map 0 -c copy"
            OutputFormat.MP3 -> "-vn -c:a libmp3lame -q:a 2"
            OutputFormat.M4A -> "-vn -c:a aac -b:a 192k"
            OutputFormat.FLAC -> "-vn -c:a flac"
        }
        return "-y -i ${q(input)} $codecs ${q(output)}"
    }

    private fun q(value: String) = "'${value.replace("'", "'\\''")}'"
    private fun setBusy(value: Boolean) {
        binding.progressBar.visibility = if (value) View.VISIBLE else View.GONE
        binding.cancelButton.visibility = if (value) View.VISIBLE else View.GONE
        binding.convertButton.isEnabled = !value
        binding.chooseSourceButton.isEnabled = !value
    }
    private fun message(value: String) = Snackbar.make(binding.root, value, Snackbar.LENGTH_LONG).show()

    override fun onDestroy() {
        activeSession?.cancel()
        activeProxy?.close()
        ioWorker.shutdownNow()
        super.onDestroy()
    }

    enum class OutputFormat(private val titleRes: Int, val extension: String) {
        MP4(R.string.l10n_mp4_video_prefer_lossless_remux, "mp4"), MKV(R.string.l10n_mkv_video_prefer_lossless_remux, "mkv"),
        MP3(R.string.l10n_mp3_audio, "mp3"), M4A(R.string.l10n_m4a_aac_audio, "m4a"), FLAC(R.string.l10n_flac_audio, "flac");

        val title: String get() = L10n.text(titleRes)
    }

    companion object {
        private val HTTP_CLIENT = OkHttpClient.Builder().followRedirects(true).followSslRedirects(true).build()
        const val EXTRA_SOURCE_URL = "source_url"
        const val EXTRA_REFERER = "referer"
    }
}
