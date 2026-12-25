package com.example.cryptoapp.Activities

import com.example.cryptoapp.L10n

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.WebSettings
import android.widget.TextView
import android.widget.Toast
import com.example.cryptoapp.Base.BaseActivity
import com.example.cryptoapp.BuildConfig
import com.example.cryptoapp.R
import com.example.cryptoapp.databinding.ActivityAboutBinding

/** About and device information screen; basic system information no longer requires blocking shell calls. */
class AboutActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = L10n.text(R.string.l10n_about)

        binding.root.findViewById<android.view.View>(R.id.version_info).setOnClickListener {
            Toast.makeText(this, L10n.text(R.string.l10n_current_version, BuildConfig.VERSION_NAME), Toast.LENGTH_SHORT).show()
        }
        binding.root.findViewById<android.view.View>(R.id.using_helper).setOnClickListener {
            startActivity(Intent(this, UsingHelperActivity::class.java))
        }
        binding.root.findViewById<android.view.View>(R.id.github_address).setOnClickListener {
            // The app includes a complete browser; ordinary HTTPS pages should not interrupt the user by leaving the app.
            startActivity(Intent(this, SearchActivity::class.java).putExtra("web_address", GITHUB))
        }
        binding.root.findViewById<android.view.View>(R.id.email_to_author).setOnClickListener {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$EMAIL")), L10n.text(R.string.l10n_send_email)))
        }

        text(binding, R.id.android_version, getString(R.string.android_version, Build.VERSION.RELEASE))
        text(binding, R.id.android_sdk, getString(R.string.android_sdk, Build.VERSION.SDK_INT))
        text(binding, R.id.kernel_version, System.getProperty("os.version") ?: L10n.text(R.string.l10n_unknown))
        text(binding, R.id.cpu_name, Build.SUPPORTED_ABIS.joinToString())
        text(binding, R.id.chromium_agent, WebSettings.getDefaultUserAgent(this))
    }

    private fun text(binding: ActivityAboutBinding, id: Int, value: String) {
        binding.root.findViewById<TextView>(id).text = value
    }

    companion object {
        private const val GITHUB = "https://github.com/LittleCabbage-00/CryptoApp"
        private const val EMAIL = "jiangfy299792458@gmail.com"
    }
}
