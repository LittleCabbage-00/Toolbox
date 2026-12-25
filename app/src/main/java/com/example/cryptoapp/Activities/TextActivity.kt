package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.ImageView
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.R
import com.example.cryptoapp.Utils.CryptoEngine
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.activity.CaptureActivity
import com.google.zxing.common.BitMatrix

class TextActivity : BaseActivity() {
    private lateinit var root: View
    private lateinit var algorithmInput: AutoCompleteTextView
    private lateinit var secretLayout: TextInputLayout
    private lateinit var secretInput: TextInputEditText
    private lateinit var input: TextInputEditText
    private lateinit var output: TextInputEditText
    private lateinit var generateKeyButton: View
    private var algorithm = CryptoEngine.Algorithm.AES_GCM

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_text)
        root = findViewById(R.id.textRoot)
        algorithmInput = findViewById(R.id.algorithmInput)
        secretLayout = findViewById(R.id.secretLayout)
        secretInput = findViewById(R.id.secretInput)
        input = findViewById(R.id.inputEditText)
        output = findViewById(R.id.outputEditText)
        generateKeyButton = findViewById(R.id.generateKeyButton)

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        configureAlgorithmPicker()

        findViewById<View>(R.id.encryptButton).setOnClickListener { transform(true) }
        findViewById<View>(R.id.decryptButton).setOnClickListener { transform(false) }
        findViewById<View>(R.id.copyOutputButton).setOnClickListener { copy(output.text.toString()) }
        findViewById<View>(R.id.scanInputButton).setOnClickListener {
            startActivityForResult(
                Intent(this, CaptureActivity::class.java).putExtra(CaptureActivity.EXTRA_RETURN_RESULT, true),
                REQUEST_SCAN
            )
        }
        findViewById<View>(R.id.showQrButton).setOnClickListener { showQr(output.text.toString()) }
        generateKeyButton.setOnClickListener { generateKeyPair() }
    }

    private fun configureAlgorithmPicker() {
        val algorithms = CryptoEngine.Algorithm.values()
        algorithmInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, algorithms.map { it.title }))
        algorithmInput.setText(algorithm.title, false)
        algorithmInput.setOnItemClickListener { _, _, position, _ ->
            algorithm = algorithms[position]
            val asymmetric = algorithm == CryptoEngine.Algorithm.RSA_OAEP || algorithm == CryptoEngine.Algorithm.SM2
            secretLayout.visibility = if (algorithm.needsSecret) View.VISIBLE else View.GONE
            secretLayout.hint = if (asymmetric) L10n.text(R.string.l10n_paste_a_public_key_to_encrypt_or_a_private_key_to_de) else L10n.text(R.string.l10n_password)
            secretLayout.endIconMode = if (asymmetric) TextInputLayout.END_ICON_NONE else TextInputLayout.END_ICON_PASSWORD_TOGGLE
            generateKeyButton.visibility = if (asymmetric) View.VISIBLE else View.GONE
            findViewById<View>(R.id.decryptButton).isEnabled = algorithm.canDecrypt
        }
    }

    private fun transform(encrypt: Boolean) {
        try {
            val source = input.text?.toString().orEmpty()
            require(source.isNotEmpty()) { L10n.text(R.string.l10n_enter_content_to_process) }
            output.setText(
                if (encrypt) CryptoEngine.encrypt(algorithm, source, secretInput.text?.toString().orEmpty())
                else CryptoEngine.decrypt(algorithm, source, secretInput.text?.toString().orEmpty())
            )
        } catch (e: Exception) {
            output.setText("")
            Snackbar.make(root, e.message ?: L10n.text(R.string.l10n_processing_failed_check_input_and_key), Snackbar.LENGTH_LONG).show()
        }
    }

    private fun generateKeyPair() {
        try {
            val keys = CryptoEngine.generateKeyPair(algorithm)
            val all = L10n.text(R.string.l10n_public_key_for_encryption_private_key_for_decryption, keys.publicKey, keys.privateKey)
            MaterialAlertDialogBuilder(this)
                .setTitle(L10n.text(R.string.l10n_key_pair, algorithm.title))
                .setMessage(all)
                .setNeutralButton(L10n.text(R.string.l10n_copy_all)) { _, _ -> copy(all) }
                .setNegativeButton(L10n.text(R.string.l10n_use_private_key)) { _, _ -> secretInput.setText(keys.privateKey) }
                .setPositiveButton(L10n.text(R.string.l10n_use_public_key)) { _, _ -> secretInput.setText(keys.publicKey) }
                .show()
        } catch (e: Exception) {
            Snackbar.make(root, e.message ?: L10n.text(R.string.l10n_key_generation_failed), Snackbar.LENGTH_LONG).show()
        }
    }

    private fun showQr(value: String) {
        if (value.isBlank()) {
            Snackbar.make(root, L10n.text(R.string.l10n_generate_an_output_first), Snackbar.LENGTH_SHORT).show()
            return
        }
        try {
            val matrix = MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 900, 900)
            val bitmap = matrix.toBitmap()
            val image = ImageView(this).apply {
                setImageBitmap(bitmap)
                adjustViewBounds = true
                setPadding(32, 16, 32, 16)
            }
            MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_scan_to_transfer_the_result)).setView(image)
                .setPositiveButton(L10n.text(R.string.l10n_close), null).show()
        } catch (e: Exception) {
            Snackbar.make(root, L10n.text(R.string.l10n_content_is_too_long_to_generate_a_qr_code), Snackbar.LENGTH_LONG).show()
        }
    }

    private fun BitMatrix.toBitmap(): Bitmap {
        val pixels = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            pixels[y * width + x] = if (get(x, y)) 0xff111111.toInt() else 0xffffffff.toInt()
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun copy(value: String) {
        if (value.isBlank()) return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Toolbox", value))
        Snackbar.make(root, L10n.text(R.string.l10n_copied_to_clipboard), Snackbar.LENGTH_SHORT).show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SCAN && resultCode == Activity.RESULT_OK) {
            input.setText(data?.getStringExtra(CaptureActivity.EXTRA_SCAN_RESULT).orEmpty())
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    companion object { private const val REQUEST_SCAN = 2101 }
}
