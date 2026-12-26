package app.seaofproblems

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.view.ViewGroup
import androidx.core.content.ContextCompat

/**
 * Sistema visual único de SOP (2.4):
 *  · Paleta pastel amanecer unificada (#DCEBF7 -> #DCD4F2 -> #F6D9E2 -> #FBE7D6), texto #1D2456 y acento mínimo #5B54C7.
 *  · Bordes finos (2–4 dp) y una única placa con sombra en capas recogida hacia las esquinas (puntas).
 *  · Premium usa cristal empañado claro (desenfoque simple + velo lechoso); Básico usa placas opacas con la misma sombra.
 */
object Estilo {
    const val PREMIUM = "premium"
    const val BASICO = "basico"

    // Escala de espacios y radio fino (dp)
    const val E1 = 4
    const val E2 = 8
    const val E3 = 12
    const val E4 = 16
    const val E5 = 24
    const val RADIO = 3

    fun es32Bits(): Boolean = Build.SUPPORTED_64_BIT_ABIS.isNullOrEmpty()

    fun porDefecto(): String = if (es32Bits()) BASICO else PREMIUM

    private fun idActivo(ctx: Context): String =
        ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"

    fun de(ctx: Context, perfil: String): String =
        if (Tv.esTv(ctx)) BASICO else Almacen.prefs(ctx, perfil, "estilo").getString("aspecto", null) ?: porDefecto()

    fun guardar(ctx: Context, perfil: String, aspecto: String) {
        Almacen.prefs(ctx, perfil, "estilo").edit().putString("aspecto", aspecto).apply()
    }

    fun premium(ctx: Context, perfil: String = idActivo(ctx)) = de(ctx, perfil) == PREMIUM

    /** Aspecto vigente del perfil activo (se actualiza al arrancar, al cambiar de perfil y al elegir aspecto). */
    @Volatile var premiumActivo: Boolean = false
    /** Modo rendimiento celular: desactiva sombras difuminadas (`BlurMaskFilter`) para ahorrar GPU. */
    @Volatile var sinSombras: Boolean = false
    fun refrescar(ctx: Context) {
        val rend = CelRendimiento.activo(ctx)
        sinSombras = rend
        premiumActivo = !rend && premium(ctx)
    }

    /** Degradado continuo del fondo principal: cielo -> lila -> rosa -> durazno. */
    fun fondoAmanecer(ctx: Context): Drawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(
            ContextCompat.getColor(ctx, R.color.amanecer_cielo),
            ContextCompat.getColor(ctx, R.color.amanecer_lila),
            ContextCompat.getColor(ctx, R.color.amanecer_rosa),
            ContextCompat.getColor(ctx, R.color.amanecer_durazno)
        )
    )

    /** Superficie azul clara con tinta marina de alto contraste. */
    const val TINTA_PLATA = 0xFF112645.toInt()
    const val TINTA_PLATA_SUAVE = 0xFF354E70.toInt()

    fun fondoPlateadoMetalizado(
        ctx: Context,
        radioDp: Float = 0f,
        activo: Boolean = false,
        bordeArriba: Boolean = false,
        bordeAbajo: Boolean = false
    ): Drawable {
        val d = ctx.resources.displayMetrics.density
        val colores = if (activo) {
            intArrayOf(0xFFDAF3FF.toInt(), 0xFFBDDBFF.toInt())
        } else {
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFF2F7FF.toInt())
        }
        val grad = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colores).apply {
            if (radioDp > 0f) cornerRadius = radioDp * d
            if (radioDp > 0f) setStroke(maxOf(1, (1f * d).toInt()), if (activo) 0xFF70A6DB.toInt() else 0xFFCFDEEF.toInt())
        }
        if (!bordeArriba && !bordeAbajo) return grad
        val layers = ArrayList<Drawable>()
        layers.add(grad)
        val linea = GradientDrawable().apply { setColor(0xFFD3E1F3.toInt()) }
        val brillo = GradientDrawable().apply { setColor(0xFFEFF3F6.toInt()) }
        val px = maxOf(1, (1f * d).toInt())
        if (bordeArriba) {
            layers.add(brillo)
            layers.add(linea)
            return android.graphics.drawable.LayerDrawable(layers.toTypedArray()).apply {
                setLayerGravity(1, android.view.Gravity.TOP)
                setLayerHeight(1, px)
                setLayerGravity(2, android.view.Gravity.TOP)
                setLayerHeight(2, px)
                setLayerInsetTop(1, px)
            }
        }
        layers.add(linea)
        return android.graphics.drawable.LayerDrawable(layers.toTypedArray()).apply {
            setLayerGravity(1, android.view.Gravity.BOTTOM)
            setLayerHeight(1, px)
        }
    }

    /** Fondos base que usa toda la app: con cristal empañado en Premium, sólidos lechosos en Básico. */
    fun degradado(): Int = if (premiumActivo) R.drawable.fondo_degradado_cristal else R.drawable.fondo_degradado
    /** Tema Gris oscuro activo (lo fija [Tema.aplicar]). */
    @JvmField var oscuro = false

    /** Superficie lechosa de las placas: blanco translúcido en el tema claro, gris elevado en el oscuro. */
    fun lechoso(alfa: Int = 0xFF): Int = (alfa shl 24) or (if (oscuro) Edicion.LECHOSO_OSCURO_RGB else 0xFFFFFF)

    fun buscador(): Int = if (premiumActivo) R.drawable.fondo_buscador_cristal else R.drawable.fondo_buscador

    /** Sombra en capas característica de SOP: varias capas suaves recogidas hacia las puntas (esquinas). */
    fun dibujarSombraEnCapas(canvas: Canvas, rect: RectF, radiosPx: FloatArray, density: Float, intensidad: Float = 1f, bajoEsquinas: Boolean = false) {
        if (sinSombras || rect.width() <= 1f || rect.height() <= 1f || intensidad <= 0f) return
        val k = intensidad.coerceIn(0.4f, 1.8f)

        // La sombra solo se pinta FUERA de la caja de la vista: dentro, en los rincones que deja la esquina redondeada,
        // se veía como cuadritos grises (sobre todo donde el padre recorta al borde de la vista)
        canvas.save()
        if (bajoEsquinas) {
            // Botones y tarjetas que NO recorta el padre: se descuenta solo la forma redondeada de la placa, así la sombra también rellena los
            // rincones de las esquinas y no asoman cuadritos claros (puntas) alrededor del botón
            val forma = Path().apply { addRoundRect(rect, radiosPx.let { if (it.size >= 8) it else FloatArray(8) { _ -> it[0] } }, Path.Direction.CW) }
            if (android.os.Build.VERSION.SDK_INT >= 26) canvas.clipOutPath(forma)
            else @Suppress("DEPRECATION") canvas.clipPath(forma, android.graphics.Region.Op.DIFFERENCE)
        } else if (android.os.Build.VERSION.SDK_INT >= 26) canvas.clipOutRect(rect)
        else @Suppress("DEPRECATION") canvas.clipRect(rect, android.graphics.Region.Op.DIFFERENCE)

        // Tres capas suaves apiladas y recogidas lateralmente en los centros para dejar respirar las puntas
        val capas = arrayOf(
            floatArrayOf(1.0f * density, 2.0f * density, 3.2f * density, (70 * k).coerceAtMost(120f)),
            floatArrayOf(3.0f * density, 7.0f * density, 11f * density, (52 * k).coerceAtMost(96f))
        )
        val path = Path()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val r8 = if (radiosPx.size >= 8) radiosPx else floatArrayOf(
            radiosPx[0], radiosPx[0], radiosPx[1], radiosPx[1],
            radiosPx[2], radiosPx[2], radiosPx[3], radiosPx[3]
        )
        for (c in capas) {
            val dxInset = c[0]
            val dy = c[1]
            val blur = c[2].coerceAtLeast(1f)
            val alfa = c[3].toInt().coerceIn(0, 255)
            p.color = (alfa shl 24) or Edicion.SOMBRA_RGB
            p.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            val sr = RectF(rect.left + dxInset, rect.top + dy * 0.45f, rect.right - dxInset, rect.bottom + dy)
            if (sr.width() > 2f && sr.height() > 2f) {
                path.reset()
                path.addRoundRect(sr, r8, Path.Direction.CW)
                canvas.drawPath(path, p)
            }
        }
        p.maskFilter = null
        canvas.restore()

        // Sin destellos radiales en las esquinas: se cortaban en el borde de la vista y asomaban como puntas cuadradas grises
    }

    /** Placa única de bordes finos (2–4 dp), velo lechoso o color indicado, borde fino 1 px y sombra en capas. */
    fun placa(
        ctx: Context,
        colorFondo: Int = ContextCompat.getColor(ctx, R.color.mar_elevada),
        radioDp: Float = 3f,
        conBorde: Boolean = true,
        intensidadSombra: Float = 1f,
        soloArriba: Boolean = false,
        sombraBajoEsquinas: Boolean = false
    ): Drawable = PlacaSombraDrawable(ctx, colorFondo, radioDp, conBorde, intensidadSombra, soloArriba, sombraBajoEsquinas)

    /** Cabecera superior: fondo transparente o velo lechoso suave con borde inferior fino. */
    fun fondoCabecera(ctx: Context): Drawable = PlacaSombraDrawable(
        ctx,
        if (premiumActivo) ContextCompat.getColor(ctx, R.color.mar_cristal) else ContextCompat.getColor(ctx, R.color.mar_superficie),
        0f,
        conBorde = true,
        intensidadSombra = 0.7f
    )

    private fun px(ctx: Context, dp: Int) = (dp * ctx.resources.displayMetrics.density)

    /** Barra inferior: placa flotante de cristal empañado o respaldo lechoso, bordes finos 3–4 dp y sombra en capas. */
    fun fondoBarraCristal(ctx: Context): Drawable = placa(
        ctx,
        ContextCompat.getColor(ctx, R.color.mar_superficie),
        radioDp = 4f,
        conBorde = true,
        intensidadSombra = 1.15f
    )

    /** Fondo de hoja/diálogo: esquinas superiores finas (4 dp), velo lechoso y borde 1 px. */
    fun fondoHoja(ctx: Context, perfil: String = idActivo(ctx)): Drawable {
        val color = ContextCompat.getColor(ctx, R.color.mar_superficie)
        return placa(ctx, color, radioDp = 16f, conBorde = true, intensidadSombra = .55f, soloArriba = true)
    }

    /** Tarjeta única con placa blanca lechosa, borde fino 1 px y sombra en capas recogida hacia las puntas. */
    fun tarjetaCristal(ctx: Context, radioDp: Int = 3, hDp: Int = 10, vDp: Int = 4): Drawable {
        val d = ctx.resources.displayMetrics.density
        val r = radioDp.coerceIn(9, 16).toFloat()
        val p = PlacaSombraDrawable(
            ctx,
            if (premiumActivo) lechoso(0xCC) else ContextCompat.getColor(ctx, R.color.mar_elevada),
            r,
            conBorde = true,
            intensidadSombra = 1f
        )
        return if (hDp == 0 && vDp == 0) p
        else InsetDrawable(p, (hDp * d).toInt(), (vDp * d).toInt(), (hDp * d).toInt(), (vDp * d).toInt())
    }
}

/** Dibuja una sola placa rectangular de bordes finos con borde 1 px y sombra en capas hacia las esquinas. */
class PlacaSombraDrawable(
    ctx: Context,
    private val colorFondo: Int,
    private val radioDp: Float = 3f,
    private val conBorde: Boolean = true,
    private val intensidadSombra: Float = 1f,
    private val soloArriba: Boolean = false,
    private val sombraBajoEsquinas: Boolean = false
) : Drawable() {
    private val d = ctx.resources.displayMetrics.density
    private val colorBorde = ContextCompat.getColor(ctx, R.color.mar_borde)
    private val pFondo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = colorFondo }
    private val pBorde = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = maxOf(1f, 0.85f * d); color = colorBorde }
    private val camino = Path()

    private fun radiosPx(w: Int, h: Int): FloatArray {
        val r = minOf((if (radioDp > 0f) radioDp + 8f else 0f) * d, minOf(w, h) / 2f)
        return if (soloArriba) floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        else floatArrayOf(r, r, r, r, r, r, r, r)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val rect = RectF(b)
        val r8 = radiosPx(b.width(), b.height())
        if (intensidadSombra > 0f) Estilo.dibujarSombraEnCapas(canvas, rect, r8, d, intensidadSombra, sombraBajoEsquinas)
        camino.reset()
        camino.addRoundRect(rect, r8, Path.Direction.CW)
        canvas.drawPath(camino, pFondo)
        if (conBorde) {
            val mitad = pBorde.strokeWidth * 0.5f
            val br = RectF(rect.left + mitad, rect.top + mitad, rect.right - mitad, rect.bottom - mitad)
            camino.reset()
            camino.addRoundRect(br, r8, Path.Direction.CW)
            canvas.drawPath(camino, pBorde)
        }
    }

    override fun setAlpha(alpha: Int) { pFondo.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { pFondo.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Hilo de respuestas: una línea a la izquierda del grupo y un codo hasta cada respuesta, para leerlas como una cadena. */
class HiloRespuestas(private val grupo: ViewGroup, private val color: Int) : Drawable() {
    private val d = grupo.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND; this.color = color }
    private val camino = Path()
    override fun draw(canvas: Canvas) {
        val n = grupo.childCount
        if (n == 0) return
        val x = 9f * d
        val codo = 10f * d
        val sube = 4f * d
        val ultimo = grupo.getChildAt(n - 1)
        val yUltimo = ultimo.top + 20f * d
        canvas.drawLine(x, sube, x, yUltimo - codo, p)
        for (k in 0 until n) {
            val y = grupo.getChildAt(k).top + 20f * d
            camino.reset()
            camino.moveTo(x, y - codo); camino.quadTo(x, y, x + codo, y)
            canvas.drawPath(camino, p)
            if (k < n - 1) canvas.drawLine(x, y - codo, x, grupo.getChildAt(k + 1).top + 20f * d - codo, p)
        }
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { p.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
