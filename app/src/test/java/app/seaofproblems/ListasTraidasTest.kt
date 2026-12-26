package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class ListasTraidasTest {
    private fun p(id: String) = Spotify.Pista(id, "t$id", "a$id", 200_000, null)
    private fun par(t: Spotify.Tipo) = Spotify.Emparejo(t, Spotify.Candidato("u", "x", null, 200))

    @Test fun refrescarAgregaSoloLoNuevoYConservaParejas() {
        val col = Spotify.Coleccion("playlist", "X", "Lista", "", null, listOf(p("1"), p("2")), false).also { it.anunciadas = 2 }
        val res = arrayOf<Spotify.Emparejo?>(par(Spotify.Tipo.EMPAREJADA), par(Spotify.Tipo.RESPALDO))
        val fresca = Spotify.Coleccion("playlist", "X", "Lista nueva", "", null, listOf(p("1"), p("2"), p("3")), false).also { it.anunciadas = 5 }
        val (unida, parejas, nuevas) = ListasTraidas.fusionar(col, res, fresca)
        assertEquals(1, nuevas)
        assertEquals(listOf("1", "2", "3"), unida.pistas.map { it.id })
        assertEquals(Spotify.Tipo.EMPAREJADA, parejas[0]?.tipo)
        assertEquals(Spotify.Tipo.RESPALDO, parejas[1]?.tipo)
        assertNull(parejas[2])
        assertEquals(5, unida.anunciadas)
    }

    @Test fun refrescarSinNovedadesNoCambiaNada() {
        val col = Spotify.Coleccion("playlist", "X", "L", "", null, listOf(p("1")), false)
        val (unida, parejas, nuevas) = ListasTraidas.fusionar(col, arrayOf(par(Spotify.Tipo.EMPAREJADA)), col)
        assertEquals(0, nuevas); assertEquals(1, unida.pistas.size); assertEquals(1, parejas.size)
    }

    @Test fun refrescarNoVuelveATraerLoQuitado() {
        val col = Spotify.Coleccion("playlist", "X", "L", "", null, listOf(p("1")), false).also { it.descartadas = setOf("2") }
        val fresca = Spotify.Coleccion("playlist", "X", "L", "", null, listOf(p("1"), p("2"), p("3")), false)
        val (unida, _, nuevas) = ListasTraidas.fusionar(col, arrayOf(par(Spotify.Tipo.EMPAREJADA)), fresca)
        assertEquals(1, nuevas); assertEquals(listOf("1", "3"), unida.pistas.map { it.id }); assertEquals(setOf("2"), unida.descartadas)
    }
}
