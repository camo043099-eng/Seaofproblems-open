package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parte 38: enlaces, normalización de títulos y reglas de emparejamiento (sin red). */
class SpotifyTest {
    @Test fun enlacesYUris() {
        assertEquals("track" to "4cOdK2wGLETKBW3PvgPWqT", Spotify.parse("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc"))
        assertEquals("album" to "6eUW0wxWtzkFdaEFsTJto6", Spotify.parse("https://open.spotify.com/intl-es/album/6eUW0wxWtzkFdaEFsTJto6"))
        assertEquals("playlist" to "37i9dQZF1DXcBWIGoYBM5M", Spotify.parse("mira esto https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals("artist" to "0gxyHStUsqpMadRV0Di1Qt", Spotify.parse("spotify:artist:0gxyHStUsqpMadRV0Di1Qt"))
        assertNull(Spotify.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(Spotify.parse("https://open.spotify.com/show/abcdefghijk"))
    }

    @Test fun normalizacion() {
        assertEquals("acdc", Spotify.normalizar("AC/DC"))
        assertEquals(Spotify.normalizar("ACDC"), Spotify.normalizar("AC/DC"))
        assertEquals("never gonna give you up", Spotify.normalizar("Never Gonna Give You Up - 2022 Remaster"))
        assertEquals("never gonna give you up", Spotify.normalizar("Never Gonna Give You Up (Official Video)"))
        assertEquals("never gonna give you up", Spotify.normalizar("Never Gonna Give You Up (Remastered 2015)"))
        assertEquals("bohemian rhapsody", Spotify.normalizar("Bohemian Rhapsody - Live at Wembley"))
        assertEquals("la camisa negra", Spotify.normalizar("La Camisa Negra (feat. Alguien)"))
        assertEquals("cancion", Spotify.normalizar("Canción"))
    }

    @Test fun duracion() {
        assertTrue(Spotify.duracionAceptable(213_000, 220))      // 7 s
        assertTrue(Spotify.duracionAceptable(600_000, 680))      // 80 s pero 13 %
        assertFalse(Spotify.duracionAceptable(213_000, 260))     // 47 s y 22 %
        assertFalse(Spotify.duracionAceptable(0, 200))
    }

    private val rick = Spotify.Pista("1", "Never Gonna Give You Up - 2022 Remaster", "Rick Astley", 213_560, null)

    @Test fun eligeLaVersionDeEstudio() {
        val c = listOf(
            Spotify.Candidato("u/live", "Rick Astley - Never Gonna Give You Up (Live)", "Rick Astley", 215),
            Spotify.Candidato("u/est", "Rick Astley - Never Gonna Give You Up (Official Video)", "Rick Astley", 213),
            Spotify.Candidato("u/otro", "Otra canción distinta", "Alguien", 213)
        )
        val (ok, _) = Spotify.elegir(rick, c)
        assertEquals("u/est", ok?.candidato?.url)
    }

    @Test fun duracionFueraNoEmpareja_yHayRespaldo() {
        val c = listOf(Spotify.Candidato("u/largo", "Rick Astley - Never Gonna Give You Up", "Rick Astley", 600))
        val (ok, primero) = Spotify.elegir(rick, c)
        assertNull(ok)
        assertEquals("u/largo", primero?.url)
    }

    @Test fun artistaConBarraEmparejaSinBarra() {
        val p = Spotify.Pista("2", "Back In Black", "AC/DC", 255_000, null)
        val (ok, _) = Spotify.elegir(p, listOf(Spotify.Candidato("u/1", "ACDC - Back In Black", "ACDC", 255)))
        assertEquals("u/1", ok?.candidato?.url)
    }
}
