package app.seaofproblems

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object AmbienteSonoro {
    private val principal = Handler(Looper.getMainLooper())
    private class Muestra(val generacion: Int, val color: Int?)
    // Solo el hilo gráfico consulta el mapa. El color no retiene el bitmap.
    private val cache = WeakHashMap<Bitmap, Muestra>()
    private val paletas = ThreadPoolExecutor(0, 1, 15L, TimeUnit.SECONDS,
        ArrayBlockingQueue(8), ThreadPoolExecutor.DiscardOldestPolicy())

    fun pedir(bmp: Bitmap?, defecto: Int, pintar: (Int) -> Unit) {
        if (bmp == null || bmp.isRecycled) return pintar(defecto)
        val generacion = bmp.generationId
        val conocida = cache[bmp]
        if (conocida?.generacion == generacion) return pintar(conocida.color ?: defecto)
        paletas.execute {
            val color = try {
                val lado = 12
                val pixeles = IntArray(lado * lado) { i ->
                    bmp.getPixel((2 * (i % lado) + 1) * bmp.width / (2 * lado),
                        (2 * (i / lado) + 1) * bmp.height / (2 * lado))
                }
                PaletaArte.dominante(pixeles)
            } catch (_: IllegalStateException) { null } // bitmap de hardware o liberado
            principal.post {
                if (!bmp.isRecycled && bmp.generationId == generacion) {
                    cache[bmp] = Muestra(generacion, color)
                    pintar(color ?: defecto)
                }
            }
        }
    }

    fun vertical(vararg colores: Int) = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colores)
}
