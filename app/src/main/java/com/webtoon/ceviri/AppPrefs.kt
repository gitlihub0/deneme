package com.webtoon.ceviri

import android.content.Context
import android.content.SharedPreferences

/**
 * Tüm ayarların tek yeri. Dosya adı ve eski anahtarlar ("last", "auto_update", "last_update_check")
 * önceki sürümle aynıdır; böylece güncellemede ayarlar korunur.
 * Sonraki aşamalarda yeni ayarlar buraya eklenir.
 */
class AppPrefs(ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("wt", Context.MODE_PRIVATE)

    /** Çevrilecek (görseldeki) dil. Varsayılan İngilizce. */
    var sourceLang: String
        get() = sp.getString("source_lang", "en") ?: "en"
        set(v) { if (v != sourceLang) sp.edit().putString("source_lang", v).putInt("read_rev", readRev + 1).apply() }

    /** Çeviri dili. Varsayılan Türkçe. */
    var targetLang: String
        get() = sp.getString("target_lang", "tr") ?: "tr"
        set(v) = sp.edit().putString("target_lang", v).apply()

    /** Sayfalarda okuma/çeviri açık mı? (Eski sürümle aynı anahtar.) */
    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Bölümün geri kalanını arka planda önceden işle. (Eski sürümle aynı anahtar.) */
    var prefetch: Boolean
        get() = sp.getBoolean("prefetch", true)
        set(v) = sp.edit().putBoolean("prefetch", v).apply()

    /** Okuma sonucunu etkileyen bir ayar her değiştiğinde artar; ana ekran sayfayı yeniden yükler. */
    val readRev: Int get() = sp.getInt("read_rev", 0)

    /** Okuma hassasiyeti: 0 sıkı, 1 normal, 2 gevşek, 3 çok gevşek. */
    var sensitivity: Int
        get() = sp.getInt("sensitivity", 1).coerceIn(0, 3)
        set(v) { if (v != sensitivity) sp.edit().putInt("sensitivity", v).putInt("read_rev", readRev + 1).apply() }

    /** Tanılama modu: okunan balonları yeşil, atlananları nedeniyle kırmızı göster. */
    var debug: Boolean
        get() = sp.getBoolean("debug", false)
        set(v) { if (v != debug) sp.edit().putBoolean("debug", v).putInt("read_rev", readRev + 1).apply() }

    /** Balonsuz (karışık arka plan üstündeki) yazıları da oku. */
    var freeText: Boolean
        get() = sp.getBoolean("free_text", false)
        set(v) { if (v != freeText) sp.edit().putBoolean("free_text", v).putInt("read_rev", readRev + 1).apply() }

    var autoUpdate: Boolean
        get() = sp.getBoolean("auto_update", true)
        set(v) = sp.edit().putBoolean("auto_update", v).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0L)
        set(v) = sp.edit().putLong("last_update_check", v).apply()

    var lastUrl: String?
        get() = sp.getString("last", null)
        set(v) = sp.edit().putString("last", v).apply()

    var homeUrl: String
        get() = sp.getString("home_url", DEFAULT_HOME) ?: DEFAULT_HOME
        set(v) = sp.edit().putString("home_url", v).apply()

    companion object {
        const val DEFAULT_HOME = "https://www.webtoons.com/en/"
    }
}
