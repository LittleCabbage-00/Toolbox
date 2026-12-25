package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R
import com.example.cryptoapp.Utils.PingHopParser

import android.os.Bundle
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.databinding.ActivityNetworkUtilitiesBinding
import com.google.android.material.snackbar.Snackbar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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
        binding.traceRouteButton.isEnabled = false
        worker.execute {
            try {
                // Resolve once so round-robin DNS cannot change the destination between hops.
                val addresses = InetAddress.getAllByName(host)
                val destination = addresses.firstOrNull { it is Inet4Address } ?: addresses.first()
                val output = StringBuilder(L10n.text(R.string.l10n_traceroute_target,
                    "$host (${destination.hostAddress})"))
                output.appendLine(L10n.text(R.string.l10n_note_intermediate_hops_may_time_out_if_the_carrier_o))
                for (ttl in 1..30) {
                    if (Thread.currentThread().isInterrupted || isDestroyed || isFinishing) break
                    val (line, stop) = probeHop(destination, ttl)
                    output.appendLine("${ttl.toString().padStart(2)}  $line")
                    val snapshot = output.toString()
                    runOnUiThread { if (!isDestroyed && !isFinishing) binding.resultText.text = snapshot }
                    if (stop) break
                }
            } catch (error: Exception) {
                val detail = L10n.text(R.string.l10n_operation_failed, error.message.orEmpty())
                runOnUiThread { if (!isDestroyed && !isFinishing) binding.resultText.text = detail }
            } finally {
                runOnUiThread { if (!isDestroyed && !isFinishing) binding.traceRouteButton.isEnabled = true }
            }
        }
    }

    private fun probeHop(destination: InetAddress, ttl: Int): Pair<String, Boolean> {
        val args = mutableListOf("/system/bin/ping")
        if (destination is Inet6Address) {
            if (File("/system/bin/ping6").canExecute()) args[0] = "/system/bin/ping6"
            else args.add("-6")
        }
        args.addAll(listOf("-c", "1", "-t", ttl.toString(), "-W", "1", "-w", "3", destination.hostAddress!!))
        val process = try {
            ProcessBuilder(args).redirectErrorStream(true).apply {
                environment()["LC_ALL"] = "C"
                environment()["LANG"] = "C"
            }.start()
        } catch (error: IOException) {
            return L10n.text(R.string.l10n_unable_to_execute_ping, error.message) to true
        }
        val text = try {
            // A single ping produces a short response. Enforce a process deadline before reading
            // so a stuck or cancelled ping cannot block the worker in readText().
            if (!process.waitFor(4, TimeUnit.SECONDS)) {
                return L10n.text(R.string.l10n_timeout_no_response) to false
            }
            process.inputStream.bufferedReader().use { it.readText() }
        } catch (error: IOException) {
            return L10n.text(R.string.l10n_unable_to_read_output, error.message) to true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return L10n.text(R.string.l10n_timeout_no_response) to true
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }

        val hop = PingHopParser.parse(text, destination)
        if (hop == null) {
            val hint = text.lineSequence().firstOrNull {
                it.contains("unknown", true) || it.contains("not found", true) ||
                    it.contains("permission denied", true) || it.contains("invalid option", true) ||
                    it.contains("operation not permitted", true)
            }
            return if (hint != null) L10n.text(R.string.l10n_unable_to_execute_ping, hint) to true
                else L10n.text(R.string.l10n_timeout_no_response) to false
        }
        val detail = hop.latencyMs?.let { L10n.text(R.string.l10n_hop_latency, it) } ?: ""
        return (if (hop.reached) L10n.text(R.string.l10n_reached_target, hop.address, detail)
            else L10n.text(R.string.l10n_hop, hop.address, detail)) to hop.reached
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
