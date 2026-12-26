package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class MomentosGuardadosTest {

    @Test
    fun formateaTiemposCorrectamente() {
        assertEquals("0:00", MomentosGuardados.formatearTiempo(0L))
        assertEquals("0:00", MomentosGuardados.formatearTiempo(-500L))
        assertEquals("1:05", MomentosGuardados.formatearTiempo(65_000L))
        assertEquals("1:01:01", MomentosGuardados.formatearTiempo(3_661_000L))
        assertEquals("Momento 3:24", MomentosGuardados.etiquetaPorDefecto(204_000L))
    }

    @Test
    fun agregaLeeRenombraYBorraMomentos() {
        val m1 = MomentosGuardados.Momento(
            uid = "v1@12000_100",
            id = "abcdefghijk",
            titulo = "Concierto en vivo",
            canal = "Banda",
            miniatura = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
            segundoMs = 12_000L,
            etiqueta = "Intro",
            guardadoMs = 100L
        )
        val m2 = MomentosGuardados.Momento(
            uid = "v1@95000_200",
            id = "abcdefghijk",
            titulo = "Concierto en vivo",
            canal = "Banda",
            miniatura = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
            segundoMs = 95_000L,
            etiqueta = "Solo",
            guardadoMs = 200L,
            esMusica = true
        )

        var json = MomentosGuardados.agregarEnJson("[]", m1)
        json = MomentosGuardados.agregarEnJson(json, m2)

        val leidos = MomentosGuardados.parsearLista(json)
        assertEquals(2, leidos.size)
        // Más reciente primero
        assertEquals("Solo", leidos[0].etiqueta)
        assertEquals(95_000L, leidos[0].segundoMs)
        assertTrue(leidos[0].esMusica)
        assertEquals("Intro", leidos[1].etiqueta)

        // Renombrar
        val (renombradoJson, okRen) = MomentosGuardados.renombrarEnJson(json, m1.uid, "Inicio acústico")
        assertTrue(okRen)
        val trasRen = MomentosGuardados.parsearLista(renombradoJson)
        assertEquals("Inicio acústico", trasRen.first { it.uid == m1.uid }.etiqueta)

        // Borrar uno
        val (borradoJson, okDel) = MomentosGuardados.eliminarEnJson(renombradoJson, m2.uid)
        assertTrue(okDel)
        val trasDel = MomentosGuardados.parsearLista(borradoJson)
        assertEquals(1, trasDel.size)
        assertEquals(m1.uid, trasDel[0].uid)
    }

    @Test
    fun actualizaMismoVideoMismoSegundoSinDuplicar() {
        val m1 = MomentosGuardados.Momento("u1", "vid12345678", "Video", "Canal", "", 30_200L, "Vieja", 100L)
        val m2 = MomentosGuardados.Momento("u2", "vid12345678", "Video", "Canal", "", 30_800L, "Nueva", 200L)
        val json = MomentosGuardados.agregarEnJson(MomentosGuardados.agregarEnJson("[]", m1), m2)
        val lista = MomentosGuardados.parsearLista(json)
        assertEquals(1, lista.size)
        assertEquals("Nueva", lista[0].etiqueta)
    }

    @Test
    fun toleraJsonInvalido() {
        assertTrue(MomentosGuardados.parsearLista("no es json").isEmpty())
        val (_, okDel) = MomentosGuardados.eliminarEnJson("[]", "inexistente")
        assertFalse(okDel)
        val (_, okRen) = MomentosGuardados.renombrarEnJson("[]", "inexistente", "   ")
        assertFalse(okRen)
    }
}
