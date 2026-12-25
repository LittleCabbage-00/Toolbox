package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.os.Bundle
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.databinding.ActivityNetworkUtilitiesBinding
import com.google.android.material.snackbar.Snackbar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Network utilities: URL parsing, DNS lookup and HTTPS certificate inspection. */
class NetworkUtilitiesActivity : BaseActivity() {
    private lateinit var binding: ActivityNetworkUtilitiesBinding
    private val worker = Executors.newSingleThreadExecutor()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNetworkUtilitiesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.parseUrlButton.setOnClickListener { parseUrl() }
        binding.dnsButton.setOnClickListener { resolveDns() }
        binding.certButton.setOnClickListener { checkCertificate() }
        binding.traceRouteButton.setOnClickListener { traceRoute() }
        binding.copyButton.setOnClickListener {
            val manager = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            manager.setPrimaryClip(
                android.content.ClipData.newPlainText("Toolbox network utilities", binding.resultText.text)
            )
            message(L10n.text(R.string.l10n_result_copied))
        }
    }

    private fun urlInput(): String {
        val raw = binding.input.text?.toString()?.trim().orEmpty()
        require(raw.isNotBlank()) { L10n.text(R.string.l10n_enter_a_url_or_domain) }
        return if (raw.contains("://")) raw else "https://$raw"
    }

    private fun parseUrl() = runCatching {
        val input = urlInput()
        val uri = URI(input)
        binding.resultText.text = buildString {
            appendLine(L10n.text(R.string.l10n_url_analysis))
            appendLine(L10n.text(R.string.l10n_full_url, input))
            appendLine(L10n.text(R.string.l10n_protocol, uri.scheme.orEmpty().ifEmpty { L10n.text(R.string.l10n_none_223) }))
            val userInfo = uri.rawUserInfo
            if (userInfo.isNullOrEmpty()) {
                appendLine(L10n.text(R.string.l10n_user_info_none))
            } else {
                val user = userInfo.substringBefore(':')
                val hasPassword = userInfo.contains(':')
                appendLine(L10n.text(R.string.l10n_user_info, user, if (hasPassword) L10n.text(R.string.l10n_password_hidden) else ""))
            }
            appendLine(L10n.text(R.string.l10n_host, uri.host.orEmpty().ifEmpty { L10n.text(R.string.l10n_none_223) }))
            val port = uri.port
            appendLine(L10n.text(R.string.l10n_port, if (port < 0) L10n.text(R.string.l10n_default, defaultPort(uri.scheme)) else port))
            appendLine(L10n.text(R.string.l10n_path_encoded, uri.rawPath.orEmpty().ifEmpty { "/" }))
            appendLine(L10n.text(R.string.l10n_path_decoded, uri.path.orEmpty().ifEmpty { "/" }))
            val rawQuery = uri.rawQuery
            if (rawQuery.isNullOrEmpty()) {
                appendLine(L10n.text(R.string.l10n_query_parameters_none))
            } else {
                appendLine(L10n.text(R.string.l10n_query_parameters_raw, rawQuery))
                appendLine(L10n.text(R.string.l10n_query_parameter_details))
                rawQuery.split("&").forEach { pair ->
                    val index = pair.indexOf('=')
                    val key = if (index >= 0) pair.substring(0, index) else pair
                    val value = if (index >= 0) pair.substring(index + 1) else ""
                    appendLine("  ${decode(key)} = ${decode(value).ifEmpty { L10n.text(R.string.l10n_empty_value) }}")
                }
            }
            appendLine(L10n.text(R.string.l10n_fragment, uri.rawFragment.orEmpty().ifEmpty { L10n.text(R.string.l10n_none_236) }))
            appendLine(L10n.text(R.string.l10n_absolute_url, if (uri.isAbsolute) L10n.text(R.string.l10n_yes) else L10n.text(R.string.l10n_no)))
        }
    }.onFailure { message(it.message ?: L10n.text(R.string.l10n_invalid_url_format)) }

    private fun defaultPort(scheme: String?): String = when (scheme?.lowercase(Locale.ROOT)) {
        "http" -> "80"
        "https" -> "443"
        "ftp" -> "21"
        "ws" -> "80"
        "wss" -> "443"
        else -> L10n.text(R.string.l10n_unknown)
    }

    private fun decode(value: String) = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun resolveDns() = background(L10n.text(R.string.l10n_looking_up_dns)) {
        val input = urlInput()
        val host = URI(input).host ?: error(L10n.text(R.string.l10n_unable_to_identify_domain))
        val start = System.currentTimeMillis()
        val addresses = InetAddress.getAllByName(host)
        val elapsed = System.currentTimeMillis() - start
        val distinct = addresses.distinctBy { it.hostAddress }
        buildString {
            appendLine(L10n.text(R.string.l10n_dns_lookup))
            appendLine(L10n.text(R.string.l10n_domain, host))
            appendLine(L10n.text(R.string.l10n_elapsed_ms, elapsed))
            appendLine(L10n.text(R.string.l10n_results, distinct.size))
            distinct.forEachIndexed { index, address ->
                val type = when (address) {
                    is Inet4Address -> "IPv4"
                    is Inet6Address -> "IPv6"
                    else -> L10n.text(R.string.l10n_unknown)
                }
                appendLine("  ${index + 1}. $type ${address.hostAddress}")
                val canonical = address.canonicalHostName
                if (!canonical.isNullOrEmpty() && canonical != address.hostAddress && canonical != host) {
                    appendLine(L10n.text(R.string.l10n_hostname, canonical))
                }
            }
        }.trim()
    }

    private fun checkCertificate() = background(L10n.text(R.string.l10n_checking_certificate)) {
        val input = urlInput()
        client.newCall(Request.Builder().url(input).head().build()).execute().use { response ->
            val handshake = response.handshake ?: error(L10n.text(R.string.l10n_not_an_https_connection_no_certificate))
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val now = Date()
            buildString {
                appendLine(L10n.text(R.string.l10n_https_certificate_inspection))
                appendLine(L10n.text(R.string.l10n_url_250, input))
                appendLine(L10n.text(R.string.l10n_status_http_251, response.code))
                appendLine(L10n.text(R.string.l10n_tls_version, handshake.tlsVersion.javaName))
                appendLine(L10n.text(R.string.l10n_cipher_suite_253, handshake.cipherSuite.javaName))
                handshake.peerCertificates.filterIsInstance<X509Certificate>()
                    .forEachIndexed { index, cert ->
                        appendLine(L10n.text(R.string.l10n_certificate_254, index + 1))
                        appendLine(L10n.text(R.string.l10n_subject_255, cert.subjectX500Principal.name))
                        appendLine(L10n.text(R.string.l10n_issuer_256, cert.issuerX500Principal.name))
                        appendLine(L10n.text(R.string.l10n_serial_number, cert.serialNumber))
                        appendLine(L10n.text(R.string.l10n_validity_to_258, format.format(cert.notBefore), format.format(cert.notAfter)))
                        val expired = cert.notAfter.before(now)
                        val notYet = cert.notBefore.after(now)
                        val days = (cert.notAfter.time - now.time) / 86_400_000L
                        val state = when {
                            expired -> L10n.text(R.string.l10n_expired)
                            notYet -> L10n.text(R.string.l10n_not_yet_valid)
                            days < 14 -> L10n.text(R.string.l10n_expiring_soon_days_remaining, days)
                            else -> L10n.text(R.string.l10n_valid_days_remaining, days)
                        }
                        appendLine(L10n.text(R.string.l10n_status, state))
                    }
            }.trim()
        }
    }

    private fun traceRoute() {
        val input = runCatching { urlInput() }.getOrElse {
            message(it.message ?: L10n.text(R.string.l10n_enter_a_url_or_domain))
            return
        }
        val host = runCatching { URI(input).host }.getOrNull()
        if (host.isNullOrBlank()) {
            message(L10n.text(R.string.l10n_unable_to_identify_domain))
            return
        }
        binding.resultText.text = L10n.text(R.string.l10n_traceroute_target_probing_each_hop, host)
        worker.execute {
            val output = StringBuilder(L10n.text(R.string.l10n_traceroute_target, host))
            output.appendLine(L10n.text(R.string.l10n_note_intermediate_hops_may_time_out_if_the_carrier_o))
            for (ttl in 1..30) {
                if (isDestroyed || isFinishing) break
                val (line, reached) = probeHop(host, ttl)
                output.appendLine("${ttl.toString().padStart(2)}  $line")
                runOnUiThread { if (!isDestroyed && !isFinishing) binding.resultText.text = output.toString() }
                if (reached) break
            }
        }
    }

    private fun probeHop(host: String, ttl: Int): Pair<String, Boolean> {
        val process = try {
            ProcessBuilder("/system/bin/ping", "-c", "1", "-t", ttl.toString(), "-W", "1", host)
                .redirectErrorStream(true)
                .start()
        } catch (error: IOException) {
            return L10n.text(R.string.l10n_unable_to_execute_ping, error.message) to false
        }
        val text = try {
            process.inputStream.bufferedReader().use { it.readText() }
        } catch (error: IOException) {
            process.destroy()
            return L10n.text(R.string.l10n_unable_to_read_output, error.message) to false
        }
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroy()
        } catch (_: InterruptedException) {
            process.destroy()
        }
        val hopIp = Regex("""from ([0-9a-fA-F:.]+)""")
        val hopTime = Regex("""time=([0-9.]+)\s*ms""")
        val line = text.lineSequence().firstOrNull { hopIp.containsMatchIn(it) }
        if (line == null) {
            val hint = text.lineSequence().firstOrNull { it.contains("unknown") || it.contains("not found") }
            return (hint ?: L10n.text(R.string.l10n_timeout_no_response)) to false
        }
        val ip = hopIp.find(line)?.groupValues?.get(1) ?: "?"
        val time = hopTime.find(line)?.groupValues?.get(1)
        val reached = line.contains(" time=")
        val detail = time?.let { L10n.text(R.string.l10n_hop_latency, it) } ?: ""
        return (if (reached) L10n.text(R.string.l10n_reached_target, ip, detail) else L10n.text(R.string.l10n_hop, ip, detail)) to reached
    }

    private fun background(progress: String, action: () -> String) {
        binding.resultText.text = progress
        worker.execute {
            val result = runCatching(action)
            runOnUiThread { binding.resultText.text = result.getOrElse { L10n.text(R.string.l10n_operation_failed, it.message.orEmpty()) } }
        }
    }

    private fun message(value: String) = Snackbar.make(binding.root, value, Snackbar.LENGTH_SHORT).show()

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
