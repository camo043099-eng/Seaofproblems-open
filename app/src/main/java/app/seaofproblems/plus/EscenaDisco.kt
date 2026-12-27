/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Adaptación de ReChord v1.32.5, 9f867e437995d933cf0aed4cc83610789883eadf.
 * BitChord Project / Kushagra Singh y colaboradores. ReChord, dabestakoh y colaboradores.
 * Vinilo y póster inspirados originalmente por Mochy Music (realidkroo).
 * SOP Open, 26-12-2026. Conversión de Compose a Views, controles y dibujo propios.
 * Ver avisos/ReChord.md y LICENSE.
 */
package app.seaofproblems.plus

import android.graphics.*
import android.graphics.drawable.*
import android.content.res.ColorStateList
import android.view.*
import android.widget.*
import app.seaofproblems.*
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

/** Controla la sesión existente. Las superficies de diseño se instalan sólo en el reproductor del teléfono. */
internal class EscenaDisco(
    val act: MainActivity,
    private val original: PortadaInicio,
    private val evento: (String) -> Unit,
    private val buscar: (Float) -> Unit
) : FrameLayout(act) {
    private fun dp(n: Int) = (resources.displayMetrics.density*n).roundToInt()
    private val maquina = Mecanica(act)
    private val mandos = ArrayList<ImageView>()
    private fun boton(nombre: String, icono: Int, accion: String) = ImageView(act).apply {
        contentDescription = nombre
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageResource(icono)
        setPadding(dp(12),dp(12),dp(12),dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(0x493f424b)
        }
        setOnClickListener {
            if (!act.reducirMovimiento()) {
                scaleX = .87f; scaleY = .87f
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }
            evento(accion)
        }
        mandos.add(this)
    }
    private val bajar = boton("Minimizar",R.drawable.ic_mus_abajo,"bajar")
    private val menu = boton("Opciones de la canción",R.drawable.ic_op_tres_puntos,"menu")
    private val fav = boton("Favorito",R.drawable.ic_fav_contorno,"fav")
    private val anterior = boton("Anterior",R.drawable.ic_mus_prev,"anterior")
    private val play = boton("Reproducir",R.drawable.ic_mus_play,"play")
    private val siguiente = boton("Siguiente",R.drawable.ic_mus_next,"siguiente")
    private val letra = boton("Letra",R.drawable.ic_op_lista,"letra")
    private val eq = boton("Ecualizador",R.drawable.ic_op_ecualizador,"eq")
    private val cola = boton("Cola",R.drawable.ic_op_cola,"cola")
    private val ruta = boton("Ruta de audio",R.drawable.ic_op_audio,"ruta")
    private val lateral = listOf(menu,fav,anterior,play,siguiente)
    private val pie = listOf(letra,eq,ruta,cola)
    private fun etiqueta(tam: Float, negrita: Boolean = false) = TextView(act).apply {
        textSize = tam
        if (negrita) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        ellipsize = android.text.TextUtils.TruncateAt.END
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(Color.WHITE)
        includeFontPadding = false
    }
    private val titulo = etiqueta(21f,true)
    private val artista = etiqueta(15f)
    private val verso = etiqueta(16f,true)
    private val formato = etiqueta(12f)
    private val pos = etiqueta(12f)
    private val fin = etiqueta(12f)
    private val avance = SeekBar(act)
    private var arrastre = false
    private var tono = 0
    private var estilo = -1
    private var tocando: Boolean? = null
    private var guardada: Boolean? = null
    private var ultima = -1
    private var puedeAnimar = false
    private var iniciado = false
    private var ultimoArte: Drawable? = null
    private var ultimaUrl = ""
    private var duracion = 0L
    private val energia = act.getSystemService(android.os.PowerManager::class.java)

    init {
        addView(maquina)
        maquina.contentDescription = "Diseño del reproductor"
        maquina.setOnClickListener { evento("diseno") }
        titulo.setOnClickListener { evento("diseno") }
        artista.setOnClickListener { evento("artista") }
        verso.setOnClickListener { evento("letra") }
        formato.setOnClickListener { evento("ruta") }
        pos.gravity = Gravity.CENTER
        fin.gravity = Gravity.CENTER
        formato.gravity = Gravity.CENTER
        avance.max = 1000
        avance.contentDescription = "Posición de la canción"
        avance.setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { arrastre = true }
            override fun onProgressChanged(bar: SeekBar,v: Int, usuario: Boolean) {
                if (usuario && duracion > 0) {
                    maquina.progreso = v/1000f
                    maquina.invalidate()
                    val s = (duracion*v/1000000).toInt()
                    pos.text = "%d:%02d".format(s/60,s%60)
                }
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                if (duracion>0) buscar(bar.progress/1000f)
                arrastre = false
            }
        })
        listOf(titulo,artista,verso,formato,pos,fin,avance).forEach { addView(it) }
        mandos.forEach { addView(it) }
        iniciado = true
    }

    private fun colocar(v: View,x: Int,y: Int,w: Int,h: Int) {
        val lp = v.layoutParams as LayoutParams
        val a = w.coerceAtLeast(1)
        val b = h.coerceAtLeast(1)
        if (lp.width != a || lp.height != b) {
            lp.width = a; lp.height = b
            v.measure(MeasureSpec.makeMeasureSpec(a,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(b,MeasureSpec.EXACTLY))
        }
        v.layout(x,y,x+a,y+b)
    }
    override fun onLayout(changed: Boolean,l: Int,t: Int,r: Int,b: Int) {
        val w = r-l
        val h = b-t
        if (w <= 0 || h <= 0) return
        val horizontal = w > h
        val x0 = if(horizontal) w/2 else 0
        val ancho = w-x0
        val m = dp(16)
        val boton = dp(48)
        val pista = h-dp(124)
        val pieY = h-dp(61)
        val tope = pista-dp(6)
        val textoY = tope-dp(109)
        val altoArte = if(horizontal) h else textoY-dp(7)
        colocar(maquina,0,0,if(horizontal) x0 else w,altoArte)
        colocar(bajar,dp(9),dp(10),boton,boton)
        val paso = ((tope-dp(8))/5).coerceIn(dp(44),dp(54))
        lateral.forEachIndexed { i,v ->
            colocar(v,w-boton-dp(12),tope-(5-i)*paso,boton, minOf(paso-dp(2),dp(44)))
        }
        val tx = x0 + m
        val tw = ancho - 2*m - boton - dp(6)
        colocar(titulo,tx,textoY,tw,dp(37))
        colocar(artista,tx,textoY+dp(37),tw,dp(26))
        if (estilo == 3 && !horizontal) {
            val y = minOf((w*.99f).toInt(),(altoArte*.78f).toInt())
            colocar(verso,tx,y,tw,altoArte-y)
        } else colocar(verso,tx,textoY+dp(65),tw,dp(44))
        colocar(pos,x0+dp(4),pista,dp(46),dp(36))
        colocar(avance,x0+dp(43),pista,ancho-dp(86),dp(36))
        colocar(fin,w-dp(50),pista,dp(46),dp(36))
        colocar(formato,x0+m,pista+dp(34),ancho-2*m,dp(29))
        pie.forEachIndexed { i,v -> colocar(v,x0+ancho*(2*i+1)/8-boton/2,pieY,boton,boton) }
    }
    fun cambiar(nuevo: Int, muestra: Int) {
        if (estilo != nuevo) {
            estilo = nuevo
            maquina.estilo = nuevo
            verso.textSize = if (nuevo==3) 23f else 16f
            verso.maxLines = if(nuevo==3) 3 else 1
            requestLayout()
        }
        if (muestra == tono && background != null) return
        tono = muestra
        val tinte = if (muestra == 0) 0xff6e8a9a.toInt() else muestra
        val claro = ColorUtils.blendARGB(tinte,Color.WHITE,.57f)
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(
            ColorUtils.blendARGB(tinte,0xff11121a.toInt(),.55f),
            ColorUtils.blendARGB(tinte,0xff090a10.toInt(),.85f)))
        mandos.forEach { it.setColorFilter(claro) }
        maquina.tono = claro
        maquina.invalidate()
        verso.setTextColor(claro)
        titulo.setTextColor(claro)
        artista.setTextColor(0xe6ffffff.toInt())
        formato.setTextColor(0xcaffffff.toInt())
        avance.progressTintList = ColorStateList.valueOf(claro)
        avance.progressBackgroundTintList = ColorStateList.valueOf(0x4bffffff)
        avance.thumbTintList = ColorStateList.valueOf(claro)
    }

    private fun TextView.poner(s: CharSequence?) { if (!android.text.TextUtils.equals(text,s)) text=s }
    fun pintar(id: String,nombre: CharSequence,canal: CharSequence,linea: CharSequence,calidad: CharSequence,
               ahora: CharSequence,total: CharSequence,ms: Long,instante: Long,punto: Int,suena: Boolean,esFav: Boolean) {
        duracion = ms
        if (ultimaUrl != id) { ultimaUrl = id; ultima = -1 }
        if (ultimoArte !== original.drawable) {
            ultimoArte = original.drawable
            maquina.arte(ultimoArte)
        }
        titulo.poner(nombre)
        artista.poner(canal)
        verso.poner(linea)
        formato.poner(calidad)
        fin.poner(total)
        if (!arrastre) {
            maquina.sincronizar(instante)
            pos.poner(ahora)
            if (punto != ultima) {
                ultima = punto
                avance.progress = punto
                maquina.progreso = punto/1000f
                maquina.invalidate()
            }
        }
        if (tocando != suena) {
            tocando = suena
            play.setImageResource(if (suena) R.drawable.ic_mus_pause else R.drawable.ic_mus_play)
            play.contentDescription = if(suena) "Pausar" else "Reproducir"
        }
        if (guardada != esFav) {
            guardada = esFav
            fav.setImageResource(if (esFav) R.drawable.ic_fav_lleno else R.drawable.ic_fav_contorno)
            fav.contentDescription = if(esFav) "Quitar de favoritos" else "Añadir a favoritos"
        }
        puedeAnimar = suena && !act.reducirMovimiento() && !energia.isPowerSaveMode
        mover()
    }
    private fun mover() {
        if (iniciado) maquina.girar = puedeAnimar && isShown && hasWindowFocus() && windowVisibility == VISIBLE
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); mover() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView,visibility); mover() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); mover() }
}
