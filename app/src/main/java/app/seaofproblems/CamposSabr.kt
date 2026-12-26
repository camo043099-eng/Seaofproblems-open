package app.seaofproblems

import java.io.ByteArrayOutputStream
import java.io.IOException

internal class ProtocoloInvalido(val fase:String):IOException(fase)
internal fun comprobarSabr(ok:Boolean, fase:String) { if(!ok) throw ProtocoloInvalido(fase) }

/** Subconjunto de protobuf para mensajes acotados. Los medios no pasan por este lector. */
internal class CamposSabr(bytes:ByteArray) {
    private val numeros=mutableMapOf<Int,Long>()
    private val datos=mutableMapOf<Int,ByteArray>()
    fun n(k:Int, defecto:Long=0)=numeros[k] ?: defecto
    fun b(k:Int)=datos[k]
    fun lista(k:Int):List<Long> {
        val dentro=datos[k] ?: return listOfNotNull(numeros[k])
        val c=Cursor(dentro)
        return buildList { while(c.resta()>0) { comprobarSabr(size<64,"politica");add(c.numero()) } }
    }
    private class Cursor(val bytes:ByteArray) {
        var p=0
        fun resta()=bytes.size-p
        fun numero():Long {
            var valor=0L
            for(i in 0..9) {
                comprobarSabr(resta()>0,"varint")
                val x=bytes[p++].toInt() and 255
                comprobarSabr(i!=9 || x<=1,"desborde")
                valor=valor or ((x and 127).toLong() shl (i*7))
                if(x<128) return valor
            }
            throw ProtocoloInvalido("varint")
        }
    }
    init {
        comprobarSabr(bytes.size<=65536,"control")
        val c=Cursor(bytes)
        var cuenta=0
        while(c.resta()>0) {
            val etiqueta=c.numero()
            comprobarSabr(etiqueta in 8..0xffffffffL && ++cuenta<=512,"etiqueta")
            val k=(etiqueta ushr 3).toInt()
            when((etiqueta and 7L).toInt()) {
                0 -> numeros[k]=c.numero()
                1 -> c.p+=8
                2 -> {
                    val len=c.numero()
                    comprobarSabr(len in 0..c.resta().toLong(),"longitud")
                    datos[k]=bytes.copyOfRange(c.p,c.p+len.toInt())
                    c.p+=len.toInt()
                }
                5 -> c.p+=4
                else -> throw ProtocoloInvalido("tipo")
            }
            comprobarSabr(c.resta()>=0,"truncado")
        }
    }
}

internal class MensajeSabr {
    private val buf=ByteArrayOutputStream()
    private fun numero(n:Long) {
        var v=n
        while(v ushr 7!=0L) {
            buf.write(128 or (v.toInt() and 127))
            v=v ushr 7
        }
        buf.write(v.toInt())
    }
    fun n(k:Int,v:Long) { numero(k*8L);numero(v) }
    fun b(k:Int,v:ByteArray) {
        comprobarSabr(v.size<=65536 && buf.size()+v.size<=262144,"peticion")
        numero(k*8L+2);numero(v.size.toLong());buf.write(v)
    }
    fun datos()=buf.toByteArray()
}
internal fun mensajeSabr(fn:MensajeSabr.()->Unit)=MensajeSabr().apply(fn).datos()
