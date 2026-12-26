package app.seaofproblems

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat

// Piezas de interfaz de la casa que se reutilizan en los menús (Ajustes, Sincronización…). Todo usa los colores del tema.
object UiCasa {
    private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun c(ctx: Context, res: Int) = ContextCompat.getColor(ctx, res)

    fun columna(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun titulo(ctx: Context, texto: String) = TextView(ctx).apply {
        text = texto; textSize = 13f; setTypeface(null, Typeface.BOLD)
        setTextColor(c(ctx, R.color.mar_acento))
        setPadding(0, dp(ctx, 16), 0, dp(ctx, 4))
    }

    fun texto(ctx: Context, texto: String, suave: Boolean = true) = TextView(ctx).apply {
        text = texto; textSize = 14f
        setTextColor(c(ctx, if (suave) R.color.mar_texto_suave else R.color.mar_texto))
        setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
    }

    /** Fila con interruptor real: título, subtítulo opcional y el interruptor a la derecha (acento #5B54C7). */
    fun interruptor(ctx: Context, titulo: String, subtitulo: String?, marcado: Boolean, alCambiar: (Boolean) -> Unit): LinearLayout {
        val fila = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 64)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(c(ctx, R.color.mar_borde)),
                Estilo.placa(ctx, c(ctx, R.color.mar_elevada), 9f, intensidadSombra = .3f), null)
            setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
        }
        val textos = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textos.addView(TextView(ctx).apply { text = titulo; textSize = 16f; setTextColor(c(ctx, R.color.mar_texto)) })
        if (subtitulo != null) textos.addView(TextView(ctx).apply { text = subtitulo; textSize = 13f; setTextColor(c(ctx, R.color.mar_texto_suave)) })
        fila.addView(textos, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sw = SwitchCompat(ctx).apply {
            isChecked = marcado
            val acento = c(ctx, R.color.mar_acento)
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(acento, c(ctx, R.color.mar_texto_suave)))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf((acento and 0x00FFFFFF) or 0x66000000, c(ctx, R.color.mar_borde)))
            setOnCheckedChangeListener { _, v -> alCambiar(v) }
        }
        fila.addView(sw)
        fila.setOnClickListener { sw.toggle() }
        return fila
    }

    /** Fila tocable: título, valor opcional a la derecha. */
    fun accion(ctx: Context, titulo: String, valor: String? = null, principal: Boolean = false, descripcion: String? = null, alTocar: () -> Unit): LinearLayout {
        val fila = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 64)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(c(ctx, R.color.mar_borde)),
                Estilo.placa(ctx, c(ctx, R.color.mar_elevada), 9f, intensidadSombra = .3f), null)
            setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
            setOnClickListener { alTocar() }
        }
        val textos = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textos.addView(TextView(ctx).apply {
            text = titulo; textSize = 16f
            if (principal) setTypeface(null, Typeface.BOLD)
            setTextColor(c(ctx, if (principal) R.color.mar_acento else R.color.mar_texto))
        })
        if (descripcion != null) textos.addView(TextView(ctx).apply { text = descripcion; textSize = 13f; setTextColor(c(ctx, R.color.mar_texto_suave)) })
        fila.addView(textos, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (valor != null) fila.addView(TextView(ctx).apply { text = valor; textSize = 14f; setTextColor(c(ctx, R.color.mar_texto_suave)) })
        return fila
    }

    fun separador(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(c(ctx, R.color.mar_borde))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { topMargin = dp(ctx, 8); bottomMargin = dp(ctx, 8) }
    }

    /** Fila de índice: icono de trazo de 24 dp a la izquierda (color suave), nombre y, si se quiere, una descripción suave debajo. Sin caja ni fondo. */
    fun seccion(ctx: Context, icono: Int, nombre: String, descripcion: String? = null, alTocar: () -> Unit): LinearLayout {
        val fila = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 70)
            setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(ctx, 9) }
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(c(ctx, R.color.mar_borde)),
                Estilo.placa(ctx, c(ctx, R.color.mar_superficie), 12f, intensidadSombra = .38f), null)
            setOnClickListener { alTocar() }
        }
        fila.addView(android.widget.ImageView(ctx).apply {
            setImageResource(icono); setColorFilter(c(ctx, R.color.mar_acento))
            setPadding(dp(ctx, 9), dp(ctx, 9), dp(ctx, 9), dp(ctx, 9))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(c(ctx, R.color.amanecer_lila))
            }
        }, LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40)).apply { marginEnd = dp(ctx, 14) })
        val textos = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textos.addView(TextView(ctx).apply { text = nombre; textSize = 17f; setTypeface(null, Typeface.BOLD); setTextColor(c(ctx, R.color.mar_texto)) })
        if (descripcion != null) textos.addView(TextView(ctx).apply { text = descripcion; textSize = 13f; setTextColor(c(ctx, R.color.mar_texto_suave)) })
        fila.addView(textos, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return fila
    }

    /** Encabezado de grupo: 15 sp fuerte, 24 dp de aire arriba y 8 debajo. */
    fun grupo(ctx: Context, texto: String) = TextView(ctx).apply {
        text = texto; textSize = 15f; setTypeface(null, Typeface.BOLD); setTextColor(c(ctx, R.color.mar_texto))
        setPadding(0, dp(ctx, 24), 0, dp(ctx, 8))
    }
}
