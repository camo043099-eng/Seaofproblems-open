package app.seaofproblems

import app.seaofproblems.plus.FuentesInternas
import app.seaofproblems.plus.MejoraCalidad
import app.seaofproblems.plus.VerificadorFlujo
import org.junit.Assert.*
import org.junit.Test

class MejoraCalidadTest {

    private fun flacMinimo(sampleRate: Int = 44100, channels: Int = 2, bits: Int = 16, totalSamples: Long = 44100L * 180L): ByteArray {
        val out = ByteArray(4 + 4 + 34 + 8)
        "fLaC".toByteArray().copyInto(out, 0)
        out[4] = 0x80.toByte() // last=1, tipo=0 (STREAMINFO)
        out[5] = 0; out[6] = 0; out[7] = 34
        val s = 8
        out[s + 10] = ((sampleRate ushr 12) and 0xFF).toByte()
        out[s + 11] = ((sampleRate ushr 4) and 0xFF).toByte()
        val chBits = ((channels - 1) and 0x07) shl 1
        val bps = bits - 1
        out[s + 12] = (((sampleRate and 0x0F) shl 4) or chBits or ((bps ushr 4) and 0x01)).toByte()
        out[s + 13] = (((bps and 0x0F) shl 4) or ((totalSamples ushr 32) and 0x0F).toInt()).toByte()
        out[s + 14] = ((totalSamples ushr 24) and 0xFF).toByte()
        out[s + 15] = ((totalSamples ushr 16) and 0xFF).toByte()
        out[s + 16] = ((totalSamples ushr 8) and 0xFF).toByte()
        out[s + 17] = (totalSamples and 0xFF).toByte()
        // Frame sync válido FLAC (0xFF 0xF8) + bloque/tasa/canales válidos
        out[42] = 0xFF.toByte()
        out[43] = 0xF8.toByte()
        out[44] = 0x99.toByte() // blockCode=9, rateCode=9
        out[45] = 0x10.toByte() // stereo
        return out
    }

    @Test fun verificadorAceptaFlacRealYRechazaHtml() {
        val flac = flacMinimo(sampleRate = 44100, channels = 2, bits = 16, totalSamples = 44100L * 180L)
        val ok = VerificadorFlujo.validarBytes(
            flac, 20_000_000L, "https://archive.org/download/demo/song.flac",
            "internet_archive", "Internet Archive", "song.flac", "audio/flac", duracionEsperadaSeg = 180L
        )
        assertNotNull(ok)
        assertTrue(ok!!.esFlacReal)
        assertEquals("FLAC", ok.codec)
        assertEquals(16, ok.bitsPorMuestra)
        assertEquals(44100, ok.frecuenciaHz)

        // Duración muy distinta se rechaza (canción equivocada o recorte).
        val malDur = VerificadorFlujo.validarBytes(
            flac, 20_000_000L, "https://archive.org/download/demo/song.flac",
            "internet_archive", "Internet Archive", "song.flac", "audio/flac", duracionEsperadaSeg = 240L
        )
        assertNull(malDur)

        // HTML disfrazado de .flac se rechaza siempre.
        val html = "<!DOCTYPE html><html><body>404</body></html>".toByteArray()
        assertNull(
            VerificadorFlujo.validarBytes(
                html, html.size.toLong(), "https://example.com/fake.flac",
                "ext", "Ext", "fake.flac", "audio/flac", duracionEsperadaSeg = 180L
            )
        )
    }

    @Test fun coincidenciaEstrictaPista() {
        assertTrue(FuentesInternas.coincidePista("Everlong", "Foo Fighters", 250L, "Everlong", "Foo Fighters", 251L))
        assertTrue(FuentesInternas.coincidePista("Everlong (Official Video)", "Foo Fighters - Topic", 250L, "Everlong", "Foo Fighters", 248L))
        assertFalse(FuentesInternas.coincidePista("Everlong", "Foo Fighters", 250L, "My Hero", "Foo Fighters", 250L))
        assertFalse(FuentesInternas.coincidePista("Everlong", "Foo Fighters", 250L, "Everlong", "Otro Artista", 250L))
        assertFalse(FuentesInternas.coincidePista("Everlong", "Foo Fighters", 250L, "Everlong", "Foo Fighters", 310L))
    }

    @Test fun cuarentenaExponencialYTecho() {
        val base = 1_000_000L
        assertEquals(0L, FuentesInternas.calcularCuarentenaMs(1, base))
        assertEquals(0L, FuentesInternas.calcularCuarentenaMs(2, base))
        assertEquals(base + 5 * 60_000L, FuentesInternas.calcularCuarentenaMs(3, base))
        assertEquals(base + 10 * 60_000L, FuentesInternas.calcularCuarentenaMs(4, base))
        assertEquals(base + 20 * 60_000L, FuentesInternas.calcularCuarentenaMs(5, base))
        assertEquals(base + 30 * 60_000L, FuentesInternas.calcularCuarentenaMs(6, base))
        assertEquals(base + 30 * 60_000L, FuentesInternas.calcularCuarentenaMs(10, base))
    }

    @Test fun reglasDeMejoraSeguras() {
        assertTrue(MejoraCalidad.yaEsSinPerdida("audio/flac"))
        assertTrue(MejoraCalidad.yaEsSinPerdida("audio/wav"))
        assertFalse(MejoraCalidad.yaEsSinPerdida("audio/opus"))

        assertTrue(MejoraCalidad.debeBuscar("https://youtube.com/watch?v=abc", true, false, "audio/opus", false, false, false, false, false).first)
        assertFalse(MejoraCalidad.debeBuscar("https://youtube.com/watch?v=abc", false, false, "audio/opus", false, false, false, false, false).first)
        assertFalse(MejoraCalidad.debeBuscar("https://youtube.com/watch?v=abc", true, false, "audio/flac", false, false, false, false, false).first)
        assertFalse(MejoraCalidad.debeBuscar("https://youtube.com/watch?v=abc", true, false, "audio/opus", false, true, false, false, false).first)
        assertFalse(MejoraCalidad.debeBuscar("https://youtube.com/watch?v=abc", true, false, "audio/opus", false, false, false, true, false).first)
        assertTrue(MejoraCalidad.debeBuscar("https://youtube.com/watch?v=abc", true, false, "audio/opus", false, false, false, true, true).first)
    }

    @Test fun sieteFuentesExperimentoConectadas() {
        val activas = app.seaofproblems.plus.FuentesExperimento.activas
        assertEquals(7, activas.size)
        assertEquals(7, app.seaofproblems.plus.FuentesCalidad.ordenInterno.size)
        for (id in activas) {
            assertTrue(FuentesInternas.activaEnExperimento(id))
            assertNotNull("Falta mapeo para $id", FuentesInternas.fuenteCalidadDe(id))
        }
        val flacOk = app.seaofproblems.plus.CandidatoCalidad(
            app.seaofproblems.plus.FuenteCalidad.INTERNET_ARCHIVE,
            "https://archive.org/download/demo/song.flac",
            "flac", 16, 44100
        )
        assertTrue(app.seaofproblems.plus.FuentesCalidad.esFlacVerificado(flacOk))
        assertFalse(app.seaofproblems.plus.FuentesCalidad.esFlacVerificado(flacOk.copy(urlHttps = "http://archive.org/a.flac")))
        assertFalse(app.seaofproblems.plus.FuentesCalidad.esFlacVerificado(flacOk.copy(bits = 8)))
    }
}
