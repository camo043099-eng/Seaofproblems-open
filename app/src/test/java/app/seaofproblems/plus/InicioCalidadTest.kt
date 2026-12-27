package app.seaofproblems.plus

import org.junit.Assert.*
import org.junit.Test

class InicioCalidadTest {
    @Test fun nuncaReemplazaLaPistaEnCurso() {
        for (ms in listOf(1L, 59000L, 62000L, 180000L)) {
            assertFalse(MejoraCalidad.permiteInicio(ms, 100, true, true))
        }
    }
    @Test fun soloDesdeCeroYConFuenteVigente() {
        assertTrue(MejoraCalidad.permiteInicio(0, 100, true, true))
        assertFalse(MejoraCalidad.permiteInicio(0, 100, true, false))
        assertFalse(MejoraCalidad.permiteInicio(0, 100, false, true))
        assertFalse(MejoraCalidad.permiteInicio(0, 900001, true, true))
        assertFalse(MejoraCalidad.permiteInicio(0, -1, true, true))
    }
}
