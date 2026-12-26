package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LetraEnArchivoTest {
    @Test fun la_letra_se_lee_de_vuelta_y_el_peso_sube() {
        val f = File.createTempFile("cancion", ".mp3")
        f.writeBytes(ByteArray(5000) { if (it % 417 == 0) 0xFF.toByte() else (it % 97).toByte() })   // «audio» de relleno
        val antes = f.length()
        val lrc = "[00:12.00]Hola mundo\n[00:15.50]Segunda linea con acentos: ñ á é\n[00:20.00]你好"
        assertTrue(Etiquetas.aplicarMp3(f, listOf(Etiquetas.marcoLetra(lrc))))
        val tag = Etiquetas.leerId3(f.readBytes())!!
        val m = tag.marcos.first { it.id == "USLT" }
        val leida = Etiquetas.letraDe(m)
        println("LETRA_EN_ARCHIVO antes=$antes despues=${f.length()} leida=${leida?.replace("\n", " / ")}")
        assertTrue(leida!!.contains("Hola mundo") && leida.contains("你好"))
        assertTrue(f.length() > antes)
        f.delete()
    }
}
