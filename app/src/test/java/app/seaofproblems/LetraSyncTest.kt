package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LetraSyncTest {

    @Test
    fun minimoDiezFuentesRealesRegistradas() {
        assertTrue(
            "Se requieren al menos 10 fuentes verificadas; hay ${Letras.FUENTES_VERIFICADAS.size}",
            Letras.FUENTES_VERIFICADAS.size >= 10
        )
        assertEquals(Letras.FUENTES_VERIFICADAS.size, Letras.FUENTES_VERIFICADAS.toSet().size)
    }

    @Test
    fun variantesLupaYCuadraConSufijosDeJuego() {
        val tituloOriginal = "Wuthering Waves EP2.4 — Lupa — RUNNING FOR YOUR LIFE"
        val (titulos, artistas) = Letras.variantes(tituloOriginal, "Wuthering Waves")
        assertTrue("Debe extraer el título final limpio", titulos.any { it.equals("RUNNING FOR YOUR LIFE", ignoreCase = true) })
        assertTrue("Debe conservar artista limpio", artistas.any { it.equals("Wuthering Waves", ignoreCase = true) })
        assertTrue(
            "Debe cuadrar con LRCLIB/NetEase/YTMusic sin importar EP2.4",
            Letras.cuadra("Running For Your Life", listOf("Wuthering Waves"), 232.0, titulos, "Wuthering Waves", 232.0)
        )
        // Incluso si el artista del video estuviera vacío
        val (t2, _) = Letras.variantes(tituloOriginal, "")
        assertTrue(Letras.cuadra("Running For Your Life", listOf("Wuthering Waves"), 232.0, t2, "", 232.0))
    }

    @Test
    fun parsearLrcAplicaOffsetPositivoYNegativoExacto() {
        val posOffset = "[offset:+1500]\n[00:10.00]<00:10.00>Hola <00:10.50>mundo"
        val lPos = Letras.parsearLRC(posOffset)
        assertEquals(1, lPos.size)
        assertEquals(8.5, lPos[0].t, 0.001)
        assertEquals(8.5, lPos[0].palabras[0].first, 0.001)
        assertEquals(9.0, lPos[0].palabras[1].first, 0.001)

        val negOffset = "[offset:-1000]\n[00:05.00]Linea siguiente"
        val lNeg = Letras.parsearLRC(negOffset)
        assertEquals(1, lNeg.size)
        assertEquals(6.0, lNeg[0].t, 0.001)
    }

    @Test
    fun cadenaAmpliadaPriorizaSincronizadaSobrePlana() {
        val soloPlana = Letras.Letra("", "Hola mundo\nSegunda linea", "", "FuenteA")
        val conTiempo = Letras.Letra("[00:02.00]Hola mundo\n[00:05.00]Segunda linea", "", "Hola\nDos", "FuenteB")
        val res = Letras.cadenaAmpliada(
            sincronizadas = listOf({ soloPlana }, { conTiempo }),
            planas = listOf { soloPlana }
        )
        assertNotNull(res)
        assertTrue("La letra plana previa nunca debe pisar la sincronizada posterior", res!!.sincronizada.isNotBlank())
        assertTrue("Debe conservar la plana como respaldo", res.plana.isNotBlank())
        assertTrue("Debe conservar la traducción disponible", res.traduccion.contains("Hola"))
    }

    @Test
    fun prepararTraduccionDescartaChinoDeNetEaseYTraduceAlSegundoConDeduplicacion() {
        val prev = Letras.traductorOverride
        var llamadas = 0
        var lineasEnviadas = 0
        try {
            Letras.traductorOverride = { lineas, destino ->
                llamadas++
                lineasEnviadas += lineas.size
                assertEquals("es", destino)
                lineas.map { "Trad($it)" }
            }
            val letra = Letras.Letra(
                sincronizada = "[00:02.00]Hello\n[00:05.00]Repeat\n[00:08.00]Repeat",
                plana = "",
                traduccion = "[00:02.00]你好\n[00:05.00]重复\n[00:08.00]重复",
                fuente = "NetEase"
            )
            val res = Letras.prepararTraduccion(letra, "es")
            assertEquals(1, llamadas)
            assertEquals(2, lineasEnviadas) // «Repeat» solo se envía una vez
            assertEquals(3, res.lineas.size)
            assertEquals("Trad(Hello)", res.lineas[0].traduccion)
            assertEquals("Trad(Repeat)", res.lineas[1].traduccion)
            assertEquals("Trad(Repeat)", res.lineas[2].traduccion)
            assertTrue(res.traduccionLrc.contains("[00:08.00]Trad(Repeat)"))
        } finally {
            Letras.traductorOverride = prev
        }
    }

    @Test
    fun precargarColaCargaActualYSiguienteEnSegundoPlanoSinBloquear() {
        Letras.limpiarCacheDoble()
        val prevBusc = Letras.buscadorOverride
        val prevTrad = Letras.traductorOverride
        try {
            Letras.buscadorOverride = { pista ->
                Thread.sleep(30)
                Letras.Letra("[00:01.00]Line ${pista.titulo}", "", "", "Test")
            }
            Letras.traductorOverride = { lineas, _ ->
                Thread.sleep(20)
                lineas.map { "ES $it" }
            }

            val latch = java.util.concurrent.CountDownLatch(1)
            val entregas = java.util.Collections.synchronizedList(mutableListOf<Letras.ResultadoDoble?>())
            val actual = Letras.PistaLetra("id-actual", "Song One", "Artist", 180.0)
            val siguiente = Letras.PistaLetra("id-siguiente", "Song Two", "Artist", 200.0)

            Letras.precargarCola(actual, siguiente, destino = "es", incluirTraduccion = true) { res ->
                entregas.add(res)
                if (res != null && res.tieneTraduccion) latch.countDown()
            }

            assertTrue("La precarga debe entregar resultado en segundo plano", latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val ultimoActual = entregas.last()!!
            assertEquals("Line Song One", ultimoActual.lineas[0].original)
            assertEquals("ES Line Song One", ultimoActual.lineas[0].traduccion)

            // Esperar breve a que termine también la siguiente pista
            var sigCache: Letras.ResultadoDoble? = null
            val limite = System.currentTimeMillis() + 5000L
            while (System.currentTimeMillis() < limite) {
                sigCache = Letras.enCacheDoble("id-siguiente", "es", exigirTraduccion = true)
                if (sigCache != null) break
                Thread.sleep(25)
            }
            assertNotNull("La canción siguiente debe quedar precargada con traducción en caché", sigCache)
            assertEquals("Line Song Two", sigCache!!.lineas[0].original)
            assertEquals("ES Line Song Two", sigCache.lineas[0].traduccion)
        } finally {
            Letras.buscadorOverride = prevBusc
            Letras.traductorOverride = prevTrad
            Letras.limpiarCacheDoble()
        }
    }
}
