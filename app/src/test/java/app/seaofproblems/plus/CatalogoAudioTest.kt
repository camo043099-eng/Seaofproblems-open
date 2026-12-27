package app.seaofproblems.plus

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CatalogoAudioTest {
    @Test fun repositorioNoEsServicio() {
        val f = Fuente("x", "Archivo", "https://raw.githubusercontent.com/autor/proyecto/main")
        assertFalse(f.disponible)
        assertTrue(f.estado().contains("API"))
        assertTrue(f.copy(base = "https://catalogo.example.org").disponible)
    }

    @Test fun versiones() {
        fun acepta(t: String, a: String = "Linkin Park", seg: Long? = 217) =
            FuentesInternas.coincidePista("In the End", "Linkin Park - Topic", 217, t, a, seg)
        assertTrue(acepta("In the End [Official Music Video]"))
        for (tipo in listOf("Live", "En vivo", "Karaoke", "Remix", "Remastered", "Instrumental", "Cover"))
            assertFalse(acepta("In the End ($tipo)"))
        assertFalse(acepta("In the End", "Park"))
        assertFalse(acepta("In the End", ""))
        assertFalse(acepta("In the End", seg = null))
        assertFalse(acepta("In the End", seg = 221))
    }

    @Test fun creditosDeBandaSonora() {
        val titulo = "Voyaging Star's Farewell"
        val creditos = "Wuthering Waves, jixwang, Tarokiki, Emi Evans"
        fun coincide(artista: String, version: String) = FuentesInternas.coincidePista(
            titulo, "Wuthering Waves y Tarokiki", 225, version, artista, 225)
        assertTrue(coincide(creditos, titulo))
        assertFalse(coincide("Wuthering Waves, Otro", titulo))
        assertFalse(coincide(creditos, "$titulo (karaoke)"))
    }

    @Test fun ordenConservaBase() {
        val orden = FuentesInternas.ordenar(listOf("jamendo", "otro", "jamendo"))
        assertEquals("jamendo", orden.first())
        assertEquals(7, orden.size)
        assertEquals(1, orden.count { it == "youtube_music" })
        assertEquals(listOf("qobuz","lossless_flac","jiosaavn","youtube_music","internet_archive","jamendo","webdav"),
            FuentesInternas.ordenar(emptyList()))
    }

    private fun zip(js: String, accion: String = "audio.source", tam: Int = 1): ManifiestoAudio {
        val salida = ByteArrayOutputStream()
        ZipOutputStream(salida).use {
            it.putNextEntry(ZipEntry("manifest.json"))
            it.write("""{"id":"demo","version":"1","main":"main.js","actions":[{"name":"$accion"}]}""".toByteArray())
            it.putNextEntry(ZipEntry(js))
            it.write(ByteArray(tam))
        }
        return ManifiestoAudio.leer(salida.toByteArray().inputStream())
    }

    @Test fun manifiesto() {
        assertEquals("demo", zip("main.js").id)
        assertThrows(IllegalArgumentException::class.java) { zip("../main.js") }
        assertThrows(IllegalArgumentException::class.java) { zip("otro.js") }
        assertThrows(IllegalArgumentException::class.java) { zip("main.js", "download.source") }
        assertThrows(IllegalArgumentException::class.java) { zip("main.js", tam = 4194305) }
    }
}
