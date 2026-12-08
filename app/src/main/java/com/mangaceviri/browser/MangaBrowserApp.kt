package com.mangaceviri.browser

import android.app.Application
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

class MangaBrowserApp : Application() {
    lateinit var geckoRuntime: GeckoRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        val settings = GeckoRuntimeSettings.Builder()
            .consoleOutput(false)
            .javaScriptEnabled(true)
            .build()
        geckoRuntime = GeckoRuntime.create(this, settings)
    }
}
