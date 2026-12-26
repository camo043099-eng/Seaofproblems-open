package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LetrasTest {
    @Test fun lineaSimpleSigueIgual() {
        val l = Letras.parsearLRC("[00:12.50]Hola mundo")
        assertEquals(1, l.size)
        assertEquals("Hola mundo", l[0].txt)
        assertTrue(l[0].palabras.isEmpty())
    }

    @Test fun tiemposPorPalabra() {
        val l = Letras.parsearLRC("[00:12.00]<00:12.00>Hola <00:12.50>mundo <00:13.20>feliz")
        assertEquals(1, l.size)
        assertEquals("Hola mundo feliz", l[0].txt)
        assertEquals(3, l[0].palabras.size)
        assertEquals(12.5, l[0].palabras[1].first, 0.001)
        assertEquals("mundo ", l[0].palabras[1].second)
    }

    @Test fun lineaActualBuscaPorTiempo() {
        val l = Letras.parsearLRC("[00:01.00]a\n[00:05.00]b\n[00:09.00]c")
        assertEquals(-1, Letras.lineaActual(l, 0.5))
        assertEquals(1, Letras.lineaActual(l, 6.0))
        assertEquals(2, Letras.lineaActual(l, 99.0))
    }

    @Test fun alinearDobleLineaConMarcasDesfasadasYPalabras() {
        val orig = """
            [00:10.00]<00:10.00>Hello <00:10.60>world
            [00:14.00]
            [00:18.20]<00:18.20>Good <00:18.70>night
        """.trimIndent()
        val trad = """
            [00:10.35]Hola mundo
            [00:14.00]//
            [00:18.00]Buenas noches
        """.trimIndent()
        val dobles = Letras.alinearDobleLinea(orig, trad)
        assertEquals(3, dobles.size)
        assertEquals("Hello world", dobles[0].original)
        assertEquals("Hola mundo", dobles[0].traduccion)
        assertEquals(2, dobles[0].palabras.size)
        assertEquals("", dobles[1].traduccion)
        assertEquals("Good night", dobles[2].original)
        assertEquals("Buenas noches", dobles[2].traduccion)

        assertEquals(-1, Letras.lineaDobleActual(dobles, 5.0))
        assertEquals(0, Letras.lineaDobleActual(dobles, 12.0))
        assertEquals(2, Letras.lineaDobleActual(dobles, 18.20))
    }

    @Test fun separarLrcBilingueYRoundTripJson() {
        val bilingue = """
            [00:05.00]First line
            [00:05.00]Primera línea
            [00:10.00]Second line
            [00:10.00]Segunda línea
            [00:15.00]Third line
            [00:15.00]Tercera línea
        """.trimIndent()
        val dobles = Letras.alinearDobleLinea(bilingue, null)
        assertEquals(3, dobles.size)
        assertEquals("First line", dobles[0].original)
        assertEquals("Primera línea", dobles[0].traduccion)
        assertEquals("Tercera línea", dobles[2].traduccion)

        val lrcTrad = Letras.formatearLRC(dobles.map { it.aLinea() }, dobles.map { it.traduccion })
        val res = Letras.ResultadoDoble(
            Letras.Letra("[00:05.00]First line\n[00:10.00]Second line\n[00:15.00]Third line", "", lrcTrad, "Test"),
            dobles,
            lrcTrad,
            dobles.map { it.traduccion },
            "es"
        )
        val restaurado = Letras.resultadoDeJson(Letras.resultadoAJson(res))!!
        assertEquals(3, restaurado.lineas.size)
        assertEquals("Segunda línea", restaurado.lineas[1].traduccion)
        assertEquals(10.0, restaurado.lineas[1].t, 0.001)
    }

    @Test fun traducirRecuperaAlineacionSiElTraductorCambiaSaltos() {
        val prev = Letras.traductorHttp
        try {
            Letras.traductorHttp = { consulta, _ ->
                val n = consulta.split("\n").size
                val traducido = if (n >= 3) {
                    // Simula fallo de saltos en el bloque completo para forzar división binaria
                    "linea extra\n" + consulta.split("\n").joinToString("\n") { "ES:$it" }
                } else {
                    consulta.split("\n").joinToString("\n") { "ES:$it" }
                }
                org.json.JSONArray().put(org.json.JSONArray().put(org.json.JSONArray().put(traducido))).toString()
            }
            val entrada = listOf("One", "", "Three", "Four")
            val salida = Letras.traducir(entrada, "es")!!
            assertEquals(listOf("ES:One", "", "ES:Three", "ES:Four"), salida)
        } finally {
            Letras.traductorHttp = prev
        }
    }
}
