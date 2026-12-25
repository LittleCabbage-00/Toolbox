package com.example.cryptoapp.Browser

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Browser history record; a unique timestamp-based ID supports individual deletion. */
data class BrowserHistoryEntry(
    val id: Long,
    val title: String,
    val url: String,
    val visitedAt: Long
)

/**
 * Browser history store.
 *
 * Limit to 300 entries. SharedPreferences keeps the implementation lightweight; all serialization is centralized
 * here so activities and WebView never handle JSON directly and a future Room migration need not change the UI.
 */
class BrowserHistoryStore(context: Context) {
    private val settings = context.applicationContext
        .getSharedPreferences(BrowserPreferences.CONFIG, Context.MODE_PRIVATE)
    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun getAll(): List<BrowserHistoryEntry> = synchronized(STORE_LOCK) { parse(preferences.getString(KEY_HISTORY, "[]")) }

    fun search(keyword: String): List<BrowserHistoryEntry> = synchronized(STORE_LOCK) {
        val query = keyword.trim()
        if (query.isEmpty()) return@synchronized getAll()
        getAll().filter {
            it.title.contains(query, ignoreCase = true) || it.url.contains(query, ignoreCase = true)
        }
    }

    fun add(title: String?, url: String?): Unit = synchronized(STORE_LOCK) {
        if (!settings.getBoolean(BrowserPreferences.SAVE_HISTORY, true)) return@synchronized
        val safeUrl = url?.trim().orEmpty()
        if (safeUrl.isEmpty() || safeUrl.startsWith("about:")) return@synchronized
        val now = System.currentTimeMillis()
        val current = getAll()
        val id = BrowserRecordIds.next(now, current.map { it.id })
        val entry = BrowserHistoryEntry(id, title?.takeIf { it.isNotBlank() } ?: safeUrl, safeUrl, now)
        val updated = buildList {
            add(entry)
            addAll(current.filterNot { it.url == safeUrl }.take(MAX_HISTORY - 1))
        }
        save(updated)
    }

    fun delete(id: Long): Unit = synchronized(STORE_LOCK) { save(getAll().filterNot { it.id == id }) }

    fun clear(): Unit = synchronized(STORE_LOCK) { preferences.edit().remove(KEY_HISTORY).apply() }

    private fun save(entries: List<BrowserHistoryEntry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().apply {
                put("id", entry.id)
                put("title", entry.title)
                put("url", entry.url)
                put("time", entry.visitedAt)
            })
        }
        preferences.edit().putString(KEY_HISTORY, array.toString()).apply()
    }

    private fun parse(raw: String?): List<BrowserHistoryEntry> = runCatching {
        val array = JSONArray(raw ?: "[]")
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val time = item.optLong("time", System.currentTimeMillis())
                add(
                    BrowserHistoryEntry(
                        id = item.optLong("id", time),
                        title = item.optString("title", L10n.text(R.string.l10n_web_page)),
                        url = item.optString("url", ""),
                        visitedAt = time
                    )
                )
            }
        }.filter { it.url.isNotBlank() }
    }.getOrDefault(emptyList())

    companion object {
        private val STORE_LOCK = Any()
        private const val PREFERENCES_NAME = "browser_state"
        private const val KEY_HISTORY = "history"
        private const val MAX_HISTORY = 300
    }
}
