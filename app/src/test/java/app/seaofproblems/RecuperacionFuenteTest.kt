package app.seaofproblems

import app.seaofproblems.RecuperacionFuente.EstadoSimulado
import app.seaofproblems.RecuperacionFuente.Paso403
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecuperacionFuenteTest {

    @Test
    fun musica403RefrescaYReanudaMismaPosicionYColaSinError() {
        val estado = EstadoSimulado(
            esMusica = true,
            hayRed = true,
            posicionMs = 123_456L,
            cola = mutableListOf("pista-1", "pista-2", "pista-3"),
            colaIdx = 1,
            velocidad = 1.25f,
            letraActiva = true,
            tieneOtraRutaMusica = true,
            tieneEnAlmacen = true
        )
        val res = RecuperacionFuente.simularRecuperacion(
            estado = estado,
            refrescarSalva = { intento -> intento == 1 }
        )
        assertTrue(res.recuperado)
        assertEquals(0, res.erroresReportados)
        assertEquals(listOf(Paso403.REFRESCAR_URL), res.pasos)
        assertEquals(123_456L, estado.posicionMs)
        assertEquals(1, estado.colaIdx)
        assertEquals(listOf("pista-1", "pista-2", "pista-3"), estado.cola)
        assertEquals(1.25f, estado.velocidad)
        assertTrue(estado.letraActiva)
    }

    @Test
    fun video403AgotaFrescaYBajaCalidadEnSilencioRespetandoTecho1080p() {
        val estado = EstadoSimulado(
            esMusica = false,
            hayRed = true,
            posicionMs = 95_000L,
            cola = mutableListOf("v1", "v2"),
            colaIdx = 0,
            subtitulo = "es",
            velocidad = 1.5f,
            alturaVideo = 1080,
            techoVideo = 1080
        )
        val res = RecuperacionFuente.simularRecuperacion(
            estado = estado,
            refrescarSalva = { false },
            bajarCalidadSalva = { nuevaAltura -> nuevaAltura == 720 }
        )
        assertTrue(res.recuperado)
        assertEquals(0, res.erroresReportados)
        assertEquals(
            listOf(Paso403.REFRESCAR_URL, Paso403.REFRESCAR_URL, Paso403.BAJAR_CALIDAD_SILENCIOSA),
            res.pasos
        )
        assertEquals(720, estado.alturaVideo)
        assertEquals(95_000L, estado.posicionMs)
        assertEquals("es", estado.subtitulo)
        assertEquals(1.5f, estado.velocidad)
        assertEquals(1080, RecuperacionFuente.siguienteAlturaSilenciosa(2160, 1080))
    }

    @Test
    fun musica403PasaAOtraRutaYAlmacenSiFrescaFallaSinEmitirError() {
        val estado = EstadoSimulado(
            esMusica = true,
            hayRed = true,
            posicionMs = 45_000L,
            tieneOtraRutaMusica = true,
            tieneEnAlmacen = true
        )
        val res = RecuperacionFuente.simularRecuperacion(
            estado = estado,
            refrescarSalva = { false },
            otraRutaMusicaSalva = { false },
            almacenSalva = { true }
        )
        assertTrue(res.recuperado)
        assertEquals(0, res.erroresReportados)
        assertEquals(
            listOf(Paso403.REFRESCAR_URL, Paso403.REFRESCAR_URL, Paso403.OTRA_RUTA_MUSICA, Paso403.ALMACEN_MUSICA),
            res.pasos
        )
    }

    @Test
    fun sinRedReportaRedYNoPideUrlFrescaNiDiceUrlCaducada() {
        val estado = EstadoSimulado(esMusica = false, hayRed = false)
        val res = RecuperacionFuente.simularRecuperacion(
            estado = estado,
            refrescarSalva = { true }
        )
        assertFalse(res.recuperado)
        assertEquals(1, res.erroresReportados)
        assertEquals(FalloFuente.RED, res.motivoFinal)
        assertEquals(listOf(Paso403.SIN_RED_ERROR), res.pasos)
    }

    @Test
    fun falloTotalAcotaReintentosYEmiteUnSoloAvisoHonesto() {
        val estado = EstadoSimulado(
            esMusica = false,
            hayRed = true,
            alturaVideo = 480,
            techoVideo = 1080,
            tieneHls = true,
            dashPropio = true
        )
        val res = RecuperacionFuente.simularRecuperacion(
            estado = estado,
            refrescarSalva = { false }
        )
        assertFalse(res.recuperado)
        assertEquals(1, res.erroresReportados)
        assertEquals(FalloFuente.URL_CADUCADA, res.motivoFinal)
        assertEquals(2, res.pasos.count { it == Paso403.REFRESCAR_URL })
        assertEquals(Paso403.SIN_SALIDA, res.pasos.last())
    }
}
