package app.seaofproblems

import kotlin.math.pow

/** Cálculo independiente de Android para el reproductor y las tarjetas. */
internal object PaletaArte {
    fun mezclar(origen: Int, destino: Int, porcentaje: Int): Int {
        fun canal(bit: Int): Int {
            val a = (origen ushr bit) and 255
            val b = (destino ushr bit) and 255
            return (a * (100 - porcentaje) + b * porcentaje + 50) / 100
        }
        return (255 shl 24) or (canal(16) shl 16) or (canal(8) shl 8) or canal(0)
    }

    // Agrupar tonos evita que un píxel aislado o un reflejo dicte todo el tema.
    fun dominante(muestras: IntArray): Int? {
        val peso = IntArray(64)
        val rojo = IntArray(64)
        val verde = IntArray(64)
        val azul = IntArray(64)
        for (c in muestras) {
            if (c ushr 24 < 192) continue
            val r = c ushr 16 and 255
            val g = c ushr 8 and 255
            val b = c and 255
            val maximo = maxOf(r, g, b)
            val diferencia = maximo - minOf(r, g, b)
            if (maximo < 45 || diferencia < 18) continue
            val grupo = ((r shr 6) shl 4) or ((g shr 6) shl 2) or (b shr 6)
            peso[grupo] += diferencia
            rojo[grupo] += diferencia * r
            verde[grupo] += diferencia * g
            azul[grupo] += diferencia * b
        }
        val i = peso.indices.maxByOrNull { peso[it] } ?: return null
        val p = peso[i]
        if (p == 0) return null
        return (255 shl 24) or ((rojo[i] / p) shl 16) or ((verde[i] / p) shl 8) or (azul[i] / p)
    }

    private val lineal = DoubleArray(256) {
        val v = it / 255.0
        if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
    }
    private fun luz(c: Int) = .2126 * lineal[c ushr 16 and 255] +
        .7152 * lineal[c ushr 8 and 255] + .0722 * lineal[c and 255]
    fun contraste(a: Int, b: Int): Double {
        val x = luz(a)
        val y = luz(b)
        return (maxOf(x, y) + .05) / (minOf(x, y) + .05)
    }
    fun tinta(fondo: Int) = if (luz(fondo) > .179) 0xFF000000.toInt() else -1

    fun acento(color: Int, fondo: Int): Int {
        val extremo = tinta(fondo)
        for (paso in 0..95 step 5) {
            val tono = mezclar(color, extremo, paso)
            if (contraste(tono, fondo) >= 4.8) return tono
        }
        return extremo
    }
}
