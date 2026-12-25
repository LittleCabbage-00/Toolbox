package com.example.cryptoapp.Browser

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Lightweight ABP network rule blocker.
 *
 * Domain rules such as ||ads.example^ go into a HashSet and match parent domains; simple URL wildcard rules
 * are split into sequential fragments and checked only after domain rules miss, avoiding 100,000 regex checks per subresource.
 */
class AdBlockRuleStore private constructor(private val appContext: Context) {
    private val preferences = appContext.getSharedPreferences(BrowserPreferences.CONFIG, Context.MODE_PRIVATE)
    private val state = AtomicReference<RuleSet?>(null)
    private val lock = Any()

    fun isEnabled(): Boolean = preferences.getBoolean(BrowserPreferences.BLOCK_WEB_ADS, true)

    fun setEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(BrowserPreferences.BLOCK_WEB_ADS, enabled).apply()
    }

    fun shouldBlock(url: String): Boolean {
        if (!isEnabled()) return false
        val host = try { Uri.parse(url).host?.lowercase(Locale.ROOT) } catch (_: Exception) { null } ?: return false
        return rules().matches(host, url.lowercase(Locale.ROOT))
    }

    fun blockedResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
    )

    fun status(): Status {
        val rules = rules()
        return Status(rules.blocked.size, rules.updatedAt, L10n.text(rules.source))
    }

    /** Run on the caller's background thread; retain current or bundled rules if updating fails. */
    fun update(): Result {
        val client = OkHttpClient.Builder().build()
        val texts = ArrayList<String>()
        try {
            for (source in SOURCES) {
                client.newCall(Request.Builder().url(source).header("User-Agent", "Toolbox/3.0").build()).execute().use { response ->
                    if (!response.isSuccessful) return Result(false, L10n.text(R.string.l10n_rule_download_failed_http, response.code))
                    val body = response.body?.string().orEmpty()
                    if (!body.contains("[Adblock Plus")) return Result(false, L10n.text(R.string.l10n_invalid_rule_file_format))
                    texts += body
                }
            }
            val combined = texts.joinToString("\n\n! Toolbox combined list\n")
            val parsed = parse(combined, System.currentTimeMillis(), R.string.l10n_easylist_easylist_china_updated)
            if (parsed.blocked.size < MIN_RULE_COUNT) return Result(false, L10n.text(R.string.l10n_unexpected_rule_count_existing_rules_retained))
            val directory = File(appContext.filesDir, "adblock")
            if (!directory.exists() && !directory.mkdirs()) return Result(false, L10n.text(R.string.l10n_cannot_create_rules_directory))
            val target = File(directory, RULE_FILE)
            val temporary = File(directory, "$RULE_FILE.tmp")
            FileOutputStream(temporary).bufferedWriter(Charsets.UTF_8).use { it.write(combined) }
            if (target.exists() && !target.delete()) return Result(false, L10n.text(R.string.l10n_cannot_replace_old_rules))
            if (!temporary.renameTo(target)) return Result(false, L10n.text(R.string.l10n_cannot_save_new_rules))
            preferences.edit().putLong(BrowserPreferences.AD_BLOCK_UPDATED_AT, parsed.updatedAt).apply()
            state.set(parsed)
            return Result(true, L10n.text(R.string.l10n_updated_network_blocking_rules, parsed.blocked.size))
        } catch (error: Exception) {
            return Result(false, L10n.text(R.string.l10n_update_failed, error.localizedMessage ?: L10n.text(R.string.l10n_network_unavailable)))
        }
    }

    private fun rules(): RuleSet {
        state.get()?.let { return it }
        synchronized(lock) {
            state.get()?.let { return it }
            val downloaded = File(File(appContext.filesDir, "adblock"), RULE_FILE)
            val result = if (downloaded.isFile) {
                runCatching { parse(downloaded.readText(Charsets.UTF_8), downloaded.lastModified(), R.string.l10n_locally_updated_rules) }.getOrNull()
            } else null
            val resolved = result?.takeIf { it.blocked.size >= MIN_RULE_COUNT } ?: loadBundled()
            state.set(resolved)
            return resolved
        }
    }

    private fun loadBundled(): RuleSet {
        val text = buildString {
            appContext.assets.open("easylist.txt").bufferedReader().use { append(it.readText()) }
            append('\n')
            appContext.assets.open("easylistchina.txt").bufferedReader().use { append(it.readText()) }
        }
        return parse(text, 0L, R.string.l10n_bundled_easylist_easylist_china)
    }

    private fun parse(text: String, updatedAt: Long, source: Int): RuleSet {
        val blocked = HashSet<String>()
        val exceptions = HashSet<String>()
        val pathRules = ArrayList<UrlPatternRule>()
        text.lineSequence().forEach { raw ->
            var line = raw.trim()
            if (line.isEmpty() || line.startsWith('!') || line.startsWith('[') || line.contains("##")) return@forEach
            val exception = line.startsWith("@@")
            if (exception) line = line.substring(2)
            val optionsAt = line.indexOf('$')
            if (optionsAt >= 0) {
                val options = line.substring(optionsAt + 1)
                // Rules scoped to specific page domains/resource types cannot be safely reused globally; skip to avoid false blocking.
                if (options.contains("domain=", true) || options.contains("third-party", true)
                    || options.contains("~third-party", true)) return@forEach
                line = line.substring(0, optionsAt)
            }
            if (line.startsWith("||")) {
                val rule = line.substring(2)
                val host = rule.substringBefore('^').substringBefore('/').lowercase(Locale.ROOT)
                val tail = rule.substring(host.length)
                if (HOST_PATTERN.matches(host) && (tail.isEmpty() || tail == "^")) {
                    if (exception) exceptions += host else blocked += host
                }
            } else if (!exception && line.contains('/') && !line.contains("|")) {
                UrlPatternRule.from(line)?.let { pathRules += it }
            }
        }
        return RuleSet(blocked, exceptions, pathRules, updatedAt, source)
    }

    data class Status(val count: Int, val updatedAt: Long, val source: String)
    data class Result(val success: Boolean, val message: String)

    private data class RuleSet(
        val blocked: Set<String>,
        val exceptions: Set<String>,
        val pathRules: List<UrlPatternRule>,
        val updatedAt: Long,
        val source: Int
    ) {
        fun matches(host: String, url: String): Boolean {
            var candidate = host
            while (true) {
                if (candidate in exceptions) return false
                if (candidate in blocked) return true
                val dot = candidate.indexOf('.')
                if (dot < 0) break
                candidate = candidate.substring(dot + 1)
            }
            return pathRules.any { it.matches(url) }
        }
    }

    /** Keep only safe, common URL wildcard rules and match ordered fragments rather than regex. */
    private data class UrlPatternRule(private val parts: List<String>) {
        fun matches(url: String): Boolean {
            var position = 0
            for (part in parts) {
                position = url.indexOf(part, position)
                if (position < 0) return false
                position += part.length
            }
            return true
        }

        companion object {
            fun from(raw: String): UrlPatternRule? {
                val parts = raw.lowercase(Locale.ROOT).split('*').filter { it.length >= 3 }
                return if (parts.isEmpty() || parts.size > 4) null else UrlPatternRule(parts)
            }
        }
    }

    companion object {
        private const val RULE_FILE = "rules.txt"
        private const val MIN_RULE_COUNT = 1_000
        private val HOST_PATTERN = Regex("^[a-z0-9][a-z0-9.-]*[a-z0-9]$")
        private val SOURCES = listOf(
            "https://easylist.to/easylist/easylist.txt",
            // Current public EasyList China URL; the historical easylist.to chinalist.txt path is offline.
            "https://easylist-downloads.adblockplus.org/easylistchina.txt"
        )
        @Volatile private var instance: AdBlockRuleStore? = null
        fun get(context: Context): AdBlockRuleStore = instance ?: synchronized(this) {
            instance ?: AdBlockRuleStore(context.applicationContext).also { instance = it }
        }
    }
}
