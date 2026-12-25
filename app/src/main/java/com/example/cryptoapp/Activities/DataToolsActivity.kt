package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.ArrayAdapter
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.Utils.DataToolsEngine
import com.example.cryptoapp.databinding.ActivityDataToolsBinding
import com.google.android.material.snackbar.Snackbar

/** Common offline developer utilities for encoding, JSON, timestamps and random data. */
class DataToolsActivity : BaseActivity() {
    private lateinit var binding: ActivityDataToolsBinding
    private val operations = DataToolsEngine.Operation.entries
    private var operation = operations.first()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDataToolsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.operationInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, operations.map { it.title }))
        binding.operationInput.setText(operation.title, false)
        binding.operationInput.setOnItemClickListener { _, _, position, _ ->
            operation = operations[position]
            updateDescription()
        }
        binding.processButton.setOnClickListener { process() }
        binding.copyButton.setOnClickListener { copyResult() }
        binding.useResultButton.setOnClickListener {
            binding.sourceInput.setText(binding.resultOutput.text)
            binding.resultOutput.setText("")
        }
        updateDescription()
    }

    private fun updateDescription() {
        binding.descriptionText.text = buildString {
            append(operation.hint)
            if (operation.name.startsWith("BASE64")) append(L10n.text(R.string.l10n_base64_is_encoding_not_encryption))
        }
        val needsInput = operation != DataToolsEngine.Operation.UUID_GENERATE
        binding.sourceInput.isEnabled = needsInput
        if (!needsInput) binding.sourceInput.setText("")
    }

    private fun process() {
        val result = runCatching { DataToolsEngine.transform(operation, binding.sourceInput.text?.toString().orEmpty()) }
        result.onSuccess { binding.resultOutput.setText(it) }
            .onFailure { message(it.message ?: L10n.text(R.string.l10n_conversion_failed_check_the_input_format)) }
    }

    private fun copyResult() {
        val value = binding.resultOutput.text?.toString().orEmpty()
        if (value.isBlank()) return message(L10n.text(R.string.l10n_no_result_to_copy))
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(L10n.text(R.string.l10n_tool_result), value))
        message(L10n.text(R.string.l10n_result_copied))
    }

    private fun message(value: String) = Snackbar.make(binding.root, value, Snackbar.LENGTH_SHORT).show()
}
