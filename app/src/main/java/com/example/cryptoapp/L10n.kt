package com.example.cryptoapp

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** Resource lookup for services, adapters and non-Activity helper classes. */
object L10n {
    @Volatile private var application: Application? = null
    @Volatile private var activityLocalesInitialized = false

    private data class CachedContext(val config: Configuration, val tags: String, val context: Context)
    @Volatile private var cachedContext: CachedContext? = null

    internal fun initialize(app: Application) {
        application = app
    }

    // AppCompat loads stored locales when the first Activity attaches on Android 12 and older.
    internal fun onActivityCreated() {
        activityLocalesInitialized = true
    }

    private fun localizedContext(app: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return app
        if (!activityLocalesInitialized) return ContextCompat.getContextForLanguage(app)
        val locales = AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return app
        val tags = locales.toLanguageTags()
        val currentConfig = app.resources.configuration
        cachedContext?.let { cached ->
            if (cached.tags == tags && cached.config == currentConfig) return cached.context
        }
        synchronized(this) {
            cachedContext?.let { cached ->
                if (cached.tags == tags && cached.config == currentConfig) return cached.context
            }
            val originalConfig = Configuration(currentConfig)
            val override = Configuration(originalConfig)
            override.setLocales(LocaleList.forLanguageTags(tags))
            val context = app.createConfigurationContext(override)
            cachedContext = CachedContext(originalConfig, tags, context)
            return context
        }
    }

    @JvmStatic
    fun text(@StringRes resource: Int, vararg args: Any?): String {
        val context = localizedContext(checkNotNull(application) { "Toolbox application not initialized" })
        return if (args.isEmpty()) context.getString(resource) else context.getString(resource, *args)
    }

    /**
     * Pure engines also run in host JVM tests without Android resources. Only that
     * environment uses the English fallback; installed apps always read resources.
     */
    @JvmStatic
    fun textOr(@StringRes resource: Int, fallback: String, vararg args: Any?): String {
        if (application != null) return text(resource, *args)
        return if (args.isEmpty()) fallback else String.format(Locale.ROOT, fallback, *args)
    }

    fun matchesSupportedTranslation(@StringRes resource: Int, value: String): Boolean {
        val app = checkNotNull(application)
        return listOf("en", "zh-Hans").any { tag ->
            val config = Configuration(app.resources.configuration)
            config.setLocales(LocaleList.forLanguageTags(tag))
            app.createConfigurationContext(config).getString(resource) == value
        }
    }

    /** An empty locale list means follow the device language. */
    fun selectedLanguage(): String = AppCompatDelegate.getApplicationLocales()[0]?.language.orEmpty()

    fun setLanguage(tag: String) {
        cachedContext = null
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList()
            else LocaleListCompat.forLanguageTags(tag)
        )
    }
}
