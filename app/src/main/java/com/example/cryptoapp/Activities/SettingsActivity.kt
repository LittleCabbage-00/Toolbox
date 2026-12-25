package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Bing.BingWallpaperDay
import com.example.cryptoapp.Bing.BingWallpaperRepository
import com.example.cryptoapp.Bing.Orientation
import com.example.cryptoapp.Bing.SaveResult
import com.example.cryptoapp.Browser.BrowserHistoryStore
import com.example.cryptoapp.Browser.BrowserPreferences
import com.example.cryptoapp.Browser.AdBlockRuleStore
import com.example.cryptoapp.databinding.SettingsActivityBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.text.DateFormat
import java.util.Date

/** Settings screen. Each option corresponds to actual browser or home-screen behavior. */
class SettingsActivity : BaseActivity() {
    private lateinit var binding: SettingsActivityBinding
    private val preferences by lazy {
        getSharedPreferences(BrowserPreferences.CONFIG, Context.MODE_PRIVATE)
    }
    private val adBlockRules by lazy { AdBlockRuleStore.get(this) }

    /** API 28 and below needs WRITE_EXTERNAL_STORAGE for public folder saves; MediaStore on API 29+ does not. */
    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) saveTodayWallpaper() else message(L10n.text(R.string.l10n_storage_permission_denied_cannot_save_wallpaper)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = SettingsActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        bindCurrentValues()
        binding.wallpaperSwitch.setOnCheckedChangeListener { _, value -> save(BrowserPreferences.BING_WALLPAPER, value) }
        binding.saveTodayWallpaperButton.setOnClickListener { saveTodayWallpaper() }
        binding.openWallpaperGalleryButton.setOnClickListener {
            startActivity(Intent(this, BingWallpaperGalleryActivity::class.java))
        }
        binding.languageRow.setOnClickListener { showLanguagePicker() }
        binding.themeModeRow.setOnClickListener { showThemePicker() }
        binding.saveHistorySwitch.setOnCheckedChangeListener { _, value ->
            save(BrowserPreferences.SAVE_HISTORY, value)
        }
        binding.showSearchHistorySwitch.setOnCheckedChangeListener { _, value -> save(BrowserPreferences.SHOW_SEARCH_HISTORY, value) }
        binding.showBookmarkBarSwitch.setOnCheckedChangeListener { _, value -> save(BrowserPreferences.SHOW_BOOKMARK_BAR, value) }
        binding.javascriptSwitch.setOnCheckedChangeListener { _, value -> save(BrowserPreferences.JAVASCRIPT_ENABLED, value) }
        binding.blockThirdPartyCookiesSwitch.setOnCheckedChangeListener { _, value -> save(BrowserPreferences.BLOCK_THIRD_PARTY_COOKIES, value) }
        binding.adBlockSwitch.setOnCheckedChangeListener { _, value ->
            adBlockRules.setEnabled(value)
            bindAdBlockStatus()
        }
        binding.updateAdBlockRulesButton.setOnClickListener { updateAdBlockRules() }
        binding.videoFormatRow.setOnClickListener { showMediaFormatPicker(video = true) }
        binding.audioFormatRow.setOnClickListener { showMediaFormatPicker(video = false) }
        binding.searchEngineRow.setOnClickListener { showSearchEnginePicker() }
        binding.homepageRow.setOnClickListener { showHomepageEditor() }
        binding.clearHistoryButton.setOnClickListener { confirmClearHistory() }
        binding.openHistoryButton.setOnClickListener {
            startActivity(Intent(this, BrowserHistoryActivity::class.java))
        }
        binding.clearBrowserDataButton.setOnClickListener { confirmClearBrowserData() }
    }

    private fun bindCurrentValues() = with(binding) {
        languageValue.text = languageLabels()[selectedLanguageIndex()]
        wallpaperSwitch.isChecked = preferences.getBoolean(BrowserPreferences.BING_WALLPAPER, true)
        themeModeValue.text = when (preferences.getString(BrowserPreferences.THEME_MODE, "system")) {
            "light" -> L10n.text(R.string.l10n_light)
            "dark" -> L10n.text(R.string.l10n_dark)
            else -> L10n.text(R.string.l10n_use_system_setting)
        }
        saveHistorySwitch.isChecked = preferences.getBoolean(BrowserPreferences.SAVE_HISTORY, true)
        showSearchHistorySwitch.isChecked = preferences.getBoolean(BrowserPreferences.SHOW_SEARCH_HISTORY, true)
        showBookmarkBarSwitch.isChecked = preferences.getBoolean(BrowserPreferences.SHOW_BOOKMARK_BAR, false)
        javascriptSwitch.isChecked = preferences.getBoolean(BrowserPreferences.JAVASCRIPT_ENABLED, true)
        blockThirdPartyCookiesSwitch.isChecked = preferences.getBoolean(BrowserPreferences.BLOCK_THIRD_PARTY_COOKIES, true)
        adBlockSwitch.isChecked = adBlockRules.isEnabled()
        bindAdBlockStatus()
        videoFormatValue.text = preferences.getString(BrowserPreferences.SNIFF_VIDEO_FORMAT, "mp4")?.uppercase()
        audioFormatValue.text = preferences.getString(BrowserPreferences.SNIFF_AUDIO_FORMAT, "mp3")?.uppercase()
        searchEngineValue.text = BrowserPreferences.searchEngineName(preferences.getInt(BrowserPreferences.METHOD_INDEX, 0))
        homepageValue.text = preferences.getString(BrowserPreferences.HOME_URL, "https://cn.bing.com")
        clearHistoryButton.isEnabled = BrowserHistoryStore(this@SettingsActivity).getAll().isNotEmpty()
    }

    private fun bindAdBlockStatus() {
        val status = adBlockRules.status()
        val time = if (status.updatedAt > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(status.updatedAt)) else L10n.text(R.string.l10n_bundled_with_app)
        binding.adBlockStatusValue.text = L10n.text(R.string.l10n_network_rules, status.source, status.count, time)
    }

    private fun updateAdBlockRules() {
        binding.updateAdBlockRulesButton.isEnabled = false
        binding.updateAdBlockRulesButton.text = L10n.text(R.string.l10n_updating_rules)
        Thread {
            val result = adBlockRules.update()
            runOnUiThread {
                binding.updateAdBlockRulesButton.isEnabled = true
                binding.updateAdBlockRulesButton.text = L10n.text(R.string.l10n_update_ad_blocking_rules)
                bindAdBlockStatus()
                message(result.message)
            }
        }.start()
    }

    private fun showSearchEnginePicker() {
        val engines = listOf(
            SearchEngine(L10n.text(R.string.l10n_bing), "https://cn.bing.com", "https://cn.bing.com/search?q="),
            SearchEngine(L10n.text(R.string.l10n_sogou), "https://www.sogou.com", "https://www.sogou.com/web?query="),
            SearchEngine(L10n.text(R.string.l10n_baidu), "https://www.baidu.com", "https://www.baidu.com/s?wd="),
            SearchEngine(L10n.text(R.string.l10n_google), "https://www.google.com", "https://www.google.com/search?q="),
            SearchEngine("Yandex", "https://yandex.com", "https://yandex.com/search/?text=")
        )
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_default_search_engine))
            .setSingleChoiceItems(engines.map { it.name }.toTypedArray(), preferences.getInt(BrowserPreferences.METHOD_INDEX, 0)) { dialog, index ->
                val selected = engines[index]
                preferences.edit()
                    .putString(BrowserPreferences.HOME_URL, selected.homeUrl)
                    .putString(BrowserPreferences.SEARCH_METHOD, selected.searchUrl)
                    .putInt(BrowserPreferences.METHOD_INDEX, index).apply()
                binding.searchEngineValue.text = selected.name
                binding.homepageValue.text = selected.homeUrl
                dialog.dismiss()
            }.setNegativeButton(L10n.text(R.string.l10n_cancel), null).show()
    }

    private fun languageLabels() = arrayOf(
        getString(R.string.app_language_system),
        getString(R.string.app_language_english),
        getString(R.string.app_language_chinese)
    )

    private fun selectedLanguageIndex(): Int = when (L10n.selectedLanguage()) {
        "en" -> 1
        "zh" -> 2
        else -> 0
    }

    private fun showLanguagePicker() {
        val tags = arrayOf("", "en", "zh-Hans")
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_language)
            .setSingleChoiceItems(languageLabels(), selectedLanguageIndex()) { dialog, index ->
                dialog.dismiss()
                L10n.setLanguage(tags[index])
            }
            .setNegativeButton(R.string.l10n_cancel, null)
            .show()
    }

    private fun showThemePicker() {
        val values = arrayOf("system", "light", "dark")
        val labels = arrayOf(L10n.text(R.string.l10n_use_system_setting), L10n.text(R.string.l10n_light), L10n.text(R.string.l10n_dark))
        val current = values.indexOf(preferences.getString(BrowserPreferences.THEME_MODE, "system")).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(L10n.text(R.string.l10n_appearance_theme))
            .setSingleChoiceItems(labels, current) { dialog, index ->
                preferences.edit().putString(BrowserPreferences.THEME_MODE, values[index]).apply()
                binding.themeModeValue.text = labels[index]
                dialog.dismiss()
                recreate()
            }
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .show()
    }

    private fun showMediaFormatPicker(video: Boolean) {
        val values = if (video) arrayOf("mp4", "mkv") else arrayOf("mp3", "m4a", "flac")
        val labels = values.map(String::uppercase).toTypedArray()
        val key = if (video) BrowserPreferences.SNIFF_VIDEO_FORMAT else BrowserPreferences.SNIFF_AUDIO_FORMAT
        val current = values.indexOf(preferences.getString(key, values[0])).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(if (video) L10n.text(R.string.l10n_automatic_video_conversion_format) else L10n.text(R.string.l10n_automatic_audio_conversion_format))
            .setSingleChoiceItems(labels, current) { dialog, index ->
                preferences.edit().putString(key, values[index]).apply()
                if (video) binding.videoFormatValue.text = labels[index] else binding.audioFormatValue.text = labels[index]
                dialog.dismiss()
            }.setNegativeButton(L10n.text(R.string.l10n_cancel), null).show()
    }

    private fun showHomepageEditor() {
        val editor = EditText(this).apply {
            setText(preferences.getString(BrowserPreferences.HOME_URL, "https://cn.bing.com"))
            setSelectAllOnFocus(true)
        }
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_custom_browser_homepage)).setView(editor)
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_save)) { _, _ ->
                val value = editor.text.toString().trim()
                val url = if (value.startsWith("http://") || value.startsWith("https://")) value else "https://$value"
                preferences.edit().putString(BrowserPreferences.HOME_URL, url).apply()
                binding.homepageValue.text = url
            }.show()
    }

    private fun confirmClearHistory() {
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_clear_all_history))
            .setMessage(L10n.text(R.string.l10n_deleted_items_cannot_be_recovered))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_clear)) { _, _ ->
                BrowserHistoryStore(this).clear()
                binding.clearHistoryButton.isEnabled = false
                message(L10n.text(R.string.l10n_history_cleared))
            }.show()
    }

    private fun confirmClearBrowserData() {
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_clear_browsing_data))
            .setMessage(L10n.text(R.string.l10n_this_deletes_cookies_http_cache_and_local_web_storag))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_clear_341)) { _, _ ->
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                WebView(this).apply { clearCache(true); destroy() }
                message(L10n.text(R.string.l10n_browsing_data_cleared))
            }.show()
    }

    private fun save(key: String, value: Boolean) = preferences.edit().putBoolean(key, value).apply()
    private fun message(value: String) = Snackbar.make(binding.root, value, Snackbar.LENGTH_SHORT).show()

    /** Manually save today's landscape UHD wallpaper and optional portrait image. Ask before replacing an existing file. */
    private fun saveTodayWallpaper() {
        // API 28 and below requires storage permission to write public pictures; API 29+ uses MediaStore without permission.
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
            && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val repo = BingWallpaperRepository.get(this)
        val includePortrait = false
        repo.ensureTodayUhd({ day ->
            saveDayWithDedup(repo, day, Orientation.LANDSCAPE)
            if (includePortrait) saveDayWithDedup(repo, day, Orientation.PORTRAIT)
        }, { message(L10n.text(R.string.l10n_save_failed_check_the_network)) })
    }

    private fun saveDayWithDedup(repo: BingWallpaperRepository, day: BingWallpaperDay, orientation: Orientation) {
        repo.saveDayWithDedup(day, orientation,
            onDuplicate = { showReplaceDialog(repo, day, orientation) },
            onResult = { result -> message(result.toLabel()) })
    }

    private fun showReplaceDialog(repo: BingWallpaperRepository, day: BingWallpaperDay, orientation: Orientation) {
        MaterialAlertDialogBuilder(this)
            .setTitle(L10n.text(R.string.l10n_image_already_saved))
            .setMessage(L10n.text(R.string.l10n_this_wallpaper_is_already_in_pictures_toolbox_replac, day.startDate))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_replace)) { _, _ ->
                repo.saveDayForce(day, orientation) { result -> message(result.toLabel()) }
            }
            .show()
    }

    private fun SaveResult.toLabel(): String = when (this) {
        SaveResult.SAVED -> L10n.text(R.string.l10n_saved_to_pictures_toolbox)
        SaveResult.ALREADY_SAVED -> L10n.text(R.string.l10n_already_saved)
        SaveResult.FAILED -> L10n.text(R.string.l10n_save_failed)
    }

    private data class SearchEngine(val name: String, val homeUrl: String, val searchUrl: String)
}
