package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Browser.BrowserHistoryEntry
import com.example.cryptoapp.Browser.BrowserHistoryStore
import com.example.cryptoapp.Browser.BrowserPreferences
import com.example.cryptoapp.R
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Search entry with shared-element-style animation and deletable history suggestions. */
class EnterSearchStringFragment : BaseActivity() {
    private val emphasized = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val historyAdapter = SearchHistoryAdapter()
    private lateinit var searchCard: MaterialCardView
    private lateinit var historyCard: MaterialCardView
    private lateinit var searchInput: EditText
    private lateinit var scrim: View
    private lateinit var historyStore: BrowserHistoryStore
    private var finishing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_enter_search_string)
        searchCard = findViewById(R.id.input_layout)
        historyCard = findViewById(R.id.searchHistoryCard)
        searchInput = findViewById(R.id.search_text_tv)
        scrim = findViewById(R.id.scrim)
        // Start with a transparent scrim; playEnterAnimation fades it in during the transition to avoid an opaque flash.
        scrim.alpha = 0f
        applyImmersiveStatusBar()
        extendScrimToStatusBar()
        historyStore = BrowserHistoryStore(this)
        val historyList = findViewById<RecyclerView>(R.id.searchHistoryList)
        // RecyclerView does not arrange children itself; without a LayoutManager it skips drawing even when data exists.
        historyList.layoutManager = LinearLayoutManager(this)
        historyList.adapter = historyAdapter
        findViewById<View>(R.id.cancelSearch).setOnClickListener { closeWithAnimation() }
        findViewById<View>(R.id.clearSearchHistory).setOnClickListener { confirmClearHistory() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                closeWithAnimation()
            }
        })
        searchInput.setOnEditorActionListener { _, actionId, event -> onEditorAction(actionId, event) }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshHistory()
            }
            override fun afterTextChanged(s: Editable?) { }
        })
        refreshHistory()
    }

    override fun onResume() {
        super.onResume()
        refreshHistory()
        // Coordinates are reliable after window attachment. Post after the first layout to avoid flashing in transparent windows.
        searchCard.post { playEnterAnimation() }
    }

    private fun refreshHistory() {
        val settings = getSharedPreferences(BrowserPreferences.CONFIG, MODE_PRIVATE)
        val visible = settings.getBoolean(BrowserPreferences.SHOW_SEARCH_HISTORY, true)
        var entries: List<BrowserHistoryEntry> = if (visible)
            historyStore.search(searchInput.text.toString())
            else ArrayList()
        if (entries.size > 6) entries = entries.subList(0, 6)
        historyAdapter.setEntries(entries)
        historyCard.visibility = if (visible && entries.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun confirmClearHistory() {
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_delete_all_history))
            .setMessage(L10n.text(R.string.l10n_this_action_cannot_be_undone))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_delete_all)) { _, _ ->
                historyStore.clear()
                refreshHistory()
            }
            .show()
    }

    private fun openHistory(entry: BrowserHistoryEntry) {
        startActivity(Intent(this, SearchActivity::class.java).putExtra("web_address", entry.url))
        finish()
    }

    /** Transparent window: the search scrim covers the status bar; icon colors follow the theme. */
    private fun applyImmersiveStatusBar() {
        window.statusBarColor = Color.TRANSPARENT
        val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val dark = nightMode == Configuration.UI_MODE_NIGHT_YES
        ViewCompat.getWindowInsetsController(window.decorView)
            ?.setAppearanceLightStatusBars(!dark)
    }

    /** Extend the scrim behind the status bar by compensating for BaseActivity's top padding with a negative topMargin. */
    private fun extendScrimToStatusBar() {
        scrim.post {
            if (isFinishing || isDestroyed) return@post
            val statusBarHeight = getStatusBarHeight()
            val params = scrim.layoutParams as android.widget.FrameLayout.LayoutParams
            params.height = scrim.height + statusBarHeight
            params.topMargin = -statusBarHeight
            scrim.layoutParams = params
        }
    }

    private fun getStatusBarHeight(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resourceId > 0) {
            val px = resources.getDimensionPixelSize(resourceId)
            if (px > 0) return px
        }
        // Fallback: read insets.
        val insets = ViewCompat.getRootWindowInsets(window.decorView)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        return if (insets == null) (24 * resources.displayMetrics.density).toInt() else insets.top
    }

    private fun playEnterAnimation() {
        // Slide the input up a fixed distance and fade in the scrim; avoid relying on transparent-window coordinates.
        val slideIn = resources.displayMetrics.heightPixels / 4f
        searchCard.translationY = slideIn
        scrim.alpha = 0f
        historyCard.alpha = 0f
        searchCard.animate().translationY(0f).setDuration(DURATION).setInterpolator(emphasized).start()
        scrim.animate().alpha(1f).setDuration(DURATION).setInterpolator(emphasized).start()
        historyCard.animate().alpha(1f).setStartDelay(100L).setDuration(220L).start()
        searchInput.requestFocus()
        searchInput.postDelayed({
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        }, 180L)
    }

    private fun onEditorAction(actionId: Int, event: KeyEvent?): Boolean {
        val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER
            && event.action == KeyEvent.ACTION_DOWN
        if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO || enter) {
            val query = searchInput.text.toString().trim()
            if (query.isNotEmpty()) {
                startActivity(Intent(this, SearchActivity::class.java).putExtra("web_address", query))
                finish()
            }
            return true
        }
        return false
    }

    private fun closeWithAnimation() {
        if (finishing) return
        finishing = true
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchInput.windowToken, 0)
        val slideOut = resources.displayMetrics.heightPixels / 4f
        searchCard.animate().translationY(slideOut).setDuration(DURATION)
            .setInterpolator(emphasized).withEndAction { finish() }.start()
        scrim.animate().alpha(0f).setDuration(DURATION).setInterpolator(emphasized).start()
        historyCard.animate().alpha(0f).setDuration(140L).start()
    }

    private inner class SearchHistoryAdapter : RecyclerView.Adapter<SearchHistoryAdapter.Holder>() {
        private val entries = ArrayList<BrowserHistoryEntry>()

        fun setEntries(values: List<BrowserHistoryEntry>) {
            entries.clear()
            entries.addAll(values)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context)
                .inflate(R.layout.item_search_history, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(entries[position])
        }

        override fun getItemCount(): Int = entries.size

        inner class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val title: TextView = itemView.findViewById(R.id.historyTitle)
            private val url: TextView = itemView.findViewById(R.id.historyUrl)

            fun bind(entry: BrowserHistoryEntry) {
                title.text = entry.title
                url.text = entry.url
                itemView.setOnClickListener { openHistory(entry) }
                itemView.findViewById<View>(R.id.deleteHistory).setOnClickListener {
                    historyStore.delete(entry.id)
                    refreshHistory()
                }
            }
        }
    }

    companion object {
        private const val DURATION = 280L
    }
}
