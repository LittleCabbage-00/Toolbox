package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.MenuItem
import android.view.View
import android.widget.ImageView
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.appcompat.app.ActionBar
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Bing.BingWallpaperRepository
import com.example.cryptoapp.Browser.BrowserPreferences
import com.example.cryptoapp.R
import com.example.cryptoapp.Utils.SystemFileManagerLauncher
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import com.google.zxing.activity.CaptureActivity
import java.io.File

class MainActivity : BaseActivity() {
    private lateinit var drawer: DrawerLayout
    private lateinit var bingImage: ImageView
    private lateinit var toolbar: Toolbar
    private lateinit var config: SharedPreferences
    private lateinit var navigation: NavigationView
    @Volatile
    private var wallpaperLoading = false
    /** Only true after a wallpaper image has appeared; a dark placeholder must not permanently prevent loading. */
    @Volatile
    private var wallpaperReady = false
    /** Delay and retry twice at most if the network is unavailable at first launch. */
    private var wallpaperRetryCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        config = getSharedPreferences("config", MODE_PRIVATE)
        initializeDefaults()

        drawer = findViewById(R.id.drawerLayout)
        bingImage = findViewById(R.id.image_bing)
        toolbar = findViewById(R.id.toolbar)
        navigation = findViewById(R.id.navView)
        val searchText = findViewById<TextView>(R.id.search_text_tv)
        val searchButton = findViewById<ImageView>(R.id.search_button)
        positionSearchAtLowerThird()

        setSupportActionBar(toolbar)
        val actionBar: ActionBar? = supportActionBar
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true)
            actionBar.setHomeAsUpIndicator(R.drawable.ic_menu)
        }

        searchText.setOnClickListener { openSearch(searchText) }
        searchButton.setOnClickListener { openSearch(searchText) }
        // Show the message after the first frame to avoid measuring the drawer, cards and Snackbar together at startup.
        searchText.postDelayed({
            if (!isFinishing && !isDestroyed) {
                Snackbar.make(searchText, L10n.text(R.string.l10n_current_search_engine) + BrowserPreferences.searchEngineName(config.getInt(BrowserPreferences.METHOD_INDEX, 0)),
                    Snackbar.LENGTH_SHORT).show()
            }
        }, 350L)

        setNavigationSelection(R.id.home)
        navigation.setNavigationItemSelectedListener { item ->
            // Menu groups serve as headings; by default each group can retain its own selection.
            // Clear all selections before selecting the current entry so only one drawer item is highlighted.
            setNavigationSelection(item.itemId)
            handleNavigation(item.itemId)
            drawer.closeDrawer(GravityCompat.START)
            true
        }
    }

    override fun onStart() {
        super.onStart()
        if (config.getBoolean("bing_pic_check", true)) {
            // Do not reload a wallpaper already shown. A dark placeholder is not ready; load when the network recovers.
            if (wallpaperReady) return
            if (!wallpaperLoading) ensureBingWallpaper()
        } else {
            cancelWallpaperLoad()
            bingImage.setImageDrawable(null)
        }
    }

    override fun onResume() {
        super.onResume()
        // MainActivity is the drawer's Home screen. Restore the Home highlight when returning from any tool,
        // so the drawer does not highlight a tool while Home is displayed.
        if (::navigation.isInitialized) setNavigationSelection(R.id.home)
    }

    /** Position the search box one-third of the screen height above the bottom, scaling with screen size. */
    private fun positionSearchAtLowerThird() {
        val searchContainer = findViewById<View>(R.id.searchContainer) ?: return
        val params = searchContainer.layoutParams as RelativeLayout.LayoutParams
        params.bottomMargin = resources.displayMetrics.heightPixels / 3
        searchContainer.layoutParams = params
    }

    private fun openSearch(source: TextView) {
        startActivity(Intent(this, EnterSearchStringFragment::class.java))
        // The search page handles its own slide and scrim fade-in; disable the default transition to avoid overlap.
        overridePendingTransition(0, 0)
    }

    private fun handleNavigation(id: Int) {
        when (id) {
            R.id.info -> startActivity(Intent(this, AboutActivity::class.java))
            R.id.settings -> startActivity(Intent(this, SettingsActivity::class.java))
            R.id.navTextLayout -> startActivity(Intent(this, TextActivity::class.java))
            R.id.navFileLayout -> startActivity(Intent(this, FileActivity::class.java))
            R.id.navPicLayout -> startActivity(Intent(this, PicActivity::class.java))
            R.id.fake_terminal -> startActivity(Intent(this, FakeTerminalActivity::class.java))
            R.id.data_tools -> startActivity(Intent(this, DataToolsActivity::class.java))
            R.id.unit_converter -> startActivity(Intent(this, UnitConverterActivity::class.java))
            R.id.media_converter -> startActivity(Intent(this, MediaTranscodeActivity::class.java))
            R.id.api_debug -> startActivity(Intent(this, ApiDebugActivity::class.java))
            R.id.network_utils -> startActivity(Intent(this, NetworkUtilitiesActivity::class.java))
            R.id.open_sys_file_mgr -> SystemFileManagerLauncher.open(this)
            R.id.qr_scan -> openScannerWithPermission()
        }
    }

    private fun setNavigationSelection(selectedId: Int) {
        fun clear(menu: android.view.Menu) {
            for (index in 0 until menu.size()) {
                val item = menu.getItem(index)
                item.isChecked = false
                item.subMenu?.let(::clear)
            }
        }
        clear(navigation.menu)
        navigation.menu.findItem(selectedId)?.isChecked = true
    }

    private fun openScannerWithPermission() {
        // Request permission before creating the live scanner preview. Gallery recognition remains available on denial.
        startActivity(Intent(this, CaptureActivity::class.java))
    }

    private fun initializeDefaults() {
        if (config.getBoolean("isFirstIn", true)) {
            config.edit()
                .putBoolean("bing_pic_check", true)
                .putString("home_url", "https://cn.bing.com")
                .putString("search_method", "https://cn.bing.com/search?q=")
                .putInt("method_num", 0)
                .putBoolean(BrowserPreferences.SAVE_HISTORY, true)
                .putBoolean(BrowserPreferences.SHOW_SEARCH_HISTORY, true)
                .putBoolean(BrowserPreferences.SHOW_BOOKMARK_BAR, false)
                .putBoolean(BrowserPreferences.JAVASCRIPT_ENABLED, true)
                .putBoolean(BrowserPreferences.BLOCK_THIRD_PARTY_COOKIES, true)
                .putBoolean("isFirstIn", false)
                .apply()
        }
    }

    // ------------------------------------------------------------------ Bing wallpaper

    /** Display the local cache first to avoid a white screen, then check for Bing image changes and prefetch in the background. */
    private fun ensureBingWallpaper() {
        showCachedWallpaper()
        val repo = BingWallpaperRepository.get(this)
        wallpaperLoading = true
        repo.ensureTodayUhd({ day ->
            wallpaperRetryCount = 0
            if (isFinishing || isDestroyed) {
                wallpaperLoading = false
                return@ensureTodayUhd
            }
            val landscape = day.landscapeUhdFile(repo.cacheDir)
            Log.d(TAG, "ensureBing: portraitScreen=" + isScreenPortrait(this) +
                " landscapeLen=" + landscape.length() + " screenDim=" + screenMaxDim())
            if (isScreenPortrait(this) && landscape.exists()) {
                // In portrait, generate or rebuild a wallpaper fitted to the screen, replacing outdated 9:16 caches;
                // this avoids partial display. Call back and show the image after success.
                repo.ensurePortrait(day) { portrait ->
                    if (portrait == null || !portrait.exists() || isFinishing || isDestroyed) {
                        wallpaperLoading = false
                        return@ensurePortrait
                    }
                    val bitmap = repo.decodeSampled(portrait, screenMaxDim())
                    Log.d(TAG, "ensureBing: portrait file=" + portrait.absolutePath +
                        " len=" + portrait.length() + " bmp=" +
                        (if (bitmap != null) "${bitmap.width}x${bitmap.height}" else "null"))
                    if (bitmap == null) {
                        wallpaperLoading = false
                        return@ensurePortrait
                    }
                    wallpaperLoading = false
                    crossFadeWallpaper(bitmap)
                    bingImage.postDelayed({
                        if (!isFinishing && !isDestroyed) applyToolbarContrast(bitmap)
                    }, 650L)
                }
                return@ensureTodayUhd
            }
            if (!landscape.exists()) {
                wallpaperLoading = false
                return@ensureTodayUhd
            }
            val bitmap = repo.decodeSampled(landscape, screenMaxDim())
            Log.d(TAG, "ensureBing: landscape file=" + landscape.absolutePath +
                " len=" + landscape.length() + " bmp=" +
                (if (bitmap != null) "${bitmap.width}x${bitmap.height}" else "null"))
            if (bitmap == null) {
                wallpaperLoading = false
                return@ensureTodayUhd
            }
            wallpaperLoading = false
            crossFadeWallpaper(bitmap)
            // Adjust toolbar foreground based on the new image brightness after the transition to avoid flickering.
            bingImage.postDelayed({
                if (!isFinishing && !isDestroyed) applyToolbarContrast(bitmap)
            }, 650L)
        }, {
            wallpaperLoading = false
            // If the network is initially unavailable and no actual wallpaper has appeared, retry after a bounded delay.
            if (!wallpaperReady && wallpaperRetryCount < 2
                && !isFinishing && !isDestroyed) {
                wallpaperRetryCount++
                bingImage.postDelayed({
                    if (!wallpaperReady && !wallpaperLoading
                        && !isFinishing && !isDestroyed) {
                        ensureBingWallpaper()
                    }
                }, 3000L)
            }
        })
        repo.startBackgroundPrefetch()
    }

    /**
     * Two-stage loading of cached wallpaper:
     * 1. Decode a small thumbnail on the main thread (4K sampled at 1/8, about 20 ms) for the first frame.
     * 2. Decode full resolution in the background and crossfade to the sharp image.
     * Only an initial installation without a cache may briefly show white; later launches have a cached first frame.
     */
    private fun showCachedWallpaper() {
        // Skip only after an actual image has appeared. A dark placeholder permits cache checks on retries.
        if (wallpaperReady) return
        val repo = BingWallpaperRepository.get(this)
        val image = firstCachedDisplay(repo)
        Log.d(TAG, "showCached: file=" + image.absolutePath + " exists=" + image.exists() +
            " len=" + image.length())
        if (!image.exists()) {
            // No cache on first install: use a dark background to avoid a bright white screen before download completes.
            bingImage.setImageDrawable(ColorDrawable(Color.parseColor("#1A1A1A")))
            return
        }
        // First-frame placeholder: decoding the small image is fast enough to show content immediately.
        val placeholder = repo.decodeSampled(image, 640)
        Log.d(TAG, "showCached: placeholder=" +
            (if (placeholder != null) "${placeholder.width}x${placeholder.height}" else "null"))
        if (placeholder != null) {
            bingImage.setImageBitmap(placeholder)
            wallpaperReady = true
            applyToolbarContrast(placeholder)
            // Window insets may not be ready. Recalculate status bar brightness from the placeholder after layout.
            bingImage.post {
                if (!isFinishing && !isDestroyed && bingImage.drawable != null) {
                    applyToolbarContrast(placeholder)
                }
            }
        }
        // Upgrade to full resolution in the background, using the thumbnail as a smooth crossfade starting point.
        Thread(Runnable {
            val cached = repo.decodeSampled(image, screenMaxDim()) ?: return@Runnable
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    cached.recycle()
                } else {
                    crossFadeWallpaper(cached)
                    // Adjust toolbar foreground to the full-size image brightness after the transition.
                    bingImage.postDelayed({
                        if (!isFinishing && !isDestroyed) applyToolbarContrast(cached)
                    }, 650L)
                }
            }
        }, "bing-cache-load").start()
    }

    /** Prefer the dated UHD cache for the current orientation; fall back to the legacy single image. */
    private fun firstCachedDisplay(repo: BingWallpaperRepository): File {
        val dir = repo.cacheDir
        val portrait = isScreenPortrait(this)
        // Read wallpaper.date to locate the corresponding dated file.
        val dateFile = File(dir, "wallpaper.date")
        if (dateFile.exists()) {
            val date = readDate(dateFile)
            if (date.isNotEmpty()) {
                val portraitFile = File(dir, date + "_portrait.jpg")
                val landscapeFile = File(dir, date + "_UHD.jpg")
                if (portrait && portraitFile.exists()) return portraitFile
                if (landscapeFile.exists()) return landscapeFile
                if (portraitFile.exists()) return portraitFile
            }
        }
        return File(dir, "wallpaper.jpg")
    }

    private fun readDate(file: File): String {
        try {
            java.io.FileInputStream(file).use { input ->
                val buffer = ByteArray(minOf(64, file.length()).toInt())
                val count = input.read(buffer)
                return if (count > 0) String(buffer, 0, count).trim() else ""
            }
        } catch (ignored: Exception) {
            return ""
        }
    }

    private fun screenMaxDim(): Int =
        maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)

    /** 600 ms crossfade: blend old and new images, or fade in from transparent on first load. */
    private fun crossFadeWallpaper(newBitmap: Bitmap) {
        wallpaperReady = true
        val oldDrawable = bingImage.drawable
        val newDrawable = BitmapDrawable(resources, newBitmap)
        val transition = TransitionDrawable(arrayOf<Drawable>(
            oldDrawable ?: ColorDrawable(Color.TRANSPARENT), newDrawable))
        transition.isCrossFadeEnabled = true
        bingImage.setImageDrawable(transition)
        transition.startTransition(600)
    }

    /**
     * Choose foreground colors separately based on image brightness in the status bar and toolbar areas:
     * - Status bar icons: sample only the narrow status bar strip; dark icons on light backgrounds and vice versa.
     * - Toolbar title/navigation icons: sample the toolbar below the status bar.
     * Ensure adequate contrast against the local background regardless of changes in image brightness.
     */
    private fun applyToolbarContrast(bitmap: Bitmap) {
        if (isFinishing || isDestroyed || bingImage.width <= 0) return
        val viewW = bingImage.width
        val viewH = bingImage.height
        // centerCrop: use the larger scale ratio and crop centrally.
        val scale = maxOf(viewW / bitmap.width.toFloat(), viewH / bitmap.height.toFloat())
        val cropW = (viewW / scale).toInt()
        val cropH = (viewH / scale).toInt()
        val offX = (bitmap.width - cropW) / 2
        val offY = (bitmap.height - cropH) / 2

        // Status bar height (transparent top strip); the toolbar is below it.
        var statusBarHeight = 0
        val insets = ViewCompat.getRootWindowInsets(bingImage)?.getInsets(
            androidx.core.view.WindowInsetsCompat.Type.statusBars())
        if (insets != null) statusBarHeight = insets.top
        val toolbarTop = statusBarHeight
        val toolbarBottom = minOf(toolbarTop + toolbar.height, viewH)

        // Status bar: sample image brightness for y from 0 to the status bar height.
        val statusLight = sampleRegionBrightness(bitmap, offX, offY, cropW, cropH, 0, statusBarHeight, scale)
        // Toolbar: sample image brightness from status bar height through toolbar height.
        val toolbarLight = sampleRegionBrightness(bitmap, offX, offY, cropW, cropH, toolbarTop, toolbarBottom, scale)

        val fg = if (toolbarLight) 0xFF1A1A1A.toInt() else 0xFFFFFFFF.toInt()
        toolbar.setTitleTextColor(fg)
        val icon = toolbar.navigationIcon
        if (icon != null) DrawableCompat.setTint(icon, fg)
        // Status bar icons use their own local brightness; light background means dark icons (light=true).
        ViewCompat.getWindowInsetsController(bingImage)?.setAppearanceLightStatusBars(statusLight)
    }

    /** Check whether average brightness in the image crop for screen y in [top,bottom) is light. */
    private fun sampleRegionBrightness(bitmap: Bitmap, offX: Int, offY: Int, cropW: Int, cropH: Int,
                                       top: Int, bottom: Int, scale: Float): Boolean {
        val topY = minOf(offY + (top / scale).toInt(), offY + cropH)
        val bottomY = minOf(offY + (bottom / scale).toInt(), offY + cropH)
        if (bottomY <= topY) return false
        var total = 0.0
        var count = 0
        val step = maxOf(1, cropW / 40)
        var y = topY
        while (y < bottomY) {
            var x = offX
            while (x < offX + cropW) {
                total += ColorUtils.calculateLuminance(bitmap.getPixel(x, y))
                count++
                x += step
            }
            y += step
        }
        return count > 0 && total / count > 0.5
    }

    private fun cancelWallpaperLoad() {
        wallpaperLoading = false
        // Reset readiness when wallpaper is disabled or the activity is destroyed so enabling it again reloads.
        wallpaperReady = false
    }

    override fun onDestroy() {
        cancelWallpaperLoad()
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            drawer.openDrawer(GravityCompat.START)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private companion object {
        private const val TAG = "BingDiag"
        private fun isScreenPortrait(context: Context): Boolean =
            context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
    }
}
