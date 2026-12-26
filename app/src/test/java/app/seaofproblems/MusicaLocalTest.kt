package app.seaofproblems

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicaLocalTest {
    @Test fun carpetaContieneSusSubcarpetas() {
        assertTrue(MusicaLocal.contiene("primary:Music", "primary:Music"))
        assertTrue(MusicaLocal.contiene("primary:Music", "primary:Music/Telegram"))
        assertTrue(MusicaLocal.contiene("primary:Music", "primary:Music/Telegram/Rock"))
    }

    @Test fun nombreParecidoNoEsSubcarpeta() {
        assertFalse(MusicaLocal.contiene("primary:Music", "primary:Musica"))
        assertFalse(MusicaLocal.contiene("primary:Music/Telegram", "primary:Music"))
        assertFalse(MusicaLocal.contiene("primary:Music", "1A2B-3C4D:Music"))
    }

    @Test fun raizDeUnaUnidadContieneTodo() {
        assertTrue(MusicaLocal.contiene("1A2B-3C4D:", "1A2B-3C4D:Music/Rock"))
        assertFalse(MusicaLocal.contiene("1A2B-3C4D:", "primary:Music"))
    }
}

class MusicaLocalNombresTest {
    @Test fun nombreDeArchivoSinEtiquetas() {
        org.junit.Assert.assertEquals("Foreword" to "Linkin Park", MusicaLocal.desdeNombre("Linkin Park - Foreword.flac"))
        org.junit.Assert.assertEquals("Numb" to null, MusicaLocal.desdeNombre("07 - Numb.mp3"))
        org.junit.Assert.assertEquals("BANG (Official Video)(M4A 128K)" to "AJR", MusicaLocal.desdeNombre("AJR_-_BANG__(Official_Video)(M4A_128K).m4a"))
        org.junit.Assert.assertEquals("1979" to null, MusicaLocal.desdeNombre("1979.mp3"))
    }

    @Test fun artistasPorSeparado() {
        org.junit.Assert.assertEquals(listOf("Wuthering Waves", "马鑫驰"), MusicaLocal.separarArtistas("Wuthering Waves, 马鑫驰"))
        org.junit.Assert.assertEquals(listOf("鸣潮先约电台", "Thena A", "N2V"), MusicaLocal.separarArtistas("鸣潮先约电台/ Thena A/ N2V"))
        org.junit.Assert.assertEquals(listOf("AC/DC"), MusicaLocal.separarArtistas("AC/DC"))
        org.junit.Assert.assertEquals(listOf("Eminem", "Rihanna"), MusicaLocal.separarArtistas("Eminem feat. Rihanna"))
        org.junit.Assert.assertEquals(listOf("Desconocido"), MusicaLocal.separarArtistas(""))
    }

    @Test fun claveDeAlbum() {
        org.junit.Assert.assertNull(MusicaLocal.claveAlbum("", "x", "c", "r"))
        org.junit.Assert.assertEquals("meteora|linkin park", MusicaLocal.claveAlbum("Meteora", "Linkin Park", "c", "r"))
        org.junit.Assert.assertEquals("ost|dir:c|Telegram", MusicaLocal.claveAlbum("OST", "", "c", "Telegram"))
    }
}

class MusicaLocalLimpioTest {
    @Test fun sinMarcasInvisibles() {
        org.junit.Assert.assertNull(MusicaLocal.limpio("\uFEFF"))
        org.junit.Assert.assertEquals("BASS DROP", MusicaLocal.limpio("\uFEFF BASS  DROP "))
        org.junit.Assert.assertEquals(listOf("Desconocido"), MusicaLocal.separarArtistas("\uFEFF"))
    }
}


class MusicaLocalBusquedaTest {
    private fun pista(titulo: String, artista: String, album: String) = MusicaLocal.Pista(
        uri = "content://x/$titulo", carpeta = "c", nombre = "$artista - $titulo.flac", ruta = "", tam = 1L, fecha = 0L,
        durMs = 180_000L, titulo = titulo, artista = artista, album = album, artistaAlbum = artista
    )

    @Test fun buscaSinAcentosPorTituloArtistaYAlbum() {
        val p = pista("Canción del corazón", "José Ángel", "Álbum Azul")
        assertTrue(MusicaLocal.pistaCoincideBusqueda(p, "cancion corazon"))
        assertTrue(MusicaLocal.pistaCoincideBusqueda(p, "jose angel"))
        assertTrue(MusicaLocal.pistaCoincideBusqueda(p, "album azul"))
        assertTrue(MusicaLocal.pistaCoincideBusqueda(p, "azul cancion"))
        assertFalse(MusicaLocal.pistaCoincideBusqueda(p, "cancion roja"))
    }
}
