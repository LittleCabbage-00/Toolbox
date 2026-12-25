package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Browser.BrowserDownloadService
import com.example.cryptoapp.Browser.BrowserDownloadStore
import com.example.cryptoapp.R
import com.example.cryptoapp.databinding.ActivityBrowserDownloadsBinding
import com.example.cryptoapp.databinding.ItemBrowserDownloadBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.util.Locale

/** In-app download manager displays persistent records and shares notification pause, resume and cancel actions. */
class BrowserDownloadsActivity : BaseActivity() {
    private lateinit var binding: ActivityBrowserDownloadsBinding
    private lateinit var store: BrowserDownloadStore
    private val adapter = DownloadAdapter(::openRecord, ::controlDownload, ::confirmDeleteRecord)
    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBrowserDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = BrowserDownloadStore(this)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.downloadList.layoutManager = LinearLayoutManager(this)
        binding.downloadList.adapter = adapter
        binding.clearFinishedButton.setOnClickListener { confirmClearFinished() }
        refresh()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this, updateReceiver, IntentFilter(BrowserDownloadService.ACTION_DOWNLOAD_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        refresh()
    }

    override fun onStop() {
        unregisterReceiver(updateReceiver)
        super.onStop()
    }

    private fun refresh() {
        val records = store.getAll()
        adapter.submitList(records)
        binding.emptyView.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
        val hasFinished = records.any {
            it.status != BrowserDownloadStore.STATUS_DOWNLOADING &&
                it.status != BrowserDownloadStore.STATUS_PAUSED
        }
        binding.clearFinishedButton.visibility = if (hasFinished) View.VISIBLE else View.GONE
    }

    private fun controlDownload(record: BrowserDownloadStore.DownloadRecord) {
        val action = when (record.status) {
            BrowserDownloadStore.STATUS_DOWNLOADING -> BrowserDownloadService.ACTION_PAUSE
            BrowserDownloadStore.STATUS_PAUSED -> BrowserDownloadService.ACTION_RESUME
            else -> BrowserDownloadService.ACTION_CANCEL
        }
        startService(
            Intent(this, BrowserDownloadService::class.java).setAction(action)
                .putExtra(BrowserDownloadService.EXTRA_DOWNLOAD_ID, record.id)
        )
    }

    private fun openRecord(record: BrowserDownloadStore.DownloadRecord) {
        if (record.status != BrowserDownloadStore.STATUS_COMPLETED || record.localUri.isBlank()) return
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(record.localUri), record.mimeType)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: ActivityNotFoundException) {
            Snackbar.make(binding.root, L10n.text(R.string.l10n_no_app_can_open_this_file_type), Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun confirmClearFinished() {
        MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_clear_completed_download_records))
            .setMessage(L10n.text(R.string.l10n_only_records_will_be_removed_files_in_download_toolb))
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_clear_99)) { _, _ -> store.clearFinished(); refresh() }
            .show()
    }

    private fun confirmDeleteRecord(record: BrowserDownloadStore.DownloadRecord) {
        val checkBox = com.google.android.material.checkbox.MaterialCheckBox(this).apply {
            text = L10n.text(R.string.l10n_also_delete_files_from_download_toolbox)
            setPadding(24.dp(), 8.dp(), 24.dp(), 8.dp())
            isEnabled = record.localUri.isNotBlank()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(L10n.text(R.string.l10n_delete_this_download))
            .setMessage(L10n.text(R.string.l10n_if_unchecked_only_the_in_app_record_will_be_deleted))
            .setView(checkBox)
            .setNegativeButton(L10n.text(R.string.l10n_cancel), null)
            .setPositiveButton(L10n.text(R.string.l10n_delete)) { _, _ ->
                if (checkBox.isChecked && record.localUri.isNotBlank()) {
                    runCatching { contentResolver.delete(Uri.parse(record.localUri), null, null) }
                }
                store.delete(record.id)
                refresh()
                Snackbar.make(binding.root,
                    if (checkBox.isChecked) L10n.text(R.string.l10n_file_and_record_deleted) else L10n.text(R.string.l10n_record_deleted),
                    Snackbar.LENGTH_SHORT).show()
            }.show()
    }

    private fun Int.dp() = (this * resources.displayMetrics.density).toInt()
}

private class DownloadAdapter(
    private val onOpen: (BrowserDownloadStore.DownloadRecord) -> Unit,
    private val onControl: (BrowserDownloadStore.DownloadRecord) -> Unit,
    private val onDelete: (BrowserDownloadStore.DownloadRecord) -> Unit
) : ListAdapter<BrowserDownloadStore.DownloadRecord, DownloadAdapter.Holder>(Diff) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemBrowserDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val binding: ItemBrowserDownloadBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(record: BrowserDownloadStore.DownloadRecord) = with(binding) {
            fileName.text = record.fileName
            val active = record.status == BrowserDownloadStore.STATUS_DOWNLOADING ||
                record.status == BrowserDownloadStore.STATUS_PAUSED
            statusText.text = statusLabel(record)
            pauseResumeButton.visibility = if (active) View.VISIBLE else View.GONE
            cancelButton.visibility = if (active) View.VISIBLE else View.GONE
            deleteButton.visibility = if (active) View.GONE else View.VISIBLE
            pauseResumeButton.setIconResource(
                if (record.status == BrowserDownloadStore.STATUS_PAUSED) R.drawable.ic_play_24
                else R.drawable.ic_pause_24
            )
            pauseResumeButton.contentDescription =
                if (record.status == BrowserDownloadStore.STATUS_PAUSED) L10n.text(R.string.l10n_resume_download) else L10n.text(R.string.l10n_pause_download)
            progressIndicator.isIndeterminate = active && record.total <= 0
            progressIndicator.progress = when {
                record.status == BrowserDownloadStore.STATUS_COMPLETED -> 100
                record.total > 0 -> (record.downloaded * 100 / record.total).toInt().coerceIn(0, 100)
                else -> 0
            }
            detailText.text = buildString {
                val ffmpegIsPreparing = active && record.downloaded == 0L && record.error.isNotBlank()
                if (!ffmpegIsPreparing) {
                    append(formatBytes(record.downloaded))
                    if (record.total > 0) append(" / ").append(formatBytes(record.total))
                    append("  ·  ").append(record.mimeType)
                }
                if (record.error.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append(record.error)
                }
            }
            detailText.maxLines = if (record.status == BrowserDownloadStore.STATUS_FAILED) 8 else 2
            pauseResumeButton.setOnClickListener { onControl(record) }
            cancelButton.setOnClickListener {
                itemView.context.startService(
                    Intent(itemView.context, BrowserDownloadService::class.java)
                        .setAction(BrowserDownloadService.ACTION_CANCEL)
                        .putExtra(BrowserDownloadService.EXTRA_DOWNLOAD_ID, record.id)
                )
            }
            deleteButton.setOnClickListener { onDelete(record) }
            root.setOnClickListener { onOpen(record) }
        }

        private fun statusLabel(record: BrowserDownloadStore.DownloadRecord) = when (record.status) {
            BrowserDownloadStore.STATUS_DOWNLOADING -> L10n.text(R.string.l10n_downloading)
            BrowserDownloadStore.STATUS_PAUSED -> L10n.text(R.string.l10n_paused)
            BrowserDownloadStore.STATUS_COMPLETED -> L10n.text(R.string.l10n_download_complete_tap_to_open)
            BrowserDownloadStore.STATUS_CANCELLED -> L10n.text(R.string.l10n_cancelled)
            else -> L10n.text(R.string.l10n_download_failed)
        }

        private fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            var value = bytes.toDouble()
            val units = arrayOf("B", "KB", "MB", "GB", "TB")
            var unit = 0
            while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
            return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
        }
    }

    private object Diff : DiffUtil.ItemCallback<BrowserDownloadStore.DownloadRecord>() {
        override fun areItemsTheSame(old: BrowserDownloadStore.DownloadRecord, new: BrowserDownloadStore.DownloadRecord) = old.id == new.id
        override fun areContentsTheSame(old: BrowserDownloadStore.DownloadRecord, new: BrowserDownloadStore.DownloadRecord) =
            old.status == new.status && old.downloaded == new.downloaded && old.total == new.total &&
                old.fileName == new.fileName && old.error == new.error
    }
}
