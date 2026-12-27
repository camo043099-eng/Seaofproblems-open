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
                borde.addRoundRect(.1f*d,.05f*d,.9f*d,.96f*d,
                    floatArrayOf(.4f*d,.4f*d,.4f*d,.4f*d,.06f*d,.06f*d,.06f*d,.06f*d),Path.Direction.CW)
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

internal fun editarPanel(act: Activity, vista: PortadaInicio) {
    val opciones = listOf("Original", "Vinilo con brazo", "Cassette", "Altavoz", "Póster teatral", "Arch Drop", "Synth Vinyl", "Halo Arch", "Carretes")
    var elegido = vista.panel?.estilo ?: 0
    val panel = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    val muestra = PortadaInicio(act, null).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        panelDeMuestra(elegido)
        this.panel?.avance = .38f
        setImageDrawable(vista.drawable?.constantState?.newDrawable(resources)?.mutate() ?: act.getDrawable(R.drawable.logo_ola))
    }
    panel.addView(muestra, -1, (220 * act.resources.displayMetrics.density).toInt())
    val tira = LinearLayout(act)
    val indicador = TextView(act).apply {
        gravity = android.view.Gravity.CENTER
        text = opciones[elegido]
        textSize = 18f
        setTextColor(act.getColor(R.color.mar_texto))
    }
    panel.addView(indicador)
    opciones.forEachIndexed { i, nombre ->
        tira.addView(Button(act).apply {
            text = nombre
            isAllCaps = false
            setOnClickListener { elegido = i; indicador.text = nombre; muestra.panelDeMuestra(i); muestra.panel?.avance = .38f }
        })
    }
    panel.addView(HorizontalScrollView(act).apply { addView(tira) })
    DialogoCasa(act).setTitle("Diseñar portada").setView(panel)
        .setPositiveButton("Aplicar") { _, _ ->
            act.getSharedPreferences("panel", 0).edit().putInt("estilo", elegido).apply()
            vista.panelDeMuestra(elegido)
        }.setNegativeButton("Cancelar", null).show()
}
