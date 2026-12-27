/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Adaptación de ReChord v1.32.5, 9f867e437995d933cf0aed4cc83610789883eadf.
 * BitChord Project / Kushagra Singh y colaboradores. ReChord, dabestakoh y colaboradores.
 * Vinilo y póster inspirados originalmente por Mochy Music (realidkroo).
 * SOP Open, 26-12-2026. Conversión de Compose a Views, controles y dibujo propios.
 * Ver avisos/ReChord.md y LICENSE.
 */
package app.seaofproblems.plus

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.*
import app.seaofproblems.plus.GeometriaDisco as G

/** Una sola superficie para el reproductor y la galería. Sin recodificar ni duplicar la imagen. */
internal class Mecanica(ctx: Context) : View(ctx) {
    var estilo = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    var progreso = 0f
    var tono = 0xff9ce8d4.toInt()
    var girar = false
        set(v) { if (field != v) { field = v; reloj = 0L; invalidate() } }
    private var tiempo = 0f
    private var reloj = 0L
    fun sincronizar(ms: Long) {
        tiempo = ms.coerceAtLeast(0L) * .001f
        reloj = android.os.SystemClock.uptimeMillis()
        invalidate()
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val pista = Path()
    private val activo = Path()
    private var alto = 1400f
    private var brazo = G.Brazo(1000f, alto)
    private var origen: Drawable? = null
    private var imagen: Drawable? = null
    fun arte(d: Drawable?) {
        if (origen === d) return
        origen = d
        imagen = d?.constantState?.newDrawable(resources)?.mutate() ?: d
        invalidate()
    }
    private val negro = 0xff090a0e.toInt()
    private val plata = 0xffb7bbc3.toInt()
    private val luz = 0xfff5f5f4.toInt()
    private val acero = SweepGradient(0f,0f,intArrayOf(0xff6a6d75.toInt(),luz,0xff91939b.toInt(),
        plata,0xff464952.toInt(),luz,0xff878a92.toInt(),plata,0xff6a6d75.toInt()),null)
    private val brillo = SweepGradient(0f,0f,intArrayOf(0x03ffffff,0x04ffffff,0x39ffffff,0x08ffffff,
        0x01ffffff,0x02ffffff,0x3affffff,0x09ffffff,0x03ffffff),null)
    private val goma = RadialGradient(0f,0f,1f,intArrayOf(negro,0xff33333b.toInt(),negro,
        0xff54555f.toInt(),0xff23252c.toInt(),negro,0xff383940.toInt(),negro),
        floatArrayOf(0f,.59f,.72f,.78f,.83f,.87f,.95f,1f), Shader.TileMode.CLAMP)
    private val cono = RadialGradient(0f,0f,1f,intArrayOf(negro,0xff18191f.toInt(),0xff5b5c66.toInt(),
        0xff3c3f47.toInt(),0xff12141a.toInt()),floatArrayOf(0f,.44f,.71f,.94f,1f),Shader.TileMode.CLAMP)
    private val sombra = RadialGradient(0f,0f,1f,intArrayOf(0xcc000000.toInt(),0xbb000000.toInt(),0),
        floatArrayOf(0f,.84f,1f),Shader.TileMode.CLAMP)
    private val perfil = LinearGradient(-15f,0f,15f,0f,intArrayOf(negro,plata,luz,0xff777984.toInt(),negro),
        null,Shader.TileMode.CLAMP)
    override fun onSizeChanged(w: Int,h: Int,ow: Int,oh: Int) {
        alto = 1000f*h/max(1,w)
        brazo = G.Brazo(1000f,alto)
    }
    private fun color(c: Int, grosor: Float = 0f, shader: Shader? = null) {
        p.color = c
        p.shader = shader
        p.style = if (grosor > 0f) Paint.Style.STROKE else Paint.Style.FILL
        p.strokeWidth = grosor
        p.strokeCap = Paint.Cap.ROUND
    }
    private fun Canvas.disco(x: Float,y: Float,r: Float,c: Int,g: Float = 0f,material: Shader? = null) {
        color(c,g,material)
        drawCircle(x,y,r,p)
    }
    private fun Canvas.caja(x: Float,y: Float,w: Float,h: Float,r: Float,c: Int) {
        color(c)
        drawRoundRect(x,y,x+w,y+h,r,r,p)
    }
    private fun Canvas.capa(r: Float, material: Shader) {
        save()
        scale(r,r)
        disco(0f,0f,1f,luz,material=material)
        restore()
    }
    private fun Canvas.foto(cx: Float,cy: Float,ancho: Float,h: Float,redonda: Boolean = false) {
        val d = imagen ?: return
        save()
        if (redonda) {
            pista.rewind()
            pista.addCircle(cx,cy,ancho/2,Path.Direction.CW)
            clipPath(pista)
        } else clipRect(cx-ancho/2,cy-h/2,cx+ancho/2,cy+h/2)
        val w0 = max(1,d.intrinsicWidth)
        val h0 = max(1,d.intrinsicHeight)
        val s = max(ancho/w0,h/h0)
        translate(cx,cy)
        scale(s,s)
        translate(-w0*.5f,-h0*.5f)
        if (d !== origen) d.setBounds(0,0,w0,h0)
        d.draw(this)
        restore()
    }
    override fun onDraw(c: Canvas) {
        if (width <= 0 || height <= 0) return
        if (girar && isShown && windowVisibility == VISIBLE) {
            val ahora = android.os.SystemClock.uptimeMillis()
            if (reloj != 0L) tiempo += (ahora - reloj).coerceIn(0L,100L) * .001f
            reloj = ahora
            if (estilo != 3 && estilo != 0 && estilo != 4) postInvalidateDelayed(40)
        }
        c.save()
        c.scale(width/1000f,width/1000f)
        when (estilo) {
            1 -> c.vinilo()
            2 -> c.magnetofono()
            3 -> c.poster()
            4 -> c.altavoz()
            5 -> c.casete()
            else -> c.foto(500f,alto/2,1000f,alto)
        }
        c.restore()
    }
    private fun Canvas.vinilo() {
        val a = brazo
        val r = a.r
        save()
        translate(a.centro,r)
        capa(r*1.12f,sombra)
        disco(0f,0f,r,negro)
        disco(0f,0f,r*.994f,0xff555961.toInt(),4f)
        for (i in 0..120) disco(0f,0f,r*(.532f+.0037f*i),if (i%23==0) 0x4c94969b else 0x24888990,1.35f)
        disco(0f,0f,r*.529f,0xff252529.toInt(),5f)
        disco(0f,0f,r*.519f,negro,5f)
        save()
        rotate(tiempo*28f)
        foto(0f,0f,r*1.032f,r*1.032f,true)
        restore()
        disco(0f,0f,r,Color.WHITE,material=brillo)
        disco(0f,0f,13f,negro)
        disco(0f,0f,8f,luz,material=acero)
        restore()
        save()
        translate(a.x,a.y)
        caja(-74f,-82f,148f,191f,50f,negro)
        disco(0f,0f,61f,luz,material=acero)
        disco(0f,0f,46f,0xff414550.toInt())
        disco(0f,0f,38f,luz,material=acero)
        rotate(a.angulo(progreso)*180f/PI.toFloat()-90f)
        val largo = a.alcance
        pista.rewind()
        pista.moveTo(0f,-80f)
        pista.lineTo(0f,largo*.82f)
        pista.quadTo(0f,largo*.9f,32f,largo*.95f)
        color(0x80000000.toInt(),37f)
        save(); translate(13f,12f);drawPath(pista,p);restore()
        color(luz,27f,perfil);drawPath(pista,p)
        caja(-24f,-100f,48f,82f,10f,plata)
        caja(-24f,-45f,48f,10f,3f,negro)
        translate(32f,largo*.95f);rotate(-22f)
        caja(-23f,-18f,46f,95f,10f,negro)
        disco(0f,8f,6f,plata)
        disco(0f,55f,5f,plata)
        restore()
    }
    private fun Canvas.altavoz() {
        val r = brazo.r
        save()
        translate(brazo.centro,r)
        capa(r*1.1f,sombra)
        capa(r,goma)
        capa(r*G.RADIO_CONO,cono)
        for (i in 0..14) {
            val rr = r*(.37f+i*.024f)
            disco(0f,0f,rr,0x6604060c,4f)
            disco(0f,0f,rr+4f,0x24ffffff,2f)
        }
        val tapa = r*G.RADIO_TAPA
        disco(0f,0f,tapa+14f,negro)
        foto(0f,0f,2*tapa,2*tapa,true)
        disco(0f,0f,tapa,0x42ffffff,3f)
        for (i in 0..7) {
            save(); rotate(i*45f+22.5f);translate(0f,-G.RADIO_TORNILLO*r)
            disco(0f,0f,15f,negro)
            disco(0f,0f,11f,luz,material=acero)
            caja(-7f,-2f,14f,4f,1f,negro)
            restore()
        }
        val arco = G.RADIO_ARCO*r
        rect.set(-arco,-arco,arco,arco)
        color(0x66ffffff,8f);drawArc(rect,-70f,145f,false,p)
        color(tono,9f);drawArc(rect,-70f,145f*progreso,false,p)
        rotate(G.arco(progreso));disco(0f,-arco,15f,luz)
        restore()
    }
    private fun Canvas.carrete(x: Float,y: Float,r: Float,paso: Float,conArte: Boolean) {
        save()
        translate(x,y)
        capa(r*1.08f,sombra)
        disco(0f,0f,r,luz,material=acero)
        disco(0f,0f,.955f*r,negro)
        val cinta = r*G.bobina(paso)
        disco(0f,0f,cinta,0xff593d2b.toInt())
        for (i in 0..27) {
            val vuelta = r*(.455f+.017f*i)
            if (vuelta < cinta) disco(0f,0f,vuelta,if (i%3==0) 0xff30211b.toInt() else 0xff967656.toInt(),2f)
        }
        save()
        rotate(tiempo*34f*(if(conArte)1f else -1f))
        rect.set(-r,-r,r,r)
        color(luz,shader=acero)
        for (i in 0..2) drawArc(rect,i*120f+10f,49f,true,p)
        disco(0f,0f,r*.452f,luz,material=acero)
        disco(0f,0f,r*.34f,0xff25252a.toInt())
        if (conArte) foto(0f,0f,r*.68f,r*.68f,true)
        else disco(0f,0f,r*.334f,0xff999999.toInt(),material=acero)
        restore()
        disco(0f,0f,r*.997f,0x90ffffff.toInt(),3f)
        restore()
    }
    private fun Canvas.magnetofono() {
        val r = G.radioCinta(1000f,alto)
        val cy = alto-r
        val a = r*.59f
        val b = cy-r*.67f
        color(0xffb88756.toInt(),5f)
        pista.rewind();pista.moveTo(800f,r-r*.6f)
        pista.lineTo(359f,a);pista.lineTo(269f,b);pista.lineTo(44f,cy-r*.96f);pista.lineTo(-30f,cy)
        drawPath(pista,p)
        for (i in 0..2) {
            save()
            when (i) { 0 -> translate(360f,a); 1 -> translate(270f,b); else -> translate(44f,cy-r*.96f) }
            disco(0f,0f,26f,negro)
            disco(0f,0f,21f,luz,material=acero)
            disco(0f,0f,8f,negro)
            restore()
        }
        save();translate(313f,(a+b)/2);rotate(13f)
        caja(-40f,-45f,58f,90f,9f,plata)
        caja(-23f,-40f,20f,80f,4f,negro)
        disco(-42f,-81f,9f,0xff77f2ac.toInt())
        restore()
        carrete(800f,r,r,progreso,true)
        carrete(180f,cy,r,1f-progreso,false)
    }
    private fun Canvas.poster() {
        val h = minOf(1070f,alto*.79f)
        pista.rewind();activo.rewind()
        pista.moveTo(0f,0f);pista.lineTo(0f,G.borde(h,0f))
        val n = (progreso*100).toInt()
        for (i in 0..100) {
            val y = G.borde(h,i/100f)
            pista.lineTo(i*10f,y)
            if (i==0) activo.moveTo(0f,y) else if (i<=n) activo.lineTo(i*10f,y)
        }
        pista.lineTo(1000f,0f);pista.close()
        save();clipPath(pista);foto(500f,h/2,1000f,h);restore()
        color(0x70ffffff,9f)
        pista.rewind()
        pista.moveTo(0f,G.borde(h,0f))
        for(i in 1..100) pista.lineTo(i*10f,G.borde(h,i/100f))
        drawPath(pista,p)
        color(tono,12f);drawPath(activo,p)
        disco(1000f*progreso,G.borde(h,progreso),15f,luz)
    }
    private fun Canvas.casete() {
        save()
        val y = (alto-632f)*.44f
        translate(0f,y)
        caja(48f,20f,920f,608f,43f,0x99000000.toInt())
        caja(40f,0f,920f,600f,40f,0xff17181b.toInt())
        caja(52f,10f,896f,576f,34f,0xff434246.toInt())
        caja(60f,20f,880f,556f,30f,0xff1f1f24.toInt())
        caja(88f,56f,824f,393f,28f,0xfff0e6d2.toInt())
        foto(500f,197f,795f,260f)
        caja(102f,327f,796f,24f,0f,tono)
        caja(102f,356f,796f,15f,0f,0xffbc5736.toInt())
        caja(203f,192f,594f,164f,79f,negro)
        caja(396f,230f,208f,90f,7f,0xff897c68.toInt())
        for (i in 0..10) caja(407f+i*18f,294f,3f,if(i%5==0) 20f else 10f,0f,negro)
        for (i in 0..1) {
            save();translate(if(i==0) 291f else 709f,273f)
            rotate(tiempo*62f)
            disco(0f,0f,60f,plata)
            disco(0f,0f,48f,negro)
            for (j in 0..5) { rotate(60f);caja(-7f,34f,14f,17f,1f,plata) }
            restore()
        }
        caja(191f,470f,618f,108f,23f,0xff38383d.toInt())
        for (x in 0..3) disco(254f+x*164f,532f,23f,negro)
        for(i in 0..3) disco(if(i%2==0) 79f else 921f,if(i<2) 39f else 557f,10f,plata)
        restore()
    }
}
