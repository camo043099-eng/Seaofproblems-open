package app.seaofproblems

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvInicioPersonalTest {

    private fun mosaico(id: String) = TvInicio.Mosaico(id, "Título $id", "Canal", 120L, 1000L, "hace 1 día", false, false, "")

    @Test
    fun resuelveOrdenYOcultasConRespaldo() {
        val cfg = TvInicio.resolverConfig(
            ordenJson = """["shorts","musica","vistos","desconocida"]""",
            ocultasJson = """["noticias","shorts"]"""
        )
        assertEquals("shorts", cfg[0].id)
        assertFalse(cfg[0].visible)
        assertEquals("musica", cfg[1].id)
        assertTrue(cfg[1].visible)
        assertEquals("vistos", cfg[2].id)
        assertTrue(cfg[2].visible)
        assertFalse(cfg.first { it.id == "noticias" }.visible)
        // Todas las filas por defecto siguen presentes sin duplicados
        assertEquals(TvInicio.FILAS_POR_DEFECTO.size, cfg.size)
        assertEquals(TvInicio.FILAS_POR_DEFECTO.size, cfg.map { it.id }.toSet().size)
    }

    @Test
    fun mueveFilasEnLimitesYAlternaVisibilidad() {
        val base = listOf("vistos", "canales", "shorts")
        assertEquals(listOf("vistos", "canales", "shorts"), TvInicio.moverEnLista(base, "vistos", -1))
        assertEquals(listOf("canales", "vistos", "shorts"), TvInicio.moverEnLista(base, "vistos", +1))
        assertEquals(listOf("vistos", "shorts", "canales"), TvInicio.moverEnLista(base, "shorts", -1))
        assertEquals(listOf("vistos", "canales", "shorts"), TvInicio.moverEnLista(base, "shorts", +1))

        val oc1 = TvInicio.alternarEnOcultas(emptySet(), "shorts")
        assertTrue("shorts" in oc1)
        val oc2 = TvInicio.alternarEnOcultas(oc1, "shorts")
        assertFalse("shorts" in oc2)
    }

    @Test
    fun ordenaYOcultaEstantesYJsonConservandoMultiplesDeMismaClave() {
        val config = TvInicio.resolverConfig(
            ordenJson = """["musica","vistos","canales"]""",
            ocultasJson = """["shorts","noticias"]"""
        )
        val estantes = listOf(
            TvInicio.Estante("Porque viste «A»", listOf(mosaico("1")), clave = "vistos"),
            TvInicio.Estante("Shorts", listOf(mosaico("2")), shorts = true, clave = "shorts"),
            TvInicio.Estante("Noticias", listOf(mosaico("3")), clave = "noticias"),
            TvInicio.Estante("Porque viste «B»", listOf(mosaico("4")), clave = "vistos"),
            TvInicio.Estante("Música", listOf(mosaico("5")), clave = "musica")
        )
        val filtrados = TvInicio.aplicarPersonalizacionAEstantes(estantes, config)
        assertEquals(listOf("Música", "Porque viste «A»", "Porque viste «B»"), filtrados.map { it.titulo })

        val json = TvInicio.aJson(TvInicio.Armado("local", estantes, 1000L, 10L))
        val jsonFiltrado = TvInicio.aplicarPersonalizacionJson(json, config)
        val arr = jsonFiltrado.getJSONArray("e")
        assertEquals(3, arr.length())
        assertEquals("Música", arr.getJSONObject(0).getString("t"))
        assertEquals("Porque viste «A»", arr.getJSONObject(1).getString("t"))
        assertEquals("Porque viste «B»", arr.getJSONObject(2).getString("t"))
    }

    @Test
    fun toleraJsonCorruptoEnConfig() {
        val cfg = TvInicio.resolverConfig("{malo", "][")
        assertEquals(TvInicio.FILAS_POR_DEFECTO, cfg)
        assertTrue(cfg.all { it.visible })
    }
}
