package com.webtoon.ceviri

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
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
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var urlBar: EditText
    private lateinit var toggle: Button
    private lateinit var prefs: SharedPreferences
    private lateinit var engine: Engine
    private lateinit var shimJs: String
    private lateinit var contentJs: String
    private lateinit var updater: Updater
    private var translateOn = true
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("wt", Context.MODE_PRIVATE)
        translateOn = prefs.getBoolean("enabled", true)
        shimJs = assets.open("shim.js").bufferedReader().use { it.readText() }
        contentJs = assets.open("content.js").bufferedReader().use { it.readText() }

        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        engine = Engine(applicationContext, prefs, web.settings.userAgentString)
        engine.notice = { msg -> runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } }
        web.addJavascriptInterface(Bridge(), "WTBridge")
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) urlBar.setText(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) prefs.edit().putString("last", url).apply()
                inject()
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
            setOnClickListener { setTranslate(!translateOn) }
        }
        val settingsBtn = Button(this).apply {
            text = "⚙"
            setOnClickListener { showSettings() }
        }
        bar.addView(urlBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(toggle)
        bar.addView(settingsBtn)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bar)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        refreshToggle()
        web.loadUrl(prefs.getString("last", null) ?: "https://www.webtoons.com/en/")

        updater = Updater(applicationContext)
        updater.cleanup()
        // Açılışta en fazla 6 saatte bir sessizce yeni sürüm ara.
        val now = System.currentTimeMillis()
        if (prefs.getBoolean("auto_update", true) && now - prefs.getLong("last_update_check", 0) > 6 * 3600_000L) {
            prefs.edit().putLong("last_update_check", now).apply()
            checkUpdate(manual = false)
        }
    }

    /** GitHub'da yeni sürüm var mı diye bakar; varsa onay penceresi açar. */
    private fun checkUpdate(manual: Boolean) {
        scope.launch {
            try {
                val r = updater.check()
                if (r == null) {
                    if (manual) Toast.makeText(this@MainActivity, "Uygulama güncel (v${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                } else {
                    showUpdateDialog(r)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (manual) Toast.makeText(this@MainActivity, "Güncelleme denetlenemedi: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showUpdateDialog(r: ReleaseInfo) {
        if (isFinishing) return
        val mb = if (r.size > 0) " (%.1f MB)".format(r.size / 1048576.0) else ""
        val notes = if (r.notes.isBlank()) "" else "\n\n" + r.notes.take(600)
        AlertDialog.Builder(this)
            .setTitle("Yeni sürüm: ${r.tag}")
            .setMessage("Şu an: v${BuildConfig.VERSION_NAME}$mb$notes")
            .setPositiveButton("Güncelle") { _, _ -> downloadAndInstall(r) }
            .setNegativeButton("Sonra", null)
            .show()
    }

    private fun downloadAndInstall(r: ReleaseInfo) {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val box = LinearLayout(this).apply {
            setPadding(48, 32, 48, 8)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        var job: Job? = null
        val dlg = AlertDialog.Builder(this)
            .setTitle("${r.tag} indiriliyor…")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("İptal") { _, _ -> job?.cancel() }
            .show()
        job = scope.launch {
            try {
                val apk = updater.download(r) { p -> runOnUiThread { bar.progress = p } }
                dlg.dismiss()
                if (!updater.install(this@MainActivity, apk)) {
                    Toast.makeText(
                        this@MainActivity,
                        "Bu uygulama için \"bilinmeyen kaynaklardan yüklemeye\" izin ver, sonra tekrar Güncelle'ye bas.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: CancellationException) {
                dlg.dismiss()
            } catch (e: Throwable) {
                dlg.dismiss()
                Toast.makeText(this@MainActivity, "Güncelleme başarısız: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshToggle() {
        toggle.text = if (translateOn) "Çeviri: AÇIK" else "Çeviri: KAPALI"
    }

    private fun setTranslate(v: Boolean) {
        translateOn = v
        prefs.edit().putBoolean("enabled", v).apply()
        refreshToggle()
        web.evaluateJavascript("window.__wtSet && window.__wtSet('enabled', $v)", null)
    }

    private fun inject() {
        val prefetch = prefs.getBoolean("prefetch", true)
        val shim = shimJs.replace("__ENABLED__", translateOn.toString()).replace("__PREFETCH__", prefetch.toString())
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

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setPadding(0, 28, 0, 0)
    }

    private fun spinner(items: List<String>, selected: Int) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(selected)
    }

    private fun field(hintText: String, value: String) = EditText(this).apply {
        hint = hintText
        setText(value)
        setSingleLine()
    }

    private fun showSettings() {
        val engines = listOf("google", "deepl", "ai")
        val providers = listOf("claude", "gemini")
        val cb = CheckBox(this).apply {
            text = "Bölümün geri kalanını arka planda önceden çevir"
            isChecked = prefs.getBoolean("prefetch", true)
        }
        val joinCb = CheckBox(this).apply {
            text = "Cümleyi birleştir (. ! ? görene kadar tek parça çevir)"
            isChecked = prefs.getBoolean("join_sentences", true)
        }
        val autoUpd = CheckBox(this).apply {
            text = "Açılışta güncellemeyi denetle"
            isChecked = prefs.getBoolean("auto_update", true)
        }
        val updBtn = Button(this).apply {
            text = "Güncellemeleri denetle (v${BuildConfig.VERSION_NAME})"
            setOnClickListener { checkUpdate(manual = true) }
        }
        val engineSp = spinner(
            listOf("Google Translate (ücretsiz)", "DeepL (anahtar gerekir)", "Yapay zekâ modeli (anahtar gerekir)"),
            engines.indexOf(prefs.getString("engine", "google") ?: "google").coerceAtLeast(0)
        )
        val deeplKey = field("DeepL anahtarı", prefs.getString("deepl", "") ?: "")
        val provSp = spinner(
            listOf("Claude (Anthropic)", "Gemini (Google)"),
            providers.indexOf(prefs.getString("ai_provider", "claude") ?: "claude").coerceAtLeast(0)
        )
        val aiKey = field("Yapay zekâ API anahtarı", prefs.getString("ai_key", "") ?: "")
        val aiModel = field("Model adı (boşsa varsayılan)", prefs.getString("ai_model", "") ?: "")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(cb)
            addView(joinCb)
            addView(autoUpd)
            addView(updBtn)
            addView(label("Çeviri motoru"))
            addView(engineSp)
            addView(label("DeepL"))
            addView(deeplKey)
            addView(label("Yapay zekâ sağlayıcı"))
            addView(provSp)
            addView(aiKey)
            addView(aiModel)
        }
        AlertDialog.Builder(this)
            .setTitle("Ayarlar")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Kaydet") { _, _ ->
                prefs.edit()
                    .putBoolean("prefetch", cb.isChecked)
                    .putBoolean("join_sentences", joinCb.isChecked)
                    .putBoolean("auto_update", autoUpd.isChecked)
                    .putString("engine", engines[engineSp.selectedItemPosition])
                    .putString("deepl", deeplKey.text.toString().trim())
                    .putString("ai_provider", providers[provSp.selectedItemPosition])
                    .putString("ai_key", aiKey.text.toString().trim())
                    .putString("ai_model", aiModel.text.toString().trim())
                    .apply()
                web.evaluateJavascript("window.__wtSet && window.__wtSet('prefetch', ${cb.isChecked})", null)
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    /** content.js'ten gelen çeviri isteklerini karşılar. */
    inner class Bridge {
        @JavascriptInterface
        fun translate(id: Int, json: String) {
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
