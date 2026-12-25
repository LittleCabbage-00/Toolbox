package com.example.cryptoapp.Browser

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

/** Share browser and Home configuration keys to prevent inconsistent preference names between screens. */
object BrowserPreferences {
    const val CONFIG = "config"
    const val HOME_URL = "home_url"
    const val SEARCH_METHOD = "search_method"
    const val METHOD_NAME = "method_name"
    fun searchEngineName(index: Int): String = when (index) {
        1 -> L10n.text(R.string.l10n_sogou)
        2 -> L10n.text(R.string.l10n_baidu)
        3 -> L10n.text(R.string.l10n_google)
        4 -> "Yandex"
        else -> L10n.text(R.string.l10n_bing)
    }

    const val METHOD_INDEX = "method_num"
    const val BING_WALLPAPER = "bing_pic_check"
    const val SAVE_HISTORY = "save_browser_history"
    const val SHOW_SEARCH_HISTORY = "show_search_history"
    const val SHOW_BOOKMARK_BAR = "show_bookmark_bar"
    const val JAVASCRIPT_ENABLED = "javascript_enabled"
    const val BLOCK_THIRD_PARTY_COOKIES = "block_third_party_cookies"
    const val BLOCK_WEB_ADS = "block_web_ads"
    const val AD_BLOCK_UPDATED_AT = "ad_block_updated_at"
    const val THEME_MODE = "theme_mode"
    const val SNIFF_VIDEO_FORMAT = "sniff_video_format"
    const val SNIFF_AUDIO_FORMAT = "sniff_audio_format"
}
