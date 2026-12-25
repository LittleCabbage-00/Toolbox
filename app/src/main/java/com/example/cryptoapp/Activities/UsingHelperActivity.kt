package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.os.Bundle
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.databinding.ActivityUsingHelperBinding

/** In-app help screen; all body text comes from resources for maintenance and localization. */
class UsingHelperActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityUsingHelperBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = L10n.text(R.string.l10n_help)
    }
}
