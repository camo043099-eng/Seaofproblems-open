package app.seaofproblems

/**
 * Pronunciación (lectura en alfabeto latino) de las escrituras índicas: devanagari (hindi, maratí, bhojpuri), gurmukhi (panyabí),
 * bengalí, tamil, télugu, canarés y malabar. Todo en el aparato, por tablas: las nueve escrituras comparten la misma disposición de
 * Unicode (la consonante «ka» está siempre 0x15 después del inicio del bloque), así que un solo motor las lee con una configuración por escritura.
 */
internal object PronIndica {
    class Config(
        val base: Int,
        val inherente: String,            // vocal que lleva toda consonante sin signo vocálico
        val caeA: Boolean,                // aplica la caída de la «a» inherente (hindi y panyabí; en tamil/télugu/canarés/malabar se escribe siempre)
        val nasal: String,                // anusvara al final o ante consonante sin asimilación
        val asimila: Boolean,             // ñ ante palatal, m ante labial
        val eLarga: String, val oLarga: String,
        val consonantes: Map<Int, String> = emptyMap(),   // cambios sobre la tabla común, por distancia al inicio del bloque
        val ligaduras: Map<String, String> = emptyMap(),  // grupos de consonantes con lectura propia (en romano ya convertido)
        val extra: Map<Int, String> = emptyMap(),         // caracteres propios del bloque: precompuestos con nukta, chillus, etc.
    )

    // Tabla común de consonantes, por distancia a la base (0x15 = ka)
    private val CONS: Map<Int, String> = mapOf(
        0x15 to "k", 0x16 to "kh", 0x17 to "g", 0x18 to "gh", 0x19 to "ṅ",
        0x1A to "ch", 0x1B to "chh", 0x1C to "j", 0x1D to "jh", 0x1E to "ñ",
        0x1F to "ṭ", 0x20 to "ṭh", 0x21 to "ḍ", 0x22 to "ḍh", 0x23 to "ṇ",
        0x24 to "t", 0x25 to "th", 0x26 to "d", 0x27 to "dh", 0x28 to "n", 0x29 to "ṉ",
        0x2A to "p", 0x2B to "ph", 0x2C to "b", 0x2D to "bh", 0x2E to "m",
        0x2F to "y", 0x30 to "r", 0x31 to "ṟ", 0x32 to "l", 0x33 to "ḷ", 0x34 to "ḻ", 0x35 to "v",
        0x36 to "ś", 0x37 to "ṣ", 0x38 to "s", 0x39 to "h",
    )
    private val VOC_IND = mapOf(
        0x05 to "a", 0x06 to "ā", 0x07 to "i", 0x08 to "ī", 0x09 to "u", 0x0A to "ū", 0x0B to "ṛ", 0x0C to "ḷ",
        0x0D to "e", 0x0E to "e", 0x10 to "ai", 0x11 to "o", 0x12 to "o", 0x14 to "au",
    )
    private val VOC_SIGNO = mapOf(
        0x3E to "ā", 0x3F to "i", 0x40 to "ī", 0x41 to "u", 0x42 to "ū", 0x43 to "ṛ", 0x44 to "ṝ",
        0x45 to "e", 0x46 to "e", 0x48 to "ai", 0x49 to "o", 0x4A to "o", 0x4C to "au",
    )
    private val NUKTA_BASE = mapOf(0x15 to "q", 0x16 to "kh", 0x17 to "gh", 0x1C to "z", 0x21 to "ṛ", 0x22 to "ṛh", 0x2B to "f", 0x2F to "y", 0x32 to "ḷ", 0x36 to "sh")
    private const val VIRAMA = 0x4D
    private const val NUKTA = 0x3C

    private val DEVA = Config(
        0x0900, "a", true, "n", true, "e", "o",
        ligaduras = mapOf("kṣ" to "kṣ", "jñ" to "gy"),
        extra = mapOf(0x58 to "q", 0x59 to "kh", 0x5A to "gh", 0x5B to "z", 0x5C to "ṛ", 0x5D to "ṛh", 0x5E to "f", 0x5F to "y", 0x50 to "om"),
    )
    private val GURM = Config(
        0x0A00, "a", true, "n", true, "e", "o",
        consonantes = mapOf(0x36 to "sh"),
        extra = mapOf(0x59 to "kh", 0x5A to "gh", 0x5B to "z", 0x5C to "ṛ", 0x5E to "f", 0x33 to "ḷ", 0x36 to "sh", 0x72 to "i", 0x73 to "u"),
    )
    private val BENG = Config(
        0x0980, "ô", true, "ṅ", false, "e", "o",
        consonantes = mapOf(0x1A to "ch", 0x1C to "j", 0x2F to "j", 0x36 to "sh", 0x37 to "sh", 0x38 to "s", 0x3 to "ḥ"),
        ligaduras = mapOf("kṣ" to "kkh", "jñ" to "gg"),
        extra = mapOf(0x5C to "ṛ", 0x5D to "ṛh", 0x5F to "y", 0x4E to "t", 0x70 to "r", 0x71 to "w"),
    )
    private val TAML = Config(0x0B80, "a", false, "m", false, "ē", "ō", consonantes = mapOf(0x1A to "ch", 0x2F to "y"))
    private val TELU = Config(0x0C00, "a", false, "m", false, "ē", "ō")
    private val KANN = Config(0x0C80, "a", false, "m", false, "ē", "ō", extra = mapOf(0x5E to "ḻ"))
    private val MALA = Config(0x0D00, "a", false, "m", false, "ē", "ō", extra = mapOf(0x7A to "ṇ", 0x7B to "n", 0x7C to "r", 0x7D to "l", 0x7E to "ḷ", 0x7F to "k"))

    fun configDe(esc: Pronunciacion.Escritura): Config? = when (esc) {
        Pronunciacion.Escritura.DEVANAGARI -> DEVA
        Pronunciacion.Escritura.GURMUKHI -> GURM
        Pronunciacion.Escritura.BENGALI -> BENG
        Pronunciacion.Escritura.TAMIL -> TAML
        Pronunciacion.Escritura.TELUGU -> TELU
        Pronunciacion.Escritura.CANARES -> KANN
        Pronunciacion.Escritura.MALABAR -> MALA
        else -> null
    }

    private class Silaba {
        val onset = StringBuilder()
        var primera = -1            // distancia de su primera consonante (para asimilar la nasal de la sílaba anterior)
        var grupo = false           // varias consonantes juntas (ligadura)
        var vocal: String? = null   // null = inherente
        var sinVocal = false        // terminó en virama o es un carácter suelto
        var coda = ""               // nasal o visarga
        var nasal = false
        var borrada = false
        var duplica = false         // «addak» del gurmukhi: la consonante se duplica
        val inherente get() = vocal == null && !sinVocal && onset.isNotEmpty()
        val conVocal get() = !sinVocal && !borrada
    }

    /** Convierte una palabra (tramo seguido de la escritura, sin espacios). Lo que no se conoce se deja tal cual. */
    fun convertir(palabra: String, c: Config): String {
        val sil = ArrayList<Silaba>()
        var pendDup = false
        var i = 0
        val n = palabra.length
        fun off(k: Int) = palabra[k].code - c.base
        fun esCons(o: Int) = o in 0x15..0x39 && !(c.base == 0x0980 && o == 0x35) || c.extra.containsKey(o) && o in 0x58..0x5F || (c.base == 0x0D00 && o in 0x7A..0x7F)
        fun consRom(o: Int): String? = c.extra[o]?.takeIf { o in 0x58..0x5F || o in 0x7A..0x7F || o == 0x33 || o == 0x36 || o == 0x4E || o == 0x70 || o == 0x71 }
            ?: c.consonantes[o] ?: CONS[o]
        while (i < n) {
            val ch = palabra[i]
            val o = off(i)
            if (ch.code == 0x200C || ch.code == 0x200D) { i++; continue }
            // dígitos propios de cada escritura
            if (o in 0x66..0x6F) { val s = Silaba(); s.sinVocal = true; s.onset.append(('0' + (o - 0x66))); sil.add(s); i++; continue }
            // gurmukhi: ੳ ੲ ਅ llevan el signo vocálico sin sonido de consonante
            val portadora = c.base == 0x0A00 && (o == 0x05 || o == 0x72 || o == 0x73)
            if (portadora) {
                val s = Silaba(); i++
                val sig = if (i < n) VOC_SIGNO[off(i)].let { if (off(i) == 0x47) c.eLarga else if (off(i) == 0x4B) c.oLarga else it } else null
                if (sig != null && i < n && off(i) in VOC_SIGNO.keys + setOf(0x47, 0x4B)) { s.vocal = sig; i++ } else s.vocal = if (o == 0x72) "i" else if (o == 0x73) "u" else "a"
                sil.add(s); i = leerSignos(palabra, i, c, s); continue
            }
            if (o in VOC_IND.keys || o == 0x0F || o == 0x13) {
                val s = Silaba()
                s.vocal = when (o) { 0x0F -> c.eLarga; 0x13 -> c.oLarga; else -> VOC_IND[o]!! }
                i++; sil.add(s); i = leerSignos(palabra, i, c, s); continue
            }
            if (esCons(o)) {
                val s = Silaba()
                if (pendDup) { s.duplica = true; pendDup = false }
                var cuenta = 0
                var terminoEnVirama = false
                var romCons: String
                while (true) {
                    var oo = off(i)
                    romCons = consRom(oo) ?: break
                    i++
                    if (i < n && off(i) == NUKTA) { NUKTA_BASE[oo]?.let { romCons = it }; i++ }
                    if (s.primera < 0) s.primera = oo
                    s.onset.append(romCons); cuenta++
                    if (i < n && off(i) == VIRAMA) {
                        i++
                        if (i < n && esCons(off(i))) continue
                        terminoEnVirama = true
                    }
                    break
                }
                if (c.base == 0x0D00 && off(i - 1) in 0x7A..0x7F) s.sinVocal = true   // chillu: consonante sola, sin «a»
                s.grupo = cuenta > 1
                if (cuenta > 1) for ((k, v) in c.ligaduras) { val ix = s.onset.indexOf(k); if (ix >= 0) s.onset.replace(ix, ix + k.length, v) }
                if (terminoEnVirama) s.sinVocal = true
                else if (i < n) {
                    val oo = off(i)
                    val sig = when (oo) {
                        0x47 -> c.eLarga
                        0x4B -> c.oLarga
                        else -> VOC_SIGNO[oo]
                    }
                    if (sig != null) {
                        i++
                        // dos piezas de la «o» sudasiática: signo «e» + «ā» (o) o «ē» + «ā» (ō)
                        if (i < n && off(i) == 0x3E && (oo == 0x46 || oo == 0x47)) { s.vocal = if (oo == 0x46) "o" else c.oLarga; i++ } else s.vocal = sig
                    }
                }
                if (s.duplica && s.onset.isNotEmpty()) s.onset.insert(0, s.onset.toString().take(1))
                sil.add(s); i = leerSignos(palabra, i, c, s)
                continue
            }
            if (c.base == 0x0A00 && o == 0x71) { pendDup = true; i++; continue }   // addak
            // cualquier otra cosa se conserva tal cual
            val s = Silaba(); s.sinVocal = true; s.onset.append(ch); sil.add(s); i++
        }
        if (c.caeA) caidaDeLaA(sil)
        val sb = StringBuilder()
        for ((k, s) in sil.withIndex()) {
            sb.append(s.onset)
            if (!s.sinVocal && !s.borrada) sb.append(s.vocal ?: c.inherente)
            if (s.nasal) sb.append(nasalDe(c, sil.getOrNull(k + 1))) else sb.append(s.coda)
        }
        return sb.toString()
    }

    /** Signos que siguen a la sílaba: nasal (candrabindu, anusvara, tippi, bindi) y visarga. Devuelve la posición nueva. */
    private fun leerSignos(p: String, desde: Int, c: Config, s: Silaba): Int {
        var i = desde
        while (i < p.length) {
            val o = p[i].code - c.base
            when {
                o == 0x00 || o == 0x01 || o == 0x02 || (c.base == 0x0A00 && o == 0x70) -> { s.nasal = true; i++ }
                o == 0x03 -> { s.coda = "ḥ"; i++ }
                else -> return i
            }
        }
        return i
    }

    private fun nasalDe(c: Config, sig: Silaba?): String {
        if (!c.asimila || sig == null) return c.nasal
        return when (sig.primera) {
            in 0x1A..0x1E -> "ñ"
            in 0x2A..0x2E -> "m"
            else -> c.nasal
        }
    }

    /**
     * La «a» inherente que no se pronuncia: la final («rāma» se lee «rām») y la de en medio cuando la rodean dos sílabas con vocal
     * («kamala» → «kamal», «laṛakī» → «laṛkī»). Se decide de derecha a izquierda. Una final tras ligadura se conserva («satya»).
     */
    private fun caidaDeLaA(sil: List<Silaba>) {
        for (i in sil.indices.reversed()) {
            val s = sil[i]
            if (i == 0 || !s.inherente || s.coda.isNotEmpty() || s.nasal) continue
            if (i == sil.size - 1) {
                val ant = sil[i - 1]
                if (!s.grupo && ant.onset.isNotEmpty()) s.borrada = true
            } else {
                val ant = sil[i - 1]; val sig = sil[i + 1]
                if (ant.conVocal && sig.conVocal && ant.onset.isNotEmpty() && sig.onset.isNotEmpty() && !s.grupo) s.borrada = true
            }
        }
    }
}
