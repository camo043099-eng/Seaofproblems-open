package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class ReconocedorTest {
    private val angels = """{"matches":[{"id":"1","offset":10.2}],"track":{"title":"Angels","subtitle":"Within Temptation","isrc":"DEC760400309",
        "images":{"coverart":"https://x/c.jpg","coverarthq":"https://x/hq.jpg"},
        "sections":[{"type":"SONG","metadata":[{"title":"Album","text":"The Silent Force"},{"title":"Released","text":"2004"}]},{"type":"LYRICS"}]}}"""
    private fun ruido(semilla: Long) = java.util.Random(semilla).let { r -> ShortArray(16000 * 6) { (r.nextGaussian() * 3000).toInt().toShort() } }

    @Test fun leeLaRespuestaDeAngels() {
        val r = Reconocedor.interpretar(angels) as Reconocedor.Resultado.Coincidencia
        assertEquals("Angels", r.titulo); assertEquals("Within Temptation", r.artista)
        assertEquals("The Silent Force", r.album); assertEquals("2004", r.anio)
        assertEquals("DEC760400309", r.isrc); assertEquals("https://x/hq.jpg", r.portada)
    }
    @Test fun sinPistaEsSinCoincidencia() { assertTrue(Reconocedor.interpretar("""{"matches":[]}""") is Reconocedor.Resultado.SinCoincidencia) }
    @Test fun basuraNoSeLee() { assertNull(Reconocedor.interpretar("<html>")) }

    @Test fun esperaAlMenos1200msEntreEnvios() {
        var t = 1_000_000L; val envios = ArrayList<Long>()
        Reconocedor.reconocer(ruido(11), { t }, { t += it }, { _, _ -> envios.add(t); 500 to "" })
        assertEquals(3, envios.size)
        assertTrue(envios.zipWithNext().all { (a, b) -> b - a >= Reconocedor.ESPERA_MIN_MS })
    }

    @Test fun tresIntentosYSeRinde() {
        var n = 0; var t = 2_000_000L
        val r = Reconocedor.reconocer(ruido(12), { t }, { t += it }, { _, _ -> n++; 500 to "" })
        assertEquals(Reconocedor.MAX_INTENTOS, n); assertTrue(r is Reconocedor.Resultado.ServicioNoDisponible)
    }
    @Test fun demasiadosIntentos() {
        var t = 3_000_000L
        assertTrue(Reconocedor.reconocer(ruido(13), { t }, { t += it }, { _, _ -> 429 to "" }) is Reconocedor.Resultado.DemasiadosIntentos)
    }
    @Test fun cacheEvitaRepetirEnvio() {
        var n = 0; var t = 4_000_000L; val a = ruido(14)
        val tr = Reconocedor.Transporte { _, _ -> n++; 200 to angels }
        Reconocedor.reconocer(a, { t }, { t += it }, tr); Reconocedor.reconocer(a.copyOf(), { t + 1000 }, { t += it }, tr)
        assertEquals(1, n)
    }
    @Test fun cacheCaducaAlos5Minutos() {
        var n = 0; var t = 5_000_000L; val a = ruido(15)
        val tr = Reconocedor.Transporte { _, _ -> n++; 200 to angels }
        Reconocedor.reconocer(a, { t }, { t += it }, tr); t += 5 * 60_000 + 1
        Reconocedor.reconocer(a, { t }, { t += it }, tr)
        assertEquals(2, n)
    }
    @Test fun errorDeRedNoCierra() {
        var t = 6_000_000L
        assertTrue(Reconocedor.reconocer(ruido(16), { t }, { t += it }, { _, _ -> throw java.io.IOException() }) is Reconocedor.Resultado.ServicioNoDisponible)
    }
}
