package app.seaofproblems

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class EtiquetasFichaTest {
    private val imagen = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())

    private fun be32(o: ByteArrayOutputStream, v: Int) { o.write(v ushr 24); o.write(v ushr 16); o.write(v ushr 8); o.write(v) }
    private fun bloque(o: ByteArrayOutputStream, tipo: Int, ultimo: Boolean, cuerpo: ByteArray) {
        o.write((if (ultimo) 0x80 else 0) or tipo); o.write(cuerpo.size ushr 16); o.write(cuerpo.size ushr 8); o.write(cuerpo.size); o.write(cuerpo)
    }

    private fun flac(conImagenPrimero: Boolean = false): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("fLaC".toByteArray())
        // STREAMINFO: 44 100 Hz, 200 s de muestras
        val si = ByteArray(34)
        val sr = 44100; val tot = 44100L * 200
        si[10] = (sr ushr 12).toByte(); si[11] = (sr ushr 4).toByte(); si[12] = ((sr and 0x0F) shl 4).toByte()
        si[13] = ((tot ushr 32) and 0x0F).toByte(); si[14] = (tot ushr 24).toByte(); si[15] = (tot ushr 16).toByte(); si[16] = (tot ushr 8).toByte(); si[17] = tot.toByte()
        bloque(o, 0, false, si)
        val pic = ByteArrayOutputStream().apply {
            be32(this, 3); val mime = "image/jpeg".toByteArray(); be32(this, mime.size); write(mime); be32(this, 0)
            repeat(4) { be32(this, 0) }; be32(this, imagen.size); write(imagen)
        }.toByteArray()
        if (conImagenPrimero) bloque(o, 6, false, pic)
        val vc = Etiquetas.bloqueVorbis(listOf("TITLE" to "Canción", "ARTIST" to "Uno", "ARTIST" to "Dos", "ALBUM" to "Disco", "ALBUMARTIST" to "Varios",
            "TRACKNUMBER" to "3/12", "DISCNUMBER" to "2", "DATE" to "2019-05-01", "REPLAYGAIN_TRACK_GAIN" to "-7.20 dB", "REPLAYGAIN_TRACK_PEAK" to "0.980000",
            "LYRICS" to "la la la"))
        bloque(o, 4, conImagenPrimero, vc)
        if (!conImagenPrimero) bloque(o, 6, true, pic)
        o.write(ByteArray(64))   // «audio»
        return o.toByteArray()
    }

    @Test fun flacCompleto() {
        val f = Etiquetas.leerFicha(ByteArrayInputStream(flac())) { _, _ -> true }
        assertNotNull(f); f!!
        assertEquals("Canción", f.titulo)
        assertEquals("Uno, Dos", f.artista)
        assertEquals("Disco", f.album)
        assertEquals("Varios", f.artistaAlbum)
        assertEquals(3, f.pista); assertEquals(2, f.disco); assertEquals(2019, f.anio)
        assertEquals(200_000L, f.durMs)
        assertTrue(f.tieneLetra)
        assertEquals(-7.2, f.rg!!.gananciaDb, 1e-9); assertEquals(0.98, f.rg!!.pico, 1e-9)
        assertArrayEquals(imagen, f.portada)
    }

    @Test fun flacPreguntaPorLaPortadaConElAlbumYaLeido() {
        var visto: String? = "sin preguntar"
        val f = Etiquetas.leerFicha(ByteArrayInputStream(flac())) { album, _ -> visto = album; false }!!
        assertEquals("Disco", visto)
        assertNull(f.portada)
        assertEquals("Canción", f.titulo)
    }

    @Test fun flacConImagenAntesDeLosComentarios() {
        val f = Etiquetas.leerFicha(ByteArrayInputStream(flac(conImagenPrimero = true))) { _, _ -> true }!!
        assertArrayEquals(imagen, f.portada)
        assertEquals("Disco", f.album)
    }

    private fun apic(tipo: Int) = Etiquetas.Marco("APIC", byteArrayOf(0) + "image/jpeg".toByteArray() + byteArrayOf(0, tipo.toByte()) + "tapa".toByteArray() + byteArrayOf(0) + imagen)

    private fun mp3(): ByteArray = Etiquetas.escribirId3(listOf(
        Etiquetas.marcoTexto("TIT2", "Título ñ"), Etiquetas.marcoTexto("TPE1", "Artista"), Etiquetas.marcoTexto("TALB", "Álbum"),
        Etiquetas.marcoTexto("TPE2", "Grupo"), Etiquetas.marcoTexto("TRCK", "5/10"), Etiquetas.marcoTexto("TYER", "1999"),
        Etiquetas.marcoTxxx("REPLAYGAIN_TRACK_GAIN", "+1.50 dB"), Etiquetas.marcoLetra("letra"), apic(0), apic(3)
    ), ByteArray(32), 0)

    @Test fun mp3Id3v23() {
        val f = Etiquetas.leerFicha(ByteArrayInputStream(mp3())) { _, _ -> true }!!
        assertEquals("Título ñ", f.titulo)
        assertEquals("Artista", f.artista)
        assertEquals("Álbum", f.album)
        assertEquals("Grupo", f.artistaAlbum)
        assertEquals(5, f.pista); assertEquals(1999, f.anio)
        assertTrue(f.tieneLetra)
        assertEquals(1.5, f.rg!!.gananciaDb, 1e-9)
        assertArrayEquals(imagen, f.portada)
    }

    @Test fun mp3SinPortadaSiNoSePide() {
        val f = Etiquetas.leerFicha(ByteArrayInputStream(mp3())) { _, _ -> false }!!
        assertNull(f.portada)
        assertFalse(f.titulo.isNullOrEmpty())
    }

    @Test fun formatosQueLeeElSistema() {
        val v24 = mp3().copyOf().also { it[3] = 4 }
        assertNull(Etiquetas.leerFicha(ByteArrayInputStream(v24)) { _, _ -> true })
        assertNull(Etiquetas.leerFicha(ByteArrayInputStream("....ftypM4A ".toByteArray())) { _, _ -> true })
        assertNull(Etiquetas.leerFicha(ByteArrayInputStream("OggS".toByteArray() + ByteArray(40))) { _, _ -> true })
    }

    @Test fun numerosDeEtiqueta() {
        assertEquals(3, Etiquetas.entero("3/12")); assertEquals(7, Etiquetas.entero("07")); assertEquals(0, Etiquetas.entero(null)); assertEquals(0, Etiquetas.entero("x"))
        assertEquals(2019, Etiquetas.anioDe("2019-05-01")); assertEquals(0, Etiquetas.anioDe(""))
    }
}
