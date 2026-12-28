package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class RelevoVideoTest {
    @Test fun ordenAlCaducar() {
        assertEquals(listOf(PasoVideo.HLS, PasoVideo.PRODUCTOR, PasoVideo.RESPALDO),
            siguientesVideo(PasoVideo.MOVIL, true, true))
        assertEquals(listOf(PasoVideo.PRODUCTOR, PasoVideo.RESPALDO),
            siguientesVideo(PasoVideo.HLS, true, true))
        assertEquals(PasoVideo.MOVIL, siguientesVideo(PasoVideo.MOVIL, false, true).first())
        assertEquals(listOf(PasoVideo.RESPALDO), siguientesVideo(PasoVideo.PRODUCTOR, false, false))
    }

    @Test fun indiceDeDuracionVariable() {
        val b = ByteBuffer.allocate(64)
        b.putInt(8).putInt(0).putInt(56).putInt(0x73696478).putInt(0).putInt(1)
            .putInt(48000).putInt(0).putInt(0).putInt(2)
        for (d in listOf(48000,24000)) b.putInt(100).putInt(d).putInt(0)
        assertEquals(listOf(0L,1000L,1500L), tiemposSabr(b.array()))
        assertThrows(IllegalArgumentException::class.java) { tiemposSabr(b.array().copyOf(63)) }
    }

    @Test fun espanolYTecho() {
        val a = PistaFuente(140,"audio/mp4; codecs=mp4a",120000,"es-MX.4",adaptativa=true)
        val v = PistaFuente(137,"video/mp4; codecs=avc1",500000,"",adaptativa=true,ancho=640,alto=360)
        val f = FichaFuente("x","","",10,false,listOf(a,a.copy(idioma="en",tasa=220000),v,v.copy(alto=720)),emptyList(),null,null)
        assertEquals(listOf(a,v), pistasMoviles(f,360))
    }

    @Test fun uhdRequiereTechoYDecodificador() {
        val a = PistaFuente(140,"audio/mp4; codecs=mp4a",120000,"es",adaptativa=true)
        val hd = PistaFuente(137,"video/mp4; codecs=avc1",500000,null,adaptativa=true,ancho=1920,alto=1080)
        val uhd = hd.copy(itag=401,mime="video/mp4; codecs=av01",ancho=3840,alto=2160)
        val f = FichaFuente("x","","",10,false,listOf(a,hd,uhd),emptyList(),null,null)
        assertEquals(hd, pistasMoviles(f,2160).last())
        assertEquals(hd, pistasMoviles(f,1080) { true }.last())
        assertEquals(uhd, pistasMoviles(f,2160) { true }.last())
    }

    @Test fun rechazoDeSegmento() {
        assertEquals(FalloFuente.URL_CADUCADA,FalloFuente.clase(java.io.IOException(ProtocoloInvalido("http_403"))))
        assertNotEquals(FalloFuente.URL_CADUCADA,FalloFuente.clase(ProtocoloInvalido("sin_indice")))
    }
}
