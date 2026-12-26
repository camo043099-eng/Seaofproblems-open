package app.seaofproblems

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.cos
import kotlin.math.sin

// Apertura «la tormenta se forma» (recreada del GIF de referencia): solo en arranque en frío
object Apertura {
    private var yaMostrada = false
    private const val COREOGRAFIA_MS = 1600L
    private const val MAXIMO_MS = 2500L

    fun mostrar(act: Activity, esArranqueFrio: Boolean, cargaLista: () -> Boolean) {
        if (!esArranqueFrio || yaMostrada) return
        yaMostrada = true
        val dm = act.resources.displayMetrics
        val d = dm.density
        fun dp(v: Int) = (v * d).toInt()
        val h = Handler(Looper.getMainLooper())
        val raiz = act.findViewById<ViewGroup>(android.R.id.content)

        val capa = FrameLayout(act).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    ContextCompat.getColor(act, R.color.amanecer_cielo),
                    ContextCompat.getColor(act, R.color.amanecer_lila),
                    ContextCompat.getColor(act, R.color.amanecer_rosa),
                    ContextCompat.getColor(act, R.color.amanecer_durazno)
                )
            )
            isClickable = true
            elevation = dp(100).toFloat()
        }
        // Como en la referencia: el vórtice a ~38 % de la altura y el nombre debajo
        val dy = ((0.38f - 0.5f) * dm.heightPixels).toInt()
        val lado = (dm.widthPixels * 0.35f).toInt()
        fun lp(w: Int, hh: Int, y: Int) = FrameLayout.LayoutParams(w, hh, Gravity.CENTER).apply { topMargin = 2 * y }

        // Halo suave blanco/lila amanecer
        val tamHalo = (lado * 1.5f).toInt()
        val halo = View(act).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = tamHalo / 2f
                colors = intArrayOf(0x66FFFFFF, 0x26DCD4F2, 0x00DCD4F2)
            }
            alpha = 0f
        }
        val olaAvanzado = Edicion.OLA_QUE_SE_FORMA
        if (!olaAvanzado) capa.addView(halo, lp(tamHalo, tamHalo, dy))

        val logo: View = if (olaAvanzado) OlaQueSeForma(act).apply { alpha = 0f; scaleX = 0.92f; scaleY = 0.92f }
        else ImageView(act).apply {
            setImageResource(R.drawable.logo_ola)
            scaleX = 0.15f; scaleY = 0.15f; alpha = 0f
            if (Build.VERSION.SDK_INT >= 31) setRenderEffect(RenderEffect.createBlurEffect(30f, 30f, Shader.TileMode.CLAMP))
        }
        capa.addView(logo, lp(lado, lado, dy))

        // Gotas de espuma blanca: arco por encima del vórtice
        val gotas = List(7) { i ->
            View(act).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (olaAvanzado) ContextCompat.getColor(act, R.color.mar_acento_claro) else 0xFFFFFFFF.toInt())
                }
                alpha = 0f
            }.also { capa.addView(it, lp(dp(6), dp(6), dy)) }
        }

        // Nombre palabra por palabra
        val fila = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val palabras = listOf("S", "O", "P").map { t ->
            TextView(act).apply {
                text = t
                setTextColor(ContextCompat.getColor(act, R.color.mar_texto))
                textSize = 34f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                alpha = 0f; translationY = dp(10).toFloat()
                setPadding(dp(8), 0, dp(8), 0)
            }.also { fila.addView(it) }
        }
        val yTexto = dy + (lado * 0.92f).toInt()
        capa.addView(fila, lp(-2, -2, yTexto))

        // Línea fina en el degradado de la casa
        val linea = View(act).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(ContextCompat.getColor(act, R.color.mar_acento), ContextCompat.getColor(act, R.color.mar_acento_claro))
            ).apply { cornerRadius = dp(2).toFloat() }
            scaleX = 0f
        }
        capa.addView(linea, lp(dp(120), dp(3), yTexto + dp(30)))
        linea.pivotX = 0f

        raiz.addView(capa, ViewGroup.LayoutParams(-1, -1))

        // Sin sonido de apertura: la animación de la ola va en silencio
        val mp: MediaPlayer? = null

        val dec = DecelerateInterpolator(2f)
        val anims = mutableListOf<Animator>()
        fun a(v: View, prop: String, vararg x: Float, dur: Long, ini: Long, interp: android.animation.TimeInterpolator = dec) {
            anims += ObjectAnimator.ofFloat(v, prop, *x).apply { duration = dur; startDelay = ini; interpolator = interp }
        }
        if (olaAvanzado) {
            // La ola se forma: aparece, crece apenas y el dibujo avanza solo (trazo, agua y brillo)
            a(logo, "alpha", 0f, 1f, dur = 200, ini = 0)
            a(logo, "scaleX", 0.92f, 1f, dur = 900, ini = 0)
            a(logo, "scaleY", 0.92f, 1f, dur = 900, ini = 0)
            anims += ValueAnimator.ofFloat(0f, OlaQueSeForma.DURACION_MS).apply {
                duration = OlaQueSeForma.DURACION_MS.toLong()
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { (logo as OlaQueSeForma).progresoMs = it.animatedValue as Float }
            }
        } else {
            // Logo: entra pequeño y desenfocado, gira rápido y desacelera mientras crece, con leve sobreimpulso
            a(logo, "rotation", -720f, 0f, dur = 900, ini = 0)
            a(logo, "scaleX", 0.15f, 1f, dur = 900, ini = 0, interp = OvershootInterpolator(1.1f))
            a(logo, "scaleY", 0.15f, 1f, dur = 900, ini = 0, interp = OvershootInterpolator(1.1f))
            a(logo, "alpha", 0f, 1f, dur = 250, ini = 0)
            if (Build.VERSION.SDK_INT >= 31) {
                anims += ValueAnimator.ofFloat(30f, 0f).apply {
                    duration = 750
                    interpolator = dec
                    addUpdateListener {
                        val r = it.animatedValue as Float
                        logo.setRenderEffect(if (r > 0.5f) RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP) else null)
                    }
                }
            }
            // Halo: pulsa tras el logo, se expande y se apaga
            a(halo, "scaleX", 0.7f, 2.2f, dur = 800, ini = 350)
            a(halo, "scaleY", 0.7f, 2.2f, dur = 800, ini = 350)
            anims += ObjectAnimator.ofFloat(halo, "alpha", 0f, 1f, 0f).apply { duration = 800; startDelay = 350 }
        }
        // Gotas: salen del vórtice en arco hacia arriba y se desvanecen
        gotas.forEachIndexed { i, g ->
            val ang = Math.toRadians(215.0 + i * 15.0)
            val dist = lado * (0.62f + (i % 2) * 0.12f)
            anims += ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 700; startDelay = 800L + i * 20; interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    g.translationX = (cos(ang) * dist * t).toFloat()
                    g.translationY = (sin(ang) * dist * t).toFloat()
                    g.alpha = if (t < 0.15f) t / 0.15f else (1f - (t - 0.15f) / 0.85f).coerceAtLeast(0f)
                }
            }
        }
        // Nombre: palabra por palabra, fundido con subida leve
        palabras.forEachIndexed { i, p ->
            a(p, "alpha", 0f, 1f, dur = 300, ini = 900L + i * 150)
            a(p, "translationY", dp(10).toFloat(), 0f, dur = 300, ini = 900L + i * 150)
        }
        // Línea: se dibuja de izquierda a derecha
        a(linea, "scaleX", 0f, 1f, dur = 350, ini = 1250)

        var terminada = false
        fun salir() {
            if (terminada) return
            terminada = true
            h.removeCallbacksAndMessages(null)
            capa.animate().alpha(0f).setDuration(300).withEndAction { raiz.removeView(capa) }.start()
            mp?.let { try { if (it.isPlaying) it.stop(); it.release() } catch (_: Exception) { } }
        }
        AnimatorSet().apply { playTogether(anims); start() }
        capa.setOnClickListener { salir() }

        // Dura lo que tarde la carga inicial: mínimo la coreografía, máximo 2,5 s; tocar la salta
        val t0 = System.currentTimeMillis()
        val sondeo = object : Runnable {
            override fun run() {
                val t = System.currentTimeMillis() - t0
                if (t >= MAXIMO_MS || (t >= COREOGRAFIA_MS && cargaLista())) salir() else h.postDelayed(this, 80)
            }
        }
        h.postDelayed(sondeo, COREOGRAFIA_MS)
    }
}
