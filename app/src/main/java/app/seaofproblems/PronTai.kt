package app.seaofproblems

/**
 * Tailandés → romanización legible tipo RTGS simplificado: sin marcas de tono; vocales largas con macrón (ā ī ū ē ō; un solo criterio).
 * El tailandés no separa palabras: cada tramo sale como una cadena continua de sílabas unidas con guion. Aproximado, aceptado como límite.
 */
internal object PronTai {
    private val INI = HashMap<Char, String>().apply {
        fun p(cs: String, r: String) = cs.forEach { put(it, r) }
        p("ก", "k"); p("ขฃคฅฆ", "kh"); p("ง", "ng"); p("จ", "ch"); p("ฉชฌ", "ch"); p("ซศษส", "s"); p("ญย", "y"); p("ฎด", "d"); p("ฏต", "t")
        p("ฐฑฒถทธ", "th"); p("ณน", "n"); p("บ", "b"); p("ป", "p"); p("ผพภ", "ph"); p("ฝฟ", "f"); p("ม", "m"); p("ร", "r"); p("ลฬ", "l"); p("ว", "w"); p("หฮ", "h"); p("อ", "")
    }
    private val FIN = HashMap<Char, String>().apply {
        fun p(cs: String, r: String) = cs.forEach { put(it, r) }
        p("กขฃคฅฆ", "k"); p("ง", "ng"); p("จชซฎฏดตถทธศษสฉฐฑฒผ", "t"); p("นณญรลฬ", "n"); p("บปพฟภ", "p"); p("ม", "m"); p("ย", "i"); p("ว", "o")
    }
    private fun cons(c: Char) = c in 'ก'..'ฮ'
    private fun lead(c: Char) = c in 'เ'..'ไ'
    private fun dep(c: Char) = c == 'ะ' || c == 'ั' || c == 'า' || c == 'ำ' || c in 'ิ'..'ู' || c == '็'
    private val CLUS_R = "กขคตปผพทศ"; private val CLUS_L = "กขคปผพ"

    fun convertir(entrada: String): String {
        // limpieza: tonos, repetidor, «ฯ», dígitos y consonantes silenciadas por ์
        val sb0 = StringBuilder()
        for ((k, c) in entrada.withIndex()) {
            val sig = entrada.getOrNull(k + 1)
            when {
                c in '\u0E48'..'\u0E4B' || c == 'ๆ' || c == 'ฯ' || c == '\u0E4C' -> {}
                sig == '\u0E4C' -> {}
                else -> sb0.append(c)
            }
        }
        val s = sb0.toString()
        val n = s.length
        val sils = ArrayList<String>()
        var i = 0
        while (i < n) {
            val c = s[i]
            if (c in '๐'..'๙') { sils.add(('0' + (c - '๐')).toString()); i++; continue }
            if (!cons(c) && !lead(c)) { sils.add(c.toString()); i++; continue }
            val pre = if (lead(c)) c else null
            if (pre != null) i++
            if (i >= n || !cons(s[i])) { sils.add(pre.toString()); continue }
            var ini = s[i]; i++
            // «ห» o «อ» mudas delante de consonante baja
            if ((ini == 'ห' || ini == 'อ') && i < n && s[i] in "งญนมยรลว" && (i + 1 >= n || dep(s[i + 1]) || cons(s[i + 1]) || lead(s[i + 1]))) {
                if (!(ini == 'อ' && s[i] != 'ย')) { ini = s[i]; i++ }
            }
            var onset = INI[ini] ?: ""
            // grupo de consonantes
            if (i < n && ((s[i] == 'ร' && ini in CLUS_R) || (s[i] == 'ล' && ini in CLUS_L) || (s[i] == 'ว' && ini in "กขค"))) {
                val d = s.getOrNull(i + 1)
                val ok = pre != null || (d != null && dep(d)) || (d != null && cons(d) && i + 2 >= n && s[i] != 'ว')
                if (ok) { onset += INI[s[i]] ?: ""; i++ }
            }
            var v: String? = null
            var largo = false
            fun sigue(k: Int) = s.getOrNull(i + k)
            when (pre) {
                'เ' -> when {
                    sigue(0) == 'ี' && sigue(1) == 'ย' -> { v = "ia"; i += 2 }
                    sigue(0) == 'ื' && sigue(1) == 'อ' -> { v = "uea"; i += 2 }
                    sigue(0) == 'ื' -> { v = "uea"; i++ }
                    sigue(0) == 'า' && sigue(1) == 'ะ' -> { v = "o"; i += 2 }
                    sigue(0) == 'า' -> { v = "ao"; i++ }
                    sigue(0) == 'ะ' -> { v = "e"; i++ }
                    sigue(0) == 'ิ' -> { v = "oe"; i++ }
                    sigue(0) == 'ี' -> { v = "ī"; i++ }
                    sigue(0) == '็' -> { v = "e"; i++ }
                    sigue(0) == 'อ' && (sigue(1) == null || !(dep(sigue(1)!!))) -> { v = "oe"; i++ }
                    sigue(0) == 'ย' && (sigue(1) == null || !dep(sigue(1)!!)) -> { v = "oei"; i++ }
                    else -> { v = "ē"; largo = true }
                }
                'แ' -> if (sigue(0) == 'ะ') { v = "ae"; i++ } else if (sigue(0) == '็') { v = "ae"; i++ } else v = "ae"
                'โ' -> if (sigue(0) == 'ะ') { v = "o"; i++ } else { v = "ō"; largo = true }
                'ใ', 'ไ' -> v = "ai"
                else -> when {
                    sigue(0) == 'ั' && sigue(1) == 'ว' -> { v = "ua"; i += 2 }
                    sigue(0) == 'ั' && sigue(1) == 'ย' -> { v = "ai"; i += 2 }
                    sigue(0) == 'ั' -> { v = "a"; i++ }
                    sigue(0) == 'ะ' -> { v = "a"; i++ }
                    sigue(0) == 'า' && sigue(1) == 'ย' -> { v = "ai"; i += 2 }
                    sigue(0) == 'า' && sigue(1) == 'ว' -> { v = "ao"; i += 2 }
                    sigue(0) == 'า' -> { v = "ā"; i++; largo = true }
                    sigue(0) == 'ำ' -> { v = "am"; i++ }
                    sigue(0) == 'ิ' && sigue(1) == 'ว' -> { v = "io"; i += 2 }
                    sigue(0) == 'ิ' -> { v = "i"; i++ }
                    sigue(0) == 'ี' -> { v = "ī"; i++; largo = true }
                    sigue(0) == 'ึ' -> { v = "ue"; i++ }
                    sigue(0) == 'ื' && sigue(1) == 'อ' -> { v = "uea"; i += 2 }
                    sigue(0) == 'ื' -> { v = "ue"; i++ }
                    sigue(0) == 'ุ' && sigue(1) == 'ย' -> { v = "ui"; i += 2 }
                    sigue(0) == 'ุ' -> { v = "u"; i++ }
                    sigue(0) == 'ู' -> { v = "ū"; i++; largo = true }
                    sigue(0) == 'อ' && (sigue(1) == null || !dep(sigue(1)!!)) -> { v = "o"; i++ }
                    sigue(0) == 'ว' && sigue(1) != null && cons(sigue(1)!!) && (sigue(2) == null || !dep(sigue(2)!!)) -> { v = "ua"; i++ }   // «-ัว» sin la marca: ตวง
                    else -> v = null
                }
            }
            // consonante final
            var fin = ""
            if (i < n && cons(s[i])) {
                val d = s.getOrNull(i + 1)
                val inicioDeGrupo = d != null && s.getOrNull(i + 2)?.let { dep(it) } == true && ((d == 'ร' && s[i] in CLUS_R) || (d == 'ล' && s[i] in CLUS_L) || (d == 'ว' && s[i] in "กขค"))
                val esFinal = if (v != null) !(d != null && dep(d) && d != '็') && !inicioDeGrupo else (i == n - 1 || (d != null && lead(d)) || (d != null && cons(d) && i + 2 >= n && false))
                // sin vocal escrita: la consonante siguiente es final solo al terminar la palabra o antes de otra vocal inicial
                if (esFinal && !(v != null && s[i] == 'ว' && d != null && dep(d))) {
                    if (v == null) v = "o"
                    fin = if ((pre == 'ใ' || pre == 'ไ') && s[i] == 'ย') "" else FIN[s[i]] ?: ""; i++
                }
            }
            if (v == null) v = "a"
            if (fin.isNotEmpty() && largo && fin != "i") v = v.replace("ā", "a").replace("ī", "i").replace("ū", "u").replace("ē", "e").replace("ō", "o").let { if (pre == null && sigue(-1) == 'า') "a" else it }
            sils.add(onset + v + fin)
        }
        // unir con guion solo sílabas seguidas
        val out = StringBuilder()
        var previaSil = false
        for (x in sils) {
            val esSil = x.length > 1 || x[0].isLetter()
            if (previaSil && esSil) out.append('-')
            out.append(x); previaSil = esSil
        }
        return out.toString()
    }
}
