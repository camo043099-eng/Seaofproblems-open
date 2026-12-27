package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class FiltrosCorteTest {
    private fun db(tipo: String, frecuencia: Double, sr: Double = 48000.0): Double {
        val co = EqAvanzado.coefBiquad(tipo, 1000.0, 0.0, 0.70710678, sr)
        return EqAvanzado.magnitudBiquadDb(co, frecuencia, sr)
    }

    @Test fun pasoBajoDejaGraves() {
        assertTrue(db("LP", 100.0) > -0.1)
        assertEquals(-3.01, db("LP", 1000.0), 0.02)
        assertTrue(db("LP", 10000.0) < -38.0)
    }

    @Test fun pasoAltoDejaAgudos() {
        assertTrue(db("HP", 100.0) < -38.0)
        assertEquals(-3.01, db("HP", 1000.0), 0.02)
        assertTrue(db("HP", 10000.0) > -0.1)
    }

    @Test fun rechazoSoloEnLaBanda() {
        for (sr in listOf(44100.0, 48000.0, 96000.0)) {
            assertTrue(db("NO", 1000.0, sr) < -80)
            assertTrue(db("NO", 100.0, sr) > -0.2)
            assertTrue(db("NO", 10000.0, sr) > -0.2)
        }
    }

    @Test fun leeFiltrosSinGanancia() {
        val (filtros, _, descartados) = Ecualizador.leerAutoEQ(
            "Filter 1: ON LP Fc 1200 Hz Q 0.71\nFilter 2: ON HP Fc 100 Hz Q 1\nFilter 3: ON NO Fc 60 Hz Q 5"
        )
        assertEquals(0, descartados)
        assertEquals(listOf("LP", "HP", "NO"), filtros.map { it.codigo })
        assertEquals(5.0, filtros.last().q, 0.0)
    }
}
