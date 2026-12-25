package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.FileCrypto
import com.example.cryptoapp.Utils.CryptoEngine
import com.example.cryptoapp.Utils.BoundedIo
import com.example.cryptoapp.Utils.FileUtil
import com.example.cryptoapp.databinding.ActivityPicBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import java.util.concurrent.Executors

/** Multi-algorithm encrypted image preview; decryption and bitmap decoding run in the background. */
class PicActivity : BaseActivity() {
    private lateinit var binding: ActivityPicBinding
    private var sourceUri: Uri? = null
    private var algorithm = FileCrypto.Algorithm.AES_GCM
    private val worker = Executors.newSingleThreadExecutor()
    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        sourceUri = uri
        binding.readPicEditText.text = FileUtil.uriToFileName(uri, this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPicBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = L10n.text(R.string.l10n_encrypted_image_decryption)
        sourceUri = savedInstanceState?.getString("source_uri")?.let(Uri::parse)
        algorithm = savedInstanceState?.getString("algorithm")?.let { name -> FileCrypto.Algorithm.values().firstOrNull { it.name == name } }
            ?: FileCrypto.Algorithm.AES_GCM
        sourceUri?.let { binding.readPicEditText.text = FileUtil.uriToFileName(it, this) }
        configureAlgorithms()
        binding.readPicButton.setOnClickListener { openDocument.launch(arrayOf("*/*")) }
        binding.generateKeyButton.setOnClickListener { generateKeyPair() }
        binding.decryptPicButton.setOnClickListener { decryptPreview() }
    }

    private fun configureAlgorithms() {
        val values = FileCrypto.Algorithm.values()
        binding.algorithmInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, values.map { it.title }))
        binding.algorithmInput.setText(algorithm.title, false)
        applyAlgorithmUi()
        binding.algorithmInput.setOnItemClickListener { _, _, position, _ -> algorithm = values[position]; applyAlgorithmUi() }
    }

    private fun applyAlgorithmUi() {
        binding.secretLayout.hint = if (algorithm.asymmetric) L10n.text(R.string.l10n_private_decryption_key) else L10n.text(R.string.l10n_password)
        binding.secretLayout.endIconMode = if (algorithm.asymmetric) TextInputLayout.END_ICON_NONE else TextInputLayout.END_ICON_PASSWORD_TOGGLE
        binding.generateKeyButton.visibility = if (algorithm.asymmetric) View.VISIBLE else View.GONE
    }

    private fun generateKeyPair() {
        val type = if (algorithm == FileCrypto.Algorithm.RSA_OAEP) CryptoEngine.Algorithm.RSA_OAEP else CryptoEngine.Algorithm.SM2
        runCatching { CryptoEngine.generateKeyPair(type) }.onSuccess { keys ->
            val all = L10n.text(R.string.l10n_public_key_encryption_private_key_decryption, keys.publicKey, keys.privateKey)
            MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_key_pair, algorithm.title)).setMessage(all)
                .setNeutralButton(L10n.text(R.string.l10n_copy_all)) { _, _ -> copy(all) }
                .setNegativeButton(L10n.text(R.string.l10n_use_private_key)) { _, _ -> binding.passwordEditText.setText(keys.privateKey) }
                .setPositiveButton(L10n.text(R.string.l10n_close), null).show()
        }.onFailure { message(it.message ?: L10n.text(R.string.l10n_key_generation_failed)) }
    }

    private fun decryptPreview() {
        val uri = sourceUri ?: return message(L10n.text(R.string.l10n_select_an_encrypted_image_first))
        val secret = binding.passwordEditText.text?.toString().orEmpty()
        if (secret.isBlank()) return message(if (algorithm.asymmetric) L10n.text(R.string.l10n_paste_the_private_decryption_key) else L10n.text(R.string.l10n_password_cannot_be_empty))
        val selectedAlgorithm = algorithm
        binding.decryptPicButton.isEnabled = false
        worker.execute {
            val bitmap = runCatching {
                val encrypted = File.createTempFile("toolbox-picture-", ".tbx", cacheDir)
                val decrypted = File.createTempFile("toolbox-picture-dec-", ".img", cacheDir)
                try {
                    try {
                        contentResolver.openInputStream(uri)!!.use { input ->
                            encrypted.outputStream().use { output -> BoundedIo.copy(input, output, MAX_IMAGE_BYTES) }
                        }
                    } catch (_: BoundedIo.LimitExceeded) {
                        error(L10n.text(R.string.l10n_file_exceeds_32_mb))
                    }
                    require(FileCrypto(secret, selectedAlgorithm).decrypt(encrypted, decrypted)) { L10n.text(R.string.l10n_incorrect_password_private_key_or_file_format) }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(decrypted.absolutePath, bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0) {
                        L10n.text(R.string.l10n_decrypted_data_is_not_a_valid_image)
                    }
                    val sample = BoundedIo.imageSampleSize(bounds.outWidth, bounds.outHeight, 4096, 4_000_000)
                    BitmapFactory.decodeFile(decrypted.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                        ?: error(L10n.text(R.string.l10n_decrypted_data_is_not_a_valid_image))
                } finally { encrypted.delete(); decrypted.delete() }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                binding.decryptPicButton.isEnabled = true
                bitmap.onSuccess(binding.decryptImageView::setImageBitmap).onFailure { message(it.message ?: L10n.text(R.string.l10n_image_decryption_failed)) }
            }
        }
    }

    private fun copy(value: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Toolbox key pair", value))
        message(L10n.text(R.string.l10n_copied_to_clipboard))
    }
    private fun message(text: String) = Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("source_uri", sourceUri?.toString()); outState.putString("algorithm", algorithm.name)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
    companion object { private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024 }
}
