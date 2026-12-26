package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pruebas unitarias para VincularTvActivity (PRO y AVANZADO):
 * validación de códigos manuales y URLs de activación del QR.
 */
class VincularTvUrlTest {

    @Test
    fun codigoManualYUrlDeActivacionSonAceptados() {
        assertEquals(
            "https://yt.be/activate?user_code=ABCD-EFGH",
            VincularTvActivity.extraerUrlActivacionTexto("abcd-efgh")
        )
        assertEquals(
            "https://yt.be/activate?user_code=ABC-DEF-GHI",
            VincularTvActivity.extraerUrlActivacionTexto(" ABC-DEF-GHI ")
        )
        assertEquals(
            "https://yt.be/activate?user_code=XYZ",
            VincularTvActivity.extraerUrlActivacionTexto("http://yt.be/activate?user_code=XYZ")
        )
        assertEquals(
            "https://www.youtube.com/activate?code=123",
            VincularTvActivity.extraerUrlActivacionTexto("https://www.youtube.com/activate?code=123")
        )
        assertEquals(
            "https://tv.youtube.com/activate",
            VincularTvActivity.extraerUrlActivacionTexto("https://tv.youtube.com/activate")
        )
        assertEquals(
            "https://www.google.com/device?user_code=ABCD",
            VincularTvActivity.extraerUrlActivacionTexto("https://www.google.com/device?user_code=ABCD")
        )
    }

    @Test
    fun qrAjenosOInsegurosSonRechazados() {
        assertNull(VincularTvActivity.extraerUrlActivacionTexto(""))
        assertNull(VincularTvActivity.extraerUrlActivacionTexto("https://ejemplo.invalid/activate"))
        assertNull(VincularTvActivity.extraerUrlActivacionTexto("sopavanzado://vincular?c=7K3M-Q9TX"))
        assertNull(VincularTvActivity.extraerUrlActivacionTexto("javascript:alert(1)"))
    }
}
