package app.seaofproblems

/**
 * Árabe (y urdu) → latino. APROXIMADO por naturaleza: el árabe escrito casi no marca las vocales cortas, así que solo se escriben donde el texto
 * las marca (harakat) o en una lista corta de palabras muy frecuentes; lo demás sale como esqueleto de consonantes con las vocales largas.
 */
internal object PronArabe {
    private val CONS = mapOf(
        'ب' to "b", 'ت' to "t", 'ث' to "th", 'ج' to "j", 'ح' to "ḥ", 'خ' to "kh", 'د' to "d", 'ذ' to "dh", 'ر' to "r", 'ز' to "z",
        'س' to "s", 'ش' to "sh", 'ص' to "ṣ", 'ض' to "ḍ", 'ط' to "ṭ", 'ظ' to "ẓ", 'ع' to "ʿ", 'غ' to "gh", 'ف' to "f", 'ق' to "q",
        'ك' to "k", 'ک' to "k", 'ل' to "l", 'م' to "m", 'ن' to "n", 'ه' to "h", 'ء' to "ʾ", 'ؤ' to "ʾ", 'ئ' to "ʾ",
        // persa / urdu
        'پ' to "p", 'چ' to "ch", 'ڈ' to "ḍ", 'ٹ' to "ṭ", 'ڑ' to "ṛ", 'ژ' to "zh", 'گ' to "g", 'ہ' to "h", 'ھ' to "h", 'ۃ' to "h", 'ڤ' to "v", 'ں' to "n", 'ڻ' to "ṇ",
    )
    private val URDU_PROPIAS = "پچڈٹڑژگکہھںےۓیۂ".toSet()
    fun esUrdu(l: String) = l.any { it in URDU_PROPIAS } || l.contains("ہ") || l.contains("ے")

    private const val FATHA = 'َ'; private const val DAMMA = 'ُ'; private const val KASRA = 'ِ'
    private const val SUKUN = 'ْ'; private const val SHADDA = 'ّ'; private const val DAGGER = 'ٰ'
    private val TANWIN = mapOf('ً' to "an", 'ٌ' to "un", 'ٍ' to "in")

    // Palabras muy frecuentes con su lectura (sin harakat). Árabe y urdu.
    private val FRECUENTES = mapOf(
        "في" to "fī", "من" to "min", "على" to "ʿalā", "إلى" to "ilā", "الى" to "ilā", "عن" to "ʿan", "ما" to "mā", "لا" to "lā", "نعم" to "naʿam",
        "أنا" to "anā", "انا" to "anā", "أنت" to "anta", "انت" to "anta", "أنتِ" to "anti", "هو" to "huwa", "هي" to "hiya", "نحن" to "naḥnu",
        "هذا" to "hādhā", "هذه" to "hādhihi", "ذلك" to "dhālika", "كل" to "kull", "كيف" to "kayfa", "لماذا" to "limādhā", "ماذا" to "mādhā",
        "قلب" to "qalb", "قلبي" to "qalbī", "حب" to "ḥubb", "حبي" to "ḥubbī", "حبيبي" to "ḥabībī", "حبيبتي" to "ḥabībatī", "عيون" to "ʿuyūn",
        "عيني" to "ʿaynī", "يا" to "yā", "الله" to "allāh", "ليل" to "layl", "الليل" to "al-layl", "يوم" to "yawm", "عمري" to "ʿumrī",
        "روحي" to "rūḥī", "دنيا" to "dunyā", "الدنيا" to "ad-dunyā", "بحبك" to "baḥibbak", "أحبك" to "uḥibbuk", "احبك" to "uḥibbuk", "بعشقك" to "baʿshaqak",
        "مع" to "maʿa", "بس" to "bas", "ليه" to "laysh", "ليش" to "laysh", "شو" to "shū", "هيك" to "hayk", "كده" to "kida", "دي" to "dī",
        "أبدا" to "abadan", "أبداً" to "abadan", "اللي" to "illī", "مش" to "mish", "مين" to "mīn", "فين" to "fīn", "إيه" to "ēh", "ايه" to "ēh",
        // urdu / hindi-urdu
        "کا" to "kā", "کی" to "kī", "کے" to "ke", "کو" to "ko", "سے" to "se", "میں" to "main", "ہے" to "hai", "ہیں" to "hain", "ہو" to "ho", "تھا" to "thā",
        "تھی" to "thī", "تم" to "tum", "ہم" to "ham", "آپ" to "āp", "میرا" to "merā", "میری" to "merī", "تیرا" to "terā", "تو" to "to", "اور" to "aur",
        "نہیں" to "nahīn", "دل" to "dil", "پیار" to "pyār", "محبت" to "muḥabbat", "عشق" to "ishq", "یہ" to "yeh", "وہ" to "woh", "جان" to "jān",
        "زندگی" to "zindagī", "کیا" to "kyā", "کب" to "kab", "جب" to "jab", "اب" to "ab", "بھی" to "bhī", "ہی" to "hī", "نے" to "ne", "پر" to "par",
        "رات" to "rāt", "دن" to "din", "یار" to "yār", "ساتھ" to "sāth", "لیے" to "liye", "ایک" to "ek", "بہت" to "bohat", "صنم" to "sanam",
    )

    private fun esMarca(c: Char) = c in '\u064B'..'\u065F' || c == DAGGER || c == '\u0640'

    fun convertir(t: String, urdu: Boolean): String {
        // El tramo es una palabra de escritura árabe; la puntuación árabe va aparte
        val sb = StringBuilder()
        var ini = 0
        fun cierra(fin: Int) { if (fin > ini) sb.append(palabra(t.substring(ini, fin), urdu)); }
        for ((k, c) in t.withIndex()) {
            if (c == '،' || c == '؟' || c == '؛' || c == '۔' || c == '٪') { cierra(k); sb.append(when (c) { '،' -> ","; '؟' -> "?"; '؛' -> ";"; '۔' -> "."; else -> "%" }); ini = k + 1 }
        }
        cierra(t.length)
        return sb.toString()
    }

    private fun palabra(w: String, urdu: Boolean): String {
        val desnuda = w.filter { !esMarca(it) }
        FRECUENTES[desnuda]?.let { return it }
        // Artículo al-: «ال» al inicio seguido de más letras
        if (desnuda.length > 2 && desnuda.startsWith("ال") && !urdu) return "al-" + palabra(w.drop(w.indexOf('ل') + 1), urdu)
        val sb = StringBuilder()
        val n = w.length
        var i = 0
        var primera = true
        fun marcaDe(k: Int): Char? { var j = k + 1; while (j < n && esMarca(w[j])) { if (w[j] in "َُِّْ" || w[j] in TANWIN || w[j] == DAGGER) return w[j]; j++ }; return null }
        while (i < n) {
            val c = w[i]
            if (esMarca(c)) {
                when {
                    c == FATHA -> sb.append('a'); c == DAMMA -> sb.append('u'); c == KASRA -> sb.append('i')
                    c == DAGGER -> sb.append('ā')
                    TANWIN.containsKey(c) -> sb.append(TANWIN[c])
                    c == SHADDA -> { val ult = sb.takeLastWhile { it !in "aiuāīū" }; if (ult.isNotEmpty()) sb.append(ult) else if (sb.isNotEmpty()) sb.append(sb.last()) }
                }
                i++; continue
            }
            val sigMarca = marcaDe(i)
            val prevEsLetra = i > 0
            val ultimo = i == n - 1 || (i + 1 until n).all { esMarca(w[it]) }
            when (c) {
                'ا' -> sb.append(if (primera) "a" else "ā")
                'أ', 'إ' -> sb.append(if (c == 'إ') "i" else "a")
                'آ' -> sb.append("ʾā")
                'ى' -> sb.append(if (urdu) "ī" else "ā")
                'ة' -> sb.append("a")
                'و' -> sb.append(if (primera || sigMarca == FATHA || sigMarca == DAMMA || sigMarca == KASRA) "w" else if (urdu && ultimo) "o" else "ū")
                'ي', 'ی', 'ئ' -> if (c == 'ئ') sb.append("ʾ") else sb.append(if (primera || sigMarca == FATHA || sigMarca == DAMMA || sigMarca == KASRA) "y" else "ī")
                'ے', 'ۓ' -> sb.append("e")
                'ں' -> sb.append("n")
                'ھ' -> sb.append("h")
                else -> CONS[c]?.let { sb.append(it) } ?: sb.append(c)   // sin conversión conocida: se deja tal cual
            }
            if (c != 'ؤ') primera = false
            i++
        }
        return sb.toString()
    }
}
