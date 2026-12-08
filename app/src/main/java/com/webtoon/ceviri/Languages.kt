package com.webtoon.ceviri

class Lang(val code: String, val name: String)

/** Kaynak ve hedef dil listesi (eklentideki dil listesiyle uyumlu olacak şekilde genişletilebilir). */
object Languages {
    val all: List<Lang> = listOf(
        Lang("en", "İngilizce"),
        Lang("ja", "Japonca"),
        Lang("ko", "Korece"),
        Lang("zh", "Çince (Basitleştirilmiş)"),
        Lang("zh-TW", "Çince (Geleneksel)"),
        Lang("tr", "Türkçe"),
        Lang("ar", "Arapça"),
        Lang("el", "Yunanca"),
        Lang("hi", "Hintçe"),
        Lang("ta", "Tamilce"),
        Lang("te", "Telugu"),
        Lang("th", "Tayca"),
        Lang("ru", "Rusça"),
        Lang("uk", "Ukraynaca"),
        Lang("es", "İspanyolca"),
        Lang("fr", "Fransızca"),
        Lang("de", "Almanca"),
        Lang("it", "İtalyanca"),
        Lang("pt", "Portekizce"),
        Lang("id", "Endonezce"),
        Lang("vi", "Vietnamca"),
        Lang("pl", "Lehçe"),
        Lang("nl", "Felemenkçe"),
        Lang("fa", "Farsça"),
    )

    /** Latin alfabesiyle yazılan diller (ML Kit Latin okuyucusunun okuyabildikleri). */
    val latinCodes = setOf("en", "tr", "es", "fr", "de", "it", "pt", "id", "vi", "pl", "nl")

    fun name(code: String): String = all.firstOrNull { it.code == code }?.name ?: code

    fun indexOf(code: String): Int = all.indexOfFirst { it.code == code }.coerceAtLeast(0)
}
