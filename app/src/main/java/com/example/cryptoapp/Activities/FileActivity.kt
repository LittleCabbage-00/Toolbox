package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.FileCrypto
import com.example.cryptoapp.Utils.CryptoEngine
import com.example.cryptoapp.Utils.FileUtil
import com.example.cryptoapp.databinding.ActivityFileBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors

/** Streaming multi-algorithm file encryption/decryption using the Storage Access Framework. */
class FileActivity : BaseActivity() {
    private lateinit var binding: ActivityFileBinding
    private var sourceUri: Uri? = null
    private var destinationUri: Uri? = null
    private var algorithm = FileCrypto.Algorithm.AES_GCM
    private val worker = Executors.newSingleThreadExecutor()

    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        sourceUri = uri
        binding.readPathEditText.text = FileUtil.uriToFileName(uri, this)
    }

    private val createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri ?: return@registerForActivityResult
        destinationUri = uri
        binding.savePathEditText.text = FileUtil.uriToFileName(uri, this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFileBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = L10n.text(R.string.l10n_file_encryption_and_decryption)

        restoreState(savedInstanceState)
        configureAlgorithmPicker()
        binding.readFile.setOnClickListener { openDocument.launch(arrayOf("*/*")) }
        binding.saveFile.setOnClickListener { createDocument.launch(suggestedOutputName()) }
        binding.generateKeyButton.setOnClickListener { generateKeyPair() }
        binding.encryptButton.setOnClickListener { runCrypto(encrypt = true) }
        binding.decryptButton.setOnClickListener { runCrypto(encrypt = false) }
    }

    private fun configureAlgorithmPicker() {
        val algorithms = FileCrypto.Algorithm.values()
        binding.algorithmInput.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, algorithms.map { it.title })
        )
        binding.algorithmInput.setText(algorithm.title, false)
        applyAlgorithmUi()
        binding.algorithmInput.setOnItemClickListener { _, _, position, _ ->
            algorithm = algorithms[position]
            applyAlgorithmUi()
        }
    }

    private fun applyAlgorithmUi() {
        binding.secretLayout.hint = if (algorithm.asymmetric) L10n.text(R.string.l10n_paste_a_public_key_to_encrypt_or_a_private_key_to_de) else L10n.text(R.string.l10n_password)
        binding.secretLayout.endIconMode = if (algorithm.asymmetric) TextInputLayout.END_ICON_NONE
        else TextInputLayout.END_ICON_PASSWORD_TOGGLE
        binding.generateKeyButton.visibility = if (algorithm.asymmetric) View.VISIBLE else View.GONE
    }

    private fun generateKeyPair() {
        val textAlgorithm = if (algorithm == FileCrypto.Algorithm.RSA_OAEP) {
            CryptoEngine.Algorithm.RSA_OAEP
        } else CryptoEngine.Algorithm.SM2
        runCatching { CryptoEngine.generateKeyPair(textAlgorithm) }
            .onSuccess { keys ->
                val all = L10n.text(R.string.l10n_public_key_encryption_private_key_decryption_keep_se, keys.publicKey, keys.privateKey)
                MaterialAlertDialogBuilder(this)
                    .setTitle(L10n.text(R.string.l10n_key_pair, algorithm.title))
                    .setMessage(all)
                    .setNeutralButton(L10n.text(R.string.l10n_copy_all)) { _, _ -> copy(all) }
                    .setNegativeButton(L10n.text(R.string.l10n_use_private_key)) { _, _ -> binding.secretInput.setText(keys.privateKey) }
                    .setPositiveButton(L10n.text(R.string.l10n_use_public_key)) { _, _ -> binding.secretInput.setText(keys.publicKey) }
                    .show()
            }
            .onFailure { message(it.message ?: L10n.text(R.string.l10n_key_generation_failed)) }
    }

    private fun suggestedOutputName(): String {
        val input = binding.readPathEditText.text.toString().ifBlank { "toolbox-file" }
        return if (input.endsWith(".tbx", true)) input.dropLast(4).ifBlank { "decrypted-file" } else "$input.tbx"
    }

    private fun runCrypto(encrypt: Boolean) {
        val input = sourceUri
        val output = destinationUri
        val secret = binding.secretInput.text?.toString().orEmpty()
        if (input == null || output == null) return message(L10n.text(R.string.l10n_select_a_source_and_destination_file_first))
        if (secret.isBlank()) return message(if (algorithm.asymmetric) L10n.text(R.string.l10n_paste_the_appropriate_public_or_private_key) else L10n.text(R.string.l10n_password_cannot_be_empty))
        if (input == output) return message(L10n.text(R.string.l10n_task_failed_check_the_password_key_and_file_format))
        val selectedAlgorithm = algorithm
        setBusy(true)
        worker.execute {
            val success = runCatching {
                val staged = File.createTempFile("toolbox-crypto-", ".tmp", cacheDir)
                try {
                    val fd = contentResolver.openFileDescriptor(input, "r") ?: return@runCatching false
                    val transformed = ParcelFileDescriptor.AutoCloseInputStream(fd).use { from ->
                        FileOutputStream(staged).use { to ->
                            val crypto = FileCrypto(secret, selectedAlgorithm)
                            if (encrypt) crypto.encrypt(from, to) else crypto.decrypt(from, to)
                        }
                    }
                    if (!transformed || Thread.currentThread().isInterrupted) return@runCatching false
                    val destination = contentResolver.openOutputStream(output, "wt") ?: return@runCatching false
                    destination.use { to -> FileInputStream(staged).use { from -> from.copyTo(to) } }
                    true
                } finally {
                    staged.delete()
                }
            }.getOrDefault(false)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                setBusy(false)
                message(if (success) L10n.text(R.string.l10n_task_completed) else L10n.text(R.string.l10n_task_failed_check_the_password_key_and_file_format))
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        binding.progressBar.visibility = if (busy) View.VISIBLE else View.GONE
        binding.encryptButton.isEnabled = !busy
        binding.decryptButton.isEnabled = !busy
    }

    private fun restoreState(state: Bundle?) {
        sourceUri = state?.getString(STATE_SOURCE)?.let(Uri::parse)
        destinationUri = state?.getString(STATE_DESTINATION)?.let(Uri::parse)
        algorithm = state?.getString(STATE_ALGORITHM)?.let { name ->
            FileCrypto.Algorithm.values().firstOrNull { it.name == name }
        } ?: FileCrypto.Algorithm.AES_GCM
        sourceUri?.let { binding.readPathEditText.text = FileUtil.uriToFileName(it, this) }
        destinationUri?.let { binding.savePathEditText.text = FileUtil.uriToFileName(it, this) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_SOURCE, sourceUri?.toString())
        outState.putString(STATE_DESTINATION, destinationUri?.toString())
        outState.putString(STATE_ALGORITHM, algorithm.name)
        super.onSaveInstanceState(outState)
    }

    private fun copy(value: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Toolbox key pair", value))
        message(L10n.text(R.string.l10n_copied_to_clipboard))
    }

    private fun message(text: String) = Snackbar.make(binding.fileView, text, Snackbar.LENGTH_LONG).show()

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val STATE_SOURCE = "source_uri"
        private const val STATE_DESTINATION = "destination_uri"
        private const val STATE_ALGORITHM = "file_algorithm"
    }
}
