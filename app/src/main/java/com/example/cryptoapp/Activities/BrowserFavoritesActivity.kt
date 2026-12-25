package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.ItemTouchHelper
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Browser.BrowserFavorite
import com.example.cryptoapp.Browser.BrowserFavoriteFolder
import com.example.cryptoapp.Browser.BrowserFavoriteStore
import com.example.cryptoapp.databinding.ActivityBrowserHistoryBinding
import com.example.cryptoapp.databinding.ItemBrowserHistoryBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.button.MaterialButton

/** Browser bookmarks support editing, folders and search. */
class BrowserFavoritesActivity : BaseActivity() {
    private lateinit var binding: ActivityBrowserHistoryBinding
    private lateinit var store: BrowserFavoriteStore
    private val adapter = FavoriteAdapter(::open, ::edit, ::delete) { orderedIds -> store.reorder(orderedIds) }
    private lateinit var folderBar: LinearLayout
    private var selectedFolderId: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBrowserHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = BrowserFavoriteStore(this)
        binding.toolbar.title = L10n.text(R.string.l10n_bookmarks)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.menu.add(L10n.text(R.string.l10n_new_folder)).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        binding.toolbar.setOnMenuItemClickListener { createFolder(); true }
        binding.searchInput.hint = L10n.text(R.string.l10n_search_bookmarks_or_urls)
        addFolderNavigation()
        binding.historyList.layoutManager = LinearLayoutManager(this)
        binding.historyList.adapter = adapter
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(view: RecyclerView, source: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean =
                adapter.move(source.bindingAdapterPosition, target.bindingAdapterPosition)
            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun onSelectedChanged(holder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(holder, actionState)
                holder?.itemView?.alpha = if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) 0.76f else 1f
            }
            override fun clearView(view: RecyclerView, holder: RecyclerView.ViewHolder) {
                super.clearView(view, holder)
                holder.itemView.alpha = 1f
                adapter.persistOrder()
            }
            override fun isLongPressDragEnabled() = true
        }).attachToRecyclerView(binding.historyList)
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        binding.clearAllButton.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_clear_all_bookmarks))
                .setNegativeButton(L10n.text(R.string.l10n_cancel), null).setPositiveButton(L10n.text(R.string.l10n_clear)) { _, _ -> store.clear(); refresh() }.show()
        }
        refresh()
        binding.historyList.post { message(L10n.text(R.string.l10n_touch_and_hold_a_bookmark_then_drag_to_reorder_it)) }
    }

    private fun refresh() {
        val values = store.search(binding.searchInput.text?.toString().orEmpty())
            .filter { it.folderId == selectedFolderId }
        adapter.submitList(values)
        binding.emptyView.visibility = if (values.isEmpty()) View.VISIBLE else View.GONE
        binding.emptyView.text = if (selectedFolderId == null) L10n.text(R.string.l10n_no_bookmarks_on_the_bookmark_bar) else L10n.text(R.string.l10n_no_bookmarks_in_this_folder)
        binding.clearAllButton.isEnabled = store.getAll().isNotEmpty()
    }

    /** Chrome-style bookmark hierarchy: root and each folder are peer entries; show only the active level. */
    private fun addFolderNavigation() {
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
        }
        folderBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        scroll.addView(folderBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        (binding.root as LinearLayout).addView(scroll, 2)
        renderFolderNavigation()
    }

    private fun renderFolderNavigation() {
        if (!::folderBar.isInitialized) return
        folderBar.removeAllViews()
        addFolderTab(L10n.text(R.string.l10n_bookmark_bar), null)
        store.getFolders().forEach { folder -> addFolderTab(folder.name, folder.id) }
    }

    private fun addFolderTab(name: String, folderId: Long?) {
        val selected = folderId == selectedFolderId
        val tab = MaterialButton(this).apply {
            text = name; isCheckable = true; isChecked = selected; minWidth = 0
            setIconResource(if (folderId == null) com.example.cryptoapp.R.drawable.ic_bookmark_24 else com.example.cryptoapp.R.drawable.file_folder)
            iconSize = dp(18); iconPadding = dp(4)
            contentDescription = if (folderId == null) L10n.text(R.string.l10n_bookmark_bar_root) else L10n.text(R.string.l10n_bookmark_folder, name)
            setOnClickListener { selectedFolderId = folderId; renderFolderNavigation(); refresh() }
        }
        folderBar.addView(tab, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT).apply {
            marginEnd = dp(6)
        })
    }

    private fun createFolder() {
        val input = EditText(this).apply { hint = L10n.text(R.string.l10n_example_frequently_visited_sites); setSingleLine() }
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_new_bookmark_folder)).setView(input)
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null).setPositiveButton(L10n.text(R.string.l10n_create)) { _, _ ->
                val folder = store.addFolder(input.text?.toString().orEmpty())
                if (folder == null) message(L10n.text(R.string.l10n_folder_name_is_empty_or_already_exists)) else {
                    selectedFolderId = folder.id
                    renderFolderNavigation(); refresh(); message(L10n.text(R.string.l10n_folder_created))
                }
            }.show()
    }

    private fun edit(item: BrowserFavorite) {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), 0, dp(24), 0) }
        val title = EditText(this).apply { hint = L10n.text(R.string.l10n_name); setText(item.title); setSingleLine() }
        val url = EditText(this).apply { hint = L10n.text(R.string.l10n_url); setText(item.url); setSingleLine() }
        val folders = listOf<BrowserFavoriteFolder?>(null) + store.getFolders()
        val folderNames = folders.map { it?.name ?: L10n.text(R.string.l10n_uncategorized_root) }
        val folder = Spinner(this).apply { adapter = ArrayAdapter(this@BrowserFavoritesActivity, android.R.layout.simple_spinner_dropdown_item, folderNames) }
        folder.setSelection(folders.indexOfFirst { it?.id == item.folderId }.coerceAtLeast(0))
        content.addView(title); content.addView(url); content.addView(folder)
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_edit_bookmark)) .setView(content)
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null).setPositiveButton(L10n.text(R.string.l10n_save)) { _, _ ->
                runCatching { store.update(item.id, title.text.toString(), url.text.toString(), folders[folder.selectedItemPosition]?.id) }
                    .onSuccess { refresh(); message(L10n.text(R.string.l10n_bookmark_updated)) }.onFailure { message(it.message ?: L10n.text(R.string.l10n_save_failed)) }
            }.show()
    }

    private fun open(item: BrowserFavorite) {
        // Avoid Activity Result: some ROMs resume the parent early if bottom sheet dismissal and result delivery coincide.
        // singleTop brings the existing browser forward and passes the URL to onNewIntent for loading.
        startActivity(Intent(this, SearchActivity::class.java)
            .putExtra("web_address", item.url)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
    private fun delete(item: BrowserFavorite) { store.delete(item.id); refresh() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun message(value: String) = Snackbar.make(binding.root, value, Snackbar.LENGTH_SHORT).show()
}

private class FavoriteAdapter(
    private val onOpen: (BrowserFavorite) -> Unit, private val onEdit: (BrowserFavorite) -> Unit,
    private val onDelete: (BrowserFavorite) -> Unit,
    private val onOrderChanged: (List<Long>) -> Unit
) : ListAdapter<BrowserFavorite, FavoriteAdapter.Holder>(object : DiffUtil.ItemCallback<BrowserFavorite>() {
    override fun areItemsTheSame(a: BrowserFavorite, b: BrowserFavorite) = a.id == b.id
    override fun areContentsTheSame(a: BrowserFavorite, b: BrowserFavorite) = a == b
}) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(ItemBrowserHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
    fun move(from: Int, to: Int): Boolean {
        if (from !in currentList.indices || to !in currentList.indices || from == to) return false
        val reordered = currentList.toMutableList()
        val item = reordered.removeAt(from); reordered.add(to, item)
        submitList(reordered)
        return true
    }
    fun persistOrder() = onOrderChanged(currentList.map { it.id })
    inner class Holder(private val binding: ItemBrowserHistoryBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: BrowserFavorite) = with(binding) {
            titleText.text = item.title; urlText.text = item.url
            timeText.text = L10n.text(R.string.l10n_bookmarks_135, if (item.folderId == null) L10n.text(R.string.l10n_root) else L10n.text(R.string.l10n_bookmarks_in_folder))
            editButton.visibility = View.VISIBLE; root.setOnClickListener { onOpen(item) }
            editButton.setOnClickListener { onEdit(item) }; deleteButton.setOnClickListener { onDelete(item) }
        }
    }
}
