package com.example.cryptoapp.Bing

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Save result: newly saved, already exists (caller decides whether to prompt), or failed. */
enum class SaveResult { SAVED, ALREADY_SAVED, FAILED }

/**
 * Save Bing wallpaper to Pictures/Toolbox and handle existing-image replace/cancel deduplication.
 *
 * Deduplication and replacement:
 * - API 29+: look up completed MediaStore.Images rows by DISPLAY_NAME, RELATIVE_PATH and IS_PENDING=0.
 *   Overwrite the existing row using its contentUri. Inserting with the same name creates "name (1).jpg",
 *   resulting in two files instead of replacement.
 * - API < 29: check File(Pictures/Toolbox/filename).exists(); overwrite using FileOutputStream.
 *
 * Write pending files with IS_PENDING=1, clear it after completion, and delete incomplete files on failure.
 */
object BingWallpaperSaver {
    private const val PREF_KEY_SAVED = "bing_saved"
    private const val MIME_JPEG = "image/jpeg"

    /** Destination: Pictures/Toolbox. */
    private fun relativeDir() = Environment.DIRECTORY_PICTURES + "/Toolbox"

    /** Deterministic output filename used by both deduplication and replacement. */
    fun displayName(day: BingWallpaperDay, orientation: Orientation): String {
        val suffix = if (orientation == Orientation.LANDSCAPE) "UHD" else "Portrait"
        return "Bing_${day.startDate}_$suffix.jpg"
    }

    /**
     * Check whether saved: API 29+ looks for a completed MediaStore row; lower APIs check file existence.
     * Return the existing file contentUri (null on API <29); return null when absent.
     */
    fun findExisting(context: Context, day: BingWallpaperDay, orientation: Orientation): Uri? {
        val name = displayName(day, orientation)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val selection = "${MediaStore.Images.Media.DISPLAY_NAME} = ?" +
                    " AND ${MediaStore.Images.Media.RELATIVE_PATH} = ?" +
                    " AND ${MediaStore.Images.Media.IS_PENDING} = 0"
            val args = arrayOf(name, relativeDir() + "/")
            context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID),
                selection, args, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
                    return ContentUris.withAppendedId(collection, id)
                }
            }
            return null
        }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Toolbox")
        return if (File(dir, name).exists()) Uri.EMPTY else null
    }

    /**
     * Write a new version. force=true overwrites an existing file; false skips it if already present.
     * Return whether data was actually written.
     */
    fun write(context: Context, day: BingWallpaperDay, orientation: Orientation,
              source: File, force: Boolean): SaveResult {
        val name = displayName(day, orientation)
        val existing = findExisting(context, day, orientation)
        if (existing != null && !force) return SaveResult.ALREADY_SAVED

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            writeMediaStore(context, name, source, existing)
        } else {
            writeLegacy(context, name, source, existing != null)
        }
    }

    private fun writeMediaStore(context: Context, name: String, source: File,
                                existing: Uri?): SaveResult {
        val resolver = context.contentResolver
        val uri: Uri = if (existing != null) {
            existing
        } else {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, MIME_JPEG)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativeDir())
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return SaveResult.FAILED
        }
        return try {
            resolver.openOutputStream(uri, "w")?.use { out ->
                source.inputStream().use { it.copyTo(out, 64 * 1024) }
            } ?: return SaveResult.FAILED
            // Existing rows do not need IS_PENDING changes. Newly inserted rows become visible only when it is cleared.
            if (existing == null) {
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null)
            }
            SaveResult.SAVED
        } catch (e: Exception) {
            if (existing == null) {
                runCatching { resolver.delete(uri, null, null) }
            }
            SaveResult.FAILED
        }
    }

    @Suppress("DEPRECATION")
    private fun writeLegacy(context: Context, name: String, source: File,
                            overwrite: Boolean): SaveResult {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Toolbox")
        if (!dir.exists() && !dir.mkdirs()) return SaveResult.FAILED
        val target = File(dir, name)
        if (target.exists() && !overwrite) return SaveResult.ALREADY_SAVED
        return try {
            source.inputStream().use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output, 64 * 1024) }
            }
            SaveResult.SAVED
        } catch (e: IOException) {
            SaveResult.FAILED
        }
    }

    /**
     * Record or clear the marker indicating a date/orientation was saved to MediaStore.
     * Used for silent automatic-saving deduplication without repeated MediaStore queries.
     */
    fun markSaved(context: Context, day: BingWallpaperDay, orientation: Orientation, saved: Boolean) {
        val prefs = context.getSharedPreferences("config", Context.MODE_PRIVATE)
        val key = day.savedPrefKey(orientation)
        // getStringSet returns a reference set that cannot be persisted by mutation; copy to a new HashSet and put it back.
        val set = HashSet(prefs.getStringSet(PREF_KEY_SAVED, emptySet()))
        if (saved) set.add(key) else set.remove(key)
        prefs.edit().putStringSet(PREF_KEY_SAVED, set).apply()
    }

    fun isMarkedSaved(context: Context, day: BingWallpaperDay, orientation: Orientation): Boolean {
        val prefs = context.getSharedPreferences("config", Context.MODE_PRIVATE)
        return day.savedPrefKey(orientation) in (prefs.getStringSet(PREF_KEY_SAVED, emptySet()) ?: emptySet())
    }
}
