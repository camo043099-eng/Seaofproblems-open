package app.seaofproblems

/**
 * Han → pinyin con tonos (mandarín, simplificado y tradicional) o jyutping con número de tono (cantonés).
 * Diccionario en assets/pron: lectura por carácter y, aparte, palabras de varios caracteres cuya lectura cambia respecto a la de sus caracteres sueltos.
 * Se carga una sola vez, diferido; la parte cantonesa de palabras solo si la letra es cantonesa.
 */
internal object PronChino {
    private val lock = Any()
    private var man: HashMap<Char, String>? = null
    private var yue: HashMap<Char, String>? = null
    private var palMan: HashMap<String, String>? = null
    private var palYue: HashMap<String, String>? = null

    private fun leer(nombre: String, f: (List<String>) -> Unit) {
        val ins = Pronunciacion.fuente(nombre) ?: return
        ins.bufferedReader(Charsets.UTF_8).useLines { ls -> ls.forEach { f(it.split('\t')) } }
    }

    private fun cargarChars() = synchronized(lock) {
        if (man == null) {
            val m = HashMap<Char, String>(50000); val y = HashMap<Char, String>(30000)
            leer("zh_c.txt") { p -> if (p.size >= 2 && p[0].length == 1) { if (p[1].isNotEmpty()) m[p[0][0]] = p[1]; if (p.size > 2 && p[2].isNotEmpty()) y[p[0][0]] = p[2] } }
            man = m; yue = y
        }
    }
    private fun cargarPalabras(canto: Boolean) = synchronized(lock) {
        if (!canto && palMan == null) { val h = HashMap<String, String>(30000); leer("zh_w.txt") { p -> if (p.size >= 2) h[p[0]] = p[1] }; palMan = h }
        if (canto && palYue == null) { val h = HashMap<String, String>(60000); leer("yue_w.txt") { p -> if (p.size >= 2) h[p[0]] = p[1] }; palYue = h }
    }

    fun convertir(t: String, cantones: Boolean): String {
        cargarChars(); cargarPalabras(cantones)
        val pal = (if (cantones) palYue else palMan)!!
        val sueltos = (if (cantones) yue else man)!!
        val out = StringBuilder()
        var i = 0
        fun sep() { if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ') }
        while (i < t.length) {
            var tomada = 0
            for (L in minOf(4, t.length - i) downTo 2) {
                val s = pal[t.substring(i, i + L)]
                if (s != null) {
                    sep()
                    if (cantones) out.append(s) else out.append(unirPinyin(s))
                    tomada = L; break
                }
            }
            if (tomada == 0) {
                val c = t[i]
                val s = sueltos[c] ?: if (cantones) man!![c] else null
                if (s != null) { sep(); out.append(s) } else { sep(); out.append(c) }   // sin lectura conocida: el carácter se deja tal cual
                tomada = 1
            }
            i += tomada
        }
        return out.toString()
    }

    /** Sílabas de una palabra pegadas; con apóstrofo si la siguiente empieza por vocal (xī'ān). */
    private fun unirPinyin(s: String): String {
        val sil = s.split(' ')
        val sb = StringBuilder(sil[0])
        for (k in 1 until sil.size) {
            if (sil[k].isNotEmpty() && sil[k][0] in "aeoāáǎàēéěèōóǒò") sb.append('\'')
            sb.append(sil[k])
        }
        return sb.toString()
    }
}
