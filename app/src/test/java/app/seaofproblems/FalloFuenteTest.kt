package app.seaofproblems

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FalloFuenteTest {
    // El constructor público pide el reloj de Android (sin él en el escritorio): se usa el protegido, con marca de tiempo fija
    private class Pe(codigo: Int, causa: Throwable?) : PlaybackException("Source error", causa, codigo, android.os.Bundle.EMPTY, 0L)
    private fun pe(codigo: Int, causa: Throwable? = null): PlaybackException = Pe(codigo, causa)
    // El estado HTTP (403/410 → url caducada) necesita una DataSpec con Uri real: se comprueba en el aparato, no aquí

    @Test fun red() = assertEquals(FalloFuente.RED, FalloFuente.clase(pe(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
    @Test fun redPorCausa() = assertEquals(FalloFuente.RED, FalloFuente.clase(pe(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, java.net.UnknownHostException("x"))))
    @Test fun formato() = assertEquals(FalloFuente.FORMATO, FalloFuente.clase(pe(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)))
    @Test fun codec() = assertEquals(FalloFuente.CODEC, FalloFuente.clase(pe(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)))
    @Test fun sinDatos() = assertEquals(FalloFuente.SIN_DATOS, FalloFuente.clase(pe(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)))
    @Test fun region() = assertEquals(FalloFuente.REGION,
        FalloFuente.clase(org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException("x")))
    @Test fun httpSinEstado() = assertEquals(FalloFuente.FUENTE, FalloFuente.clase(pe(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)))
    @Test fun mensaje() {
        val m = FalloFuente.envolver(pe(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, java.net.SocketTimeoutException("x")), "música", "otra ruta de audio").message!!
        assertTrue(m, m.startsWith("Fallo de fuente · red · ERROR_CODE_IO_UNSPECIFIED · causa SocketTimeoutException"))
        assertTrue(m, m.endsWith("música · otra ruta de audio"))
    }

    @Test fun agrupaAvisosRepetidosConMismaHuellaTipoCodigoCausaYRuta() {
        val m1 = "Fallo de fuente · url caducada · ERROR_CODE_IO_BAD_HTTP_STATUS · http 403 · causa InvalidResponseCodeException · música · sin salida tras agotar rutas"
        val m2 = "Fallo de fuente · url caducada · ERROR_CODE_IO_BAD_HTTP_STATUS · http 403 · causa InvalidResponseCodeException · música · sin salida tras agotar rutas"
        val m3 = "Fallo de fuente · url caducada · ERROR_CODE_IO_BAD_HTTP_STATUS · http 403 · causa InvalidResponseCodeException · música · sin salida tras agotar rutas · agrupados x2"
        val mVideo = "Fallo de fuente · url caducada · ERROR_CODE_IO_BAD_HTTP_STATUS · http 403 · causa InvalidResponseCodeException · video · sin salida tras agotar rutas"
        val r1 = "wv0.a([ficha]:10)\nlinea2\nlinea3"
        val r2 = "wv0.b([ficha]:99)\notra2\notra3"
        assertEquals(FalloFuente.claveGrupo(m1, r1), FalloFuente.claveGrupo(m2, r2))
        assertEquals(FalloFuente.claveGrupo(m1, r1), FalloFuente.claveGrupo(m3, r2))
        org.junit.Assert.assertNotEquals(FalloFuente.claveGrupo(m1, r1), FalloFuente.claveGrupo(mVideo, r1))
    }
}
