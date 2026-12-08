package com.webtoon.ceviri

/** OCR çıktısındaki sık harf hatalarını çeviriden önce düzeltir; çöp gibi okunmuş satırı ayıklar. */
object TextCleanup {
    private val symbolChars = "\$@#%^*_=|\\~<>{}".toSet()

    // Tek başına "l" ya da "|" çoğu zaman yanlış okunmuş "I"dır ("l don't know", "|'ll go").
    private val loneI = Regex("""(?<![\p{L}\p{N}'’])[|l](?=\s+\p{Ll}|['’](?:m|ll|ve|d)\b)""")
    private val doubleV = Regex("""(?<![\p{L}'’])VV(?=\p{L})""")
    private val twoDots = Regex("""(?<!\.)\.\.(?!\.)""")
    private val endQuote = Regex("(?<=[A-Za-rt-zA-RT-Z])['’]\\z")

    private val capsContractions = listOf(
        Regex("""\b(DON|CAN|WON|ISN|AREN|DIDN|DOESN|WASN|WEREN|HAVEN|HASN|HADN|SHOULDN|WOULDN|COULDN) T\b""") to "\$1'T",
        Regex("""\b(YOU|WE|THEY|WHO) (RE|VE|LL)\b""") to "\$1'\$2",
        Regex("""\b(I) (M|LL|VE|D)\b""") to "\$1'\$2",
        Regex("""\b(IT|THAT|LET|WHAT|HE|SHE|THERE|HERE) S\b""") to "\$1'S"
    )

    fun clean(raw: String): String {
        var t = loneI.replace(raw, "I")
        // Harf ile simge karışmış çöp sözcükleri ("ou$3e") ve yalnız simgeden oluşan parçaları at.
        t = t.split(Regex("\\s+")).filter { tok ->
            tok.isNotEmpty() &&
                !tok.all { it in symbolChars } &&
                (censoredRe.matches(tok) || !(tok.any { it.isLetter() } && tok.any { it in symbolChars }))
        }.joinToString(" ") { uncensor(it) }
        // Büyük harfli yazıda sık okuma hataları.
        if (t.none { it.isLowerCase() }) {
            t = doubleV.replace(t, "W")
            for ((re, rep) in capsContractions) t = re.replace(t, rep)
        }
        t = twoDots.replace(t, "...")
        t = endQuote.replace(t, "!")
        t = dropTrailingCloser(t)
        return t.trim()
    }

    // Yıldızlı küfür ("B*ST*RDS", "F***"): çöp sayılmaz, bilinen sözcükse açılır.
    private val censoredRe = Regex("""^([^\p{L}\p{N}*]*)(\p{L}[\p{L}*]*\*[\p{L}*]*)([^\p{L}\p{N}*]*)$""")
    private val censorable = ("bastard bastards fuck fucks fucked fucker fuckers fucking motherfucker " +
        "shit shits shitty bitch bitches damn damned hell ass asshole assholes crap piss pissed").split(" ")

    private fun uncensor(tok: String): String {
        val m = censoredRe.matchEntire(tok) ?: return tok
        val (head, core, tail) = m.destructured
        val word = censorable.firstOrNull { w ->
            w.length == core.length && w.indices.all { core[it] == '*' || core[it].lowercaseChar() == w[it] }
        } ?: return tok
        val letters = core.filter { it.isLetter() }
        val out = when {
            letters.length >= 2 && letters.all { it.isUpperCase() } -> word.uppercase(java.util.Locale.ROOT)
            core[0].isUpperCase() -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }
        return head + out + tail
    }

    /** Satır sonundaki eşsiz kapanış imi (balon kenarının okunuşu) atılır. */
    private fun dropTrailingCloser(s: String): String {
        var t = s.trimEnd()
        while (t.length > 1) {
            val c = t.last()
            val open: Char? = when (c) {
                ')' -> '('
                ']' -> '['
                '}' -> '{'
                '|' -> null
                else -> break
            }
            val unmatched = open == null || t.count { it == c } > t.count { it == open }
            if (!unmatched || !t.dropLast(1).any { it.isLetter() }) break
            t = t.dropLast(1).trimEnd()
        }
        return t
    }

    // ---- "Okuma mantıklı mı" süzgeci: bozuk okunmuş satır çeviriye gitmesin ----

    private val wordRe = Regex("[\\p{L}\\p{N}]+(?:['’-][\\p{L}\\p{N}]+)*")
    private val vowels = "aeiouyäöüàáâãåæèéêëìíîïòóôõøùúû".toSet()
    private val grunt = "hmngrszpfbtkw".toSet()
    private val oddCase = Regex("^\\p{Ll}{3,}.*\\p{Lu}")
    private val digitInside = Regex("\\p{Ll}\\d+\\p{Ll}")
    private val common = ("the a an and or but i you he she it we they me him her us them my your his its our their " +
        "this that these those is are was were be been am do does did have has had will would can could should not no " +
        "yes to of in on at for with from by as so if then than what who when where why how all just like get got go " +
        "going know want need see look come take make say said think tell let one there here out up now well oh okay " +
        "ok please sorry thank thanks hey don't it's i'm you're that's what's can't won't").split(" ").toSet()

    private fun isBadWord(w: String): Boolean {
        val letters = w.filter { it.isLetter() }
        if (letters.length < 2) return false
        if (letters == letters.uppercase()) return false // BÜYÜK HARF bağırma
        if (letters.any { it in "ıİşŞğĞ" }) return true // İngilizce satırda yalnız Türkçede olan harfler
        if (oddCase.containsMatchIn(letters)) return true // "aeatIT"
        if (digitInside.containsMatchIn(w)) return true // "b1r"
        if (letters.length >= 4 && letters.none { it.lowercaseChar() in vowels } &&
            !letters.lowercase().all { it in grunt }
        ) return true // ünlüsüz ("flnd")
        return false
    }

    /** En az 3 sözcük, en az 2 bozuk sözcük, harflerin en az üçte biri bozuk sözcüklerde ve sözcüklerin yarısından azı sık sözcükse. */
    fun looksGarbled(text: String): Boolean {
        val words = wordRe.findAll(text).map { it.value }.filter { w -> w.any { it.isLetter() } }.toList()
        if (words.size < 3) return false
        var bad = 0
        var badLetters = 0
        var letters = 0
        var known = 0
        for (w in words) {
            val l = w.count { it.isLetter() }
            letters += l
            if (w.lowercase().replace('’', '\'') in common) known++
            if (isBadWord(w)) { bad++; badLetters += l }
        }
        return bad >= 2 && badLetters * 3 >= letters && known * 2 < words.size
    }
}
