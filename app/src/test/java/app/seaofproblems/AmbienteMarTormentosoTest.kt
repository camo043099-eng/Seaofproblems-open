package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AmbienteMarTormentosoTest {

    @Test fun soloSeActivaEnAvanzadoYEnPausaSinPanel() {
        assertFalse(AmbienteMarTormentoso.debeActivar(esAvanzado = false, sonando = true, listo = true, playWhenReady = false, panelVisible = false))
        assertFalse(AmbienteMarTormentoso.debeActivar(esAvanzado = true, sonando = false, listo = true, playWhenReady = false, panelVisible = false))
        assertFalse(AmbienteMarTormentoso.debeActivar(esAvanzado = true, sonando = true, listo = false, playWhenReady = false, panelVisible = false))
        assertFalse(AmbienteMarTormentoso.debeActivar(esAvanzado = true, sonando = true, listo = true, playWhenReady = true, panelVisible = false))
        assertFalse(AmbienteMarTormentoso.debeActivar(esAvanzado = true, sonando = true, listo = true, playWhenReady = false, panelVisible = true))
        assertTrue(AmbienteMarTormentoso.debeActivar(esAvanzado = true, sonando = true, listo = true, playWhenReady = false, panelVisible = false))
    }

    @Test fun relojSeDesplazaSuavementeSinSalirDeZonaSegura() {
        val ancho = 1920f
        val alto = 1080f
        val rw = 180f
        val rh = 70f
        val margen = 96f
        val puntos = (0L..120_000L step 10_000L).map { t ->
            AmbienteMarTormentoso.posicionReloj(t, ancho, alto, rw, rh, margen)
        }
        for ((x, y) in puntos) {
            assertTrue("x=$x fuera de margen", x >= margen && x <= ancho - rw - margen)
            assertTrue("y=$y fuera de cielo seguro", y >= margen && y <= alto * 0.56f - rh)
        }
        assertNotEquals(puntos.first(), puntos[3])
        assertNotEquals(puntos[3], puntos[6])
    }

    @Test fun formateaHoraEn24HorasY12Horas() {
        val t = 1_700_000_000_000L
        val h24 = AmbienteMarTormentoso.formatearHora(t, es24Horas = true, locale = Locale.US)
        val h12 = AmbienteMarTormentoso.formatearHora(t, es24Horas = false, locale = Locale.US)
        assertTrue(h24.matches(Regex("\\d{2}:\\d{2}")))
        assertTrue(h12.contains(":"))
        assertEquals(5, h24.length)
    }

    @Test fun musicaEnSegundoPlanoTvSoloEnAvanzadoTvYMusicaReproduciendo() {
        assertTrue(TvReproductorActivity.debeSeguirMusicaEnFondo(esAvanzado = true, esTv = true, esMusica = true, esShort = false, playWhenReady = true))
        assertFalse(TvReproductorActivity.debeSeguirMusicaEnFondo(esAvanzado = false, esTv = true, esMusica = true, esShort = false, playWhenReady = true))
        assertFalse(TvReproductorActivity.debeSeguirMusicaEnFondo(esAvanzado = true, esTv = false, esMusica = true, esShort = false, playWhenReady = true))
        assertFalse(TvReproductorActivity.debeSeguirMusicaEnFondo(esAvanzado = true, esTv = true, esMusica = false, esShort = false, playWhenReady = true))
        assertFalse(TvReproductorActivity.debeSeguirMusicaEnFondo(esAvanzado = true, esTv = true, esMusica = true, esShort = true, playWhenReady = true))
        assertFalse(TvReproductorActivity.debeSeguirMusicaEnFondo(esAvanzado = true, esTv = true, esMusica = true, esShort = false, playWhenReady = false))
    }
}
