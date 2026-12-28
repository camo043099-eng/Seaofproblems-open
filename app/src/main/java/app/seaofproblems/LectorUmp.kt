package app.seaofproblems

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Enmarcado UMP. El consumidor debe procesar el bloque antes de devolver el control. */
internal class LectorUmp(private val limite: Long = 32L * 1024 * 1024) {
    private val bloque=ByteArray(16384)
    private fun entero(primero:Int, entrada:InputStream):Long {
        val extra=when {
            primero<128 -> 0
            primero<192 -> 1
            primero<224 -> 2
            primero<240 -> 3
            else -> 4
        }
        val bits=if(extra==4) 0 else 7-extra
        var valor=(primero and ((1 shl bits)-1)).toLong()
        repeat(extra) {
            val b=entrada.read()
            if(b<0) throw EOFException()
            valor=valor or (b.toLong() shl (bits+8*it))
        }
        return valor
    }
    fun leer(entrada:InputStream, consumir:(tipo:Long,datos:ByteArray,n:Int,ultimo:Boolean)->Unit) {
        var total=0L
        var partes=0
        while(true) {
            if(Thread.currentThread().isInterrupted) throw InterruptedException()
            val inicio=entrada.read()
            if(inicio<0) return
            val tipo=entero(inicio,entrada)
            val longitud=entrada.read()
            if(longitud<0) throw EOFException()
            var falta=entero(longitud,entrada)
            total+=falta
            if(++partes>8192 || total>limite) throw IOException("Respuesta demasiado grande")
            if(falta==0L) consumir(tipo,bloque,0,true)
            while(falta>0) {
                if(Thread.currentThread().isInterrupted) throw InterruptedException()
                val n=entrada.read(bloque,0,minOf(falta.toInt(),bloque.size))
                if(n<=0) throw EOFException()
                falta-=n
                consumir(tipo,bloque,n,falta==0L)
            }
        }
    }
}
