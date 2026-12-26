package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class CalidadInicialTest {
    @Test fun automaticaConservaAdaptacionInclusoConTope() {
        assertNull(CalidadInicial.objetivo(0,null,360))
        assertFalse(CalidadInicial.priorizarDash(null,listOf(360),listOf(1080)))
    }
    @Test fun exactaAntesQueInferior() {
        assertEquals(1440,CalidadInicial.altura(1440,listOf(360,2160,1440,1080)))
        assertTrue(CalidadInicial.priorizarDash(1440,listOf(720,1080),listOf(360,1440)))
    }
    @Test fun empateMantieneRuta() {
        assertFalse(CalidadInicial.priorizarDash(1080,listOf(1080),listOf(1080,2160)))
    }
    @Test fun sinExactaMejorInferior() {
        assertEquals(720,CalidadInicial.altura(1080,listOf(0,1440,360,720)))
        assertFalse(CalidadInicial.priorizarDash(1080,listOf(720),listOf(360,1440)))
    }
    @Test fun sinInferiores() {
        assertEquals(360,CalidadInicial.altura(240,listOf(1080,360)))
        assertNull(CalidadInicial.altura(720,listOf(0)))
    }
    @Test fun bajadaTemporalNoCambiaSiguienteVideo() {
        assertEquals(480,CalidadInicial.objetivo(1440,480,null))
        assertEquals(1440,CalidadInicial.objetivo(1440,null,null))
        assertEquals(1080,CalidadInicial.objetivo(1440,null,1080))
    }
}
