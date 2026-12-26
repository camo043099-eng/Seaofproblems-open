package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletaArteTest {
    @Test fun ignoraTransparenciaYEscalaDeGrises() {
        assertNull(PaletaArte.dominante(intArrayOf(0x00FF0000, -1, 0xFF777777.toInt())))
        assertNull(PaletaArte.dominante(intArrayOf()))
    }
    @Test fun elColorDominanteNoEsElReflejoMasVivo() {
        val azul = 0xFF2448AA.toInt()
        assertEquals(azul, PaletaArte.dominante(intArrayOf(azul, azul, 0xFFFF0000.toInt(), azul)))
    }
    @Test fun coloresExtremosConservanLecturaSobreFondoYBoton() {
        for (canal in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            val c = (255 shl 24) or (canal shl 16) or (g shl 8) or b
            for (base in listOf(0xFFF2F6FC.toInt(), -1, 0xFF101930.toInt())) {
                val fondo = PaletaArte.mezclar(base, c, 17)
                val tinta = PaletaArte.acento(c, fondo)
                assertTrue(PaletaArte.contraste(tinta, fondo) >= 4.5)
                assertTrue(PaletaArte.contraste(tinta, base) >= 4.5)
                assertTrue(PaletaArte.contraste(tinta, PaletaArte.tinta(tinta)) >= 4.5)
            }
        }
    }
    @Test fun textoSecundarioSobreTodasLasSeccionesClaras() {
        for (fondo in listOf(0xFFF4F9FF, 0xFFEBF2FF, 0xFFDBF5F0, 0xFFE6EAFE, 0xFFFFE7DB, 0xFFFFFFFF)) {
            assertTrue(PaletaArte.contraste(0xFF465F7C.toInt(), fondo.toInt()) >= 4.5)
        }
    }
}
