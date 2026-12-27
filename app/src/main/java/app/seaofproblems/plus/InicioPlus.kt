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
        val perfil = ImageView(ctx)
        private val destinos = com.google.android.material.bottomnavigation.BottomNavigationView(ctx)
        private var sincronizando = false

        init {
            tag = "navegacion_musical"
            setBackgroundColor(ctx.getColor(R.color.mar_superficie))
            with(ctx) {
                destinos.apply {
                    elevation = 0f
                    minimumHeight = 0
                    setPadding(0,0,0,0)
                    setBackgroundColor(ctx.getColor(R.color.mar_superficie))
                    // La actividad ya reserva los insets del sistema.
                    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> insets }
                    labelVisibilityMode = com.google.android.material.navigation.NavigationBarView.LABEL_VISIBILITY_LABELED
                    val iconos = listOf(R.drawable.ic_nav_inicio, R.drawable.ic_nav_biblioteca, R.drawable.ic_sug_lupa)
                    listOf("Inicio", "Biblioteca", "Buscar").forEachIndexed { i, texto ->
                        menu.add(0, i + 1, i, texto).setIcon(iconos[i])
                    }
                    setOnItemSelectedListener {
                        if (!sincronizando) ir(it.itemId - 1)
                        true
                    }
                    setOnItemReselectedListener { if (!sincronizando) ir(it.itemId - 1) }
                }
                addView(destinos, LayoutParams(-1,-1).apply { marginEnd = dp(56) })
                perfil.setOnClickListener { ir(3) }
                perfil.clipToOutline = true
                addView(perfil, LayoutParams(dp(48),dp(48), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(6) })
            }
        }

        fun cambiar(indice: Int) {
            if (destinos.selectedItemId == indice + 1) return
            sincronizando = true
            try { destinos.selectedItemId = indice + 1 } finally { sincronizando = false }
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
            barra.setBackgroundColor(barra.context.getColor(R.color.mar_superficie))
            barra.addView(it, LinearLayout.LayoutParams(0, barra.context.dp(72), 1f))
        }
        // Garantiza que ninguna pestaña legada de layoutBarra vuelva a mostrarse junto al dock único.
        dock.anteriores.keys.forEach { v -> if (v.visibility != View.GONE) v.visibility = View.GONE }
        if (foto != null) {
            dock.perfil.clearColorFilter()
            dock.perfil.setPadding(4, 4, 4, 4)
            dock.perfil.setImageDrawable(foto)
        }
        dock.cambiar(activo)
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
