package app.seaofproblems

/** Cirílico (ruso; sirve para ucraniano y búlgaro en lo que comparten) y griego → latino, por tabla práctica para hispanohablantes. */
internal object PronOtras {
    private val CIR = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo", 'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y",
        'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f",
        'х' to "j", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        // ucraniano / búlgaro / serbio
        'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g", 'ў' to "u", 'ј' to "y", 'љ' to "lj", 'њ' to "nj", 'ћ' to "ch", 'ђ' to "dj", 'џ' to "dzh",
    )

    private fun conCaso(orig: Char, r: String) = if (orig.isUpperCase() && r.isNotEmpty()) r.replaceFirstChar { it.uppercaseChar() } else r

    fun cirilico(t: String): String {
        val sb = StringBuilder()
        for (c in t) {
            val r = CIR[c.lowercaseChar()]
            if (r == null) sb.append(c) else sb.append(conCaso(c, r))
        }
        return sb.toString()
    }

    private val GR = mapOf(
        'α' to "a", 'β' to "v", 'γ' to "g", 'δ' to "d", 'ε' to "e", 'ζ' to "z", 'η' to "i", 'θ' to "th", 'ι' to "i", 'κ' to "k", 'λ' to "l", 'μ' to "m",
        'ν' to "n", 'ξ' to "x", 'ο' to "o", 'π' to "p", 'ρ' to "r", 'σ' to "s", 'ς' to "s", 'τ' to "t", 'υ' to "i", 'φ' to "f", 'χ' to "j", 'ψ' to "ps", 'ω' to "o",
    )
    private val DIGRAFOS = mapOf(
        "ου" to "u", "ει" to "i", "οι" to "i", "αι" to "e", "υι" to "i", "γγ" to "ng", "γκ" to "g", "γξ" to "nx", "γχ" to "nj", "μπ" to "b", "ντ" to "d", "τσ" to "ts", "τζ" to "dz",
    )

    /** Quita los tonos y la diéresis (el griego de letras suele llevarlos) y lee por tabla con los dígrafos del griego moderno. */
    fun griego(t: String): String {
        val plano = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        val sb = StringBuilder()
        var i = 0
        while (i < plano.length) {
            val c = plano[i]
            val bajo = c.lowercaseChar()
            if (i + 1 < plano.length) {
                val par = "" + bajo + plano[i + 1].lowercaseChar()
                // αυ/ευ: «av/ev» ante vocal o consonante sonora, «af/ef» ante sorda
                if ((par == "αυ" || par == "ευ")) {
                    val sig = plano.getOrNull(i + 2)?.lowercaseChar()
                    val sorda = sig != null && sig in "κξπστφχψθ"
                    sb.append(conCaso(c, (if (bajo == 'α') "a" else "e") + if (sorda || sig == null) "f" else "v")); i += 2; continue
                }
                val d = DIGRAFOS[par]
                if (d != null && !(par == "μπ" && i > 0 && plano[i - 1].isLetter()) && !(par == "ντ" && i > 0 && plano[i - 1].isLetter())) { sb.append(conCaso(c, d)); i += 2; continue }
            }
            if (bajo == 'γ') {
                val sig = plano.getOrNull(i + 1)?.lowercaseChar()
                sb.append(conCaso(c, if (sig != null && sig in "εηιυ" ) "y" else if (sig == 'α' && false) "y" else "g")); i++; continue
            }
            val r = GR[bajo]
            sb.append(if (r == null) c else conCaso(c, r)); i++
        }
        return sb.toString()
    }
}
