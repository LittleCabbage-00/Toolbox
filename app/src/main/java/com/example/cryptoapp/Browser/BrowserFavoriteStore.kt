package com.example.cryptoapp.Browser

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

data class BrowserFavorite(
    val id: Long,
    val title: String,
    val url: String,
    val createdAt: Long,
    val folderId: Long? = null,
    val icon: String? = null
)

data class BrowserFavoriteFolder(val id: Long, val name: String, val createdAt: Long)

/** Lightweight bookmark store; bookmarks, folders and favicons live in private app preferences. */
class BrowserFavoriteStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("browser_state", Context.MODE_PRIVATE)

    fun getAll(): List<BrowserFavorite> = synchronized(STORE_LOCK) { parseFavorites(preferences.getString(KEY, "[]")) }
    fun getFolders(): List<BrowserFavoriteFolder> = synchronized(STORE_LOCK) { parseFolders(preferences.getString(FOLDERS_KEY, "[]")) }
    fun search(keyword: String): List<BrowserFavorite> = synchronized(STORE_LOCK) {
        val query = keyword.trim()
        if (query.isEmpty()) getAll() else getAll().filter {
            it.title.contains(query, true) || it.url.contains(query, true)
        }
    }

    fun add(title: String?, url: String?, folderId: Long? = null): Boolean = synchronized(STORE_LOCK) {
        val safeUrl = url?.trim().orEmpty()
        if (safeUrl.isEmpty() || safeUrl.startsWith("about:")) return@synchronized false
        val current = getAll()
        val existed = current.firstOrNull { it.url == safeUrl }
        val now = System.currentTimeMillis()
        val item = BrowserFavorite(existed?.id ?: BrowserRecordIds.next(now, current.map { it.id }), title?.trim().takeUnless { it.isNullOrEmpty() } ?: safeUrl,
            safeUrl, existed?.createdAt ?: now, folderId ?: existed?.folderId, existed?.icon)
        saveFavorites(listOf(item) + current.filterNot { it.url == safeUrl })
        existed == null
    }

    fun update(id: Long, title: String, url: String, folderId: Long?): Unit = synchronized(STORE_LOCK) {
        val safeUrl = url.trim()
        require(safeUrl.isNotEmpty()) { L10n.text(R.string.l10n_url_cannot_be_empty) }
        saveFavorites(getAll().map { old -> if (old.id == id) old.copy(
            title = title.trim().ifEmpty { safeUrl }, url = safeUrl, folderId = folderId
        ) else old })
    }

    fun addFolder(name: String): BrowserFavoriteFolder? = synchronized(STORE_LOCK) {
        val safeName = name.trim()
        val current = getFolders()
        if (safeName.isEmpty() || current.any { it.name.equals(safeName, true) }) return@synchronized null
        val now = System.currentTimeMillis()
        val folder = BrowserFavoriteFolder(BrowserRecordIds.next(now, current.map { it.id }), safeName, now)
        saveFolders(listOf(folder) + current)
        folder
    }

    fun deleteFolder(id: Long): Unit = synchronized(STORE_LOCK) {
        saveFolders(getFolders().filterNot { it.id == id })
        saveFavorites(getAll().map { if (it.folderId == id) it.copy(folderId = null) else it })
    }
    fun delete(id: Long): Unit = synchronized(STORE_LOCK) { saveFavorites(getAll().filterNot { it.id == id }) }
    fun clear(): Unit = synchronized(STORE_LOCK) { preferences.edit().remove(KEY).apply() }

    /** Reorder only the supplied bookmark IDs relative to each other, preserving other folders and positions. */
    fun reorder(ids: List<Long>): Unit = synchronized(STORE_LOCK) {
        val current = getAll()
        val reordered = BrowserRecordIds.reorder(current, ids) { it.id } ?: return@synchronized
        saveFavorites(reordered)
    }

    /** Update the bookmark after WebChromeClient receives its favicon; compress only a small PNG. */
    fun updateIcon(url: String?, bitmap: Bitmap?): Unit = synchronized(STORE_LOCK) {
        val target = url?.trim().orEmpty()
        if (target.isEmpty() || bitmap == null) return@synchronized
        val current = getAll()
        if (current.none { it.url == target }) return@synchronized
        val stream = ByteArrayOutputStream()
        val scaled = if (bitmap.width > 64 || bitmap.height > 64) Bitmap.createScaledBitmap(bitmap, 64, 64, true) else bitmap
        try {
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 90, stream)) return@synchronized
            val encoded = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            if (current.any { it.url == target && it.icon != encoded }) {
                saveFavorites(current.map { if (it.url == target) it.copy(icon = encoded) else it })
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun saveFavorites(items: List<BrowserFavorite>) = preferences.edit().putString(KEY, JSONArray().apply {
        items.forEach { put(JSONObject().apply {
            put("id", it.id); put("title", it.title); put("url", it.url); put("time", it.createdAt)
            it.folderId?.let { folder -> put("folder", folder) }; it.icon?.let { value -> put("icon", value) }
        }) }
    }.toString()).apply()

    private fun saveFolders(items: List<BrowserFavoriteFolder>) = preferences.edit().putString(FOLDERS_KEY, JSONArray().apply {
        items.forEach { put(JSONObject().apply { put("id", it.id); put("name", it.name); put("time", it.createdAt) }) }
    }.toString()).apply()

    private fun parseFavorites(raw: String?): List<BrowserFavorite> = runCatching {
        val array = JSONArray(raw ?: "[]")
        List(array.length()) { index -> array.optJSONObject(index) }.mapNotNull { item ->
            item ?: return@mapNotNull null
            val time = item.optLong("time", System.currentTimeMillis()); val url = item.optString("url", "")
            if (url.isBlank()) null else BrowserFavorite(item.optLong("id", time), item.optString("title", url), url,
                time, if (item.has("folder")) item.optLong("folder") else null, item.optString("icon").ifBlank { null })
        }
    }.getOrDefault(emptyList())

    private fun parseFolders(raw: String?): List<BrowserFavoriteFolder> = runCatching {
        val array = JSONArray(raw ?: "[]")
        List(array.length()) { index -> array.optJSONObject(index) }.mapNotNull { item ->
            item?.let { BrowserFavoriteFolder(it.optLong("id"), it.optString("name"), it.optLong("time")) }
        }
    }.getOrDefault(emptyList())

    companion object {
        private val STORE_LOCK = Any()
        private const val KEY = "favorites"
        private const val FOLDERS_KEY = "favorite_folders"
    }
}
