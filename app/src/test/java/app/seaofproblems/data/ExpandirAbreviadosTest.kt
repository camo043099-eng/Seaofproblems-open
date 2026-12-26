package app.seaofproblems.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** El reemplazo de conteos abreviados ahora va con un solo Matcher (fallo grave de la TV, 2026-12-06): el resultado tiene que ser el de siempre. */
class ExpandirAbreviadosTest {
    private fun e(s: String) = OkHttpDownloader.expandirAbreviados(s)

    // La versión de antes, tal cual, para comparar
    private val ABREVIADO = Regex("""(\d{1,3}(?:[.,]\d{1,2})?)[\s ]?(mil millones|millones|mill\.|mil|MM|[kKmMB])([\s ]+de)?([\s ]+(?:vistas|visualizaciones|reproducciones|suscriptores|suscriptor))""")
    private val ABREVIADO_SUELTO = Regex(""""(\d{1,3}(?:[.,]\d{1,2})?)[  ](mil millones|millones|mil|MM|[kKMB])"""")
    private fun factor(u: String): Double? = when (u) {
        "k", "K", "mil" -> 1_000.0
        "m", "M", "mill.", "millones" -> 1_000_000.0
        "MM", "mil millones", "B" -> 1_000_000_000.0
        else -> null
    }
    private fun antes(cuerpo: String): String {
        var t = cuerpo
        if (t.contains(' ') || t.contains(" k\"") || t.contains(" M\"")) {
            t = ABREVIADO_SUELTO.replace(t) { m ->
                val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@replace m.value
                val f = factor(m.groupValues[2]) ?: return@replace m.value
                "\"" + Math.round(n * f).toString() + "\""
            }
        }
        if (!t.contains("vistas") && !t.contains("visualizaciones") && !t.contains("reproducciones") && !t.contains("suscriptor")) return t
        return ABREVIADO.replace(t) { m ->
            val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@replace m.value
            val f = factor(m.groupValues[2]) ?: return@replace m.value
            Math.round(n * f).toString() + m.groupValues[4]
        }
    }

    @Test fun conteosConPalabra() {
        assertEquals("""{"t":"5600000 vistas"}""", e("""{"t":"5.6 M de vistas"}"""))
        assertEquals("""{"t":"421000 vistas"}""", e("""{"t":"421 k vistas"}"""))
        assertEquals("""{"t":"1200000000 visualizaciones"}""", e("""{"t":"1,2 mil millones de visualizaciones"}"""))
        assertEquals("""{"s":"3000 suscriptores"}""", e("""{"s":"3 mil suscriptores"}"""))
    }

    @Test fun conteoSueltoConEspacioDuro() {
        assertEquals("""{"c":"986000000"}""", e("{\"c\":\"986 M\"}"))
        assertEquals("""{"c":"116000"}""", e("""{"c":"116 k"}"""))
    }

    @Test fun sinConteosDevuelveElMismoTexto() {
        val t = """{"titulo":"Nada que tocar aquí","vistas":"12345"}"""
        assertSame(t, e(t))
    }

    @Test fun igualQueAntesEnUnCuerpoGrande() {
        val sb = StringBuilder("{\"items\":[")
        val unidades = listOf("k", "K", "M", "mil", "millones", "mill.", "MM", "B", "mil millones")
        for (i in 0 until 3000) {
            val u = unidades[i % unidades.size]
            sb.append("{\"a\":\"${i % 999 + 1}.${i % 10} $u de vistas\",\"b\":\"${i % 97 + 1} ${if (i % 2 == 0) "M" else "k"}\",\"c\":\"texto ${i} sin conteo\"},")
        }
        sb.append("{}]}")
        val cuerpo = sb.toString()
        assertEquals(antes(cuerpo), e(cuerpo))
    }

    @Test fun reemplazarDejaLoQueNoCambia() {
        val r = OkHttpDownloader.reemplazar(Regex("""\d+"""), "a1 b22 c333") { m -> if (m.group().length == 2) "X" else null }
        assertEquals("a1 bX c333", r)
    }
}
