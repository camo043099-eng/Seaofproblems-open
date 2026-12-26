package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class ReglaEscuchaTest {
    private fun oir(r: ReglaEscucha, segs: Int, durSeg: Long): Int { var n = 0; repeat(segs * 2) { if (r.pulso("u", true, 500, durSeg * 1000)) n++ }; return n }
    @Test fun saltoALos10sNoCuenta() { assertEquals(0, oir(ReglaEscucha(), 10, 200)) }
    @Test fun mitadDeCancionCortaCuenta() { assertEquals(1, oir(ReglaEscucha(), 90, 180)) }
    @Test fun cuatroMinutosDeLargaCuentan() { val r = ReglaEscucha(); assertEquals(0, oir(r, 239, 1200)); assertEquals(1, oir(r, 2, 1200)) }
    @Test fun oirlaDosVecesCuentaDos() { val r = ReglaEscucha(); assertEquals(2, oir(r, 180, 180)) }
}

class KaraokeTest {
    @Test fun yrcSeConvierteYSeLeePorPalabras() {
        val yrc = "[12340,3000](12340,500,0)Hel(12840,500,0)lo (13340,800,0)world\n[16000,2000](16000,900,0)Bye"
        val lrc = Letras.yrcALrc(yrc)
        val ls = Letras.parsearLRC(lrc)
        assertEquals(2, ls.size)
        assertEquals("Hello world", ls[0].txt)
        assertEquals(3, ls[0].palabras.size)
        assertEquals(12.34, ls[0].t, 0.01)
        assertEquals(13.34, ls[0].palabras[2].first, 0.01)
        // una letra solo por línea queda igual: sin palabras
        assertTrue(Letras.parsearLRC("[00:10.00]Solo por linea")[0].palabras.isEmpty())
    }

    private val porLinea = Letras.Letra("[00:10.00]Solo linea\n[00:14.00]Otra", "", fuente = "LRCLIB (exacta)")
    private val conPalabras = Letras.Letra("[00:10.00]<00:10.00>Solo <00:10.50>linea\n[00:14.00]<00:14.00>Otra", "", fuente = "NetEase")

    @Test fun lrclibSinPalabrasNoCortaLaBusquedaDeNetease() {
        var consultoNetease = false
        val r = Letras.cadena({ porLinea }, { consultoNetease = true; conPalabras }, { null }, { null })
        assertTrue(consultoNetease)
        assertEquals("NetEase", r!!.fuente)
        assertTrue(Letras.tienePalabras(r))
    }
    @Test fun siNeteaseNoTienePalabrasGanaKugouKrc() {
        val krc = Letras.Letra("[00:10.00]<00:10.00>Solo <00:10.50>linea\n[00:14.00]<00:14.00>Otra", "", fuente = "Kugou")
        val r = Letras.cadena({ porLinea }, { null }, { null }, { null }, { krc })
        assertEquals("Kugou", r!!.fuente)
        assertTrue(Letras.tienePalabras(r))
        // si nadie trae palabras, queda la mejor por línea y Kugou KRC por línea no la pisa
        assertSame(porLinea, Letras.cadena({ porLinea }, { null }, { null }, { null }, { porLinea }))
    }
    @Test fun lrclibConPalabrasNoConsultaNetease() {
        var consultoNetease = false
        val r = Letras.cadena({ conPalabras }, { consultoNetease = true; null }, { null }, { null })
        assertFalse(consultoNetease); assertSame(conPalabras, r)
    }
    @Test fun siNeteaseFallaQuedaLrclibPorLinea() {
        assertSame(porLinea, Letras.cadena({ porLinea }, { null }, { null }, { null }))
        assertSame(porLinea, Letras.cadena({ porLinea }, { throw RuntimeException() }, { null }, { null }))
    }
    @Test fun neteasePorLineaNoPisaALrclibPorLinea() {
        val n = Letras.Letra("[00:10.00]Solo linea", "", fuente = "NetEase")
        assertSame(porLinea, Letras.cadena({ porLinea }, { n }, { null }, { null }))
    }
    @Test fun yrcJsonPorLineaSeConvierteYSeLeePorPalabras() {
        val yrc = "{\"t\":0,\"c\":[{\"tx\":\"Letra: X\"}]}\n" +
            "{\"t\":12340,\"c\":[{\"tx\":\"Hel\",\"t\":12340},{\"tx\":\"lo \",\"t\":12840},{\"tx\":\"world\",\"t\":13340}]}\n" +
            "{\"t\":16000,\"c\":[{\"tx\":\"Bye\",\"t\":0}]}"
        val ls = Letras.parsearLRC(Letras.yrcALrc(yrc))
        assertEquals(2, ls.size)
        assertEquals("Hello world", ls[0].txt)
        assertEquals(3, ls[0].palabras.size)
        assertEquals(13.34, ls[0].palabras[2].first, 0.01)
        assertEquals(16.0, ls[1].palabras[0].first, 0.01)
    }

    @Test fun yrcMezcladoConservaLasLineasJson() {
        val yrc = "[12340,3000](12340,500,0)Hel(12840,500,0)lo (13340,800,0)world\n" +
            "{\"t\":16000,\"c\":[{\"tx\":\"Solo \"},{\"tx\":\"texto\"}]}\n" +
            "[20000,2000](20000,900,0)Bye(20900,500,0) now"
        val ls = Letras.parsearLRC(Letras.yrcALrc(yrc))
        assertEquals(3, ls.size)
        assertEquals(3, ls[0].palabras.size)
        assertEquals("Solo texto", ls[1].txt); assertEquals(16.0, ls[1].t, 0.01); assertTrue(ls[1].palabras.isEmpty())
        assertEquals(2, ls[2].palabras.size); assertEquals(20.9, ls[2].palabras[1].first, 0.01)
    }

    private val krcEjemplo = "[id:$00000000]\n[ar:Artista]\n[ti:Titulo]\n[by:]\n[hash:abc]\n[total:200000]\n" +
        "[10000,2000]<0,500,0>Ho<500,500,0>la <1000,900,0>mundo\n" +
        "[14000,1500]<0,700,0>Chau<800,600,0>!"

    @Test fun krcSumaElInicioDeLaLineaAlTiempoDeCadaPalabra() {
        val ls = Letras.parsearLRC(Letras.krcALrc(krcEjemplo))
        assertEquals(2, ls.size)                      // los metadatos no son líneas
        assertEquals("Hola mundo", ls[0].txt)
        assertEquals(10.0, ls[0].t, 0.01)
        assertEquals(3, ls[0].palabras.size)
        assertEquals(10.0, ls[0].palabras[0].first, 0.01)
        assertEquals(10.5, ls[0].palabras[1].first, 0.01)
        assertEquals(11.0, ls[0].palabras[2].first, 0.01)   // 10 000 + 1 000, no 1 000
        assertEquals(14.8, ls[1].palabras[1].first, 0.01)
    }

    @Test fun krcSeDecodificaDeBytesAtexto() {
        val clave = intArrayOf(0x40, 0x47, 0x61, 0x77, 0x5E, 0x32, 0x74, 0x47, 0x51, 0x36, 0x31, 0x2D, 0xCE, 0xD2, 0x6E, 0x69)
        val d = java.util.zip.Deflater(); d.setInput(krcEjemplo.toByteArray(Charsets.UTF_8)); d.finish()
        val buf = ByteArray(4096); val n = d.deflate(buf); d.end()
        val cuerpo = ByteArray(n) { i -> (buf[i].toInt() xor clave[i % 16]).toByte() }
        val datos = "krc1".toByteArray() + cuerpo
        assertEquals(krcEjemplo, Letras.krcDecodificar(datos))
        assertNull(Letras.krcDecodificar(byteArrayOf(1, 2, 3)))
    }
}
