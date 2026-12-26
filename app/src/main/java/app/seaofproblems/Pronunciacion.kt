package app.seaofproblems

import java.io.InputStream

/**
 * Pronunciación de letras en todas las escrituras: cada línea (y cada tramo de una línea mixta) se convierte con el conversor de su
 * escritura, conservando el orden. Lo que ya es alfabeto latino queda igual; el carácter sin conversión conocida se deja tal cual.
 * Todo dentro del aparato; los diccionarios (chino) se leen de los assets la primera vez que hacen falta, siempre fuera del hilo de pantalla.
 */
object Pronunciacion {
    enum class Escritura { HAN, KANA, HANGUL, DEVANAGARI, GURMUKHI, BENGALI, TAMIL, TELUGU, CANARES, MALABAR, TAI, ARABE, CIRILICO, GRIEGO, OTRA }

    /** De dónde salen los diccionarios; las pruebas de escritorio lo reemplazan. */
    @Volatile var fuente: (String) -> InputStream? = { n -> try { SeaofproblemsApp.instancia.assets.open("pron/$n") } catch (_: Exception) { null } }

    fun escrituraDe(c: Char): Escritura {
        val k = c.code
        return when {
            k in 0x4E00..0x9FFF || k in 0x3400..0x4DBF || k == 0x3005 -> Escritura.HAN
            k in 0x3041..0x3096 || k in 0x30A1..0x30FA || k == 0x30FC -> Escritura.KANA
            k in 0xAC00..0xD7A3 -> Escritura.HANGUL
            k in 0x0900..0x097F -> Escritura.DEVANAGARI
            k in 0x0980..0x09FF -> Escritura.BENGALI
            k in 0x0A00..0x0A7F -> Escritura.GURMUKHI
            k in 0x0B80..0x0BFF -> Escritura.TAMIL
            k in 0x0C00..0x0C7F -> Escritura.TELUGU
            k in 0x0C80..0x0CFF -> Escritura.CANARES
            k in 0x0D00..0x0D7F -> Escritura.MALABAR
            k in 0x0E00..0x0E7F -> Escritura.TAI
            k in 0x0600..0x06FF || k in 0x0750..0x077F || k in 0xFB50..0xFDFF || k in 0xFE70..0xFEFF -> Escritura.ARABE
            k in 0x0400..0x04FF -> Escritura.CIRILICO
            k in 0x0370..0x03FF || k in 0x1F00..0x1FFF -> Escritura.GRIEGO
            else -> Escritura.OTRA
        }
    }

    /** ¿La línea trae alguna escritura que este sistema convierte además de hangul y kana (que tienen su camino propio)? Incluye los han. */
    fun tieneEscrituraNueva(l: String) = l.any { val e = escrituraDe(it); e != Escritura.OTRA && e != Escritura.HANGUL && e != Escritura.KANA }

    private val MARCAS_CANTONESAS = "嘅喺唔冇佢哋咗嚟啲咁嘢睇乜嗰俾畀咩啱嘥諗噉".toSet()

    /** Señal cantonesa clara en la letra completa: varias de las palabras propias del cantonés. */
    fun esCantonesa(lineas: List<String>): Boolean = lineas.sumOf { l -> l.count { it in MARCAS_CANTONESAS } } >= 2

    /** Convierte una línea. Devuelve null si no hay nada que convertir o si la lectura queda igual al original. */
    fun linea(l: String, cantones: Boolean): String? {
        val sb = StringBuilder()
        var i = 0
        val n = l.length
        while (i < n) {
            val e = escrituraDe(l[i])
            if (e == Escritura.OTRA) { sb.append(l[i]); i++; continue }
            var j = i + 1
            // El tramo de una escritura incluye lo que le es propio (marcas, dígitos y signos de su bloque) pero no espacios
            while (j < n && escrituraDe(l[j]) == e) j++
            // La marca de tono o vocal que Unicode dejó como «común» (ZWJ, etc.) no corta el tramo
            val tramo = l.substring(i, j)
            val r = convertirTramo(tramo, e, cantones, l)
            // un espacio entre el tramo convertido y una palabra latina pegada para que no se junten
            if (sb.isNotEmpty() && sb.last().isLetterOrDigit() && r.firstOrNull()?.isLetterOrDigit() == true) sb.append(' ')
            sb.append(r)
            if (j < n && r.lastOrNull()?.isLetterOrDigit() == true && l[j].isLetterOrDigit()) sb.append(' ')
            i = j
        }
        val r = sb.toString().trim()
        return r.takeIf { it.isNotBlank() && it != l.trim() }
    }

    private fun convertirTramo(t: String, e: Escritura, cantones: Boolean, linea: String): String = try {
        when (e) {
            Escritura.HAN -> PronChino.convertir(t, cantones)
            Escritura.KANA -> Letras.romanizar(t) ?: t
            Escritura.HANGUL -> Letras.romanizar(t) ?: t
            Escritura.TAI -> PronTai.convertir(t)
            Escritura.ARABE -> PronArabe.convertir(t, urdu = PronArabe.esUrdu(linea))
            Escritura.CIRILICO -> PronOtras.cirilico(t)
            Escritura.GRIEGO -> PronOtras.griego(t)
            else -> PronIndica.configDe(e)?.let { c -> t.split(' ').joinToString(" ") { PronIndica.convertir(it, c) } } ?: t
        }
    } catch (x: Throwable) { android.util.Log.e("Pronunciacion", "No se pudo convertir $e", x); t }

    /** Marca la escritura de una línea para poder decidir si vale la pena lanzar el cálculo aparte. */
    fun necesitaFondo(lineas: List<String>) = lineas.any { tieneEscrituraNueva(it) }
}
