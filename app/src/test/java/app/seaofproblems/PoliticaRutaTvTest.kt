package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class PoliticaRutaTvTest {
    @Test fun soloVideoGrabado() {
        for (i in 0..15) assertEquals(i == 0, PoliticaRutaTv.usar(i and 1 != 0, i and 2 != 0, i and 4 != 0, i and 8 != 0))
    }
    @Test fun respetaDecodificador() {
        assertFalse(PoliticaRutaTv.alturaAdmitida(0, null))
        assertTrue(PoliticaRutaTv.alturaAdmitida(2160, null))
        assertTrue(PoliticaRutaTv.alturaAdmitida(720, 720))
        assertFalse(PoliticaRutaTv.alturaAdmitida(1080, 720))
    }
    @Test fun prefiereAacEnRealmePeroNoImponeTechoEnOtros() {
        val r = RespaldoAudio()
        val pistas = listOf("opus", "aac")
        assertEquals(listOf("aac"), r.candidatos("rmx3231", pistas) { it == "aac" })
        assertSame(pistas, r.candidatos("POCO", pistas) { it == "aac" })
        assertSame(pistas, r.candidatos("RMX3231", pistas) { false })
    }
    @Test fun noRepiteOpusNiPierdeElOrdenDeLasFuentes() {
        val r = RespaldoAudio()
        assertTrue(r.iniciar())
        assertFalse(r.iniciar())
        assertTrue(r.candidatos("RMX3231", listOf("opus")) { false }.isEmpty())
        assertEquals(listOf("aac", "mp3"), r.candidatos("otro", listOf("opus", "aac", "mp3")) { it != "opus" })
        r.nuevaApertura()
        assertTrue(r.iniciar())
    }
    @Test fun aprendizajeDesfaseFuenteEsSuaveYAcotado() {
        assertEquals(1.0, DesfaseLocal.aprenderDesfaseFuente(0.0, 1.0), 0.001)
        assertEquals(1.0, DesfaseLocal.aprenderDesfaseFuente(1.0, 1.0), 0.001)
        val mix = DesfaseLocal.aprenderDesfaseFuente(0.5, 2.0)
        assertTrue(mix in 0.9..1.2)
        assertEquals(2.5, DesfaseLocal.aprenderDesfaseFuente(0.0, 9.0), 0.001)
        assertEquals(-2.5, DesfaseLocal.aprenderDesfaseFuente(0.0, -9.0), 0.001)
    }
    @Test fun analizadorWavNoAfirmaOrigenConfirmado() {
        val bytes = ByteArray(44)
        "RIFF".toByteArray().copyInto(bytes, 0)
        "WAVE".toByteArray().copyInto(bytes, 8)
        "fmt ".toByteArray().copyInto(bytes, 12)
        bytes[16] = 16 // tamaño fmt
        bytes[20] = 1  // PCM
        bytes[22] = 2  // estéreo
        bytes[24] = 0x00; bytes[25] = 0x77; bytes[26] = 0x01; bytes[27] = 0x00 // 96000 Hz
        bytes[34] = 24 // 24 bits
        "data".toByteArray().copyInto(bytes, 36)
        val res = app.seaofproblems.plus.AnalizadorFlacLab.analizar(bytes.inputStream(), "prueba.wav", 44L)
        assertTrue(res.veredicto.detalleAviso.contains("No se confirma el origen", ignoreCase = true))
        assertFalse(res.veredicto.tituloAviso.contains("Hi-Res"))
    }
}
