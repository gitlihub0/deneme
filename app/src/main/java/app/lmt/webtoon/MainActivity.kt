package app.lmt.webtoon

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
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
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var btnTranslate: Button
    private lateinit var settings: Settings
    private lateinit var engine: TranslationEngine

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var enabled = false
    private var userAgent = ""
    private val overlayJs: String by lazy {
        assets.open("overlay.js").bufferedReader().use { it.readText() }
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        settings = Settings(this)
        engine = TranslationEngine(cacheDir, settings)

        web = findViewById(R.id.web)
        urlBar = findViewById(R.id.urlBar)
        progress = findViewById(R.id.progress)
        btnTranslate = findViewById(R.id.btnTranslate)

        val ws = web.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        ws.loadWithOverviewMode = true
        ws.useWideViewPort = true
        ws.allowFileAccess = false
        ws.allowContentAccess = false
        ws.mediaPlaybackRequiresUserGesture = true
        // "wv" işareti bazı sitelerin WebView'i engellemesine yol açıyor.
        userAgent = ws.userAgentString.replace("; wv", "")
        ws.userAgentString = userAgent
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.addJavascriptInterface(Bridge(), "LMTBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme?.lowercase()
                // Sadece http/https sayfalar WebView içinde açılır; intent:// vb. yok sayılır.
                return scheme != "http" && scheme != "https" && scheme != "about"
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!urlBar.hasFocus() && !url.startsWith("data:")) urlBar.setText(url)
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
                inject()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                if (newProgress >= 100) progress.visibility = View.GONE
            }
        }

        findViewById<Button>(R.id.btnBack).setOnClickListener {
            if (web.canGoBack()) web.goBack()
        }
        btnTranslate.setOnClickListener { setEnabled(!enabled) }
        findViewById<Button>(R.id.btnMenu).setOnClickListener { showMenu(it) }

        urlBar.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                go(urlBar.text.toString())
                true
            } else false
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })

        if (savedInstanceState == null) showHome()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onPause() {
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        web.removeJavascriptInterface("LMTBridge")
        web.destroy()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- gezinme

    private fun go(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(" ") && t.contains(".") -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        web.loadUrl(url)
        urlBar.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBar.windowToken, 0)
    }

    private fun showHome() {
        val html = """
            <html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{font-family:sans-serif;padding:20px;line-height:1.5;color:#222}
            a{display:block;margin:8px 0;padding:12px;background:#5B3DF5;color:#fff;border-radius:8px;text-decoration:none}
            code{background:#eee;padding:2px 5px;border-radius:4px}</style></head><body>
            <h2>Webtoon Çeviri</h2>
            <p>1. Menü (⋮) → <b>Ayarlar</b> bölümünden Gemini API anahtarını gir.<br>
            2. Bir webtoon / manga sayfası aç.<br>
            3. Üstteki <b>Çevir</b> düğmesini aç; sayfadaki görsellerin üstüne çeviri gelir.</p>
            <a href="https://www.webtoons.com">webtoons.com</a>
            <a href="https://mangadex.org">mangadex.org</a>
            <p>Anahtarı <code>aistudio.google.com/app/api-keys</code> adresinden ücretsiz alabilirsin.</p>
            </body></html>
        """.trimIndent()
        web.loadDataWithBaseURL("https://lmt.local/", html, "text/html", "UTF-8", null)
        urlBar.setText("")
    }

    // ---------------------------------------------------------------- çeviri açma/kapama

    private fun setEnabled(value: Boolean) {
        if (value && settings.apiKey.isEmpty()) {
            Toast.makeText(this, "Önce Gemini API anahtarını gir.", Toast.LENGTH_LONG).show()
            showSettings()
            return
        }
        enabled = value
        btnTranslate.text = if (value) "Çevir: AÇIK" else "Çevir: KAPALI"
        btnTranslate.setTextColor(if (value) 0xFF7CFFB2.toInt() else 0xFFFFFFFF.toInt())
        pushConfig()
    }

    private fun inject() {
        web.evaluateJavascript(overlayJs + "\n;void 0;", null)
        pushConfig()
    }

    private fun pushConfig() {
        web.evaluateJavascript(
            "window.__lmt&&(window.__lmt.setFont(${settings.fontScale}),window.__lmt.setEnabled($enabled));",
            null,
        )
    }

    // ---------------------------------------------------------------- menü & ayarlar

    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Ayarlar")
        m.menu.add(0, 2, 1, "Yenile")
        m.menu.add(0, 3, 2, "Çevirileri yeniden yap")
        m.menu.add(0, 4, 3, "Önbelleği temizle")
        m.menu.add(0, 5, 4, "Ana sayfa")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> showSettings()
                2 -> web.reload()
                3 -> web.evaluateJavascript("window.__lmt&&window.__lmt.reset();", null)
                4 -> {
                    engine.clearCache()
                    web.evaluateJavascript("window.__lmt&&window.__lmt.reset();", null)
                    Toast.makeText(this, "Önbellek temizlendi.", Toast.LENGTH_SHORT).show()
                }
                5 -> showHome()
            }
            true
        }
        m.show()
    }

    private fun field(parent: LinearLayout, label: String, value: String, hint: String = ""): EditText {
        val tv = TextView(this)
        tv.text = label
        tv.setPadding(0, 24, 0, 4)
        parent.addView(tv)
        val et = EditText(this)
        et.setText(value)
        et.hint = hint
        et.setSingleLine()
        parent.addView(et)
        return et
    }

    private fun showSettings() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(48, 16, 48, 0)

        val key = field(box, "Gemini API anahtarı", settings.apiKey, "AIza...")
        val model = field(box, "Model", settings.model, Settings.DEFAULT_MODEL)
        val lang = field(box, "Hedef dil", settings.targetLang, "Türkçe")
        val font = field(box, "Yazı boyutu çarpanı (0.5 – 2.0)", settings.fontScale.toString(), "1.0")

        AlertDialog.Builder(this)
            .setTitle("Ayarlar")
            .setView(box)
            .setPositiveButton("Kaydet") { _, _ ->
                val changed = key.text.toString().replace(Regex("\\s"), "") != settings.apiKey ||
                    model.text.toString().trim() != settings.model ||
                    lang.text.toString().trim() != settings.targetLang
                settings.apiKey = key.text.toString()
                settings.model = model.text.toString()
                settings.targetLang = lang.text.toString()
                settings.fontScale = font.text.toString().replace(',', '.').toFloatOrNull() ?: 1.0f
                pushConfig()
                if (changed) web.evaluateJavascript("window.__lmt&&window.__lmt.reset();", null)
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    // ---------------------------------------------------------------- JS köprüsü

    private fun deliver(id: String, json: String) {
        web.evaluateJavascript("window.__lmt&&window.__lmt.done(${JSONObject.quote(id)},$json);", null)
    }

    private fun fail(id: String, msg: String, fatal: Boolean) {
        web.evaluateJavascript(
            "window.__lmt&&window.__lmt.fail(${JSONObject.quote(id)},${JSONObject.quote(msg)},$fatal);",
            null,
        )
        if (fatal) {
            setEnabledSilently(false)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun setEnabledSilently(value: Boolean) {
        enabled = value
        btnTranslate.text = if (value) "Çevir: AÇIK" else "Çevir: KAPALI"
        btnTranslate.setTextColor(if (value) 0xFF7CFFB2.toInt() else 0xFFFFFFFF.toInt())
        pushConfig()
    }

    private fun run(id: String, block: suspend () -> String) {
        scope.launch {
            try {
                deliver(id, block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: TranslationException) {
                fail(id, e.message ?: "Çeviri hatası", e.fatal)
            } catch (e: Exception) {
                fail(id, "Hata: ${e.message}", false)
            }
        }
    }

    /** Sayfadaki betik buradan çağırır; metotlar WebView'in JS thread'inde çalışır. */
    private inner class Bridge {
        @JavascriptInterface
        fun translate(id: String, src: String, pageUrl: String) {
            if (!enabled) return
            run(id) { engine.translateUrl(src, pageUrl, userAgent) }
        }

        @JavascriptInterface
        fun translateData(id: String, base64: String) {
            if (!enabled) return
            run(id) { engine.translateBase64(base64) }
        }
    }
}
