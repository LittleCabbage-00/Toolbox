package com.example.cryptoapp

import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.cryptoapp.Activities.SettingsActivity
import com.example.cryptoapp.Utils.DataToolsEngine
import com.example.cryptoapp.Utils.UnitConverterEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguageSettingsTest {
    @Test fun switchesActivityAndHelperResourcesInBothDirections() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            var original = LocaleListCompat.getEmptyLocaleList()
            scenario.onActivity { original = AppCompatDelegate.getApplicationLocales() }
            try {
                scenario.onActivity { L10n.setLanguage("en") }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertEquals("App language", activity.getString(R.string.app_language))
                    assertEquals(activity.getString(R.string.app_language_english),
                        activity.findViewById<TextView>(R.id.languageValue).text.toString())
                    assertEquals("Settings", L10n.text(R.string.l10n_settings))
                    assertEquals("Base64 encode", DataToolsEngine.Operation.BASE64_ENCODE.title)
                    assertEquals("Length", UnitConverterEngine.categories.first().name)
                }
                scenario.onActivity { L10n.setLanguage("zh-Hans") }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertEquals("应用语言", activity.getString(R.string.app_language))
                    assertEquals(activity.getString(R.string.app_language_chinese),
                        activity.findViewById<TextView>(R.id.languageValue).text.toString())
                    assertEquals("软件设置", L10n.text(R.string.l10n_settings))
                    assertEquals("Base64 编码", DataToolsEngine.Operation.BASE64_ENCODE.title)
                    assertEquals("长度", UnitConverterEngine.categories.first().name)
                }
                scenario.onActivity { L10n.setLanguage("en") }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertEquals("App language", activity.getString(R.string.app_language))
                    assertEquals(activity.getString(R.string.app_language_english),
                        activity.findViewById<TextView>(R.id.languageValue).text.toString())
                    assertEquals("Base64 encode", DataToolsEngine.Operation.BASE64_ENCODE.title)
                }
            } finally {
                scenario.onActivity { AppCompatDelegate.setApplicationLocales(original) }
                instrumentation.waitForIdleSync()
            }
        }
    }
}
