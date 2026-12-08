package com.webtoon.ceviri

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Ayarlar ekranı. Her değişiklik anında kaydedilir.
 * Yeni aşamalarda ilgili bölümler (OCR, balon tespiti, yazı silme, çeviri motoru…) buraya eklenir.
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: AppPrefs
    private lateinit var updates: UpdateHelper
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AppPrefs(applicationContext)
        updates = UpdateHelper(this, scope)

        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 48)
        }
        setContentView(ScrollView(this).apply { addView(box) })

        addTitle("Ayarlar")

        addSection("Diller")
        addLabel("Kaynak dil (görseldeki yazı)")
        val src = languageSpinner(prefs.sourceLang) { prefs.sourceLang = it }
        addLabel("Hedef dil (çeviri)")
        val dst = languageSpinner(prefs.targetLang) { prefs.targetLang = it }
        box.addView(Button(this).apply {
            text = "Kaynak ⇄ Hedef değiştir"
            setOnClickListener {
                val s = prefs.sourceLang
                prefs.sourceLang = prefs.targetLang
                prefs.targetLang = s
                src.setSelection(Languages.indexOf(prefs.sourceLang))
                dst.setSelection(Languages.indexOf(prefs.targetLang))
            }
        })

        addSection("Okuma (OCR)")
        box.addView(TextView(this).apply {
            text = "OCR motoru: Google ML Kit (cihaz üstü, çevrimdışı). Şimdilik yalnızca Latin harfli kaynak diller okunur; " +
                "Japonca, Korece, Çince vb. için diğer motorlar sonraki aşamalarda eklenecek."
            textSize = 13f
        })
        box.addView(Switch(this).apply {
            text = "Bölümün geri kalanını arka planda önceden işle"
            isChecked = prefs.prefetch
            setOnCheckedChangeListener { _, v -> prefs.prefetch = v }
        })

        addLabel("Okuma hassasiyeti")
        box.addView(Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    "Sıkı (az hata, bazı balonlar kaçabilir)",
                    "Normal",
                    "Gevşek (daha çok balon, bazen çöp okuma)",
                    "Çok gevşek (hemen hiçbir şeyi atmaz)"
                )
            )
            setSelection(prefs.sensitivity)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    prefs.sensitivity = pos
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        })
        box.addView(Switch(this).apply {
            text = "Balonsuz (resim üstü) yazıları da oku"
            isChecked = prefs.freeText
            setOnCheckedChangeListener { _, v -> prefs.freeText = v }
        })
        box.addView(TextView(this).apply {
            text = "Açıkken karışık arka plan üstündeki yazılar da okunur ve bulanık bir zeminle gösterilir. " +
                "Patlama sesi gibi efekt yazıları da okunabilir."
            textSize = 12f
        })
        box.addView(Switch(this).apply {
            text = "Tanılama modu: okunan balonlar yeşil, atlananlar kırmızı (nedeniyle) gösterilir"
            isChecked = prefs.debug
            setOnCheckedChangeListener { _, v -> prefs.debug = v }
        })

        addSection("Tarayıcı")
        addLabel("Başlangıç sayfası")
        box.addView(EditText(this).apply {
            setSingleLine()
            setText(prefs.homeUrl)
            hint = AppPrefs.DEFAULT_HOME
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) saveHome(text.toString())
            }
        }.also { homeField = it })

        addSection("Güncelleme")
        box.addView(Switch(this).apply {
            text = "Açılışta güncellemeyi denetle"
            isChecked = prefs.autoUpdate
            setOnCheckedChangeListener { _, v -> prefs.autoUpdate = v }
        })
        box.addView(Button(this).apply {
            text = "Güncellemeleri denetle (v${BuildConfig.VERSION_NAME})"
            setOnClickListener { updates.check(manual = true) }
        })
    }

    private var homeField: EditText? = null

    private fun saveHome(raw: String) {
        var t = raw.trim()
        if (t.isEmpty()) t = AppPrefs.DEFAULT_HOME
        else if (!t.startsWith("http")) t = "https://$t"
        prefs.homeUrl = t
    }

    override fun onPause() {
        // Alan odağını kaybetmeden ekran kapanırsa da başlangıç sayfası kaydedilsin.
        homeField?.let { saveHome(it.text.toString()) }
        super.onPause()
    }

    private fun languageSpinner(selectedCode: String, onPick: (String) -> Unit): Spinner {
        val sp = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                Languages.all.map { it.name }
            )
            setSelection(Languages.indexOf(selectedCode))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    onPick(Languages.all[pos].code)
                }

                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        box.addView(sp)
        return sp
    }

    private fun addTitle(t: String) = box.addView(TextView(this).apply {
        text = t
        textSize = 22f
    })

    private fun addSection(t: String) = box.addView(TextView(this).apply {
        text = t
        textSize = 17f
        setPadding(0, 48, 0, 0)
    })

    private fun addLabel(t: String) = box.addView(TextView(this).apply {
        text = t
        textSize = 13f
        setPadding(0, 24, 0, 0)
    })

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
