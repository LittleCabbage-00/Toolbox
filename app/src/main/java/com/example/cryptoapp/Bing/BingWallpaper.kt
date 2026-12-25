package com.example.cryptoapp.Bing

import java.io.File

/** Wallpaper orientation: native 16:9 landscape UHD or 9:16 portrait cropped and enlarged from landscape. */
enum class Orientation { LANDSCAPE, PORTRAIT }

/**
 * One Bing daily image record. URLs and local file names derive from API fields rather than being stored separately.
 * startDate is YYYYMMDD and serves as the deduplication key and cache filename stem.
 */
data class BingWallpaperDay(
    val startDate: String,
    val title: String,
    val copyright: String,
    val copyrightLink: String,
    val landscapeUhdUrl: String,
    val landscapePreviewUrl: String,
    val portraitPreviewUrl: String
) {
    /** Landscape 4K cache: original 3840×2160 image. */
    fun landscapeUhdFile(dir: File) = File(dir, "${startDate}_UHD.jpg")

    /** Portrait 4K cache: 2160×3840, cropped and enlarged from landscape. */
    fun portraitUhdFile(dir: File) = File(dir, "${startDate}_portrait.jpg")

    /** Deduplication key for saved files (stored in config preferences). */
    fun savedPrefKey(orientation: Orientation) = "${startDate}_${orientation.name}"
}

/** Bing image URL construction. Requests need a User-Agent to avoid HTTP 403. */
object BingUrls {
    private const val HOST = "https://cn.bing.com"
    private const val API = "https://cn.bing.com/HPImageArchive.aspx?format=js&idx=%d&n=%d&mkt=zh-CN"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

    /** Official JSON metadata API: idx=0 means today and n=8 is at most eight days per request. */
    fun api(idx: Int, n: Int) = String.format(API, idx, n)

    /** Convenience Request builder with a UA on every request. */
    fun request(url: String) = okhttp3.Request.Builder()
        .url(url)
        .header("User-Agent", UA)
        .build()

    /** Convert relative paths containing 1920x1080 to absolute URLs (1920×1080 preview by default). */
    fun absolute(path: String) = HOST + path

    /** Landscape UHD: replace 1920x1080 with UHD for the original 3840×2160 image. */
    fun landscapeUhd(path: String) = HOST + path.replace("1920x1080", "UHD")

    /** Portrait preview (Bing's maximum native portrait size is 1080×1920). */
    fun portraitPreview(path: String) = HOST + path.replace("1920x1080", "1080x1920")
}
