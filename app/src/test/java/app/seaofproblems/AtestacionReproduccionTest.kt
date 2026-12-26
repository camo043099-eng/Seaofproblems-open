package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class AtestacionReproduccionTest {
    @Test fun cpnTieneLongitudYCaracteresValidos() {
        val cpn = AtestacionReproduccion.generarCpn()
        assertEquals(16, cpn.length)
        assertTrue(Regex("[A-Za-z0-9_-]{16}").matches(cpn))
    }

    @Test fun construyeRespuestaAtrConC() {
        val ch = "a=6&b=xyz&c=1798068365&d=1&c1a=1"
        val out = AtestacionReproduccion.construirRespuestaAtr(ch, "abc+123")
        assertTrue(out.startsWith(ch))
        assertTrue(out.contains("&r1a=abc%2B123&r1d=5&r6a=1798068365&r6b=1798068365"))
    }
}
