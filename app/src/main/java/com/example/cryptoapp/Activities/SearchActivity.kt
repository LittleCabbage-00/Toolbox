package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.util.Base64
import android.util.Base64InputStream
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.ContextCompat
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Browser.BrowserDownloadResolver
import com.example.cryptoapp.Browser.BrowserDownloadService
import com.example.cryptoapp.Browser.BrowserFavoriteStore
import com.example.cryptoapp.Browser.BrowserFavoriteFolder
import com.example.cryptoapp.Browser.BrowserHistoryStore
import com.example.cryptoapp.Browser.BrowserPreferences
import com.example.cryptoapp.Browser.AdBlockRuleStore
import com.example.cryptoapp.Browser.MediaResourceAggregator
import com.example.cryptoapp.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.WeakHashMap
import org.json.JSONArray
import org.json.JSONObject

/** Lightweight tabbed browser: tabs, history, UA, find in page, sharing and privacy cleanup. */
class SearchActivity : BaseActivity() {
    private val tabs = ArrayList<BrowserTab>()
    private lateinit var webContainer: FrameLayout
    private lateinit var address: EditText
    private lateinit var favicon: ImageView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var back: MaterialButton
    private lateinit var forward: MaterialButton
    private lateinit var tabButton: MaterialButton
    private lateinit var tabCount: TextView
    private lateinit var bookmarkBar: View
    private lateinit var bookmarkItems: LinearLayout
    private var current: BrowserTab? = null
    private lateinit var browserState: SharedPreferences
    private lateinit var config: SharedPreferences
    private lateinit var adBlockRules: AdBlockRuleStore
    private lateinit var historyStore: BrowserHistoryStore
    private var mediaTimelineProbeRunning = false
    private var browserResumed = false
    // Resource detection parsing, filtering and aggregation run on this background thread. The main thread only calls evaluateJavascript
    // and renders the final dialog, avoiding UI blocking from JSON parsing and streamKey computation for hundreds of URLs.
    // Use a nullable field instead of by lazy so onDestroy stops only an existing thread without creating one.
    private var sniffThread: HandlerThread? = null
    private var sniffHandler: Handler? = null
    private fun sniffHandler(): Handler {
        var handler = sniffHandler
        if (handler == null) {
            val thread = HandlerThread("ToolboxSniff")
            thread.start()
            handler = Handler(thread.looper)
            sniffThread = thread
            sniffHandler = handler
        }
        return handler
    }
    private lateinit var favoriteStore: BrowserFavoriteStore
    private var pendingDownload: PendingDownload? = null
    private val lastWebTouchPoints = WeakHashMap<WebView, FloatArray>()
    private val storagePermissionLauncher: ActivityResultLauncher<String> = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val download = pendingDownload
        if (granted && download != null) startDownloadService(download)
        else if (!granted) {
            discardPendingTemporary(download)
            pendingDownload = null
            Toast.makeText(this, L10n.text(R.string.l10n_storage_permission_denied_cannot_save_download), Toast.LENGTH_LONG).show()
        }
    }
    private val notificationPermissionLauncher: ActivityResultLauncher<String> = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val download = pendingDownload
        if (granted && download != null) requestLegacyStorageOrStart(download)
        else if (!granted) {
            discardPendingTemporary(download)
            pendingDownload = null
            Toast.makeText(this, L10n.text(R.string.l10n_notification_permission_is_required_to_display_downl), Toast.LENGTH_LONG).show()
        }
    }
    private val historyLauncher: ActivityResultLauncher<Intent> = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val url = result.data!!.getStringExtra(BrowserHistoryActivity.EXTRA_SELECTED_URL)
            if (!url.isNullOrEmpty()) navigate(url)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        browserState = getSharedPreferences(BROWSER_STATE, MODE_PRIVATE)
        config = getSharedPreferences(BrowserPreferences.CONFIG, MODE_PRIVATE)
        adBlockRules = AdBlockRuleStore.get(this)
        historyStore = BrowserHistoryStore(this)
        favoriteStore = BrowserFavoriteStore(this)
        webContainer = findViewById(R.id.webContainer)
        address = findViewById(R.id.textUrl)
        favicon = findViewById(R.id.webIcon)
        progress = findViewById(R.id.progressBar)
        back = findViewById(R.id.goBack)
        forward = findViewById(R.id.goForward)
        tabButton = findViewById(R.id.navTabs)
        tabCount = findViewById(R.id.tabCount)
        bookmarkBar = findViewById(R.id.bookmarkBar)
        bookmarkItems = findViewById(R.id.bookmarkItems)
        renderBookmarkBar()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val tab = current
                if (tab != null && tab.webView.canGoBack()) tab.webView.goBack()
                else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        address.setOnEditorActionListener { _, actionId, event ->
            if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                navigate(address.text.toString())
                address.clearFocus()
                true
            } else {
                false
            }
        }
        findViewById<View>(R.id.btnStart).setOnClickListener {
            if (address.hasFocus()) navigate(address.text.toString())
            else if (current != null) current!!.webView.reload()
        }
        findViewById<View>(R.id.browserExit).setOnClickListener { finish() }
        bindAnimatedClick(back) { current?.let { if (it.webView.canGoBack()) it.webView.goBack() } }
        bindAnimatedClick(forward) { current?.let { if (it.webView.canGoForward()) it.webView.goForward() } }
        bindAnimatedClick(findViewById(R.id.goHome)) { navigate(homeUrl()) }
        bindAnimatedClick(tabButton) { showTabs() }
        bindAnimatedClick(findViewById(R.id.navSet)) { showMenu() }

        if (savedInstanceState != null) {
            val restored = savedInstanceState.getParcelableArrayList<Bundle>("tab_states")
            if (restored != null) for (state in restored) restoreTab(state)
            if (tabs.isNotEmpty()) switchTo(tabs[minOf(
                savedInstanceState.getInt("current_tab", tabs.size - 1), tabs.size - 1)])
        }
        if (tabs.isEmpty()) {
            val initial = intent.getStringExtra("web_address")
            newTab(if (initial.isNullOrBlank()) homeUrl() else initial)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val view = WebView(this)
        view.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val settings = view.settings
        settings.domStorageEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.safeBrowsingEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        applySettings(view)
        view.webViewClient = BrowserClient()
        view.webChromeClient = BrowserChromeClient()
        view.setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            prepareDownload(url, userAgent, contentDisposition, mimeType, contentLength)
        }
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val scale = maxOf(0.01f, view.scale)
                lastWebTouchPoints[view] = floatArrayOf(event.x / scale, event.y / scale)
            }
            false
        }
        view.setOnLongClickListener { showWebElementActions(view) }
        return view
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applySettings(view: WebView) {
        view.settings.javaScriptEnabled = config.getBoolean(BrowserPreferences.JAVASCRIPT_ENABLED, true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view,
            !config.getBoolean(BrowserPreferences.BLOCK_THIRD_PARTY_COOKIES, true))
        view.settings.userAgentString = resolvedUserAgent()
    }

    private fun newTab(input: String) {
        val tab = BrowserTab(createWebView())
        tabs.add(tab)
        switchTo(tab)
        navigate(input)
    }

    private fun restoreTab(state: Bundle) {
        val tab = BrowserTab(createWebView())
        tab.url = state.getString("toolbox_url", homeUrl())
        tab.title = state.getString("toolbox_title", "").orEmpty().let {
            if (L10n.matchesSupportedTranslation(R.string.l10n_new_tab, it)) "" else it
        }
        tabs.add(tab)
        if (tab.webView.restoreState(state) == null) tab.webView.loadUrl(tab.url)
    }

    private fun switchTo(tab: BrowserTab) {
        current?.let { old ->
            old.webView.onPause()
            webContainer.removeView(old.webView)
        }
        current = tab
        webContainer.addView(tab.webView, 0)
        if (browserResumed) tab.webView.onResume() else tab.webView.onPause()
        address.setText(tab.webView.url ?: tab.url)
        updateNavigation()
    }

    private fun closeTab(tab: BrowserTab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        val wasCurrent = tab == current
        if (wasCurrent) webContainer.removeView(tab.webView)
        tab.webView.stopLoading()
        tab.webView.destroy()
        tabs.remove(tab)
        if (tabs.isEmpty()) newTab(homeUrl())
        else if (wasCurrent) switchTo(tabs[minOf(index, tabs.size - 1)])
        updateNavigation()
    }

    private fun navigate(input: String) {
        val tab = current ?: return
        val url = normalizeUrl(input)
        tab.url = url
        tab.webView.loadUrl(url)
    }

    private fun normalizeUrl(input: String): String {
        val value = input.trim()
        if (value.isEmpty()) return homeUrl()
        if (value.matches(Regex("^https?://.*"))) return value
        if (value.matches(Regex("^[^\\s]+\\.[^\\s]+.*"))) return "https://" + value
        return config.getString(BrowserPreferences.SEARCH_METHOD, "https://cn.bing.com/search?q=") + Uri.encode(value)
    }

    private fun homeUrl(): String = config.getString(BrowserPreferences.HOME_URL, "https://cn.bing.com")!!

    /** Each tab has an individual close button; closing the last tab opens a home tab. */
    private fun showTabs() {
        val scroll = ScrollView(this)
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        val padding = dp(8)
        list.setPadding(padding, padding, padding, padding)
        scroll.addView(list)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(L10n.text(R.string.l10n_tabs_count, tabs.size)).setView(scroll)
            .setPositiveButton(L10n.text(R.string.l10n_new_tab_285)) { _, _ -> newTab(homeUrl()) }
            .setNegativeButton(L10n.text(R.string.l10n_done), null).create()
        for (tab in ArrayList(tabs)) {
            val row = LinearLayout(this)
            row.gravity = Gravity.CENTER_VERTICAL
            val text = TextView(this)
            text.text = (if (tab == current) "● " else "") + safeTitle(tab) + "\n" + tab.url
            text.maxLines = 2
            text.ellipsize = TextUtils.TruncateAt.END
            text.setPadding(dp(12), dp(10), dp(8), dp(10))
            row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val close = MaterialButton(this)
            close.text = ""
            close.setIconResource(R.drawable.ic_close_24)
            close.iconPadding = 0
            close.contentDescription = L10n.text(R.string.l10n_close_tab) + safeTitle(tab)
            close.minWidth = 0
            row.addView(close, LinearLayout.LayoutParams(dp(52), dp(52)))
            text.setOnClickListener { switchTo(tab); dialog.dismiss() }
            close.setOnClickListener { closeTab(tab); dialog.dismiss(); showTabs() }
            list.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.show()
    }

    private fun safeTitle(tab: BrowserTab): String = if (tab.title.isBlank()) L10n.text(R.string.l10n_new_tab) else tab.title

    private fun showMenu() {
        val actions = arrayOf(
            BrowserMenuAction(L10n.text(R.string.l10n_new_tab_285), R.drawable.ic_add_24) { newTab(homeUrl()) },
            BrowserMenuAction(L10n.text(R.string.l10n_close_tab_288), R.drawable.ic_close_24) { current?.let { closeTab(it) } },
            BrowserMenuAction(L10n.text(R.string.l10n_history), R.drawable.ic_history_24) {
                historyLauncher.launch(Intent(this, BrowserHistoryActivity::class.java))
            },
            BrowserMenuAction(L10n.text(R.string.l10n_add_bookmark), R.drawable.ic_bookmark_add_24) { addCurrentFavorite() },
            BrowserMenuAction(L10n.text(R.string.l10n_bookmarks_291), R.drawable.ic_bookmark_24) {
                startActivity(Intent(this, BrowserFavoritesActivity::class.java))
            },
            BrowserMenuAction(L10n.text(R.string.l10n_refresh_page), R.drawable.ic_refresh_24) { current?.webView?.reload() },
            BrowserMenuAction(L10n.text(R.string.l10n_find_in_page), R.drawable.ic_find_in_page_24) { showFindInPage() },
            BrowserMenuAction(L10n.text(R.string.l10n_share_page), R.drawable.ic_share_24) { shareCurrentPage() },
            BrowserMenuAction(L10n.text(R.string.l10n_copy_link), R.drawable.ic_link_24) { copyCurrentUrl() },
            BrowserMenuAction(L10n.text(R.string.l10n_resource_detection), R.drawable.ic_video_search_24) { showSniffedResources() },
            BrowserMenuAction(L10n.text(R.string.l10n_download_manager), R.drawable.ic_download_24) {
                startActivity(Intent(this, BrowserDownloadsActivity::class.java))
            },
            BrowserMenuAction("User-Agent", R.drawable.ic_language_24) { showUserAgentSettings() },
            BrowserMenuAction(if (adBlockRules.isEnabled()) L10n.text(R.string.l10n_ad_blocking_on) else L10n.text(R.string.l10n_ad_blocking_off), R.drawable.ic_block_24) {
                val enabled = !adBlockRules.isEnabled()
                adBlockRules.setEnabled(enabled)
                current?.webView?.reload()
                Toast.makeText(this, if (enabled) L10n.text(R.string.l10n_web_ad_blocking_enabled) else L10n.text(R.string.l10n_web_ad_blocking_disabled), Toast.LENGTH_SHORT).show()
            },
            BrowserMenuAction(L10n.text(R.string.l10n_page_information), R.drawable.ic_info_24) { showPageInfo() },
            BrowserMenuAction(L10n.text(R.string.l10n_clear_data), R.drawable.ic_cleaning_24) { confirmClearBrowserData() },
            BrowserMenuAction(L10n.text(R.string.l10n_browser_settings), R.drawable.ic_settings_24) {
                startActivity(Intent(this, SettingsActivity::class.java))
            },
            BrowserMenuAction(L10n.text(R.string.l10n_open_externally), R.drawable.ic_open_in_new_24) { current?.let { openExternal(it.url) } }
        )
        val dialog = BottomSheetDialog(this)
        val sheet = LinearLayout(this)
        sheet.orientation = LinearLayout.VERTICAL
        sheet.setPadding(dp(12), dp(8), dp(12), dp(24))

        // Material 3 bottom sheet handle softens the container boundary and clarifies the sheet/page hierarchy.
        val handle = View(this)
        val handleBackground = GradientDrawable()
        handleBackground.setColor(themeColor(sheet,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            R.color.browser_on_surface_variant))
        handleBackground.setCornerRadius(dp(2).toFloat())
        handle.background = handleBackground
        handle.alpha = 0.38f
        val handleParams = LinearLayout.LayoutParams(dp(32), dp(4))
        handleParams.gravity = Gravity.CENTER_HORIZONTAL
        handleParams.bottomMargin = dp(14)
        sheet.addView(handle, handleParams)

        val title = TextView(this)
        title.text = L10n.text(R.string.l10n_browser_features)
        title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        title.setPadding(dp(8), 0, dp(8), dp(2))
        sheet.addView(title)

        val subtitle = TextView(this)
        subtitle.text = L10n.text(R.string.l10n_shortcuts_and_web_tools)
        subtitle.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        subtitle.setTextColor(themeColor(subtitle,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            R.color.browser_on_surface_variant))
        subtitle.setPadding(dp(8), 0, dp(8), dp(12))
        sheet.addView(subtitle)

        // Use four columns on compact widths and six on landscape, tablets and large HD screens.
        val menuColumns = if (resources.configuration.screenWidthDp >= 600) 6 else 4
        val grid = LinearLayout(this)
        grid.orientation = LinearLayout.VERTICAL
        sheet.addView(grid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val menuRows = (actions.size + menuColumns - 1) / menuColumns
        for (rowIndex in 0 until menuRows) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            grid.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(94)))
            for (columnIndex in 0 until menuColumns) {
                val actionIndex = rowIndex * menuColumns + columnIndex
                val tile: View
                if (actionIndex < actions.size) {
                    val action = actions[actionIndex]
                    tile = createBrowserMenuTile(action)
                    tile.setOnClickListener { view ->
                        // Show touch feedback before opening the next page or dialog.
                        view.postDelayed({
                            if (!isFinishing) dialog.dismiss()
                            action.command()
                        }, 90L)
                    }
                } else {
                    // Fill the last row with blank placeholders to keep all real items exactly as wide as earlier rows.
                    tile = View(this)
                }
                val tileParams = LinearLayout.LayoutParams(0, dp(88), 1f)
                tileParams.setMargins(dp(2), dp(3), dp(2), dp(3))
                row.addView(tile, tileParams)
            }
        }
        dialog.setContentView(sheet)
        dialog.behavior.setSkipCollapsed(true)
        dialog.setOnShowListener {
            // Automatic peekHeight on landscape tablets usually shows only one row; fully expand the feature panel.
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            sheet.translationY = dp(20).toFloat()
            sheet.alpha = 0f
            sheet.animate().translationY(0f).alpha(1f).setDuration(220L).start()
        }
        dialog.show()
    }

    /**
     * Shared Material 3 shortcut tile: the 48dp tonal container keeps the visuals consistent,
     * while the whole 88dp tile is clickable for accessibility.
     */
    private fun createBrowserMenuTile(action: BrowserMenuAction): View {
        val tile = LinearLayout(this)
        tile.orientation = LinearLayout.VERTICAL
        tile.gravity = Gravity.CENTER
        tile.isClickable = true
        tile.isFocusable = true
        tile.contentDescription = action.label

        val selectable = TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, selectable, true)) {
            tile.setBackgroundResource(selectable.resourceId)
        }

        val iconContainer = MaterialCardView(this)
        iconContainer.radius = dp(16).toFloat()
        iconContainer.cardElevation = 0f
        iconContainer.strokeWidth = 0
        iconContainer.setCardBackgroundColor(themeColor(iconContainer,
            com.google.android.material.R.attr.colorSecondaryContainer,
            R.color.browser_secondary_container))
        iconContainer.isClickable = false

        val icon = AppCompatImageView(this)
        icon.setImageResource(action.icon)
        icon.imageTintList = ColorStateList.valueOf(themeColor(icon,
            com.google.android.material.R.attr.colorOnSecondaryContainer,
            R.color.browser_on_secondary_container))
        icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        val iconParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        iconContainer.addView(icon, iconParams)
        tile.addView(iconContainer, LinearLayout.LayoutParams(dp(48), dp(48)))

        val label = TextView(this)
        label.text = action.label
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        label.setTextColor(themeColor(label,
            com.google.android.material.R.attr.colorOnSurface,
            R.color.browser_on_surface))
        label.gravity = Gravity.CENTER
        label.setSingleLine(true)
        label.ellipsize = TextUtils.TruncateAt.END
        val labelParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        labelParams.topMargin = dp(6)
        labelParams.leftMargin = dp(2)
        labelParams.rightMargin = dp(2)
        tile.addView(label, labelParams)
        return tile
    }

    /**
     * Read theme colors safely. Some ROMs overlay themes, and older Material Components themes may
     * lack Material 3 tokens; explicit fallback colors prevent crashes due to missing visual attributes.
     */
    private fun themeColor(view: View, attribute: Int, fallbackColor: Int): Int =
        MaterialColors.getColor(view.context, attribute,
            ContextCompat.getColor(view.context, fallbackColor))

    private fun addCurrentFavorite() {
        val tab = current ?: return
        val added = favoriteStore.add(safeTitle(tab), tab.url)
        renderBookmarkBar()
        Toast.makeText(this, if (added) L10n.text(R.string.l10n_added_to_bookmarks) else L10n.text(R.string.l10n_bookmark_updated_309), Toast.LENGTH_SHORT).show()
    }

    /** Render a compact bookmark bar. Show at most four characters per name; full titles remain in bookmark management. */
    private fun renderBookmarkBar() {
        if (!::bookmarkBar.isInitialized) return
        val visible = config.getBoolean(BrowserPreferences.SHOW_BOOKMARK_BAR, false)
        bookmarkBar.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        bookmarkItems.removeAllViews()
        val favorites = favoriteStore.getAll()
        // Show root URLs directly and grouped URLs only under their folders to avoid an unbounded bookmark bar.
        favorites.filter { it.folderId == null }.forEach { item ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, dp(8), 0); minimumWidth = dp(62)
                foreground = obtainSelectableItemBackgroundBorderless()
                isClickable = true; contentDescription = item.title
                setOnClickListener { navigate(item.url) }
            }
            val icon = AppCompatImageView(this).apply {
                val bytes = item.icon?.let { encoded -> runCatching { Base64.decode(encoded, Base64.DEFAULT) }.getOrNull() }
                val bitmap = bytes?.let { value -> BitmapFactory.decodeByteArray(value, 0, value.size) }
                if (bitmap == null) setImageResource(R.drawable.web_internet) else setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            chip.addView(icon, LinearLayout.LayoutParams(dp(18), dp(18)))
            val name = TextView(this).apply {
                text = item.title.take(4); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(4), 0, 0, 0)
            }
            chip.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            bookmarkItems.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        favoriteStore.getFolders().filter { folder -> favorites.any { it.folderId == folder.id } }.forEach { folder ->
            val chip = createBookmarkFolderChip(folder)
            bookmarkItems.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    /** Use tonal folder containers distinct from flat URL items, similar to desktop Chrome bookmarks. */
    private fun createBookmarkFolderChip(folder: BrowserFavoriteFolder): View {
        val card = MaterialCardView(this).apply {
            radius = dp(10).toFloat(); cardElevation = 0f; strokeWidth = 0
            setCardBackgroundColor(themeColor(this,
                com.google.android.material.R.attr.colorSecondaryContainer, R.color.browser_secondary_container))
            isClickable = true; contentDescription = L10n.text(R.string.l10n_bookmark_folder, folder.name)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0); minimumWidth = dp(68)
        }
        content.addView(AppCompatImageView(this).apply {
            setImageResource(R.drawable.file_folder); scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageTintList = ColorStateList.valueOf(themeColor(this,
                com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.browser_on_secondary_container))
        }, LinearLayout.LayoutParams(dp(18), dp(18)))
        content.addView(TextView(this).apply {
            text = folder.name.take(4); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(4), 0, 0, 0)
            setTextColor(themeColor(this, com.google.android.material.R.attr.colorOnSecondaryContainer,
                R.color.browser_on_secondary_container))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        card.setOnClickListener { showBookmarkFolder(card, folder) }
        return card
    }

    private fun showBookmarkFolder(anchor: View, folder: BrowserFavoriteFolder) {
        val values = favoriteStore.getAll().filter { it.folderId == folder.id }
        PopupMenu(this, anchor).apply {
            values.forEachIndexed { index, item -> menu.add(0, index, index, item.title) }
            setOnMenuItemClickListener { menuItem -> navigate(values[menuItem.itemId].url); true }
            show()
        }
    }

    private fun obtainSelectableItemBackgroundBorderless(): android.graphics.drawable.Drawable? {
        val value = TypedValue()
        return if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true))
            ContextCompat.getDrawable(this, value.resourceId) else null
    }

    private fun showSniffedResources() {
        val target = current ?: return
        if (mediaTimelineProbeRunning) {
            Toast.makeText(this, L10n.text(R.string.l10n_simulating_full_timeline_requests_please_wait), Toast.LENGTH_SHORT).show()
            return
        }
        mediaTimelineProbeRunning = true
        Toast.makeText(this, L10n.text(R.string.l10n_detecting_media_requests_this_takes_about_2_seconds), Toast.LENGTH_LONG).show()
        // Reinstall network capture idempotently before detection, even after page code replaces fetch/XHR.
        target.webView.evaluateJavascript(NET_CAPTURE_INSTALL, null)
        target.webView.evaluateJavascript(mediaTimelineProbeScript()) { started ->
            val delay = if ("true" == started) 2_200L else 0L
            Handler(Looper.getMainLooper()).postDelayed({ collectSniffedResources(target) }, delay)
        }
    }

    /**
     * Use only small credentialed requests to supplement captured playlist candidates; do not create MediaCodec or alter playback.
     * Hardware decoder counts are far more limited than memory; repeated seek/play with hidden video exhausts decoders.
     */
    private fun mediaTimelineProbeScript(): String {
        return "(()=>{" +
            "if(window.__toolboxMediaProbe)return false;" +
            "const f=[];const add=u=>{try{u=new URL(String(u||''),location.href).href;" +
            "if(/^https?:/i.test(u)&&/\\.(?:m3u8|mpd|mp4|webm|mkv|flv|mp3|m4a|aac|flac|ogg)(?:[/?#]|$)/i.test(u))f.push(u)}catch(_){}};" +
            "document.querySelectorAll('video,audio,source,[data-src],[data-url]').forEach(e=>" +
            "['src','data-src','data-url'].forEach(a=>add(e.getAttribute&&e.getAttribute(a))));" +
            "performance.getEntriesByType('resource').forEach(e=>add(e.name));" +
            "const urls=Array.from(new Set(f)).slice(-12);if(!urls.length)return false;" +
            "window.__toolboxMediaProbe=true;Promise.allSettled(urls.map(u=>{const c=new AbortController();" +
            "const timer=setTimeout(()=>c.abort(),1800);return fetch(u,{credentials:'include',cache:'no-store'," +
            "headers:{Range:'bytes=0-65535'},signal:c.signal}).then(r=>r.body?r.body.cancel():null)" +
            ".catch(()=>null).finally(()=>clearTimeout(timer))})).finally(()=>{window.__toolboxMediaProbe=false});" +
            "return true})()"
    }

    private fun collectSniffedResources(target: BrowserTab) {
        if (isFinishing || isDestroyed || !tabs.contains(target) || current != target) {
            mediaTimelineProbeRunning = false
            return
        }
        target.webView.evaluateJavascript(
            // Filter media URLs with a regex in JS and serialize only those back to Java. Previously all
            // performance entries and attributes were bundled, leaving hundreds of bridge copies and JSON parsing on the UI thread.
            // This was a major cause of stutter after resource detection.
            "(()=>{const R=/\\.(?:m3u8|mpd|mp4|mkv|webm|flv|mp3|m4a|aac|flac|ogg|ts|m4s|m2ts|cmfv|cmfa)(?:[?#]|$)/i;" +
                "const norm=u=>{try{return new URL(u,location.href).href}catch(e){return ''}};" +
                "const found=[],playing=[];const add=(l,u)=>{u=norm(u);if(u&&R.test(u))l.push(u)};" +
                "document.querySelectorAll('video,audio').forEach(e=>{const c=e.currentSrc,s=e.src;" +
                "if(c)add(found,c);if(s)add(found,s);if(!e.paused){if(c)add(playing,c);if(s)add(playing,s)}});" +
                "document.querySelectorAll('source,[src],[href],[data-src],[data-url]').forEach(e=>" +
                "['src','href','data-src','data-url'].forEach(a=>{const v=e.getAttribute&&e.getAttribute(a);if(v)add(found,v)}));" +
                "performance.getEntriesByType('resource').forEach(e=>add(found,e.name));" +
                "(document.documentElement.innerHTML.match(/https?:[^\\\"'<>\\s]+?\\.m3u8(?:\\?[^\\\"'<>\\s]*)?/gi)||[]).forEach(u=>add(found,u));" +
                "return JSON.stringify({urls:Array.from(new Set(found))," +
                "playing:Array.from(new Set(playing))," +
                "net:(window.__toolboxNetCapture||[]).slice(-200)})})()",
            { value ->
                mediaTimelineProbeRunning = false
                if (current != target) return@evaluateJavascript
                val raw = (value ?: "").trim()
                if (raw.isEmpty()) {
                    runOnUiThread { if (current == target) showResourceList() }
                    return@evaluateJavascript
                }
                // Parse, deduplicate, aggregate and sort in the background; the main thread only shows the final dialog.
                sniffHandler().post {
                    try {
                        // evaluateJavascript return formats differ across WebView/Chromium versions:
                        // - Standard: a returned string is JSON-encoded again, with outer quotes and escaped inner content;
                        // - Some versions return a JSON object literal directly.
                        // Support both formats to prevent losing all detected results on either version.
                        val object_ = if (raw.startsWith("{")) {
                            Log.d(TAG, "collect: object literal, prefix=" + raw.take(120))
                            JSONObject(raw)
                        } else {
                            // As in resolveTouchedImageUrl, unwrap the string literal through JSONArray before parsing the object.
                            val payload = JSONArray("[" + raw + "]").optString(0, "")
                            Log.d(TAG, "collect: string literal, prefix=" + payload.take(120))
                            JSONObject(payload)
                        }
                        val urls = object_.optJSONArray("urls")
                        var urlsCount = 0
                        var urlsMediaMatch = 0
                        var urlsManifest = 0
                        var urlsRejected = 0
                        if (urls != null) {
                            urlsCount = urls.length()
                            for (index in 0 until urls.length()) {
                                val u = urls.optString(index)
                                if (!isMediaResourceUrl(u)) {
                                    urlsRejected++
                                } else {
                                    urlsMediaMatch++
                                    if (MediaResourceAggregator.isHlsManifest(u)) urlsManifest++
                                    recordResourceTo(target, u)
                                }
                            }
                        }
                        val playing = object_.optJSONArray("playing")
                        if (playing != null && playing.length() > 0) {
                            markCurrentPlayback(target, playing.optString(0))
                        }
                        // Deduplicate captured network URLs and DOM scan URLs together through recordResource into one resource list.
                        val net = object_.optJSONArray("net")
                        var netCount = 0
                        var netMediaMatch = 0
                        var netManifest = 0
                        var netRejected = 0
                        if (net != null) {
                            netCount = net.length()
                            for (index in 0 until net.length()) {
                                val u = net.optString(index)
                                if (!isMediaResourceUrl(u)) {
                                    netRejected++
                                } else {
                                    netMediaMatch++
                                    if (MediaResourceAggregator.isHlsManifest(u)) netManifest++
                                    recordResourceTo(target, u)
                                }
                            }
                        }
                        synchronized(target.resources) {
                            Log.d(TAG, "collect: urls=" + urlsCount + "(media=" + urlsMediaMatch +
                                " m3u8=" + urlsManifest + " rej=" + urlsRejected + ") net=" + netCount +
                                "(media=" + netMediaMatch + " m3u8=" + netManifest + " rej=" + netRejected +
                                ") resources=" + target.resources.size)
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "collect parse failed, raw=" + raw.take(300), t)
                    }
                    // Aggregate and sort in the background; pass only results and the playing flag to the main-thread dialog.
                    val resources: MutableList<MediaResourceAggregator.Resource>
                    synchronized(target.resources) {
                        resources = ArrayList(MediaResourceAggregator.aggregate(target.resources))
                    }
                    sortResourcesByPlayback(resources, target)
                    val playingFirst = resources.isNotEmpty() && hasLivePlaybackSignal(target, resources[0])
                    runOnUiThread {
                        if (isFinishing || isDestroyed || current != target) return@runOnUiThread
                        showResourceList(resources, playingFirst)
                    }
                }
            })
    }

    /** If the script returns nothing, show existing resources directly; the page may not have finished loading. */
    private fun showResourceList() {
        val tab = current ?: return
        val resources: MutableList<MediaResourceAggregator.Resource>
        synchronized(tab.resources) {
            resources = ArrayList(MediaResourceAggregator.aggregate(tab.resources))
        }
        showResourceList(resources, false)
    }

    /** Render the resource dialog; resources and playingFirst were prepared in the background. */
    private fun showResourceList(
        resources: List<MediaResourceAggregator.Resource>,
        playingFirst: Boolean
    ) {
        if (resources.isEmpty()) {
            Toast.makeText(this, L10n.text(R.string.l10n_no_audio_or_video_resources_detected_play_media_on_t), Toast.LENGTH_LONG).show()
            return
        }
        val labels = arrayOfNulls<String>(resources.size)
        for (i in resources.indices) {
            val resource = resources[i]
            var value = if (resource.isReady()) resource.url!! else L10n.text(R.string.l10n_no_m3u8_playlist_captured_yet)
            if (value.length > 82) value = value.substring(0, 82) + "…"
            labels[i] = if (resource.hls) {
                val details = if (resource.segmentCount > 0) L10n.text(R.string.l10n_video_segments_detected) else ""
                resource.typeLabel + details + "\n" + value
            } else {
                resource.typeLabel + "\n" + value
            }
            if (i == 0 && playingFirst) labels[i] = L10n.text(R.string.l10n_playing) + labels[i]
        }
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_detected_resources_count, resources.size))
            .setItems(labels) { _, index ->
                val resource = resources[index]
                if (resource.isReady()) {
                    showResourceActions(resource.url!!, fallbackDirectUrls(resources, resource))
                } else {
                    Toast.makeText(this,
                        L10n.text(R.string.l10n_segments_have_been_grouped_continue_playback_for_a_f),
                        Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(L10n.text(R.string.l10n_close), null).show()
    }

    /**
     * Move currently playing media to the top. Detection priority:
     * 1) src of unpaused video/audio detected by JS (skip MSE/blob playback without a real URL);
     * 2) the stream most recently requested by WebView; ongoing HLS/range requests are newer than one-off previews;
     * 3) fall back to HLS, readiness, then segment count ordering.
     */
    private fun sortResourcesByPlayback(
        resources: MutableList<MediaResourceAggregator.Resource>, tab: BrowserTab) {
        val playingKey = tab.currentPlaybackKey
        val seen = HashMap<String, Long>()
        synchronized(tab.mediaLastSeen) { seen.putAll(tab.mediaLastSeen) }
        // The comparator runs O(n log n) times; recomputing streamKey each time repeats URI parsing and regex matching.
        // Precompute one key per resource so comparisons use only HashMap lookups.
        val keys = HashMap<MediaResourceAggregator.Resource, String>(resources.size * 2)
        for (resource in resources) keys[resource] = streamKeyOf(resource)
        resources.sortWith(Comparator { a, b ->
            val ka = keys[a]!!
            val kb = keys[b]!!
            val pa = if (playingKey != null && playingKey == ka) 0 else 1
            val pb = if (playingKey != null && playingKey == kb) 0 else 1
            if (pa != pb) Integer.compare(pa, pb)
            else {
                val la = seen.getOrDefault(ka, 0L)
                val lb = seen.getOrDefault(kb, 0L)
                if (la != lb) java.lang.Long.compare(lb, la)
                else {
                    val ha = if (a.hls) 0 else 1
                    val hb = if (b.hls) 0 else 1
                    if (ha != hb) Integer.compare(ha, hb)
                    else {
                        val ra = if (a.isReady()) 0 else 1
                        val rb = if (b.isReady()) 0 else 1
                        if (ra != rb) Integer.compare(ra, rb)
                        else Integer.compare(b.segmentCount, a.segmentCount)
                    }
                }
            }
        })
    }

    private fun streamKeyOf(resource: MediaResourceAggregator.Resource): String =
        if (resource.url.isNullOrEmpty()) "" else MediaResourceAggregator.streamKey(resource.url)

    private fun hasLivePlaybackSignal(tab: BrowserTab, resource: MediaResourceAggregator.Resource): Boolean {
        val key = streamKeyOf(resource)
        if (key.isEmpty()) return false
        if (key == tab.currentPlaybackKey) return true
        val lastSeen: Long?
        synchronized(tab.mediaLastSeen) { lastSeen = tab.mediaLastSeen[key] }
        return lastSeen != null && lastSeen > 0L
    }

    /** Record media detected as playing by JS, accepting only real HTTP(S) URLs and ignoring virtual blob URLs. */
    private fun markCurrentPlayback(tab: BrowserTab, url: String) {
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return
        val key = MediaResourceAggregator.streamKey(url)
        synchronized(tab.mediaLastSeen) { tab.mediaLastSeen[key] = SystemClock.elapsedRealtime() }
        tab.currentPlaybackKey = key
    }

    /** When the user selects HLS, use ready direct media in the same list as fallback candidates; direct links have no further fallback. */
    private fun fallbackDirectUrls(all: List<MediaResourceAggregator.Resource>,
                                  picked: MediaResourceAggregator.Resource): Array<String> {
        if (!picked.hls) return arrayOf()
        val direct = ArrayList<String>()
        for (resource in all) {
            if (!resource.hls && resource.isReady() && !direct.contains(resource.url)) {
                direct.add(resource.url!!)
            }
        }
        return direct.toTypedArray()
    }

    private fun showResourceActions(url: String, fallbackUrls: Array<String>) {
        val audio = isAudioResource(url)
        val format = config.getString(
            if (audio) BrowserPreferences.SNIFF_AUDIO_FORMAT else BrowserPreferences.SNIFF_VIDEO_FORMAT,
            if (audio) "mp3" else "mp4")!!
        val actions = arrayOf(L10n.text(R.string.l10n_download_and_automatically_convert_to) + format.uppercase(Locale.ROOT),
            L10n.text(R.string.l10n_select_ffmpeg_format_manually), L10n.text(R.string.l10n_copy_resource_url))
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_resource_actions)).setItems(actions) { _, which ->
            if (which == 0) requestMediaDownload(url, format, fallbackUrls)
            else if (which == 1) startActivity(Intent(this, MediaTranscodeActivity::class.java)
                .putExtra(MediaTranscodeActivity.EXTRA_SOURCE_URL, url)
                .putExtra(MediaTranscodeActivity.EXTRA_REFERER, current?.url.orEmpty()))
            else {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText(L10n.text(R.string.l10n_web_resource), url))
                Toast.makeText(this, L10n.text(R.string.l10n_resource_url_copied), Toast.LENGTH_SHORT).show()
            }
        }.show()
    }

    private fun isAudioResource(url: String): Boolean {
        // Kotlin split("\\?", limit=2) splits a literal backslash/question-mark substring, not a regular expression;
        // signed .m3u8/.mp3 URLs fail to match if the query remains. Use substringBefore('?') consistently.
        val clean = url.lowercase(Locale.ROOT).substringBefore('?')
        return clean.endsWith(".mp3") || clean.endsWith(".m4a") || clean.endsWith(".aac")
            || clean.endsWith(".flac") || clean.endsWith(".ogg") || clean.endsWith(".wav")
    }

    private fun requestMediaDownload(url: String, format: String, fallbackUrls: Array<String>) {
        val tab = current
        if (tab == null || tab.webView == null) {
            Toast.makeText(this, L10n.text(R.string.l10n_the_page_has_closed_run_resource_detection_again), Toast.LENGTH_SHORT).show()
            return
        }
        val name = "web_media_" + System.currentTimeMillis() + "." + format
        val mime = when (format) {
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            else -> "audio/flac"
        }
        val download = PendingDownload(url, tab.webView.settings.userAgentString,
            "", "", name, mime, true, format, tab.url, "", capturedHeaders(url), fallbackUrls)
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_download_and_convert_automatically))
            .setMessage(L10n.text(R.string.l10n_output) + name + L10n.text(R.string.l10n_format) + format.uppercase(Locale.ROOT) +
                L10n.text(R.string.l10n_location_download_toolbox_task_progress_appears_in_t))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null).setPositiveButton(L10n.text(R.string.l10n_start)) { _, _ -> requestDownload(download) }
            .show()
    }

    private fun recordResource(view: WebView, url: String) {
        val tab = tabFor(view) ?: return
        recordResourceTo(tab, url)
    }

    /**
     * Operate only on synchronized tab data, never WebView, so this is safe on background threads.
     * shouldInterceptRequest and background detection share the same deduplication logic.
     */
    private fun recordResourceTo(tab: BrowserTab, url: String) {
        if (url.isEmpty()) return
        if (!isMediaResourceUrl(url)) return
        synchronized(tab.resources) {
            val streamKey = MediaResourceAggregator.streamKey(url)
            if (MediaResourceAggregator.isHlsManifest(url)) {
                // Keep only the last captured playlist for each video; CDN signature refreshes must not grow records indefinitely.
                tab.resources.removeAll { existing ->
                    MediaResourceAggregator.isHlsManifest(existing)
                        && streamKey == MediaResourceAggregator.streamKey(existing)
                }
            } else if (MediaResourceAggregator.isHlsSegment(url)) {
                // Segments identify which group is currently playing; do not retain hundreds or thousands of URLs.
                var samples = 0
                val iterator = tab.resources.iterator()
                while (iterator.hasNext()) {
                    val existing = iterator.next()
                    if (MediaResourceAggregator.isHlsSegment(existing)
                        && streamKey == MediaResourceAggregator.streamKey(existing)) {
                        samples++
                        if (samples >= 6) {
                            iterator.remove()
                            break
                        }
                    }
                }
            }
            tab.resources.add(url)
            while (tab.resources.size > 240) {
                val iterator = tab.resources.iterator()
                var removed = false
                while (iterator.hasNext()) {
                    val existing = iterator.next()
                    if (!MediaResourceAggregator.isHlsManifest(existing)) {
                        iterator.remove()
                        removed = true
                        break
                    }
                }
                if (!removed && tab.resources.isNotEmpty()) tab.resources.remove(tab.resources.iterator().next())
            }
        }
    }

    private fun isMediaResourceUrl(url: String): Boolean {
        // Key fix: Kotlin split("\\?", limit=2) splits a literal backslash/question-mark substring,
        // not a regex, so an m3u8 with ?auth_key= keeps its query and endsWith(".m3u8") is false.
        // This caused empty HLS detection results; use substringBefore('?').
        val clean = url.lowercase(Locale.ROOT).substringBefore('?')
        return clean.endsWith(".m3u8") || clean.endsWith(".mpd") || clean.endsWith(".mp4")
            || clean.endsWith(".mkv") || clean.endsWith(".webm") || clean.endsWith(".flv")
            || clean.endsWith(".mp3") || clean.endsWith(".m4a") || clean.endsWith(".aac")
            || clean.endsWith(".flac") || clean.endsWith(".ogg") || clean.endsWith(".ts")
            || clean.endsWith(".m4s") || clean.endsWith(".m2ts") || clean.endsWith(".cmfv")
            || clean.endsWith(".cmfa")
    }

    private fun bindAnimatedClick(view: View, action: () -> Unit) {
        view.setOnClickListener { clicked -> animateTap(clicked); action() }
    }

    private fun animateTap(view: View) {
        view.animate().cancel()
        view.animate().scaleX(0.84f).scaleY(0.84f).setDuration(70).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(190)
                .setInterpolator(OvershootInterpolator(1.8f)).start()
        }.start()
    }

    private fun showFindInPage() {
        if (current == null) return
        val editor = dialogEditor("")
        editor.hint = L10n.text(R.string.l10n_enter_text_to_find_on_the_page)
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_find_in_page_331)).setView(editor)
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_find)) { _, _ -> current!!.webView.findAllAsync(editor.text.toString()) }
            .show()
    }

    private fun shareCurrentPage() {
        val tab = current ?: return
        val share = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, safeTitle(tab)).putExtra(Intent.EXTRA_TEXT, tab.url)
        startActivity(Intent.createChooser(share, L10n.text(R.string.l10n_share_page)))
    }

    private fun copyCurrentUrl() {
        val tab = current ?: return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(L10n.text(R.string.l10n_page_link), tab.url))
        Toast.makeText(this, L10n.text(R.string.l10n_link_copied), Toast.LENGTH_SHORT).show()
    }

    private fun showPageInfo() {
        val tab = current ?: return
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_page_information))
            .setMessage(L10n.text(R.string.l10n_title) + safeTitle(tab) + L10n.text(R.string.l10n_url_336) + tab.url +
                L10n.text(R.string.l10n_connection) + (if (tab.url.startsWith("https://")) "HTTPS" else L10n.text(R.string.l10n_not_https)))
            .setPositiveButton(L10n.text(R.string.l10n_close), null).show()
    }

    private fun confirmClearBrowserData() {
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_clear_browsing_data))
            .setMessage(L10n.text(R.string.l10n_this_clears_cookies_cache_and_local_web_storage_but))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_clear_341)) { _, _ ->
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                for (tab in tabs) tab.webView.clearCache(true)
                Toast.makeText(this, L10n.text(R.string.l10n_browsing_data_cleared), Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun showUserAgentSettings() {
        val choices = arrayOf(L10n.text(R.string.l10n_mobile), L10n.text(R.string.l10n_desktop), L10n.text(R.string.l10n_custom))
        val currentMode = effectiveUserAgentMode()
        val selected = when (currentMode) {
            UA_DESKTOP -> 1
            UA_CUSTOM -> 2
            else -> 0
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(L10n.text(R.string.l10n_user_agent_current, userAgentModeName(currentMode)))
            .setSingleChoiceItems(choices, selected) { dialog, which ->
            when (which) {
                0 -> applyUserAgentMode(UA_MOBILE, null)
                1 -> applyUserAgentMode(UA_DESKTOP, null)
                else -> showCustomUserAgent()
            }
            dialog.dismiss()
        }.show()
    }

    private fun showCustomUserAgent() {
        val editor = dialogEditor(browserState.getString(KEY_CUSTOM_UA, "")!!)
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_custom_user_agent)).setView(editor)
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_apply)) { _, _ ->
                applyUserAgentMode(UA_CUSTOM, editor.text.toString().trim())
            }.show()
    }

    private fun dialogEditor(value: String): EditText {
        val editor = EditText(this)
        editor.setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        editor.setText(value)
        val padding = dp(24)
        editor.setPadding(padding, padding / 2, padding, 0)
        return editor
    }

    private fun applyUserAgentMode(mode: String, custom: String?) {
        val edit = browserState.edit().putString(KEY_UA_MODE, mode)
        if (custom != null) edit.putString(KEY_CUSTOM_UA, custom)
        edit.apply()
        for (tab in tabs) {
            applySettings(tab.webView)
            tab.webView.reload()
        }
        Toast.makeText(this, L10n.text(R.string.l10n_switched_to_reloading_page, userAgentModeName(mode)), Toast.LENGTH_SHORT).show()
    }

    /**
     * Do not merely remove Mobile from the WebView UA; Android/wv indicators remain and sites still serve mobile pages.
     * Desktop and mobile modes both use complete browser User-Agents.
     */
    private fun resolvedUserAgent(): String {
        return when (effectiveUserAgentMode()) {
            UA_DESKTOP -> desktopUserAgent()
            UA_CUSTOM -> browserState.getString(KEY_CUSTOM_UA, "")
                ?.takeIf { it.isNotBlank() } ?: mobileUserAgent()
            else -> mobileUserAgent()
        }
    }

    /** Migrate the old undefined "Follow app settings" mode to mobile. */
    private fun effectiveUserAgentMode(): String =
        browserState.getString(KEY_UA_MODE, UA_MOBILE)
            ?.takeIf { it != UA_DEFAULT } ?: UA_MOBILE

    private fun mobileUserAgent(): String =
        "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${chromiumVersion()} Mobile Safari/537.36"

    private fun desktopUserAgent(): String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/${chromiumVersion()} Safari/537.36"

    private fun chromiumVersion(): String =
        Regex("Chrome/([^\\s]+)").find(WebSettings.getDefaultUserAgent(this))
            ?.groupValues?.getOrNull(1) ?: "131.0.0.0"

    private fun userAgentModeName(mode: String): String = when (mode) {
        UA_MOBILE -> L10n.text(R.string.l10n_mobile_ua)
        UA_DESKTOP -> L10n.text(R.string.l10n_desktop_ua)
        UA_CUSTOM -> L10n.text(R.string.l10n_custom_ua)
        else -> L10n.text(R.string.l10n_mobile_ua)
    }

    private fun updateNavigation() {
        val tab = current
        back.isEnabled = tab != null && tab.webView.canGoBack()
        forward.isEnabled = tab != null && tab.webView.canGoForward()
        tabCount.text = tabs.size.toString()
        tabButton.contentDescription = L10n.text(R.string.l10n_tabs_currently) + tabs.size + L10n.text(R.string.l10n_open)
    }

    private fun openExternal(url: String) {
        if (url.isEmpty()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (error: ActivityNotFoundException) {
            Toast.makeText(this, L10n.text(R.string.l10n_no_app_can_open_this_link), Toast.LENGTH_SHORT).show()
        }
    }

    /** Show resolved file name, type and fixed save directory for confirmation before downloading. */
    private fun prepareDownload(
        url: String, userAgent: String, disposition: String?, mimeType: String?, length: Long) {
        val resolvedUrl = resolveDownloadUrl(url)
        if (resolvedUrl != null && resolvedUrl.startsWith(PAGE_DATA_PREFIX)) {
            if (current == null) {
                Toast.makeText(this, L10n.text(R.string.l10n_page_closed_cannot_read_embedded_image), Toast.LENGTH_LONG).show()
            } else {
                extractPageDataImage(current!!.webView, resolvedUrl.substring(PAGE_DATA_PREFIX.length), userAgent)
            }
            return
        }
        if (resolvedUrl != null && resolvedUrl.startsWith("data:")) {
            extractDataImage(resolvedUrl, userAgent)
            return
        }
        if (resolvedUrl != null && resolvedUrl.startsWith("blob:")) {
            if (current == null) {
                Toast.makeText(this, L10n.text(R.string.l10n_page_closed_cannot_read_temporary_image), Toast.LENGTH_LONG).show()
            } else {
                extractBlobImage(current!!.webView, resolvedUrl, userAgent)
            }
            return
        }
        if (resolvedUrl == null || !(resolvedUrl.startsWith("http://") || resolvedUrl.startsWith("https://"))) {
            Toast.makeText(this, L10n.text(R.string.l10n_this_type_of_download_link_is_not_yet_supported), Toast.LENGTH_LONG).show()
            return
        }
        val info = BrowserDownloadResolver.resolve(resolvedUrl, disposition, mimeType)
        val referer = if (current == null || current!!.webView.url == null) "" else current!!.webView.url.toString()
        val download = PendingDownload(resolvedUrl, userAgent, disposition ?: "", mimeType ?: "",
            info.fileName, info.mimeType, false, "", referer, "", capturedHeaders(resolvedUrl))
        val size = if (length > 0) readableSize(length) else L10n.text(R.string.l10n_unknown)
        MaterialAlertDialogBuilder(this)
            .setTitle(L10n.text(R.string.l10n_download_file))
            .setMessage(L10n.text(R.string.l10n_file) + download.fileName + L10n.text(R.string.l10n_type) + download.mimeType +
                L10n.text(R.string.l10n_size) + size + L10n.text(R.string.l10n_location_download_toolbox))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_download)) { _, _ -> requestDownload(download) }
            .show()
    }

    private fun extractDataImage(dataUrl: String, userAgent: String) {
        Toast.makeText(this, L10n.text(R.string.l10n_extracting_image_from_page), Toast.LENGTH_SHORT).show()
        Thread(Runnable {
            var temporary: File? = null
            try {
                val comma = dataUrl.indexOf(',')
                if (comma < 0) throw IllegalArgumentException(L10n.text(R.string.l10n_invalid_data_uri_image))
                val metadata = dataUrl.substring(5, comma)
                var mime = metadata.split(";", limit = 2)[0]
                if (mime.isEmpty()) mime = "image/png"
                val payload = dataUrl.substring(comma + 1)
                temporary = File.createTempFile("toolbox-web-image-", ".part", cacheDir)
                FileOutputStream(temporary).use { output ->
                    if (metadata.lowercase(Locale.ROOT).contains(";base64")) {
                        // Avoid retaining the Base64 string, ASCII copy and decoded bytes simultaneously to limit large-image memory use.
                        Base64InputStream(StringAsciiInputStream(payload), Base64.DEFAULT).use { decoded ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = decoded.read(buffer)
                                if (count == -1) break
                                output.write(buffer, 0, count)
                            }
                        }
                    } else {
                        output.write(URLDecoder.decode(payload, "UTF-8").toByteArray(StandardCharsets.UTF_8))
                    }
                }
                val ready = temporary
                val finalMime = mime
                runOnUiThread { queueExtractedImage(ready, finalMime, userAgent, dataUrl) }
            } catch (error: Exception) {
                temporary?.delete()
                val message = error.localizedMessage
                runOnUiThread {
                    Toast.makeText(this,
                        L10n.text(R.string.l10n_image_extraction_failed) + (message ?: L10n.text(R.string.l10n_unsupported_data_format)), Toast.LENGTH_LONG).show()
                }
            }
        }, "web-data-image").start()
    }

    /** Convert large data URIs stored in page JS state into blobs, then use the reliable chunked read path. */
    private fun extractPageDataImage(view: WebView, state: String, userAgent: String) {
        Toast.makeText(this, L10n.text(R.string.l10n_extracting_embedded_image), Toast.LENGTH_SHORT).show()
        val script = "(()=>{const k=" + JSONObject.quote(state) + ";const u=window[k];" +
            "const s={ready:false,error:'',mime:'',data:''};window[k]=s;" +
            "if(typeof u!=='string'||!u.startsWith('data:')){s.error=" + JSONObject.quote(L10n.text(R.string.l10n_embedded_image_state_is_no_longer_valid)) + ";return false;}" +
            "fetch(u).then(r=>r.blob()).then(b=>{s.mime=b.type||'image/png';const f=new FileReader();" +
            "f.onload=()=>{const v=String(f.result||'');s.data=v.slice(v.indexOf(',')+1);s.ready=true};" +
            "f.onerror=()=>{s.error=" + JSONObject.quote(L10n.text(R.string.l10n_unable_to_read_image)) + "};f.readAsDataURL(b)}).catch(e=>{s.error=String(e&&e.message||e)});" +
            "return true})()"
        view.evaluateJavascript(script) {
            pollBlobImage(view, state, "toolbox-image://embedded", userAgent, 0)
        }
    }

    private fun extractBlobImage(view: WebView, blobUrl: String, userAgent: String) {
        Toast.makeText(this, L10n.text(R.string.l10n_extracting_temporary_image_from_page), Toast.LENGTH_SHORT).show()
        val state = "__toolboxImageExtract" + System.nanoTime()
        val script = "(()=>{const k=" + JSONObject.quote(state) + ";const s={ready:false,error:'',mime:'',data:''};" +
            "window[k]=s;fetch(" + JSONObject.quote(blobUrl) + ").then(r=>{if(!r.ok)throw Error('HTTP '+r.status);return r.blob()})" +
            ".then(b=>{s.mime=b.type||'image/png';const f=new FileReader();f.onload=()=>{const v=String(f.result||'');" +
            "s.data=v.slice(v.indexOf(',')+1);s.ready=true};f.onerror=()=>{s.error=" + JSONObject.quote(L10n.text(R.string.l10n_unable_to_read_image)) + "};f.readAsDataURL(b)})" +
            ".catch(e=>{s.error=String(e&&e.message||e)});return true})()"
        view.evaluateJavascript(script) {
            pollBlobImage(view, state, blobUrl, userAgent, 0)
        }
    }

    private fun pollBlobImage(
        view: WebView, state: String, sourceUrl: String, userAgent: String, attempt: Int) {
        if (isFinishing || isDestroyed) return
        val script = "(()=>{const s=window[" + JSONObject.quote(state) + "];return s?" +
            "{ready:s.ready,error:s.error,mime:s.mime,length:s.data.length}:{error:" + JSONObject.quote(L10n.text(R.string.l10n_extraction_state_lost)) + "}})()"
        view.evaluateJavascript(script) { value ->
            try {
                val status = JSONObject(value)
                val error = status.optString("error")
                if (error.isNotEmpty()) throw IllegalStateException(error)
                if (status.optBoolean("ready")) {
                    val temporary = File.createTempFile("toolbox-web-image-", ".part", cacheDir)
                    val output = FileOutputStream(temporary)
                    readBlobChunk(view, state, sourceUrl, userAgent, status.optString("mime", "image/png"),
                        temporary, output, 0, status.optInt("length"))
                    return@evaluateJavascript
                }
                if (attempt >= 150) throw IllegalStateException(L10n.text(R.string.l10n_web_extraction_timed_out))
                Handler(Looper.getMainLooper()).postDelayed(
                    { pollBlobImage(view, state, sourceUrl, userAgent, attempt + 1) }, 200)
            } catch (error: Exception) {
                view.evaluateJavascript("delete window[" + JSONObject.quote(state) + "]", null)
                Toast.makeText(this, L10n.text(R.string.l10n_image_extraction_failed) + error.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun readBlobChunk(
        view: WebView, state: String, sourceUrl: String, userAgent: String, mime: String,
        temporary: File, output: FileOutputStream, offset: Int, total: Int) {
        if (offset >= total) {
            try {
                output.close()
            } catch (ignored: Exception) {
                temporary.delete()
                return
            }
            view.evaluateJavascript("delete window[" + JSONObject.quote(state) + "]", null)
            queueExtractedImage(temporary, mime, userAgent, sourceUrl)
            return
        }
        val end = minOf(total, offset + 256 * 1024)
        val script = "window[" + JSONObject.quote(state) + "].data.slice(" + offset + "," + end + ")"
        view.evaluateJavascript(script) { value ->
            try {
                val chunk = JSONArray("[" + value + "]").optString(0, "")
                if (chunk.isEmpty()) throw IllegalStateException(L10n.text(R.string.l10n_page_returned_an_empty_image_chunk))
                output.write(Base64.decode(chunk, Base64.DEFAULT))
                readBlobChunk(view, state, sourceUrl, userAgent, mime, temporary, output, end, total)
            } catch (error: Exception) {
                try {
                    output.close()
                } catch (ignored: Exception) { }
                temporary.delete()
                view.evaluateJavascript("delete window[" + JSONObject.quote(state) + "]", null)
                Toast.makeText(this, L10n.text(R.string.l10n_image_extraction_failed) + error.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun queueExtractedImage(temporary: File, mime: String, userAgent: String, sourceUrl: String) {
        if (isFinishing || isDestroyed) {
            temporary.delete()
            return
        }
        val info = BrowserDownloadResolver.resolve(
            "https://local/image_" + System.currentTimeMillis(), "", mime)
        val referer = if (current == null || current!!.webView.url == null) "" else current!!.webView.url.toString()
        // Never put a full data URI into a service Intent or download record; large images exceed the Binder transaction limit.
        val compactSource = if (sourceUrl != null && (sourceUrl.startsWith("data:")
                || sourceUrl.startsWith(PAGE_DATA_PREFIX))) "toolbox-image://embedded" else sourceUrl
        val download = PendingDownload(compactSource, userAgent, "", mime,
            info.fileName, info.mimeType, false, "", referer, temporary.absolutePath)
        requestDownload(download)
    }

    private fun discardPendingTemporary(download: PendingDownload?) {
        if (download == null || download.localSourcePath.isEmpty()) return
        try {
            val file = File(download.localSourcePath).canonicalFile
            if (file.parentFile == cacheDir.canonicalFile && file.name.startsWith("toolbox-web-image-")) {
                file.delete()
            }
        } catch (ignored: Exception) { }
    }

    /** Resolve protocol-relative and page-relative lazy image URLs into absolute URLs accessible by the download service. */
    private fun resolveDownloadUrl(value: String?): String? {
        if (value == null) return null
        val clean = value.trim()
        if (clean.isEmpty() || clean.startsWith("blob:") || clean.startsWith("data:")) return clean
        if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
        val base = if (current == null) null else current!!.webView.url
        if (base.isNullOrEmpty()) return clean
        return try {
            URI(base).resolve(clean).toString()
        } catch (ignored: Exception) {
            clean
        }
    }

    private fun capturedHeaders(url: String): String {
        val tab = current ?: return ""
        synchronized(tab.requestHeaders) {
            val headers = tab.requestHeaders[url]
            if (headers != null) return headers
        }
        synchronized(tab.mediaRequestHeaders) {
            val headers = tab.mediaRequestHeaders[MediaResourceAggregator.streamKey(url)]
            return headers ?: ""
        }
    }

    private fun requestDownload(download: PendingDownload) {
        pendingDownload = download
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        requestLegacyStorageOrStart(download)
    }

    private fun requestLegacyStorageOrStart(download: PendingDownload) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
            && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        startDownloadService(download)
    }

    private fun startDownloadService(download: PendingDownload) {
        pendingDownload = null
        // Media CDNs often do not hold the login cookies; those cookies live on the page domain.
        // Reading cookies only for the download URL can yield nothing and cause segment requests to fail.
        // Merge page and media domain cookies and pass them to the proxy.
        val cookieManager = CookieManager.getInstance()
        val pageCookies = cookieManager.getCookie(if (current == null) download.url else current!!.url)
        val mediaCookies = cookieManager.getCookie(download.url)
        val cookies = mergeCookies(pageCookies, mediaCookies)
        val downloadId = System.currentTimeMillis()
        val service = Intent(this, BrowserDownloadService::class.java)
            .setAction(BrowserDownloadService.ACTION_START)
            .putExtra(BrowserDownloadService.EXTRA_DOWNLOAD_ID, downloadId)
            .putExtra(BrowserDownloadService.EXTRA_URL, download.url)
            .putExtra(BrowserDownloadService.EXTRA_USER_AGENT, download.userAgent)
            .putExtra(BrowserDownloadService.EXTRA_COOKIES, cookies)
            .putExtra(BrowserDownloadService.EXTRA_DISPOSITION, download.contentDisposition)
            .putExtra(BrowserDownloadService.EXTRA_MIME, download.originalMimeType)
            .putExtra(BrowserDownloadService.EXTRA_FILE_NAME, download.fileName)
            .putExtra(BrowserDownloadService.EXTRA_RESOLVED_MIME, download.mimeType)
            .putExtra(BrowserDownloadService.EXTRA_AUTO_CONVERT, download.autoConvert)
            .putExtra(BrowserDownloadService.EXTRA_OUTPUT_FORMAT, download.outputFormat)
            .putExtra(BrowserDownloadService.EXTRA_REFERER, download.referer)
        service.putExtra(BrowserDownloadService.EXTRA_LOCAL_SOURCE_PATH, download.localSourcePath)
        service.putExtra(BrowserDownloadService.EXTRA_REQUEST_HEADERS, download.requestHeaders)
        service.putExtra(BrowserDownloadService.EXTRA_FALLBACK_URLS, download.fallbackUrls)
        ContextCompat.startForegroundService(this, service)
        Toast.makeText(this, L10n.text(R.string.l10n_download_started_control_it_from_notifications), Toast.LENGTH_SHORT).show()
    }

    /** Merge page and media domain cookies; retain page cookies if the media domain has none. */
    private fun mergeCookies(pageCookies: String?, mediaCookies: String?): String {
        val merged = StringBuilder()
        if (!pageCookies.isNullOrEmpty()) merged.append(pageCookies)
        if (!mediaCookies.isNullOrEmpty()) {
            if (merged.isNotEmpty()) merged.append("; ")
            merged.append(mediaCookies)
        }
        return merged.toString()
    }

    /** Provide one download entry point for image and ordinary link WebView hit types. */
    private fun showWebElementActions(view: WebView): Boolean {
        val hit = view.hitTestResult ?: return false
        val type = hit.type
        val direct = hit.extra
        if (type == WebView.HitTestResult.IMAGE_TYPE) {
            resolveTouchedImageUrl(view, direct) { resolved -> showElementMenu(view, null, resolved) }
            return true
        }
        if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            showElementMenu(view, direct, null)
            return true
        }
        if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            val handler = Handler(Looper.getMainLooper()) { message ->
                val data = message.data
                resolveTouchedImageUrl(view, data.getString("src") ?: direct) { resolved ->
                    showElementMenu(view, data.getString("url"), resolved)
                }
                true
            }
            val msg = handler.obtainMessage()
            view.requestFocusNodeHref(msg)
            return true
        }
        if (type == WebView.HitTestResult.UNKNOWN_TYPE) {
            // CSS background images are not marked IMAGE_TYPE by WebView but still need an image download menu.
            resolveTouchedImageUrl(view, null) { resolved ->
                if (!resolved.isNullOrEmpty()) showElementMenu(view, null, resolved)
            }
            return true
        }
        return false
    }

    /**
     * HitTestResult often returns only a transparent placeholder. Prefer currentSrc, data-src, srcset
     * and CSS background-image of the long-pressed node to obtain the displayed lazy-loaded image URL.
     */
    private fun resolveTouchedImageUrl(view: WebView, fallback: String?, callback: (String?) -> Unit) {
        // Use accessible HTTP(S) image URLs already supplied by WebView instead of risking adjacent-node selection through coordinate conversion.
        if (fallback != null && (fallback.startsWith("http://") || fallback.startsWith("https://"))) {
            callback(fallback)
            return
        }
        val point = lastWebTouchPoints[view]
        if (point == null || !view.settings.javaScriptEnabled) {
            callback(fallback)
            return
        }
        val dataState = "__toolboxTouchedData" + System.nanoTime()
        val script = "(()=>{const k=" + JSONObject.quote(dataState) +
            ";let e=document.elementFromPoint(" + point[0] + "," + point[1] + ");" +
            "if(!e)return '';let n=e.closest?e.closest('img,picture,source,[data-src],[data-original],[data-lazy-src]'):e;" +
            "if(!n)n=e;const c=[];const add=v=>{if(v)c.push(String(v).trim())};" +
            "const attrs=x=>{if(!x)return;['data-original','data-src','data-lazy-src','data-url','src'].forEach(a=>add(x.getAttribute&&x.getAttribute(a)));" +
            "add(x.currentSrc);let s=x.getAttribute&&x.getAttribute('srcset');if(s)add(s.split(',').pop().trim().split(/\\s+/)[0]);};" +
            "attrs(n);attrs(n.querySelector&&n.querySelector('img'));attrs(n.querySelector&&n.querySelector('source'));attrs(e);" +
            "for(let x=e;x&&x!==document;x=x.parentElement){let b=getComputedStyle(x).backgroundImage;" +
            "let m=b&&b.match(/url\\([\"']?(.*?)[\"']?\\)/);if(m)add(m[1]);}" +
            "let u=c.find(v=>/^(https?:)?\\/\\//i.test(v));if(!u)u=c.find(v=>v&&!/^data:|^blob:/i.test(v));" +
            "if(!u)u=c.find(v=>/^data:|^blob:/i.test(v));" +
            "try{u=u?new URL(u,location.href).href:''}catch(_){}" +
            "if(/^data:/i.test(u)){window[k]=u;return '" + PAGE_DATA_PREFIX + "'+k}return u||''})()"
        view.evaluateJavascript(script) { value ->
            var resolved = ""
            try {
                resolved = JSONArray("[" + value + "]").optString(0, "")
            } catch (ignored: Exception) { }
            callback(if (resolved.isEmpty()) fallback else resolved)
        }
    }

    private fun showElementMenu(view: WebView, linkUrl: String?, imageUrl: String?) {
        val labels = ArrayList<String>()
        val actions = ArrayList<Runnable>()
        val userAgent = view.settings.userAgentString
        if (!imageUrl.isNullOrEmpty()) {
            labels.add(L10n.text(R.string.l10n_download_image))
            actions.add { prepareDownload(imageUrl, userAgent, "", "", -1) }
            labels.add(L10n.text(R.string.l10n_copy_image_url))
            actions.add { copyAddress(imageUrl, L10n.text(R.string.l10n_image_url_copied)) }
        }
        if (!linkUrl.isNullOrEmpty()) {
            labels.add(L10n.text(R.string.l10n_download_linked_file))
            actions.add { prepareDownload(linkUrl, userAgent, "", "", -1) }
            labels.add(L10n.text(R.string.l10n_copy_link_url))
            actions.add { copyAddress(linkUrl, L10n.text(R.string.l10n_link_url_copied)) }
        }
        if (labels.isEmpty()) return
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_page_element))
            .setItems(labels.toTypedArray()) { _, index -> actions[index].run() }
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null).show()
    }

    private fun copyAddress(value: String, message: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(L10n.text(R.string.l10n_web_address), value))
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun readableSize(bytes: Long): String {
        if (bytes < 1024) return bytes.toString() + " B"
        var value = bytes.toDouble()
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var unit = 0
        while (value >= 1024 && unit < units.size - 1) {
            value /= 1024
            unit++
        }
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }

    private fun dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)

    /** Provide ASCII bytes directly from the String instead of copying the whole string for Base64InputStream. */
    private class StringAsciiInputStream(private val value: String) : InputStream() {
        private var position = 0

        override fun read(): Int =
            if (position < value.length) value[position++].code and 0xff else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= value.length) return -1
            val count = minOf(length, value.length - position)
            for (index in 0 until count) {
                buffer[offset + index] = value[position + index].code.toByte()
            }
            position += count
            return count
        }
    }

    private class PendingDownload(
        val url: String,
        val userAgent: String,
        val contentDisposition: String,
        val originalMimeType: String,
        val fileName: String,
        val mimeType: String,
        val autoConvert: Boolean = false,
        val outputFormat: String = "",
        val referer: String = "",
        val localSourcePath: String = "",
        val requestHeaders: String = "",
        val fallbackUrls: Array<String> = arrayOf()
    )

    private class BrowserMenuAction(
        val label: String,
        val icon: Int,
        val command: () -> Unit
    )

    private class BrowserTab(val webView: WebView) {
        var title = ""
        var url = ""
        val resources = LinkedHashSet<String>()
        val requestHeaders = LinkedHashMap<String, String>()
        val mediaRequestHeaders = LinkedHashMap<String, String>()
        /** streamKey maps to the monotonic time of the last WebView request for a stream, identifying current playback. */
        val mediaLastSeen = HashMap<String, Long>()
        /** Stream key of playing media detected by JS; may be null during MSE/blob playback or pause. */
        @Volatile
        var currentPlaybackKey: String? = null
    }

    private inner class BrowserClient : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            recordResource(view, url)
            // Never block the top-level document; a matching navigation URL would strip CSS and scripts of page context.
            // Return an empty response only for subresources such as images, scripts, iframes and XHR.
            if (!request.isForMainFrame && adBlockRules.shouldBlock(url)) return adBlockRules.blockedResponse()
            val tab = tabFor(view)
            if (tab != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                val serialized = JSONObject(request.requestHeaders).toString()
                synchronized(tab.requestHeaders) {
                    tab.requestHeaders[url] = serialized
                    while (tab.requestHeaders.size > 200) {
                        tab.requestHeaders.remove(tab.requestHeaders.keys.iterator().next())
                    }
                }
                if (isMediaResourceUrl(url)) {
                    // Playing streams continuously request HLS segments/playlists or direct ranges; the last active stream is the current media.
                    // streamKey includes URI parsing; compute once per media request rather than once per synchronized block.
                    val key = MediaResourceAggregator.streamKey(url)
                    synchronized(tab.mediaLastSeen) {
                        tab.mediaLastSeen[key] = SystemClock.elapsedRealtime()
                    }
                    synchronized(tab.mediaRequestHeaders) {
                        tab.mediaRequestHeaders[key] = serialized
                        while (tab.mediaRequestHeaders.size > 32) {
                            tab.mediaRequestHeaders.remove(tab.mediaRequestHeaders.keys.iterator().next())
                        }
                    }
                }
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("about:")) return false
            openExternal(url)
            return true
        }

        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
            if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("about:")) return false
            openExternal(url)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
            // Install network capture before page JS runs because native HLS candidate and playlist fetches occur early.
            view.evaluateJavascript(NET_CAPTURE_INSTALL, null)
            val tab = tabFor(view)
            if (tab != null) {
                tab.url = url
                synchronized(tab.resources) { tab.resources.clear() }
                synchronized(tab.requestHeaders) { tab.requestHeaders.clear() }
                synchronized(tab.mediaRequestHeaders) { tab.mediaRequestHeaders.clear() }
                synchronized(tab.mediaLastSeen) { tab.mediaLastSeen.clear() }
                tab.currentPlaybackKey = null
            }
            if (tab == current) {
                address.setText(url)
                progress.visibility = View.VISIBLE
                if (icon != null) favicon.setImageBitmap(icon)
                updateNavigation()
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (adBlockRules.isEnabled()) view.evaluateJavascript(AD_ELEMENT_HIDE_INSTALL, null)
            val tab = tabFor(view)
            if (tab != null) {
                tab.url = url
                tab.title = view.title ?: ""
            }
            historyStore.add(view.title, url)
            if (tab == current) updateNavigation()
        }
    }

    private inner class BrowserChromeClient : WebChromeClient() {
        override fun onProgressChanged(view: WebView, value: Int) {
            if (current != null && current!!.webView == view) {
                progress.setProgressCompat(value, true)
                progress.visibility = if (value >= 100) View.GONE else View.VISIBLE
            }
        }

        override fun onReceivedTitle(view: WebView, title: String) {
            val tab = tabFor(view)
            if (tab != null) tab.title = title
        }

        override fun onReceivedIcon(view: WebView, icon: Bitmap) {
            if (current != null && current!!.webView == view) favicon.setImageBitmap(icon)
            favoriteStore.updateIcon(view.url, icon)
            if (config.getBoolean(BrowserPreferences.SHOW_BOOKMARK_BAR, false)) renderBookmarkBar()
        }
    }

    private fun tabFor(view: WebView): BrowserTab? {
        for (tab in tabs) if (tab.webView == view) return tab
        return null
    }

    override fun onResume() {
        super.onResume()
        renderBookmarkBar()
        browserResumed = true
        for (tab in tabs) {
            applySettings(tab.webView)
            if (tab != current) tab.webView.onPause()
        }
        if (current != null) current!!.webView.onResume()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("web_address")?.takeIf { it.isNotBlank() }?.let(::navigate)
    }

    override fun onPause() {
        browserResumed = false
        for (tab in tabs) tab.webView.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val states = ArrayList<Bundle>()
        for (tab in tabs) {
            val state = Bundle()
            tab.webView.saveState(state)
            state.putString("toolbox_url", if (tab.url.isNullOrEmpty()) homeUrl() else tab.url)
            state.putString("toolbox_title", tab.title)
            states.add(state)
        }
        outState.putParcelableArrayList("tab_states", states)
        outState.putInt("current_tab", maxOf(0, tabs.indexOf(current)))
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        for (tab in ArrayList(tabs)) {
            tab.webView.stopLoading()
            tab.webView.destroy()
        }
        tabs.clear()
        // Stop the detection thread to avoid leaking an idle HandlerThread when the Activity is destroyed.
        sniffThread?.quitSafely()
        sniffThread = null
        sniffHandler = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ToolboxSniff"
        private const val BROWSER_STATE = "browser_state"
        private const val KEY_UA_MODE = "user_agent_mode"
        private const val KEY_CUSTOM_UA = "custom_user_agent"
        private const val UA_DEFAULT = "default"
        private const val UA_MOBILE = "mobile"
        private const val UA_DESKTOP = "desktop"
        private const val UA_CUSTOM = "custom"
        /** Keep large data URIs inside the WebView page; use a short identifier for chunked extraction on the Java side. */
        private const val PAGE_DATA_PREFIX = "toolbox-page-data:"

        /**
         * Runtime network capture wraps fetch/XHR and records media URLs requested by page JS in
         * window.__toolboxNetCapture, covering DOM blind spots caused by native HLS and CORS/TAO restrictions.
         * Idempotent: avoid wrapping a function twice, but allow reinstalling if the page replaces fetch/XHR.
         */
        private const val NET_CAPTURE_INSTALL =
            "(function(){var L=window.__toolboxNetCapture;if(!L){L=[];window.__toolboxNetCapture=L};" +
            "var R=/\\.(?:m3u8|mpd|mp4|mkv|webm|flv|mp3|m4a|aac|flac|ogg|ts|m4s|m2ts|cmfv|cmfa)(?:[?#]|$)/i;" +
            "var A=function(u){try{if(u){u=String(u);if(R.test(u)){if(L.length>=512)L.splice(0,1);L.push(new URL(u,location.href).href)}}}catch(e){}};" +
            "var F=window.fetch;if(F&&F!==window.__tbWrapFetch){window.__tbWrapFetch=F;window.fetch=function(){try{var i=arguments[0];if(typeof i==='string')A(i);else if(i&&i.url)A(i.url)}catch(e){}return F.apply(this,arguments)}};" +
            "var X=XMLHttpRequest.prototype.open;if(X&&X!==window.__tbWrapXhr){window.__tbWrapXhr=X;XMLHttpRequest.prototype.open=function(m,u){try{A(u)}catch(e){}return X.apply(this,arguments)}};})()"

        /**
         * Supplement network rules for inline ad placements. Keep selectors conservative; avoid generic class names such as .ad
         * that could hide content or break layout. Update the style tag idempotently instead of adding duplicates.
         */
        private const val AD_ELEMENT_HIDE_INSTALL =
            "(function(){var id='toolbox-ad-hide-style',s=document.getElementById(id);" +
            "if(!s){s=document.createElement('style');s.id=id;(document.head||document.documentElement).appendChild(s)};" +
            "s.textContent='.adsbygoogle,[id^=google_ads],[id^=div-gpt-ad],[data-ad-client],[data-ad-slot]," +
            "iframe[src*=\\\"doubleclick.net\\\"],iframe[src*=\\\"googlesyndication.com\\\"]' +" +
            "'{display:none!important;visibility:hidden!important}';})()"
    }
}
