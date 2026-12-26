package app.seaofproblems

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.content.res.Resources

/** El fondo del reproductor de música: la propia carátula difuminada con velo lechoso pastel. Sin dependencias ni permisos. */
object FondoDifuminado {
    private const val LADO = 56          // la carátula se reduce a esta rejilla: el desenfoque sale de promediar y de estirar


    /** Desenfoque de caja (3 pasadas, equivale a uno gaussiano) sobre una versión pequeña de la carátula. Pensado para un hilo secundario. */
    fun difuminar(origen: Bitmap): Bitmap {
        val chico = Bitmap.createScaledBitmap(origen, LADO, LADO, true)
        val n = LADO * LADO
        var px = IntArray(n).also { chico.getPixels(it, 0, LADO, 0, 0, LADO, LADO) }
        if (chico !== origen) chico.recycle()
        var tmp = IntArray(n)
        repeat(3) {
            cajaH(px, tmp, 4); cajaV(tmp, px, 4)
        }
        val salida = Bitmap.createBitmap(LADO, LADO, Bitmap.Config.ARGB_8888)
        salida.setPixels(px, 0, LADO, 0, 0, LADO, LADO)
        return salida
    }

    private fun cajaH(src: IntArray, dst: IntArray, r: Int) {
        for (y in 0 until LADO) for (x in 0 until LADO) {
            var a = 0; var rr = 0; var g = 0; var b = 0; var c = 0
            for (k in -r..r) {
                val xx = (x + k).coerceIn(0, LADO - 1)
                val p = src[y * LADO + xx]
                a += Color.alpha(p); rr += Color.red(p); g += Color.green(p); b += Color.blue(p); c++
            }
            dst[y * LADO + x] = Color.argb(a / c, rr / c, g / c, b / c)
        }
    }

    private fun cajaV(src: IntArray, dst: IntArray, r: Int) {
        for (y in 0 until LADO) for (x in 0 until LADO) {
            var a = 0; var rr = 0; var g = 0; var b = 0; var c = 0
            for (k in -r..r) {
                val yy = (y + k).coerceIn(0, LADO - 1)
                val p = src[yy * LADO + x]
                a += Color.alpha(p); rr += Color.red(p); g += Color.green(p); b += Color.blue(p); c++
            }
            dst[y * LADO + x] = Color.argb(a / c, rr / c, g / c, b / c)
        }
    }

    /** Carátula difuminada a pantalla completa + velo oscuro encima (el texto claro se lee siempre). */
    fun fondo(recursos: Resources, difuminada: Bitmap, colorTema: Int): Drawable {
        val d = BitmapDrawable(recursos, difuminada).apply { isFilterBitmap = true }
        // Domina el color de interfaz elegido (82 %); de la carátula solo queda un halo tenue (18 %) sin bordes reconocibles.
        val velo = (colorTema and 0x00FFFFFF) or (PESO_TEMA shl 24)
        return LayerDrawable(arrayOf(d, ColorDrawable(velo)))
    }

    private const val PESO_TEMA = 0xD1   // ≈ 82 % del color del tema sobre la imagen difuminada
}
