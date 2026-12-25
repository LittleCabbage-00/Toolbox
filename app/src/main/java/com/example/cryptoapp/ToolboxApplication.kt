package com.example.cryptoapp

import android.app.Application

class ToolboxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        L10n.initialize(this)
    }
}
