package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CelRendimientoTest {

    @Test
    fun ladoDeCalculaLadoCortoEnHorizontalYVertical() {
        assertEquals(1080, CelRendimiento.ladoDe(1920, 1080))
        assertEquals(1080, CelRendimiento.ladoDe(1080, 1920))
        assertEquals(1440, CelRendimiento.ladoDe(2560, 1440))
        assertEquals(1440, CelRendimiento.ladoDe(1440, 2560))
        assertEquals(720, CelRendimiento.ladoDe(0, 720))
    }

    @Test
    fun techoCalidadLimitaA1080SoloCuandoEstaActivo() {
        // Horizontal y Shorts 1080p pasan; 1440p y 2160p quedan fuera en modo rendimiento
        assertTrue(CelRendimiento.cabeEnTecho(true, 1920, 1080))
        assertTrue(CelRendimiento.cabeEnTecho(true, 1080, 1920))
        assertTrue(CelRendimiento.cabeEnTecho(true, 1280, 720))
        assertFalse(CelRendimiento.cabeEnTecho(true, 2560, 1440))
        assertFalse(CelRendimiento.cabeEnTecho(true, 1440, 2560))
        assertFalse(CelRendimiento.cabeEnTecho(true, 3840, 2160))

        // Apagado: todo pasa sin techo
        assertTrue(CelRendimiento.cabeEnTecho(false, 2560, 1440))
        assertTrue(CelRendimiento.cabeEnTecho(false, 3840, 2160))
    }

    @Test
    fun limitarAlturaRespetaRedMovilYNoAlteraCuandoEstaApagado() {
        assertNull(CelRendimiento.limitarAltura(false, null))
        assertEquals(1440, CelRendimiento.limitarAltura(false, 1440))
        assertEquals(360, CelRendimiento.limitarAltura(false, 360))

        assertEquals(1080, CelRendimiento.limitarAltura(true, null))
        assertEquals(1080, CelRendimiento.limitarAltura(true, 0))
        assertEquals(1080, CelRendimiento.limitarAltura(true, 2160))
        assertEquals(720, CelRendimiento.limitarAltura(true, 720))
        assertEquals(360, CelRendimiento.limitarAltura(true, 360))
    }

    @Test
    fun tamanoMaximoVideoAdmiteShorts1080YBloquea1440() {
        assertEquals(Int.MAX_VALUE to Int.MAX_VALUE, CelRendimiento.tamanoMaximoVideo(false, null))
        assertEquals(Int.MAX_VALUE to 720, CelRendimiento.tamanoMaximoVideo(false, 720))

        assertEquals(1920 to 1920, CelRendimiento.tamanoMaximoVideo(true, null))
        assertEquals(1920 to 1920, CelRendimiento.tamanoMaximoVideo(true, 1440))
        assertEquals(1920 to 360, CelRendimiento.tamanoMaximoVideo(true, 360))
    }

    @Test
    fun presupuestoMemoriaYDecodificacionReducida() {
        val maxMem = 512L * 1024 * 1024
        val normal = CelRendimiento.presupuestoCacheBytes(false, maxMem)
        val rend = CelRendimiento.presupuestoCacheBytes(true, maxMem)
        assertTrue(rend < normal)
        assertEquals(32 * 1024 * 1024, rend)
        assertEquals(30L * 1024 * 1024, CelRendimiento.topeAncladasBytes(false))
        assertEquals(12L * 1024 * 1024, CelRendimiento.topeAncladasBytes(true))

        assertEquals(1, CelRendimiento.calcularInSampleSize(false, 1280, 720))
        assertEquals(2, CelRendimiento.calcularInSampleSize(true, 1280, 720))
        assertEquals(1, CelRendimiento.calcularInSampleSize(true, 640, 360))
    }

    @Test
    fun compuertasDeFluidezApaganEfectosSoloEnRendimiento() {
        assertTrue(CelRendimiento.permitirVistaPrevia(false, true))
        assertFalse(CelRendimiento.permitirVistaPrevia(false, false))
        assertFalse(CelRendimiento.permitirVistaPrevia(true, true))

        assertTrue(CelRendimiento.permitirIluminacion(false, true))
        assertFalse(CelRendimiento.permitirIluminacion(true, true))

        assertTrue(CelRendimiento.permitirFondoDifuminado(false))
        assertFalse(CelRendimiento.permitirFondoDifuminado(true))

        assertTrue(CelRendimiento.permitirAnimaciones(false))
        assertFalse(CelRendimiento.permitirAnimaciones(true))
    }
}
