package com.example.cryptoapp.Base

import android.os.Bundle
import android.util.Log
import android.view.MenuItem
import android.view.View
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.graphics.ColorUtils
import com.example.cryptoapp.R
import com.example.cryptoapp.L10n
import com.example.cryptoapp.Browser.BrowserPreferences
import com.google.android.material.shape.MaterialShapeDrawable

/**
 * Lightweight base class for all pages, handling lifecycle registration and consistent Back behavior.
 * Each Activity handles page-specific behavior (such as the home drawer) so the base class does not depend on a layout.
 */
open class BaseActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val themeMode = getSharedPreferences(BrowserPreferences.CONFIG, MODE_PRIVATE)
            .getString(BrowserPreferences.THEME_MODE, "system")
        AppCompatDelegate.setDefaultNightMode(when (themeMode) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        })
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        L10n.onActivityCreated()
        Log.d("BaseActivity", javaClass.simpleName)
        ActivityCollector.addActivity(this)
    }

    override fun onDestroy() {
        ActivityCollector.removeActivity(this)
        super.onDestroy()
    }

    override fun setContentView(view: View) {
        super.setContentView(view)
        applyEdgeToEdge(view)
        applyResponsiveWidth(view)
    }

    /**
     * Limit responsive_content to 840dp. Phones remain full width;
     * center on large and landscape screens to avoid excessively long inputs and cards.
     */
    private fun applyResponsiveWidth(root: View) {
        val content = root.findViewWithTag<View>("responsive_content") ?: return
        val originalWidth = content.layoutParams.width
        val originalGravity = when (val params = content.layoutParams) {
            is FrameLayout.LayoutParams -> params.gravity
            is LinearLayout.LayoutParams -> params.gravity
            else -> Gravity.NO_GRAVITY
        }
        val originallyCentered = (content.layoutParams as? RelativeLayout.LayoutParams)
            ?.rules?.get(RelativeLayout.CENTER_HORIZONTAL) != 0
        var updatePosted = false

        fun updateWidthAfterLayout() {
            if (updatePosted) return
            updatePosted = true
            // Changing LayoutParams triggers layout again; defer until this layout pass finishes to avoid requestLayout warnings and jitter.
            root.post {
                updatePosted = false
                val available = root.width
                if (available <= 0) return@post
                val threshold = (600 * resources.displayMetrics.density).toInt()
                val maxWidth = (840 * resources.displayMetrics.density).toInt()
                val horizontalPadding = (48 * resources.displayMetrics.density).toInt()
                val targetWidth = if (available >= threshold) {
                    minOf(maxWidth, (available - horizontalPadding).coerceAtLeast(1))
                } else {
                    originalWidth
                }
                if (content.layoutParams.width == targetWidth) return@post
                content.layoutParams = content.layoutParams.apply {
                    width = targetWidth
                    when (this) {
                        is FrameLayout.LayoutParams -> gravity = if (available >= threshold) {
                            Gravity.CENTER_HORIZONTAL
                        } else originalGravity
                        is LinearLayout.LayoutParams -> gravity = if (available >= threshold) {
                            Gravity.CENTER_HORIZONTAL
                        } else originalGravity
                        is RelativeLayout.LayoutParams -> if (available >= threshold || originallyCentered) {
                            addRule(RelativeLayout.CENTER_HORIZONTAL, RelativeLayout.TRUE)
                        } else {
                            removeRule(RelativeLayout.CENTER_HORIZONTAL)
                        }
                    }
                }
            }
        }

        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateWidthAfterLayout() }
        updateWidthAfterLayout()
    }

    override fun setContentView(layoutResID: Int) {
        setContentView(layoutInflater.inflate(layoutResID, null))
    }

    /**
     * Edge-to-edge is enabled by default from Android 15. Keep the background under system bars, applying safe insets
     * only to toolbars, bottom bars and ordinary content so full-screen imagery is not pushed inside the safe area.
     */
    private fun applyEdgeToEdge(root: View) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // findViewById is a Java platform type. Without explicit nullable types, Kotlin may infer the Elvis
        // right side as non-null View and insert a runtime null check when a fallback ID is absent.
        // Pages may not have a top or bottom bar, so preserve true nullable semantics here.
        val topBar: View? = root.findViewById<View>(R.id.toolbar)
            ?: root.findViewById<View>(R.id.browserToolbar)
        val bottomBar: View? = root.findViewById<View>(R.id.browserBottomBar)
            ?: root.findViewById<View>(R.id.nav_bottom)
        val fullScreenBackground = root.findViewById<View>(R.id.image_bing) != null

        // Status bar icon color should follow the toolbar background when transparent; Home defaults to light icons.
        topBar?.post {
            val color = when (val background = topBar.background) {
                is ColorDrawable -> background.color
                is MaterialShapeDrawable -> background.fillColor?.defaultColor ?: Color.TRANSPARENT
                else -> Color.TRANSPARENT
            }
            val lightBackground = Color.alpha(color) > 0 && ColorUtils.calculateLuminance(color) > 0.5
            ViewCompat.getWindowInsetsController(root)?.isAppearanceLightStatusBars = lightBackground
        }

        val rootLeft = root.paddingLeft
        val rootTop = root.paddingTop
        val rootRight = root.paddingRight
        val rootBottom = root.paddingBottom
        val topPadding = topBar?.paddingTop ?: 0
        val topHeight = topBar?.layoutParams?.height ?: 0
        val bottomPadding = bottomBar?.paddingBottom ?: 0
        val bottomHeight = bottomBar?.layoutParams?.height ?: 0

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val left = maxOf(bars.left, cutout.left)
            val top = maxOf(bars.top, cutout.top)
            val right = maxOf(bars.right, cutout.right)
            val bottom = maxOf(bars.bottom, cutout.bottom)

            topBar?.let { bar ->
                bar.setPadding(bar.paddingLeft, topPadding + top, bar.paddingRight, bar.paddingBottom)
                if (topHeight > 0) bar.layoutParams = bar.layoutParams.apply { height = topHeight + top }
            }
            bottomBar?.let { bar ->
                bar.setPadding(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bottomPadding + bottom)
                if (bottomHeight > 0) bar.layoutParams = bar.layoutParams.apply { height = bottomHeight + bottom }
            }
            if (!fullScreenBackground) {
                root.setPadding(rootLeft + left, rootTop + if (topBar == null) top else 0, rootRight + right,
                    if (bottomBar == null) rootBottom + bottom else rootBottom)
            }
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
