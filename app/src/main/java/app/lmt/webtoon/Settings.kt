package app.lmt.webtoon

import android.content.Context

/** Kullanıcı ayarları (uygulamaya özel SharedPreferences). */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("lmt", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString("apiKey", "") ?: ""
        set(value) = prefs.edit().putString("apiKey", value.replace(Regex("\\s"), "")).apply()

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString("model", value.trim().ifEmpty { DEFAULT_MODEL }).apply()

    var targetLang: String
        get() = prefs.getString("targetLang", "Türkçe") ?: "Türkçe"
        set(value) = prefs.edit().putString("targetLang", value.trim().ifEmpty { "Türkçe" }).apply()

    var fontScale: Float
        get() = prefs.getFloat("fontScale", 1.0f)
        set(value) = prefs.edit().putFloat("fontScale", value.coerceIn(0.5f, 2.0f)).apply()

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
    }
}
