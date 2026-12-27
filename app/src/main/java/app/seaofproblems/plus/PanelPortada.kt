package app.seaofproblems.plus

import android.app.Activity
import android.graphics.*
import android.widget.*
import app.seaofproblems.*

/** Galería propia en Views. Cada miniatura comparte los píxeles de la carátula ya cargada. */
internal fun editarPanel(act: MainActivity, vista: PortadaInicio) {
    val opciones = listOf("Original", "Vinilo", "Magnetófono", "Póster", "Altavoz", "Casete")
    val densidad = act.resources.displayMetrics.density
    fun dp(v: Int) = (v * densidad).toInt()
    val tinta = act.getColor(R.color.mar_texto)
    val acento = act.getColor(R.color.mar_acento)
    val fondo = 0xff25232b.toInt()
    val movimiento = (act as? MainActivity)?.reducirMovimiento() == false
    val ancho = minOf(dp(246), (act.resources.displayMetrics.widthPixels * .61f).toInt(),
        (act.resources.displayMetrics.heightPixels * .38f).toInt()).coerceAtLeast(dp(130))
    val margen = dp(6)
    val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    val tira = LinearLayout(act)
    val lista = HorizontalScrollView(act).apply {
        addView(tira)
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        overScrollMode = android.view.View.OVER_SCROLL_NEVER
    }
    val rotulo = TextView(act).apply {
        textSize = 18f
        setTypeface(null, Typeface.BOLD)
        gravity = android.view.Gravity.CENTER
        setTextColor(tinta)
        accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    col.addView(lista, -1, -2)
    col.addView(rotulo, -1, dp(48))
    val tarjetas = ArrayList<LinearLayout>()
    var actual = -1
    val paso = ancho + 2 * margen
    fun elegir(i: Int) {
        if (actual == i) return
        actual = i
        rotulo.text = opciones[i] + "   ·   " + (i + 1) + " / " + opciones.size
        tarjetas.forEachIndexed { j, v ->
            val activo = i == j
            v.isSelected = activo
            val escala = if (activo) 1f else .9f
            v.animate().cancel()
            if (movimiento && lista.width > 0) v.animate().scaleX(escala).scaleY(escala).setDuration(175).start()
            else { v.scaleX = escala; v.scaleY = escala }
            (v.background as android.graphics.drawable.GradientDrawable).setStroke(dp(2), if (activo) acento else Color.TRANSPARENT)
        }
    }
    fun centrar(i: Int) {
        if (movimiento) lista.smoothScrollTo(i * paso, 0) else lista.scrollTo(i * paso, 0)
    }
    opciones.forEachIndexed { i, nombre ->
        val tarjeta = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(10), dp(12), dp(10), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(fondo)
                cornerRadius = dp(22).toFloat()
            }
            contentDescription = nombre
            setOnClickListener { centrar(i) }
            isFocusable = true
        }
        val arte = Mecanica(act).apply {
            estilo = i
            progreso = .38f
            arte(vista.drawable ?: act.getDrawable(R.drawable.logo_ola))
        }
        tarjeta.addView(arte, ancho - dp(20), ((ancho - dp(20)) * 1.4f).toInt())
        tarjeta.addView(TextView(act).apply {
            text = nombre
            setTextColor(Color.WHITE)
            gravity = android.view.Gravity.CENTER
            textSize = 14f
        }, -1, dp(38))
        tarjetas.add(tarjeta)
        tira.addView(tarjeta, LinearLayout.LayoutParams(ancho, -2).apply { marginStart = margen; marginEnd = margen })
    }
    elegir(act.estiloDisco)
    lista.addOnLayoutChangeListener { _, izq, _, der, _, oldLeft, _, oldRight, _ ->
        if (der - izq != oldRight - oldLeft) {
            val pad = ((der - izq - paso) / 2).coerceAtLeast(0)
            lista.setPadding(pad, 0, pad, 0)
            lista.post { lista.scrollTo(actual * paso, 0) }
        }
    }
    var tocando = false
    val asentar = Runnable { if (!tocando && lista.isAttachedToWindow) centrar(actual) }
    lista.setOnTouchListener { _, ev ->
        tocando = ev.actionMasked != android.view.MotionEvent.ACTION_UP && ev.actionMasked != android.view.MotionEvent.ACTION_CANCEL
        lista.removeCallbacks(asentar)
        if (!tocando) lista.postDelayed(asentar, 140)
        false
    }
    lista.setOnScrollChangeListener { _, x, _, _, _ ->
        elegir(((x + paso / 2) / paso).coerceIn(opciones.indices))
        lista.removeCallbacks(asentar)
        if (!tocando && x != actual * paso) lista.postDelayed(asentar, 140)
    }
    DialogoCasa(act).setTitle("Diseño del reproductor").setView(col)
        .setPositiveButton("Aplicar") { _, _ ->
            act.elegirDisco(actual)
        }.setNegativeButton("Cancelar", null).show()
}
