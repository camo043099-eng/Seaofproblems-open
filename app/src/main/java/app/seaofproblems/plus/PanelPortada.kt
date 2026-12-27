package app.seaofproblems.plus

import android.app.Activity
import android.graphics.*
import android.widget.*
import app.seaofproblems.*

/** Se reutilizan la imagen y los trazados. Sin bitmaps a tamaño de pantalla ni animador permanente. */
internal class PanelPortada {
    // Referencias de diseño de UMtify (GPL-3.0). Dibujo propio con Canvas y un único arte.
    var estilo = 0
    var avance = 0f
    private val radios = FloatArray(8)
    private val centros = floatArrayOf(.26f, .74f)
    private val trazo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borde = Path()
    private val caja = RectF()
    fun pintar(c: Canvas, w: Int, h: Int, arte: () -> Unit) {
        if (estilo == 0 || w == 0 || h == 0) return arte()
        val d = minOf(w,h).toFloat()
        val marca = c.save()
        c.translate((w-d)/2, (h-d)/2)
        val r = d/2
        fun disco(x: Float, y: Float, radio: Float, color: Int) {
            trazo.style = Paint.Style.FILL
            trazo.color = color
            c.drawCircle(x*d,y*d,radio*d,trazo)
        }
        fun caja(x: Float, y: Float, ancho: Float, alto: Float, radio: Float, color: Int) {
            trazo.style = Paint.Style.FILL
            trazo.color = color
            this.caja.set(x*d,y*d,(x+ancho)*d,(y+alto)*d)
            c.drawRoundRect(this.caja, radio*d, radio*d, trazo)
        }
        val tinta = Color.rgb(29,49,77)
        val crema = Color.rgb(237,242,251)
        val cielo = Color.rgb(130,197,224)
        borde.rewind()
        when (estilo) {
            1 -> borde.addCircle(r,r,r,Path.Direction.CW)
            6 -> {
                disco(.5f,.5f,.5f,tinta)
                disco(.5f,.5f,.405f,0xff9763d4.toInt())
                borde.addCircle(r,r,.355f*d,Path.Direction.CW)
            }
            7 -> {
                disco(.5f,.45f,.45f,cielo)
                disco(.5f,.45f,.432f,tinta)
                radios.fill(.4f*d,0,4)
                radios.fill(.06f*d,4,8)
                borde.addRoundRect(.1f*d,.05f*d,.9f*d,.96f*d, radios,Path.Direction.CW)
            }
            8 -> {
                caja(0f,0f,1f,1f,.08f,tinta)
                borde.addRoundRect(.045f*d,.055f*d,.955f*d,.945f*d,.045f*d,.045f*d,Path.Direction.CW)
            }
            2 -> borde.addRoundRect(0f,.16f*d,d,.84f*d,.06f*d,.06f*d,Path.Direction.CW)
            3 -> {
                caja(.07f,0f,.86f,1f,.08f,tinta)
                disco(.5f,.55f,.39f,cielo)
                borde.addCircle(r,.55f*d,.36f*d,Path.Direction.CW)
            }
            4 -> {
                caja(.035f,0f,.93f,1f,.026f,crema)
                borde.addRect(.08f*d,.045f*d,.92f*d,.885f*d,Path.Direction.CW)
            }
            else -> {
                borde.moveTo(.05f*d,d)
                borde.lineTo(.05f*d,r)
                borde.arcTo(.05f*d,.05f*d,.95f*d,.95f*d,180f,180f,false)
                borde.lineTo(.95f*d,d)
                borde.close()
            }
        }
        val recorte = c.save()
        c.clipPath(borde)
        c.translate((d-w)/2,(d-h)/2)
        arte()
        c.restoreToCount(recorte)
        when (estilo) {
            1 -> {
                trazo.color = 0x88FFFFFF.toInt()
                trazo.style = Paint.Style.STROKE
                trazo.strokeWidth = d*.003f
                for (i in 0..5) c.drawCircle(r,r,d*(.415f+i*.014f),trazo)
                disco(.5f,.5f,.115f,tinta)
                disco(.5f,.5f,.045f,crema)
                disco(.89f,.14f,.066f,tinta)
                disco(.89f,.14f,.032f,cielo)
                trazo.strokeWidth = .018f*d
                trazo.color = crema
                c.drawLine(.89f*d,.14f*d,.85f*d,.52f*d,trazo)
                c.drawLine(.85f*d,.52f*d,.776f*d,.597f*d,trazo)
                disco(.776f,.597f,.022f,tinta)
            }
            2 -> {
                caja(.17f,.415f,.66f,.17f,.085f,tinta)
                caja(.39f,.477f,.22f,.046f,.015f,cielo)
                for (x in centros) {
                    disco(x,.5f,.059f,crema)
                    disco(x,.5f,.027f,tinta)
                }
                caja(.2f,.73f,.6f,.11f,.018f,tinta)
                caja(.33f,.772f,.34f,.022f,.01f,cielo)
            }
            3 -> {
                disco(.5f,.096f,.054f,crema)
                disco(.5f,.096f,.035f,tinta)
                trazo.style = Paint.Style.STROKE
                trazo.strokeWidth = d*.026f
                trazo.color = crema
                c.drawArc(.125f*d,.175f*d,.875f*d,.925f*d,-90f,360*avance,false,trazo)
            }
            6 -> {
                trazo.style = Paint.Style.STROKE
                trazo.strokeWidth = d*.007f
                for (i in 0..6) {
                    trazo.color = if (i%2 == 0) cielo else 0xffff8cbd.toInt()
                    c.drawArc(.018f*d,.018f*d,.982f*d,.982f*d,i*51f + 360f*avance,36f,false,trazo)
                }
                disco(.5f,.5f,.068f,tinta)
                disco(.5f,.5f,.022f,crema)
            }
            7 -> {
                trazo.color = crema
                trazo.style = Paint.Style.STROKE
                trazo.strokeWidth = .012f*d
                c.drawArc(.045f*d,0f,.955f*d,.91f*d,160f,220f,false,trazo)
            }
            8 -> {
                trazo.color = tinta
                trazo.strokeWidth = d*.016f
                c.drawLine(.12f*d,.58f*d,.36f*d,.80f*d,trazo)
                c.drawLine(.36f*d,.80f*d,.64f*d,.80f*d,trazo)
                c.drawLine(.64f*d,.80f*d,.88f*d,.58f*d,trazo)
                for (x in centros) {
                    disco(x,.46f,.206f,crema)
                    disco(x,.46f,.18f,tinta)
                    disco(x,.46f,.07f+.09f*if (x < .5f) 1f-avance else avance,cielo)
                    disco(x,.46f,.053f,tinta)
                    disco(x,.46f,.022f,crema)
                }
            }
            4 -> { caja(.08f,.93f,.45f,.016f,.008f,tinta); disco(.885f,.94f,.025f,cielo) }
        }
        c.restoreToCount(marca)
    }
}

/** Galería propia en Views. Cada miniatura comparte los píxeles de la carátula ya cargada. */
internal fun editarPanel(act: Activity, vista: PortadaInicio) {
    val opciones = listOf("Original", "Vinilo con brazo", "Casete", "Altavoz", "Póster teatral", "Arch Drop", "Synth Vinyl", "Halo Arch", "Carretes")
    val densidad = act.resources.displayMetrics.density
    fun dp(v: Int) = (v * densidad).toInt()
    val tinta = act.getColor(R.color.mar_texto)
    val acento = act.getColor(R.color.mar_acento)
    val fondo = act.getColor(R.color.mar_elevada)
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
    val original = vista.drawable?.constantState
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
        val arte = PortadaInicio(act, null).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            panelDeMuestra(i)
            panel?.avance = .38f
            setImageDrawable(original?.newDrawable(resources)?.mutate() ?: act.getDrawable(R.drawable.logo_ola))
        }
        tarjeta.addView(arte, ancho - dp(20), ancho - dp(20))
        tarjeta.addView(TextView(act).apply {
            text = nombre
            setTextColor(tinta)
            gravity = android.view.Gravity.CENTER
            textSize = 14f
        }, -1, dp(38))
        tarjetas.add(tarjeta)
        tira.addView(tarjeta, LinearLayout.LayoutParams(ancho, -2).apply { marginStart = margen; marginEnd = margen })
    }
    elegir(vista.panel?.estilo ?: 0)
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
            act.getSharedPreferences("panel", 0).edit().putInt("estilo", actual).apply()
            vista.panelDeMuestra(actual)
        }.setNegativeButton("Cancelar", null).show()
}
