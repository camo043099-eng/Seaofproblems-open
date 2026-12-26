package app.seaofproblems.plus.arquitectura

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import androidx.core.graphics.ColorUtils
import app.seaofproblems.PaletaArte
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Reloj monotónico de congelación sin observadores ni recomposiciones:
 * durante el desplazamiento rápido o las transiciones, el cristal opcional
 * reutiliza su última captura y evita re-blur en cada cuadro.
 */
class RelojCongelacion(private val ventanaMs: Long = 450L) {
    @Volatile
    private var congeladoHastaMs: Long = 0L

    fun marcarMovimiento(ahoraMs: Long) {
        val hasta = ahoraMs + ventanaMs.coerceAtLeast(100L)
        if (hasta > congeladoHastaMs) congeladoHastaMs = hasta
    }

    fun estaCongelado(ahoraMs: Long): Boolean = ahoraMs < congeladoHastaMs

    fun descongelar() {
        congeladoHastaMs = 0L
    }
}

/**
 * Utilidades puras de color ambiente y blur de fondo en CPU (probables en JVM).
 * Incluye guarda de croma para evitar que portadas grises o monocromáticas se tiñan de marrón.
 */
object ColorAmbienteCasa {
    const val LADO_FONDO_BLUR = 56
    const val UMBRAL_CROMA_MIN = 0.12f

    fun cromaSaturacion(rgb: Int): Float {
        val r = ((rgb ushr 16) and 0xFF) / 255f
        val g = ((rgb ushr 8) and 0xFF) / 255f
        val b = (rgb and 0xFF) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        return if (mx <= 0.0001f) 0f else (mx - mn) / mx
    }

    /** Devuelve `null` si la muestra dominante es prácticamente neutra (gris/blanco/negro). */
    fun dominanteConGuardaNeutra(muestras: IntArray): Int? {
        val dom = PaletaArte.dominante(muestras) ?: return null
        return if (cromaSaturacion(dom) < UMBRAL_CROMA_MIN) null else dom
    }

    /** Luminancia relativa lineal (0..1) del borde superior para decidir tinta clara u oscura. */
    fun luminanciaSuperior(muestras: IntArray, filas: Int, columnas: Int): Double {
        if (muestras.isEmpty() || filas <= 0 || columnas <= 0) return 1.0
        val filasTope = (filas / 5).coerceAtLeast(1)
        var suma = 0.0
        var n = 0
        for (y in 0 until filasTope) {
            for (x in 0 until columnas) {
                val i = y * columnas + x
                if (i >= muestras.size) break
                val c = muestras[i]
                fun lin(v: Int): Double {
                    val s = (v and 0xFF) / 255.0
                    return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
                }
                suma += 0.2126 * lin(c ushr 16) + 0.7152 * lin(c ushr 8) + 0.0722 * lin(c)
                n++
            }
        }
        return if (n == 0) 1.0 else suma / n
    }

    /** Box-blur separable de 3 pasadas sobre un arreglo ARGB de `ancho × alto` (reemplazo barato del blur 60 Hz). */
    fun difuminarCaja(pixeles: IntArray, ancho: Int, alto: Int, radio: Int = 4): IntArray {
        val n = ancho * alto
        if (ancho <= 1 || alto <= 1 || pixeles.size < n || radio <= 0) return pixeles.copyOf()
        var src = pixeles.copyOf()
        var dst = IntArray(n)
        repeat(3) {
            for (y in 0 until alto) {
                val off = y * ancho
                for (x in 0 until ancho) {
                    var r = 0; var g = 0; var b = 0; var c = 0
                    val x0 = (x - radio).coerceAtLeast(0)
                    val x1 = (x + radio).coerceAtMost(ancho - 1)
                    for (xx in x0..x1) {
                        val p = src[off + xx]
                        r += (p ushr 16) and 0xFF
                        g += (p ushr 8) and 0xFF
                        b += p and 0xFF
                        c++
                    }
                    dst[off + x] = (0xFF shl 24) or ((r / c) shl 16) or ((g / c) shl 8) or (b / c)
                }
            }
            val swap = src; src = dst; dst = swap
            for (x in 0 until ancho) {
                for (y in 0 until alto) {
                    var r = 0; var g = 0; var b = 0; var c = 0
                    val y0 = (y - radio).coerceAtLeast(0)
                    val y1 = (y + radio).coerceAtMost(alto - 1)
                    for (yy in y0..y1) {
                        val p = src[yy * ancho + x]
                        r += (p ushr 16) and 0xFF
                        g += (p ushr 8) and 0xFF
                        b += p and 0xFF
                        c++
                    }
                    dst[y * ancho + x] = (0xFF shl 24) or ((r / c) shl 16) or ((g / c) shl 8) or (b / c)
                }
            }
            val swap2 = src; src = dst; dst = swap2
        }
        return src
    }
}

/**
 * Superficies claras frescas de SOP Open:
 *  - Cero `OnPreDrawListener` en modo sólido (corrige el bug hallado en `Vidrio.kt`).
 *  - Cero asignaciones `Path`/`Paint`/`BlurMaskFilter` por cuadro (placas `GradientDrawable` cacheadas).
 *  - Cristal opcional ligero únicamente en [NivelRendimiento.FLUIDO] y API 31+ (`RenderEffect` blur simple,
 *    sin lente cromática AGSL de 7 lecturas), controlado por [RelojCongelacion].
 *  - Caché LRU de fondos de Música precocinados (56×56 en CPU, ~12 KB por entrada).
 */
class CristalCasa {
    val relojScroll = RelojCongelacion(450L)

    private val cachePlacas = object : LruCache<String, Drawable.ConstantState>(32) {}
    private val cacheFondosMusica = object : LruCache<String, Bitmap>(8) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    /** Construye o reutiliza una placa clara con borde real de 1 dp (sin sombras difuminadas por cuadro). */
    fun obtenerPlaca(
        fondo: Int,
        borde: Int,
        radioPx: Float,
        grosorBordePx: Int
    ): GradientDrawable {
        val clave = "$fondo|$borde|${radioPx.toInt()}|$grosorBordePx"
        cachePlacas.get(clave)?.let { st ->
            return (st.newDrawable().mutate() as GradientDrawable)
        }
        val d = GradientDrawable().apply {
            setColor(fondo)
            cornerRadius = radioPx
            if (grosorBordePx > 0 && Color.alpha(borde) > 0) setStroke(grosorBordePx, borde)
        }
        d.constantState?.let { cachePlacas.put(clave, it) }
        return d
    }

    /** Degradado suave anti-bandas (12 paradas con curva cúbica) para bordes bajo/sobre barras flotantes. */
    fun degradadoSuave(colorSolido: Int, arribaHaciaAbajo: Boolean): GradientDrawable {
        val rgb = colorSolido and 0x00FFFFFF
        val paradas = 12
        val colores = IntArray(paradas) { i ->
            val t = i.toFloat() / (paradas - 1)
            val curva = if (arribaHaciaAbajo) (1f - t).pow(3) else t.pow(1.4f)
            val tope = if (arribaHaciaAbajo) 225f else 255f
            val alfa = (curva * tope).toInt().coerceIn(0, 255)
            (alfa shl 24) or rgb
        }
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colores)
    }

    /**
     * Aplica superficie clara limpia y **legible** a una vista flotante (dock / miniplayer / hoja).
     * Mientras la vista no componga una captura desenfocada propia detrás, el fondo se mantiene
     * opaco (`alpha = 255`) para impedir que el texto que pasa debajo traspase nítido y ensucie la lectura.
     * Nunca registra observadores de pre-draw en modo sólido.
     */
    fun aplicarSuperficie(
        vista: View,
        presupuesto: PresupuestoVisual,
        colorSolido: Int,
        colorBorde: Int,
        radioPx: Float,
        grosorBordePx: Int
    ) {
        val fondoEfectivo = ColorUtils.setAlphaComponent(colorSolido, 255)
        vista.background = obtenerPlaca(fondoEfectivo, colorBorde, radioPx, grosorBordePx)
        vista.elevation = if (presupuesto.nivel == NivelRendimiento.AHORRO || presupuesto.nivel == NivelRendimiento.TV) {
            0f
        } else {
            vista.resources.displayMetrics.density * 4f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            vista.setRenderEffect(null)
        }
    }

    /**
     * Desenfoca suavemente una vista de fondo detrás de un diálogo/capa SOLO cuando `FLUIDO` + API 31+
     * y fuera de la ventana de congelación de scroll. Al cerrar se debe llamar [quitarBlur].
     */
    fun aplicarBlurCapaTrasera(vistaTrasera: View, presupuesto: PresupuestoVisual, radioPx: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!presupuesto.cristalEnVivo) {
            vistaTrasera.setRenderEffect(null)
            return
        }
        val ahora = SystemClock.uptimeMillis()
        if (relojScroll.estaCongelado(ahora)) return
        val r = (radioPx * presupuesto.escalaCapturaCristal * 2f).coerceIn(2f, 18f)
        vistaTrasera.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
    }

    fun quitarBlur(vistaTrasera: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            vistaTrasera.setRenderEffect(null)
        }
    }

    /**
     * Devuelve un fondo de portada precocinado (56×56 difuminado en CPU) desde caché LRU.
     * Nunca lee píxeles de `TextureView` ni mantiene blur vivo a 60 fps.
     */
    fun fondoMusicaPrecocinado(clave: String, portada: Bitmap): Bitmap {
        cacheFondosMusica.get(clave)?.let { if (!it.isRecycled) return it }
        val l = ColorAmbienteCasa.LADO_FONDO_BLUR
        val chico = Bitmap.createScaledBitmap(portada, l, l, true)
        val px = IntArray(l * l)
        chico.getPixels(px, 0, l, 0, 0, l, l)
        if (chico !== portada) chico.recycle()
        val blur = ColorAmbienteCasa.difuminarCaja(px, l, l, 4)
        val salida = Bitmap.createBitmap(l, l, Bitmap.Config.ARGB_8888)
        salida.setPixels(blur, 0, l, 0, 0, l, l)
        cacheFondosMusica.put(clave, salida)
        return salida
    }

    fun limpiar() {
        cachePlacas.evictAll()
        cacheFondosMusica.evictAll()
        relojScroll.descongelar()
    }
}
