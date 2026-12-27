package app.seaofproblems.plus

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.*
import app.seaofproblems.ItemLista
import app.seaofproblems.MainActivity
import app.seaofproblems.R

internal object InicioPlus {
    private fun Context.dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun Context.fondo(color: Int, radio: Int) = GradientDrawable().apply {
        cornerRadius = dp(radio).toFloat()
        setColor(getColor(color))
        setStroke(dp(1), getColor(R.color.mar_borde))
    }

    private fun Context.texto(s: String, tam: Float, fuerte: Boolean = true) = TextView(this).apply {
        text = s
        textSize = tam
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(getColor(if (fuerte) R.color.mar_texto else R.color.mar_texto_suave))
        if (fuerte) setTypeface(null, Typeface.BOLD)
    }

    private class Navegacion(ctx: Context, val original: Drawable?, val anteriores: Map<View, Int>,
                              val ir: (Int) -> Unit) : FrameLayout(ctx) {
        val base = View(ctx)
        val seleccion = View(ctx)
        val opciones = ArrayList<LinearLayout>()
        val perfil = ImageView(ctx)
        var compacto = false
        var actual = 0
        var breve = false

        init {
            tag = "navegacion_musical"
            with(ctx) {
                val diametro = dp(52)
                base.background = (ctx as? MainActivity)?.vidrioSop(30) ?: fondo(R.color.mar_superficie, 30)
                base.alpha = .94f
                addView(base, LayoutParams(-1, diametro, Gravity.CENTER_VERTICAL).apply { marginEnd = dp(60) })
                seleccion.background = fondo(R.color.pastel_menta, 26)
                addView(seleccion, LayoutParams(dp(52), dp(48), Gravity.CENTER_VERTICAL))
                val iconos = listOf(R.drawable.ic_nav_inicio, R.drawable.ic_nav_biblioteca, R.drawable.ic_sug_lupa)
                listOf("Inicio", "Biblioteca", "Buscar").forEachIndexed { i, rotulo ->
                    val opcion = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        contentDescription = rotulo
                        addView(ImageView(ctx).apply {
                            setImageResource(iconos[i])
                            setColorFilter(getColor(R.color.mar_texto))
                        }, dp(22), dp(22))
                        addView(texto(rotulo, 11f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2))
                        setOnClickListener { if (compacto) ir(-1) else ir(i) }
                    }
                    opciones.add(opcion)
                    addView(opcion, LayoutParams(dp(80), diametro, Gravity.CENTER_VERTICAL))
                }
                perfil.apply {
                    background = fondo(R.color.pastel_lila, 28)
                    setImageResource(R.drawable.ic_nav_perfil)
                    setColorFilter(getColor(R.color.mar_acento))
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    contentDescription = "Perfil"
                    setOnClickListener { ir(3) }
                }
                addView(perfil, LayoutParams(diametro, diametro, Gravity.CENTER_VERTICAL))
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= context.dp(60)) return
            val paso = (w - context.dp(60)) / 3
            opciones.forEach { v -> v.layoutParams = v.layoutParams.apply { width = paso } }
            seleccion.layoutParams = seleccion.layoutParams.apply { width = paso - context.dp(4) }
            cambiar(actual, compacto, breve, true)
        }

        fun cambiar(indice: Int, cerrar: Boolean, reducir: Boolean, inmediato: Boolean = false) {
            actual = indice
            compacto = cerrar
            breve = reducir
            val d = context.dp(52).toFloat()
            val largo = width - context.dp(60).toFloat()
            if (largo <= 0) return
            val paso = largo / 3
            val unir = cerrar && resources.configuration.screenWidthDp >= 320 &&
                rootView.findViewById<View>(R.id.layoutMini)?.visibility == VISIBLE
            val centro = if (unir) 0f else (width - 2*d - context.dp(8)) / 2f
            fun mover(v: View, x: Float, opacidad: Float, escala: Float = 1f, y: Float = 0f) {
                v.animate().cancel()
                if (inmediato || reducir) {
                    v.translationX = x; v.translationY = y; v.alpha = opacidad; v.scaleX = escala
                } else {
                    v.animate().translationX(x).translationY(y).alpha(opacidad).scaleX(escala)
                        .setDuration(if (cerrar) 230L else 290L).setInterpolator(DecelerateInterpolator(1.6f)).start()
                }
            }
            mover(base, 0f, if (cerrar) 0f else .94f)
            mover(seleccion, if (cerrar) centro + (d - paso) / 2 + context.dp(2) else indice * paso + context.dp(2),
                1f, if (cerrar) context.dp(48) / (paso - context.dp(4)) else 1f)
            opciones.forEachIndexed { i, v ->
                val activa = i == indice
                v.isSelected = activa
                v.isClickable = activa || !cerrar
                v.importantForAccessibility = if (v.isClickable) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                mover(v, if (cerrar && activa) centro + (d - paso)/2 else paso*i, if (cerrar && !activa) 0f else 1f)
                mover(v.getChildAt(1), 0f, if (cerrar) 0f else 1f)
                mover(v.getChildAt(0), 0f, 1f, y = if (cerrar) context.dp(8).toFloat() else 0f)
            }
            mover(perfil, if (cerrar && !unir) centro + d + context.dp(8) else width - d, 1f)
            perfil.bringToFront()
        }
    }

    fun dock(barra: LinearLayout, activo: Int, plegado: Boolean, reducir: Boolean, foto: Drawable?, elegir: (Int) -> Unit) {
        val actual = barra.findViewWithTag<Navegacion>("navegacion_musical")
        if (activo < 0) {
            if (actual != null) {
                barra.removeView(actual)
                barra.background = actual.original
                actual.anteriores.forEach { (v, estado) -> v.visibility = estado }
            }
            return
        }
        val dock = actual ?: Navegacion(barra.context, barra.background, (0 until barra.childCount)
            .map { barra.getChildAt(it) }.associateWith { it.visibility }, elegir).also {
            barra.background = null
            barra.addView(it, LinearLayout.LayoutParams(0, barra.context.dp(60), 1f).apply {
                marginStart = barra.context.dp(12); marginEnd = marginStart
            })
        }
        // Garantiza que ninguna pestaña legada de layoutBarra vuelva a mostrarse junto al dock único.
        dock.anteriores.keys.forEach { v -> if (v.visibility != View.GONE) v.visibility = View.GONE }
        if (foto != null) {
            dock.perfil.clearColorFilter()
            dock.perfil.setPadding(4, 4, 4, 4)
            dock.perfil.setImageDrawable(foto)
        }
        dock.cambiar(activo, plegado, reducir)
    }

    fun actualizarCristal(barra: View, act: MainActivity) {
        barra.findViewWithTag<Navegacion>("navegacion_musical")?.base?.background = act.vidrioSop(30)
    }

    fun limpiarFotoPerfil(barra: LinearLayout) {
        val dock = barra.findViewWithTag<Navegacion>("navegacion_musical") ?: return
        dock.perfil.setImageResource(R.drawable.ic_nav_perfil)
        dock.perfil.setColorFilter(barra.context.getColor(R.color.mar_acento))
        dock.perfil.setPadding(barra.context.dp(12), barra.context.dp(12), barra.context.dp(12), barra.context.dp(12))
    }

    fun marcarIncognito(barra: LinearLayout, activo: Boolean) {
        val dock = barra.findViewWithTag<Navegacion>("navegacion_musical") ?: return
        val ctx = barra.context
        dock.perfil.background = GradientDrawable().apply {
            cornerRadius = ctx.dp(28).toFloat()
            setColor(ctx.getColor(if (activo) R.color.mar_acento else R.color.pastel_lila))
            setStroke(ctx.dp(if (activo) 2 else 1), ctx.getColor(if (activo) R.color.mar_texto else R.color.mar_borde))
        }
        if (activo) {
            dock.perfil.contentDescription = "Perfil · Modo incógnito activo"
        } else {
            dock.perfil.contentDescription = "Perfil"
        }
    }

    fun portada(act: MainActivity, tipo: String, lista: List<ItemLista>, cargar: (ImageView, ItemLista) -> Unit,
                elegir: (ItemLista) -> Unit, buscar: (String) -> Unit): View = with(act) {
        val raiz = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val fila = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(5), dp(12), dp(8))
        }
        val carrusel = HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
            addView(fila)
        }
        if (tipo == "Filtros") {
            listOf("Todo", "Energía", "Relajarse", "Entrenar", "Concentración", "Fiesta", "Clásicos", "Instrumental").forEachIndexed { i, s ->
                fila.addView(texto(s, 14f).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(16), 0, dp(16), 0)
                    background = fondo(if (i == 0) R.color.pastel_menta else R.color.mar_superficie, 24)
                    setOnClickListener { if (i == 0) carrusel.smoothScrollTo(0, 0) else buscar("Música para $s") }
                }, LinearLayout.LayoutParams(-2, dp(42)).apply { marginEnd = dp(8) })
            }
            return@with carrusel
        }
        val mezcla = tipo == "Tu mezcla"
        val artistas = tipo == "Artistas"
        val cabecera = if (!mezcla) tipo else when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Tu mezcla de la mañana"
            in 12..18 -> "Tu mezcla de la tarde"
            else -> "Tu mezcla de la noche"
        }
        raiz.addView(texto(cabecera, 21f).apply { setPadding(dp(16), dp(12), dp(16), dp(7)) })
        fun imagen(pista: ItemLista, radio: Int) = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = fondo(R.color.pastel_lila, radio)
            clipToOutline = true
            cargar(this, pista)
        }
        fun nombre(p: ItemLista) = p.canal.orEmpty().removeSuffix(" - Topic")
        if (tipo == "Recientes" || tipo == "Volver a escuchar") {
            val ancho = ((resources.displayMetrics.widthPixels - dp(44)) / 2).coerceIn(dp(150), dp(248))
            lista.chunked(3).forEach { columna ->
                val par = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                columna.forEach { p ->
                    par.addView(LinearLayout(act).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        background = fondo(R.color.mar_superficie, 16)
                        setPadding(dp(6), dp(6), dp(6), dp(6))
                        addView(imagen(p, 12), dp(44), dp(44))
                        addView(LinearLayout(act).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(7), 0, 0, 0)
                            addView(texto(p.titulo, 13f))
                            addView(texto(nombre(p), 11f, false))
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        setOnClickListener { elegir(p) }
                    }, LinearLayout.LayoutParams(ancho, -2).apply { bottomMargin = dp(7) })
                }
                fila.addView(par, LinearLayout.LayoutParams(ancho, -2).apply { marginEnd = dp(10) })
            }
            raiz.addView(carrusel)
        } else {
            val lado = dp(if (artistas) 90 else if (mezcla) 106 else 134)
            lista.forEach { p ->
                val tarjeta = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    if (mezcla) {
                        background = fondo(R.color.mar_superficie, 20)
                        setPadding(dp(6), dp(6), dp(6), dp(8))
                    }
                    val tam = if (mezcla) lado - dp(12) else lado
                    addView(imagen(p, if (artistas) 60 else if (mezcla) 15 else 20), tam, tam)
                    addView(texto(if (artistas) nombre(p) else p.titulo, 14f).apply { setPadding(0, dp(6), 0, 0) })
                    if (!artistas) addView(texto(nombre(p), 12f, false))
                    setOnClickListener { if (artistas) buscar(nombre(p)) else elegir(p) }
                }
                fila.addView(tarjeta, LinearLayout.LayoutParams(lado, -2).apply { marginEnd = dp(13) })
            }
            if (mezcla && lista.size > 1) {
                val paso = lado + dp(13)
                val borde = ((resources.displayMetrics.widthPixels - lado) / 2).coerceAtLeast(0)
                fila.setPadding(borde, dp(8), (borde - dp(13)).coerceAtLeast(0), dp(8))
                fun destacar(x: Int) {
                    for (i in 0 until fila.childCount) {
                        val v = fila.getChildAt(i)
                        val distancia = (kotlin.math.abs(x - i * paso).toFloat() / paso).coerceAtMost(1f)
                        v.scaleX = 1.05f - .16f * distancia
                        v.scaleY = v.scaleX
                        v.alpha = 1f - .27f * distancia
                    }
                }
                val centrar = Runnable {
                    val elegido = ((carrusel.scrollX + paso / 2) / paso).coerceIn(0, lista.lastIndex)
                    val destino = elegido * paso
                    if (carrusel.isAttachedToWindow && kotlin.math.abs(destino - carrusel.scrollX) > 2)
                        carrusel.smoothScrollTo(destino, 0)
                }
                carrusel.setOnScrollChangeListener { _, x, _, _, _ ->
                    destacar(x)
                    carrusel.removeCallbacks(centrar)
                    carrusel.postDelayed(centrar, 140)
                }
                carrusel.post { carrusel.scrollTo(paso, 0); destacar(carrusel.scrollX) }
            }
            raiz.addView(carrusel)
        }
        raiz
    }
}
