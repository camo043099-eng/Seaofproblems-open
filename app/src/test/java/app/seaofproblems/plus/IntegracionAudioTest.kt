package app.seaofproblems.plus

import app.seaofproblems.Letras
import org.junit.Assert.*
import org.junit.Test

class IntegracionAudioTest {
    @Test fun barridoSeReubicaAlRetroceder() {
        val reloj = RelojLetra(listOf(1.0 to "Ca", 1.5 to "sa"), 2.0)
        assertEquals(0f, reloj.avance(.75))
        assertEquals(1f, reloj.avance(1.25))
        assertEquals(3f, reloj.avance(1.75))
        assertEquals(4f, reloj.avance(2.1))
        assertEquals(2f, reloj.avance(1.5))
    }

    @Test fun noExtiendeUnaSilabaSobreUnInterludio() {
        val reloj = RelojLetra(listOf(1.0 to "Ca", 1.5 to "sa"), 18.0)
        assertEquals(4f, reloj.avance(4.0))
        assertFalse(RelojLetra(listOf(2.0 to "A", 1.0 to "B"), 4.0).ordenado)
    }

    @Test fun alternativaConPerdida() {
        assertEquals("AAC · 44,1 kHz · 256 kbps", calidadEntrada("audio/mp4a-latm", 44100, 256000))
    }

    @Test fun sinFormatoNoInventaCalidad() {
        assertEquals("Calidad por comprobar", calidadEntrada(null, -1, -1))
        assertEquals("PCM · 96 kHz", calidadEntrada("audio/raw", 96000, -1))
        assertEquals("FLAC · 48 kHz", calidadEntrada("audio/flac", 48000, -1))
    }

    @Test fun marcasInternasConservanSilabasYEspacios() {
        val linea = Letras.parsearLRC("[00:04.00]Ca<00:04.30>sa<00:04.60> <00:04.80>azul").single()
        assertEquals("Casa azul", linea.txt)
        assertEquals(listOf(4.0, 4.3, 4.8), linea.palabras.map { it.first })
    }

    @Test fun sinMarcasNoInventaSilabas() {
        assertTrue(Letras.parsearLRC("[00:02.00]Prueba de texto").single().palabras.isEmpty())
    }
}
