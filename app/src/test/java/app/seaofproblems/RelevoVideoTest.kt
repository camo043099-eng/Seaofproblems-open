package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class RelevoVideoTest {
    @Test fun prepararCambioUhdConMargenAcotado() {
        assertTrue(prepararMasUhd(186773, 188293, 400000, 20, 96))
        assertFalse(prepararMasUhd(186773, 199000, 400000, 20, 96))
        assertFalse(prepararMasUhd(186773, 188293, 188500, 20, 96))
        assertFalse(prepararMasUhd(186773, 188293, 400000, 65, 96))
        assertFalse(prepararMasUhd(0, 1500, 400000, 0, 96))
    }

    @Test fun edadExplicitaEnRespuestaDeRespaldo() {
        val p = LabRutasClientes.parsearRespuestaPlayer(
            """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Inicia sesión y confirma tu edad"}}""")
        assertTrue(requiereEdad(p.status, p.motivo.orEmpty()))
        assertEquals("Este video requiere verificar la edad", AVISO_EDAD)
    }

    @Test fun edadExplicitaEnMovil() {
        val rechazo = assertThrows(RechazoFuente::class.java) {
            Fichas.leer("a", """{"playabilityStatus":{"status":"AGE_CHECK_REQUIRED"}}""")
        }
        assertTrue(rechazo.porEdad)
        assertTrue(requiereEdad("LOGIN_REQUIRED", "Sign in to confirm your age"))
    }

    @Test fun noConfundeEdadConOtrosRechazos() {
        for (motivo in listOf("", "Video privado", "Confirma que no eres un bot"))
            assertFalse(requiereEdad("LOGIN_REQUIRED", motivo))
        assertFalse(requiereEdad("OK", "confirma tu edad"))
    }

    @Test fun menuSoloMuestraAlturasOfrecidas() {
        assertEquals(listOf(1080,720,480,360,144), alturasDeVideo(listOf(720,480,360,144),listOf(1080,720,480),720,2160))
        assertEquals(listOf(720,360,144), alturasDeVideo(listOf(720,360,144),emptyList(),360,2160))
        assertEquals(listOf(2160,1080), alturasDeVideo(listOf(4320,2160,1080),emptyList(),2160,2160))
        assertEquals(listOf(1080,480), alturasDeVideo(listOf(2160,1080),emptyList(),480,1080))
    }

    @Test fun principalAnteriorYPrimeraInstalacionUsanMovil() {
        val modo = LabRutasClientes.ModoLab
        assertTrue(modo.desde(null).usaMovil())
        assertTrue(modo.desde("visionos_principal").usaMovil())
        assertTrue(modo.desde("auto").usaMovil())
        assertFalse(modo.desde("off").usaMovil())
        assertFalse(modo.desde("visionos_1_02").usaMovil())
    }

    @Test fun limite480RespetaCompatibilidadYNoSubeA720() {
        val audio = PistaFuente(140, "audio/mp4; codecs=mp4a", 128000, "es", adaptativa = true)
        val baja = PistaFuente(134, "video/mp4; codecs=avc1", 200000, null, adaptativa = true, ancho = 640, alto = 360)
        val exacta = baja.copy(itag = 396, mime = "video/mp4; codecs=av01", ancho = 854, alto = 480)
        val alta = baja.copy(itag = 136, ancho = 1280, alto = 720)
        val ficha = FichaFuente("x", "", "", 10, false, listOf(audio, baja, alta, exacta), emptyList(), null, null)
        assertEquals(exacta, pistasMoviles(ficha, 480) { true }.last())
        assertEquals(baja, pistasMoviles(ficha, 480) { false }.last())
        assertEquals(alta, pistasMoviles(ficha, 720) { true }.last())
    }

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
