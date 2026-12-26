package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Bloque20261225Test {

    // --- Pieza 3: Deduplicación de canales por ID ---
    data class FakeItem(val esCanal: Boolean, val url: String, val canal: String? = null, val titulo: String = "")

    @Test
    fun deduplicarCanalesMismoIdYHandle() {
        val lista = listOf(
            FakeItem(true, "https://www.youtube.com/channel/UC1234567890123456789012", "@Shenhe", "Shenhe"),
            FakeItem(true, "https://www.youtube.com/@shenhe", "@shenhe", "Shenhe"),
            FakeItem(true, "https://www.youtube.com/channel/UC1234567890123456789012?si=abc", "@Shenhe", "Shenhe"),
            FakeItem(false, "https://www.youtube.com/watch?v=aaaaaaaaaaa", "Shenhe", "Video 1"),
            FakeItem(true, "https://www.youtube.com/@otrocanal", "@otrocanal", "Otro Canal")
        )
        val res = CanalDeduplicador.deduplicar(lista, { it.esCanal }, { it.url }, { it.canal }, { it.titulo })
        assertEquals(3, res.size)
        assertEquals("Shenhe", res[0].titulo)
        assertEquals("Video 1", res[1].titulo)
        assertEquals("Otro Canal", res[2].titulo)
    }

    @Test
    fun filtrarNuevosPaginacionNoRepiteCanal() {
        val existentes = listOf(
            FakeItem(true, "https://www.youtube.com/channel/UC1234567890123456789012", "@Shenhe", "Shenhe")
        )
        val nuevos = listOf(
            FakeItem(true, "https://www.youtube.com/@shenhe/", "@shenhe", "Shenhe"),
            FakeItem(false, "https://www.youtube.com/watch?v=bbbbbbbbbbb", "Shenhe", "Video 2")
        )
        val filtrados = CanalDeduplicador.filtrarNuevos(existentes, nuevos, { it.esCanal }, { it.url }, { it.canal }, { it.titulo })
        assertEquals(1, filtrados.size)
        assertEquals("Video 2", filtrados[0].titulo)
    }

    // --- Pieza 4: Conteo regresivo ---
    @Test
    fun conteoRegresivoAvanzaYLlegaACero() {
        var est = ColaCuentaRegresiva.Estado("Prueba larga de título para verificar el recorte", 2)
        assertTrue(ColaCuentaRegresiva.texto(est.tituloSiguiente, est.segundosRestantes).contains("en 2 s"))
        val (e1, listo1) = ColaCuentaRegresiva.avanzar(est)
        assertFalse(listo1)
        assertEquals(1, e1.segundosRestantes)
        val (e2, listo2) = ColaCuentaRegresiva.avanzar(e1)
        assertTrue(listo2)
        assertFalse(e2.activo)
    }

    @Test
    fun conteoRegresivoRespetaReglas() {
        assertTrue(ColaCuentaRegresiva.debeMostrar(false, false, false, false, false, true))
        assertFalse(ColaCuentaRegresiva.debeMostrar(true, false, false, false, false, true))
        assertFalse(ColaCuentaRegresiva.debeMostrar(false, true, false, false, false, true))
        assertFalse(ColaCuentaRegresiva.debeMostrar(false, false, true, false, false, true))
        assertFalse(ColaCuentaRegresiva.debeMostrar(false, false, false, true, false, true))
        assertFalse(ColaCuentaRegresiva.debeMostrar(false, false, false, false, true, true))
    }

    // --- Pieza 10: Resolvedor de links ---
    @Test
    fun extraerUrlLimpiaPuntuacionYRastreo() {
        val url = Enlaces.extraerUrl("Mira esto: https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=abc&utm_source=x).")
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=abc&utm_source=x", url)
        val limpia = Enlaces.limpiarSinAndroid(url!!)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", limpia)
    }

    @Test
    fun reconoceEnlacesCortosYMediosDirectos() {
        assertTrue(Enlaces.esEnlaceCorto("https://bit.ly/3abc123"))
        assertTrue(Enlaces.esUrlParaSop("https://bit.ly/3abc123"))
        assertTrue(Enlaces.esMediaDirecta("https://example.org/peli.mkv?token=1"))
        assertTrue(Enlaces.esAudioDirecto("https://example.org/tema.flac"))
        assertFalse(Enlaces.hostSeguro("127.0.0.1"))
        assertFalse(Enlaces.hostSeguro("localhost"))
        assertFalse(Enlaces.hostSeguro("192.168.1.5"))
    }

    // --- Pieza 14: Desfase local y detección de video local ---
    @Test
    fun desfaseLocalLimitesYCompensacionNegativa() {
        DesfaseLocal.subtituloMs = 9999
        assertEquals(DesfaseLocal.MAX_SUB_MS, DesfaseLocal.subtituloMs)
        DesfaseLocal.subtituloMs = 0
        DesfaseLocal.audioMs = -300
        assertEquals(0, DesfaseLocal.audioDelayPositivoMs())
        assertEquals(300, DesfaseLocal.subtituloDelayEfectivoMs())
        DesfaseLocal.audioMs = 250
        assertEquals(250, DesfaseLocal.audioDelayPositivoMs())
        assertEquals(0, DesfaseLocal.subtituloDelayEfectivoMs())
        DesfaseLocal.audioMs = 0
        assertTrue(DesfaseLocal.esVideoLocal("pelicula.mkv"))
        assertTrue(DesfaseLocal.esVideoLocal("clip.bin", "video/mp4"))
        assertFalse(DesfaseLocal.esVideoLocal("cancion.flac", "audio/flac"))
    }

    // --- Pieza 2: EQ avanzado ---
    @Test
    fun eqAvanzadoCurvaBitrateBypassYReplayGain() {
        assertEquals(0.18, EqAvanzado.realcePorBitrate(96), 0.001)
        assertEquals(0.10, EqAvanzado.realcePorBitrate(192), 0.001)
        assertEquals(0.0, EqAvanzado.realcePorBitrate(320), 0.001)

        EqAvanzado.hiResBypass = true
        assertTrue(EqAvanzado.debeBypassHiRes(true, 24, 96000, true))
        assertFalse(EqAvanzado.debeBypassHiRes(false, 24, 96000, true))
        assertFalse(EqAvanzado.debeBypassHiRes(true, 16, 44100, false))
        EqAvanzado.hiResBypass = false

        val gainAlbum = EqAvanzado.gananciaRgLineal(-6.0, 1.0, -3.0, 1.0, EqAvanzado.RG_ALBUM, 0.0, true, false)
        val gainTrack = EqAvanzado.gananciaRgLineal(-6.0, 1.0, -3.0, 1.0, EqAvanzado.RG_PISTA, 0.0, true, false)
        assertTrue(gainAlbum > gainTrack)

        val curva = EqAvanzado.calcularCurvaRespuesta(
            doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0),
            floatArrayOf(6f, 5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            0.0, 0.0, 120.0, 0.0, 6000.0, 0.5
        )
        assertEquals(96, curva.size)
        assertTrue(curva[5] > curva[80]) // graves mayores que agudos

        assertEquals(0.5f, EqAvanzado.cuantizarVolumen(0.503f, 50), 0.001f)
        val med = EqAvanzado.Medidor8Bandas()
        med.configurar(48000)
        repeat(2048) { i -> med.alimentar(kotlin.math.sin(2.0 * Math.PI * 1000.0 * i / 48000.0) * 0.5) }
        assertNotNull(EqAvanzado.energia8)
        assertTrue(EqAvanzado.energia8.maxOrNull()!! > 0.2f)
    }
}
