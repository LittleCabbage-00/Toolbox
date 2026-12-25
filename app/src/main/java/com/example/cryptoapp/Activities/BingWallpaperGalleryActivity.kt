package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Bing.BingWallpaperDay
import com.example.cryptoapp.Bing.BingWallpaperRepository
import com.example.cryptoapp.Bing.Orientation
import com.example.cryptoapp.Bing.SaveResult
import com.example.cryptoapp.R
import com.example.cryptoapp.databinding.ActivityBingWallpaperGalleryBinding
import com.example.cryptoapp.databinding.ItemBingWallpaperBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar

/** Bing daily gallery: the last 14 days as Material cards, with previews filled by background prefetch. */
class BingWallpaperGalleryActivity : BaseActivity() {
    private lateinit var binding: ActivityBingWallpaperGalleryBinding
    private val repo by lazy { BingWallpaperRepository.get(this) }
    private val adapter = GalleryAdapter(::openDetail, ::saveCard)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBingWallpaperGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val span = if (resources.configuration.screenWidthDp >= 600) 2 else 1
        binding.galleryList.layoutManager = GridLayoutManager(this, span)
        binding.galleryList.adapter = adapter

        // After background prefetch completes for a date, refresh only its card without resetting scrolling.
        repo.setPrefetchListener { date ->
            val index = adapter.currentList.indexOfFirst { it.startDate == date }
            if (index >= 0) adapter.notifyItemChanged(index)
        }
        load()
    }

    override fun onDestroy() {
        repo.setPrefetchListener(null)
        binding.galleryList.adapter = null
        super.onDestroy()
    }

    private fun load() {
        val days = repo.allDays()
        if (days != null) show(days)
        else repo.fetchDays { show(it) }
    }

    private fun show(days: List<BingWallpaperDay>) {
        if (isFinishing || isDestroyed) return
        adapter.submitList(days)
        binding.emptyView.visibility = if (days.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openDetail(day: BingWallpaperDay) {
        startActivity(Intent(this, BingWallpaperDetailActivity::class.java)
            .putExtra(BingWallpaperDetailActivity.EXTRA_START_DATE, day.startDate))
    }

    /** Card UHD save button: ask whether to replace an existing image, otherwise save directly. */
    private fun saveCard(day: BingWallpaperDay) {
        repo.saveDayWithDedup(day, Orientation.LANDSCAPE,
            onDuplicate = { showReplaceDialog(day, Orientation.LANDSCAPE) },
            onResult = { result -> toastSaveResult(result) })
    }

    private fun showReplaceDialog(day: BingWallpaperDay, orientation: Orientation) {
        MaterialAlertDialogBuilder(this)
            .setTitle(L10n.text(R.string.l10n_image_already_saved))
            .setMessage(L10n.text(R.string.l10n_this_wallpaper_is_already_in_pictures_toolbox_replac, day.startDate))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_replace)) { _, _ ->
                repo.saveDayForce(day, orientation) { result -> toastSaveResult(result) }
            }
            .show()
    }

    private fun toastSaveResult(result: SaveResult) {
        val text = when (result) {
            SaveResult.SAVED -> L10n.text(R.string.l10n_saved_to_pictures_toolbox)
            SaveResult.ALREADY_SAVED -> L10n.text(R.string.l10n_already_saved)
            SaveResult.FAILED -> L10n.text(R.string.l10n_save_failed)
        }
        if (!isFinishing && !isDestroyed) {
            Snackbar.make(binding.root, text, Snackbar.LENGTH_SHORT).show()
        }
    }

    private class GalleryAdapter(
        private val onOpen: (BingWallpaperDay) -> Unit,
        private val onSave: (BingWallpaperDay) -> Unit
    ) : ListAdapter<BingWallpaperDay, GalleryAdapter.Holder>(Diff) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            ItemBingWallpaperBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

        override fun onViewRecycled(holder: Holder) {
            holder.invalidate()
            super.onViewRecycled(holder)
        }

        inner class Holder(private val binding: ItemBingWallpaperBinding) :
            RecyclerView.ViewHolder(binding.root) {

            private var bindGeneration = 0L

            fun invalidate() {
                bindGeneration++
                binding.preview.setImageDrawable(null)
            }

            fun bind(day: BingWallpaperDay) = with(binding) {
                val generation = ++bindGeneration
                preview.setImageDrawable(null)
                placeholder.visibility = View.VISIBLE
                dateText.text = formatDate(day.startDate)
                copyrightText.text = day.copyright

                val file = day.landscapeUhdFile(BingWallpaperRepository.get(itemView.context).cacheDir)
                if (file.exists()) {
                    BingWallpaperRepository.get(itemView.context)
                        .decodePreviewAsync(day, file, 480) { bitmap ->
                            val pos = bindingAdapterPosition
                            if (generation == bindGeneration && pos != RecyclerView.NO_POSITION && bitmap != null) {
                                placeholder.visibility = View.GONE
                                preview.setImageBitmap(bitmap)
                            }
                        }
                } else {
                    placeholder.visibility = View.VISIBLE
                    preview.setImageDrawable(null)
                }

                saveUhdButton.setOnClickListener { onSave(day) }
                root.setOnClickListener { onOpen(day) }
            }
        }

        private object Diff : DiffUtil.ItemCallback<BingWallpaperDay>() {
            override fun areItemsTheSame(old: BingWallpaperDay, new: BingWallpaperDay) =
                old.startDate == new.startDate
            override fun areContentsTheSame(old: BingWallpaperDay, new: BingWallpaperDay) =
                old == new
        }
    }

    companion object {
        private fun formatDate(startDate: String): String {
            // startDate is YYYYMMDD; display as DD.MM.YYYY.
            return if (startDate.length == 8) {
                "${startDate.takeLast(2)}.${startDate.substring(4, 6)}.${startDate.take(4)}"
            } else startDate
        }
    }
}
