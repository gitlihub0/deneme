package com.webtoon.ceviri

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Uygulama içi tarayıcı; sayfadaki görselleri okuyup üzerine katman bindirir. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var urlBar: EditText
    private lateinit var toggle: Button
    private lateinit var progress: ProgressBar
    private lateinit var prefs: AppPrefs
    private lateinit var updates: UpdateHelper
    private lateinit var engine: PageEngine
    private lateinit var shimJs: String
    private lateinit var contentJs: String
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var seenRev = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AppPrefs(applicationContext)
        seenRev = prefs.readRev
        shimJs = assets.open("shim.js").bufferedReader().use { it.readText() }
        contentJs = assets.open("content.js").bufferedReader().use { it.readText() }

        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        engine = PageEngine(applicationContext, prefs, web.settings.userAgentString)
        engine.notice = { msg -> runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } }
        web.addJavascriptInterface(Bridge(), "WTBridge")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme ?: return false
                // http/https dışındaki adresleri (intent:, market: vb.) yok say.
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) urlBar.setText(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) prefs.lastUrl = url
                inject()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) ProgressBar.VISIBLE else ProgressBar.GONE
            }
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 4, 8, 4)
        }
        urlBar = EditText(this).apply {
            setSingleLine()
            hint = "Adres ya da arama"
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> go(); true }
        }
        toggle = Button(this).apply {
            textSize = 12f
            setOnClickListener { this@MainActivity.setReading(!prefs.enabled) }
        }
        val settingsBtn = Button(this).apply {
            text = "⚙"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        bar.addView(urlBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(toggle)
        bar.addView(settingsBtn)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = ProgressBar.GONE
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bar)
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 6))
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        refreshToggle()
        web.loadUrl(prefs.lastUrl ?: prefs.homeUrl)

        updates = UpdateHelper(this, scope)
        updates.cleanup()
        // Açılışta en fazla 6 saatte bir sessizce yeni sürüm ara.
        val now = System.currentTimeMillis()
        if (prefs.autoUpdate && now - prefs.lastUpdateCheck > 6 * 3600_000L) {
            prefs.lastUpdateCheck = now
            updates.check(manual = false)
        }
    }

    override fun onResume() {
        super.onResume()
        // Ayarlardan dönünce önceden işleme tercihini sayfaya bildir.
        if (::web.isInitialized) {
            if (prefs.readRev != seenRev) {
                // Dil, hassasiyet veya tanılama ayarı değişti: sayfa yeni ayarla baştan okunsun.
                seenRev = prefs.readRev
                web.reload()
            } else {
                web.evaluateJavascript("window.__wtSet && window.__wtSet('prefetch', ${prefs.prefetch})", null)
            }
        }
    }

    private fun refreshToggle() {
        toggle.text = if (prefs.enabled) "Okuma: AÇIK" else "Okuma: KAPALI"
    }

    private fun setReading(v: Boolean) {
        prefs.enabled = v
        refreshToggle()
        web.evaluateJavascript("window.__wtSet && window.__wtSet('enabled', $v)", null)
    }

    /** Sayfa katmanını (shim + content.js) yükler. */
    private fun inject() {
        val shim = shimJs
            .replace("__ENABLED__", prefs.enabled.toString())
            .replace("__PREFETCH__", prefs.prefetch.toString())
        web.evaluateJavascript(shim + "\n" + contentJs, null)
    }

    private fun go() {
        var t = urlBar.text.toString().trim()
        if (t.isEmpty()) return
        t = when {
            t.contains(" ") || !t.contains(".") -> "https://www.google.com/search?q=" + Uri.encode(t)
            !t.startsWith("http") -> "https://$t"
            else -> t
        }
        web.loadUrl(t)
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(urlBar.windowToken, 0)
        web.requestFocus()
    }

    /** content.js'ten gelen okuma isteklerini karşılar. */
    inner class Bridge {
        @JavascriptInterface
        fun request(id: Int, json: String) {
            scope.launch {
                val out = try {
                    engine.handle(JSONObject(json)).toString()
                } catch (e: Throwable) {
                    JSONObject().put("error", e.message ?: e.toString()).toString()
                }
                web.evaluateJavascript("window.__wtResolve($id, ${JSONObject.quote(out)})", null)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        scope.cancel()
        web.destroy()
        super.onDestroy()
    }
}
