package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias JVM (ambas ediciones PRO/AVANZADO) para:
 * - B10: continuación de la cola en TV y modo música sin quedarse parada ni al terminar.
 * - B8: estructura de pista local opcional sin afectar pistas normales de YouTube.
 * - B9: presets disponibles del ecualizador en vivo.
 */
class ColaTvYEqTest {

    @Test
    fun colaTvAvanzaAlSiguienteCuandoNoHayTemporizadorAlTerminar() {
        assertEquals(1, TvReproductorActivity.siguienteIndiceAlTerminar(dormirAlTerminar = false, idx = 0, colaSize = 3))
        assertEquals(2, TvReproductorActivity.siguienteIndiceAlTerminar(dormirAlTerminar = false, idx = 1, colaSize = 3))
        assertEquals(-1, TvReproductorActivity.siguienteIndiceAlTerminar(dormirAlTerminar = false, idx = 2, colaSize = 3))
    }

    @Test
    fun temporizadorAlTerminarDetieneLaColaYNoAutoAvanza() {
        assertEquals(-1, TvReproductorActivity.siguienteIndiceAlTerminar(dormirAlTerminar = true, idx = 0, colaSize = 5))
        assertFalse(TvReproductorActivity.debeAutoAvanzarAlTerminar(dormirAlTerminar = true, esMusica = true, autoplayVideos = true))
    }

    @Test
    fun modoMusicaSigueConRelacionadosAunqueAutoplayVideosEsteApagado() {
        assertTrue(TvReproductorActivity.debeAutoAvanzarAlTerminar(dormirAlTerminar = false, esMusica = true, autoplayVideos = false))
        assertFalse(TvReproductorActivity.debeAutoAvanzarAlTerminar(dormirAlTerminar = false, esMusica = false, autoplayVideos = false))
        assertTrue(TvReproductorActivity.debeAutoAvanzarAlTerminar(dormirAlTerminar = false, esMusica = false, autoplayVideos = true))
    }

    @Test
    fun pistaPorDefectoMantieneUrlLocalNulaYPermiteMusicaLocal() {
        val online = TvFlujo.Pista(id = "dQw4w9WgXcQ", titulo = "Prueba")
        assertNull(online.urlLocal)
        val local = TvFlujo.Pista(id = "http://192.0.2.50:48000/audio/abc", titulo = "Canción local", esMusica = true, urlLocal = "http://192.0.2.50:48000/audio/abc")
        assertEquals("http://192.0.2.50:48000/audio/abc", local.urlLocal)
        assertTrue(local.esMusica)
    }

    @Test
    fun ecualizadorTienePresetsDeDiezBandasValidos() {
        assertTrue(Ecualizador.PRESETS.containsKey("Plano"))
        assertTrue(Ecualizador.PRESETS.containsKey("Bajos"))
        assertTrue(Ecualizador.PRESETS.containsKey("Voces"))
        assertEquals(10, Ecualizador.BANDAS10.size)
        for ((_, bandas) in Ecualizador.PRESETS) {
            assertEquals(10, bandas.size)
        }
    }
}
