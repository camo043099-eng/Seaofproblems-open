package app.seaofproblems.plus

import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.seaofproblems.MainActivity
import app.seaofproblems.R

/** Flujo de señal en Views. Referencia de interacción UMtify, GPL-3.0. */
internal class RutaAudioVista(
    private val act: MainActivity,
    private val leer: () -> Estado
) : LinearLayout(act) {
    data class Estado(val origen: String, val entrada: String, val pcm: String, val destino: String,
                      val mejora: String, val detalle: String, val flac: Boolean, val activo: Boolean)

    private fun px(n: Int) = (n * resources.displayMetrics.density).toInt()
    private val acento = act.getColor(R.color.mar_acento)
    private val tinta = act.getColor(R.color.mar_texto)
    private val suave = act.getColor(R.color.mar_texto_suave)
    private fun forma(color: Int, radio: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = px(radio).toFloat()
    }
    private fun texto(tam: Float, color: Int) = TextView(act).apply {
        textSize = tam
        setTextColor(color)
    }
    private val sello = texto(13f, acento)
    private val etapas = ArrayList<TextView>()
    private val enlaces = ArrayList<View>()
    private val mejora = texto(14f, tinta)
    private val detalle = texto(13f, suave)
    private val linea = texto(14f, acento)
    private var anterior: Estado? = null
    private var paso = 0
    private val reducir = act.reducirMovimiento() || act.getSystemService(android.os.PowerManager::class.java).isPowerSaveMode
    private fun TextView.poner(s: String) { if (text != s) text = s }

    init {
        orientation = VERTICAL
        sello.setPadding(px(14), px(7), px(14), px(7))
        sello.setTypeface(null, Typeface.BOLD)
        sello.background = forma(act.getColor(R.color.pastel_menta), 20)
        addView(sello, LayoutParams(-2, -2).apply { bottomMargin = px(12) })
        listOf("Origen", "Audio recibido", "Procesamiento", "Salida de Android").forEachIndexed { i, titulo ->
            if (i > 0) {
                val enlace = View(act).apply { background = forma(acento, 2) }
                enlaces.add(enlace)
                addView(enlace, LayoutParams(px(3), px(14)).apply { marginStart = px(16) })
            }
            val fila = LinearLayout(act).apply {
                orientation = VERTICAL
                setPadding(px(16), px(9), px(16), px(9))
                background = forma(act.getColor(R.color.mar_elevada), 16)
            }
            fila.addView(texto(12f, suave).apply { text = titulo })
            val valor = texto(16f, tinta).apply { setTypeface(null, Typeface.BOLD) }
            etapas.add(valor)
            fila.addView(valor)
            addView(fila, LayoutParams(-1, -2))
        }
        mejora.setPadding(0, px(14), 0, px(8))
        addView(mejora)
        addView(texto(13f, suave).apply {
            text = "Android puede mezclar o remuestrear el audio. Salida física del DAC y bit-perfect sin verificar."
        })
        linea.gravity = Gravity.CENTER_VERTICAL
        linea.minimumHeight = px(48)
        linea.text = "Ver datos técnicos"
        linea.setOnClickListener {
            detalle.visibility = if (detalle.visibility == GONE) VISIBLE else GONE
            linea.text = if (detalle.visibility == GONE) "Ver datos técnicos" else "Ocultar datos técnicos"
        }
        addView(linea)
        detalle.visibility = GONE
        addView(detalle)
    }
    private val pulso = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || windowVisibility != VISIBLE) return
            val e = leer()
            if (e != anterior) {
                sello.poner(when {
                    e.flac -> "FLAC  ·  Sin pérdida"
                    e.activo -> "En reproducción"
                    else -> "En pausa"
                })
                etapas[0].poner(e.origen)
                etapas[1].poner(e.entrada)
                etapas[2].poner(e.pcm)
                etapas[3].poner(e.destino)
                mejora.poner(e.mejora)
                detalle.poner(e.detalle)
                anterior = e
            }
            enlaces.forEachIndexed { i, v ->
                if (reducir || !e.activo) v.alpha = .55f
                else v.animate().alpha(if (i == paso) 1f else .28f).setDuration(400).start()
            }
            paso = (paso + 1) % enlaces.size
            postDelayed(this, if (e.activo && !reducir) 750L else 1600L)
        }
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(pulso)
        if (visibility == VISIBLE) post(pulso)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(pulso)
        enlaces.forEach { it.animate().cancel() }
        super.onDetachedFromWindow()
    }
}
