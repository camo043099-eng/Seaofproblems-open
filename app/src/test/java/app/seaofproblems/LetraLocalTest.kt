package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class LetraLocalTest {
    private val lrc = "[00:12.00]Hola mundo\n[00:15.50]Segunda línea: ñ á é\n[00:20.00]你好"
    private val audio = ByteArray(3000) { if (it % 417 == 0) 0xFF.toByte() else (it % 97).toByte() }

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun syncsafe(t: Int) = byteArrayOf(((t shr 21) and 0x7F).toByte(), ((t shr 14) and 0x7F).toByte(), ((t shr 7) and 0x7F).toByte(), (t and 0x7F).toByte())
    private fun marco(id: String, cuerpo: ByteArray, f2: Int = 0) = id.toByteArray() + be32(cuerpo.size) + byteArrayOf(0, f2.toByte()) + cuerpo
    private fun id3(ver: Int, marcos: ByteArray, relleno: Int) = "ID3".toByteArray() + byteArrayOf(ver.toByte(), 0, 0) + syncsafe(marcos.size + relleno) + marcos + ByteArray(relleno)
    private val tit2 = marco("TIT2", byteArrayOf(0) + "Titulo".toByteArray())
    private val raro = marco("TXXX", byteArrayOf(0) + "x\u0000y".toByteArray(), f2 = 0x20)   // con bandera de grupo: debe quedar igual

    private fun armar(vieja: ByteArray, nueva: ByteArray, archivo: ByteArray) = nueva + archivo.copyOfRange(vieja.size, archivo.size)

    @Test fun mp3_con_relleno_se_escribe_en_su_sitio_y_conserva_lo_demas() {
        val archivo = id3(3, tit2 + raro, 2000) + audio
        val (vieja, nueva, fin) = LetraLocal.cabeceras(ByteArrayInputStream(archivo), lrc)
        assertNotNull(nueva)
        assertEquals(vieja.size, nueva!!.size)
        assertEquals(vieja.size.toLong(), fin)
        val resultado = armar(vieja, nueva, archivo)
        assertEquals(lrc, LetraLocal.leer(ByteArrayInputStream(resultado)))
        // el audio y los otros marcos, idénticos
        assertArrayEquals(audio, resultado.copyOfRange(resultado.size - audio.size, resultado.size))
        val s = String(resultado, Charsets.ISO_8859_1)
        assertTrue(s.contains(String(tit2, Charsets.ISO_8859_1)) && s.contains(String(raro, Charsets.ISO_8859_1)))
    }

    @Test fun mp3_sin_sitio_crece_y_reemplaza_la_letra_anterior() {
        val vieja1 = marco("USLT", byteArrayOf(0) + "eng".toByteArray() + byteArrayOf(0) + "vieja".toByteArray())
        val archivo = id3(3, tit2 + vieja1, 0) + audio
        val (vieja, nueva, _) = LetraLocal.cabeceras(ByteArrayInputStream(archivo), lrc)
        assertTrue(nueva!!.size > vieja.size)
        val resultado = armar(vieja, nueva, archivo)
        assertEquals(lrc, LetraLocal.leer(ByteArrayInputStream(resultado)))
        assertFalse(String(resultado, Charsets.ISO_8859_1).contains("vieja"))
        assertArrayEquals(audio, resultado.copyOfRange(resultado.size - audio.size, resultado.size))
    }

    private fun marco4(id: String, cuerpo: ByteArray) = id.toByteArray() + syncsafe(cuerpo.size) + byteArrayOf(0, 0) + cuerpo

    @Test fun mp3_id3v24_conserva_sus_marcos() {
        val apic = marco4("APIC", ByteArray(300) { (it * 3).toByte() })      // 300 > 127: el tamaño sincronizado se nota
        val t4 = marco4("TIT2", byteArrayOf(3) + "Título".toByteArray(Charsets.UTF_8))
        for (relleno in listOf(5000, 10)) {
            val archivo = id3(4, t4 + apic, relleno) + audio
            val (vieja, nueva, _) = LetraLocal.cabeceras(ByteArrayInputStream(archivo), lrc)
            assertNotNull(nueva)
            assertEquals(4, nueva!![3].toInt())
            if (relleno == 5000) assertEquals(vieja.size, nueva.size) else assertTrue(nueva.size > vieja.size)
            val resultado = armar(vieja, nueva, archivo)
            assertEquals(lrc, LetraLocal.leer(ByteArrayInputStream(resultado)))
            val s = String(resultado, Charsets.ISO_8859_1)
            assertTrue(s.contains(String(t4, Charsets.ISO_8859_1)) && s.contains(String(apic, Charsets.ISO_8859_1)))
            assertArrayEquals(audio, resultado.copyOfRange(resultado.size - audio.size, resultado.size))
        }
    }

    @Test fun no_se_toca_id3v22_ni_pie_ni_tamanos_rotos_ni_flac_con_id3() {
        assertNull(LetraLocal.cabeceras(ByteArrayInputStream(id3(2, tit2, 500) + audio), lrc).second)
        val conPie = id3(4, tit2, 0).also { it[5] = 0x10 }
        assertNull(LetraLocal.cabeceras(ByteArrayInputStream(conPie + "3DI".toByteArray() + ByteArray(7) + audio), lrc).second)
        val roto = tit2.copyOf().also { it[7] = 0x7F }                        // tamaño que se sale del marco
        assertNull(LetraLocal.cabeceras(ByteArrayInputStream(id3(3, roto + tit2, 100) + audio), lrc).second)
        assertNull(LetraLocal.cabeceras(ByteArrayInputStream(id3(3, tit2, 100) + "fLaC".toByteArray() + audio), lrc).second)
        assertNull(LetraLocal.cabeceras(ByteArrayInputStream("OggS".toByteArray() + audio), lrc).second)
        assertNull(LetraLocal.cabeceras(ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xF1.toByte()) + audio), lrc).second)   // AAC suelto
    }

    @Test fun mp3_sin_etiquetas_recibe_una_con_la_letra() {
        val archivo = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64) + audio
        val (vieja, nueva, fin) = LetraLocal.cabeceras(ByteArrayInputStream(archivo), lrc)
        assertEquals(0, vieja.size); assertEquals(0L, fin)
        val resultado = nueva!! + archivo
        assertEquals(lrc, LetraLocal.leer(ByteArrayInputStream(resultado)))
    }

    private fun bloque(tipo: Int, datos: ByteArray, ultimo: Boolean) =
        byteArrayOf(((if (ultimo) 0x80 else 0) or tipo).toByte(), (datos.size ushr 16).toByte(), (datos.size ushr 8).toByte(), datos.size.toByte()) + datos
    private fun vorbis(vararg kv: String): ByteArray {
        val o = ByteArrayOutputStream()
        fun le32(v: Int) { o.write(v); o.write(v ushr 8); o.write(v ushr 16); o.write(v ushr 24) }
        val v = "ref".toByteArray(); le32(v.size); o.write(v); le32(kv.size)
        for (x in kv) { val t = x.toByteArray(Charsets.UTF_8); le32(t.size); o.write(t) }
        return o.toByteArray()
    }
    private val streaminfo = ByteArray(34) { (it * 7).toByte() }

    @Test fun flac_con_relleno_en_su_sitio() {
        val archivo = "fLaC".toByteArray() + bloque(0, streaminfo, false) + bloque(4, vorbis("TITLE=Uno", "ARTIST=Dos"), false) + bloque(1, ByteArray(4000), true) + audio
        val (vieja, nueva, fin) = LetraLocal.cabeceras(ByteArrayInputStream(archivo), lrc)
        assertArrayEquals(archivo.copyOfRange(0, vieja.size), vieja)                    // la vieja es exacta (para volver atrás)
        assertEquals(vieja.size, nueva!!.size); assertEquals(vieja.size.toLong(), fin)
        val resultado = armar(vieja, nueva, archivo)
        assertEquals(lrc, LetraLocal.leer(ByteArrayInputStream(resultado)))
        val s = String(resultado, Charsets.UTF_8)
        assertTrue(s.contains("TITLE=Uno") && s.contains("ARTIST=Dos"))
        assertArrayEquals(streaminfo, resultado.copyOfRange(8, 42))
        assertArrayEquals(audio, resultado.copyOfRange(resultado.size - audio.size, resultado.size))
    }

    @Test fun flac_sin_relleno_crece_y_el_ultimo_bloque_queda_marcado() {
        val archivo = "fLaC".toByteArray() + bloque(0, streaminfo, false) + bloque(4, vorbis("TITLE=Uno", "LYRICS=vieja"), true) + audio
        val (vieja, nueva, _) = LetraLocal.cabeceras(ByteArrayInputStream(archivo), lrc)
        assertTrue(nueva!!.size > vieja.size)
        val resultado = armar(vieja, nueva, archivo)
        assertEquals(lrc, LetraLocal.leer(ByteArrayInputStream(resultado)))
        assertFalse(String(resultado, Charsets.UTF_8).contains("vieja"))
        assertArrayEquals(audio, resultado.copyOfRange(resultado.size - audio.size, resultado.size))
        // recorrer los bloques: el último lleva la marca y después viene el audio
        var p = 4; var ultimo = false
        while (!ultimo) { ultimo = (resultado[p].toInt() and 0x80) != 0; val len = ((resultado[p + 1].toInt() and 255) shl 16) or ((resultado[p + 2].toInt() and 255) shl 8) or (resultado[p + 3].toInt() and 255); p += 4 + len }
        assertEquals(resultado.size - audio.size, p)
    }

    @Test fun lee_uslt_de_id3v24_en_utf8() {
        val cuerpo = byteArrayOf(3) + "spa".toByteArray() + byteArrayOf(0) + "Letra en UTF-8: ñ".toByteArray(Charsets.UTF_8)
        val m = "USLT".toByteArray() + syncsafe(cuerpo.size) + byteArrayOf(0, 0) + cuerpo
        assertEquals("Letra en UTF-8: ñ", LetraLocal.leer(ByteArrayInputStream(id3(4, m, 10) + audio)))
    }

    @Test fun lee_dos_uslt_y_lrc_bilingue_con_traduccion() {
        val c1 = byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(0) + "[00:05.00]Hello".toByteArray(Charsets.UTF_8)
        val c2 = byteArrayOf(3) + "spa".toByteArray() + byteArrayOf(0) + "[00:05.00]Hola".toByteArray(Charsets.UTF_8)
        val m1 = "USLT".toByteArray() + syncsafe(c1.size) + byteArrayOf(0, 0) + c1
        val m2 = "USLT".toByteArray() + syncsafe(c2.size) + byteArrayOf(0, 0) + c2
        val parMp3 = LetraLocal.leerConTraduccion(ByteArrayInputStream(id3(4, m1 + m2, 10) + audio))
        assertNotNull(parMp3)
        assertEquals("[00:05.00]Hello", parMp3!!.first)
        assertEquals("[00:05.00]Hola", parMp3.second)

        val bilingue = "[00:05.00]One\n[00:05.00]Uno\n[00:10.00]Two\n[00:10.00]Dos\n[00:15.00]Three\n[00:15.00]Tres"
        val archivoFlac = "fLaC".toByteArray() + bloque(0, streaminfo, false) + bloque(4, vorbis("LYRICS=$bilingue"), true) + audio
        assertEquals(bilingue, LetraLocal.leer(ByteArrayInputStream(archivoFlac)))
        val parFlac = LetraLocal.leerConTraduccion(ByteArrayInputStream(archivoFlac))!!
        assertTrue(parFlac.first.contains("One") && !parFlac.first.contains("Uno"))
        assertTrue(parFlac.second!!.contains("Uno") && parFlac.second!!.contains("Tres"))
    }
}

class LetraLocalParaArchivoTest {
    @Test fun quita_los_tiempos_de_cada_palabra() {
        val k = "[00:00.36]<00:00.36>Do <00:00.90>you <00:01.41>ever<00:04.08>?\n[00:04.26]<00:04.26>Everything"
        assertEquals("[00:00.36]Do you ever?\n[00:04.26]Everything", LetraLocal.paraArchivo(k))
        assertEquals("[00:12.00]Hola", LetraLocal.paraArchivo("[00:12.00]Hola"))
        assertTrue(Letras.parsearLRC(LetraLocal.paraArchivo(k)).none { it.palabras.isNotEmpty() })
    }
}
