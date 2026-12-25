package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Bing.BingWallpaperDay
import com.example.cryptoapp.Bing.BingWallpaperRepository
import com.example.cryptoapp.Bing.Orientation
import com.example.cryptoapp.Bing.SaveResult
import com.example.cryptoapp.databinding.ActivityBingWallpaperDetailBinding
import com.example.cryptoapp.databinding.ItemBingWallpaperPageBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar

/** Bing wallpaper detail: swipe between landscape and portrait UHD images, each with a lower-right save button. */
class BingWallpaperDetailActivity : BaseActivity() {
    private lateinit var binding: ActivityBingWallpaperDetailBinding
    private val repo by lazy { BingWallpaperRepository.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBingWallpaperDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val date = intent.getStringExtra(EXTRA_START_DATE)
        val current = date?.let { repo.cachedDay(it) }
        if (current == null) { finish(); return }
        binding.toolbar.title = current.copyright.ifBlank { current.startDate }
        binding.detailPager.offscreenPageLimit = 1
        binding.detailPager.adapter = PageAdapter(current)
    }

    private fun screenMaxDim(): Int = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)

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

    /** ViewPager2 adapter: 0 = landscape UHD, 1 = portrait UHD. */
    private inner class PageAdapter(private val data: BingWallpaperDay) :
        RecyclerView.Adapter<PageAdapter.PageHolder>() {

        override fun getItemCount() = 2

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            return PageHolder(
                ItemBingWallpaperPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            holder.bind(position)
        }

        override fun onViewRecycled(holder: PageHolder) {
            holder.invalidate()
            super.onViewRecycled(holder)
        }

        inner class PageHolder(private val binding: ItemBingWallpaperPageBinding) :
            RecyclerView.ViewHolder(binding.root) {

            private var bindGeneration = 0L

            fun invalidate() {
                bindGeneration++
                binding.pageImage.setImageDrawable(null)
            }

            fun bind(position: Int) {
                val generation = ++bindGeneration
                fun stillBound(): Boolean = generation == bindGeneration &&
                    bindingAdapterPosition != RecyclerView.NO_POSITION && !isDestroyed && !isFinishing

                fun loadImage(file: java.io.File) {
                    repo.decodePreviewAsync(data, file, screenMaxDim()) { bitmap ->
                        if (!stillBound()) return@decodePreviewAsync
                        binding.pageProgress.visibility = View.GONE
                        if (bitmap != null) binding.pageImage.setImageBitmap(bitmap)
                    }
                }

                val orientation = if (position == 0) Orientation.LANDSCAPE else Orientation.PORTRAIT
                val file = if (orientation == Orientation.LANDSCAPE) {
                    data.landscapeUhdFile(repo.cacheDir)
                } else {
                    data.portraitUhdFile(repo.cacheDir)
                }

                binding.pageProgress.visibility = View.VISIBLE
                binding.pageImage.setImageDrawable(null)
                binding.pageSaveButton.text =
                    if (orientation == Orientation.LANDSCAPE) L10n.text(R.string.l10n_save_landscape_uhd) else L10n.text(R.string.l10n_save_portrait_uhd)

                binding.pageSaveButton.setOnClickListener {
                    repo.saveDayWithDedup(data, orientation,
                        onDuplicate = { showReplaceDialog(data, orientation) },
                        onResult = { result -> toastSaveResult(result) })
                }

                if (file.exists()) {
                    loadImage(file)
                } else if (orientation == Orientation.PORTRAIT) {
                    // Generate missing portrait 4K wallpaper before decoding and displaying it.
                    repo.ensurePortrait(data) { generated ->
                        if (!stillBound()) return@ensurePortrait
                        if (generated != null && generated.exists()) {
                            loadImage(generated)
                        } else {
                            binding.pageProgress.visibility = View.GONE
                        }
                    }
                } else {
                    binding.pageProgress.visibility = View.GONE
                }
            }
        }
    }

    override fun onDestroy() {
        binding.detailPager.adapter = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_START_DATE = "start_date"
    }
}
