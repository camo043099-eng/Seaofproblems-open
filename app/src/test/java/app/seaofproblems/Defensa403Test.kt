package app.seaofproblems

import app.seaofproblems.RecuperacionFuente.EstadoSimulado
import app.seaofproblems.RecuperacionFuente.Paso403
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Defensa403Test {

    @Test
    fun simulado403YLuegoSuenaRecuperaEnMismaPosicion() {
        val estado = EstadoSimulado(
            esMusica = false,
            hayRed = true,
            posicionMs = 61_000L,
            alturaVideo = 1080,
            techoVideo = 1080
        )
        val res = RecuperacionFuente.simularRecuperacion(
            estado = estado,
            refrescarSalva = { intento -> intento == 2 } // falla 1er intento, suena en el 2do
        )
        assertTrue(res.recuperado)
        assertEquals(0, res.erroresReportados)
        assertEquals(listOf(Paso403.REFRESCAR_URL, Paso403.REFRESCAR_URL), res.pasos)
        assertEquals(61_000L, estado.posicionMs)
    }

    @Test
    fun simuladoSiempre403AgotaMax2ReintentosYEntregaMensajeClaroEnEspanol() {
        val estado = EstadoSimulado(
            esMusica = true,
            hayRed = true,
            posicionMs = 60_500L,
            tieneOtraRutaMusica = false,
            tieneEnAlmacen = false
        )
        val res = RecuperacionFuente.simularRecuperacion(
            estado = estado,
            refrescarSalva = { false }
        )
        assertFalse(res.recuperado)
        assertEquals(1, res.erroresReportados)
        assertEquals(
            listOf(Paso403.REFRESCAR_URL, Paso403.REFRESCAR_URL, Paso403.SIN_SALIDA),
            res.pasos
        )
        val msg = RecuperacionFuente.mensajeErrorFinal("WebView no disponible", 2)
        assertTrue(msg.contains("2 reintentos"))
        assertTrue(msg.contains("WebView no disponible"))
        assertFalse(msg.contains("conexión", ignoreCase = true))
    }

    @Test
    fun busquedaMusicaReintentaAnte403YNoReintentaOtrosErrores() {
        var intentos = 0
        val res = RecuperacionFuente.ejecutarBusquedaConReintento(
            permitirReintento = true,
            esperar = {}
        ) {
            intentos++
            if (intentos < 3) throw RuntimeException("HTTP 403 Forbidden")
            listOf("cancion1")
        }
        assertEquals(listOf("cancion1"), res)
        assertEquals(3, intentos)

        // Error que NO es rechazo: no debe reintentar
        var intentosNo403 = 0
        try {
            RecuperacionFuente.ejecutarBusquedaConReintento<String>(
                permitirReintento = true,
                esperar = {}
            ) {
                intentosNo403++
                throw IllegalArgumentException("Consulta vacía")
            }
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(1, intentosNo403)
    }
}
