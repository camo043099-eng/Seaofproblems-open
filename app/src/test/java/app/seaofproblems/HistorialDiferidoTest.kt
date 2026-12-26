package app.seaofproblems

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hallazgo 1 de la auditoría de b10ca8c: con el heap crítico, la mezcla del historial devolvía 0 («nada nuevo») y la
 * sincronización daba la página por hecha (anclas, vistos y contadores avanzados, sección cerrada). Ahora devuelve
 * [Almacen.DIFERIDO] y no avanza nada, para que la página pueda volver a mezclarse entera.
 * Sin Android: la mezcla se simula con una lambda y el heap con [Almacen.sondaHeapCritico].
 */
class HistorialDiferidoTest {
    private fun yt(i: Int) = "https://www.youtube.com/watch?v=v" + i.toString().padStart(10, '0')
    private fun item(i: Int, musica: Boolean = false) = ItemLista("t$i", "c", 100L, "m", yt(i), esMusica = musica)
    private fun clave(i: Int, musica: Boolean = false) = Almacen.claveHistorial(yt(i), musica)

    private val sondaOriginal = Almacen.sondaHeapCritico
    @After fun restaurar() { Almacen.sondaHeapCritico = sondaOriginal }

    private class Escenario {
        val vistos: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        val anclas: MutableList<String> = java.util.Collections.synchronizedList(ArrayList<String>())
        val contador = AtomicInteger(0)
        var llamadas = 0
        var ultimasAnclasRecibidas: List<String> = emptyList()
        var ultimosItems: List<ItemLista> = emptyList()
    }

    private fun aplicar(e: Escenario, raw: List<ItemLista>, respuesta: (List<ItemLista>) -> Int): Int =
        CuentaGoogle.aplicarPaginaHistorial(raw, e.vistos, e.anclas, e.contador) { items, anclas ->
            e.llamadas++; e.ultimasAnclasRecibidas = anclas; e.ultimosItems = items
            respuesta(items)
        }

    @Test fun diferidoNoEsCeroNiSePuedeSumarComoConteo() {
        assertTrue(Almacen.DIFERIDO < 0)
        assertNotEquals(0, Almacen.DIFERIDO)
    }

    @Test fun elCriterioDeHeapCriticoExigeHeapLlenoYYaCrecido() {
        val tope = 256L * 1024 * 1024
        assertTrue(Almacen.heapCritico(usado = (tope * 0.90).toLong(), reservado = (tope * 0.96).toLong(), tope = tope))
        assertFalse(Almacen.heapCritico(usado = (tope * 0.87).toLong(), reservado = tope, tope = tope))                       // aún con holgura
        assertFalse(Almacen.heapCritico(usado = (tope * 0.90).toLong(), reservado = (tope * 0.90).toLong(), tope = tope))     // el heap todavía puede crecer
    }

    @Test fun conHeapHolgadoLaPaginaSeMezclaYAvanzaTodo() {
        val e = Escenario()
        val pagina = (1..5).map { item(it) }
        val n = aplicar(e, pagina) { it.size }
        assertEquals(5, n)
        assertEquals(5, e.contador.get())
        assertEquals((1..5).map { clave(it) }.toSet(), e.vistos.toSet())
        // anclas = las 3 últimas de la página, de la más reciente a la más antigua (misma regla que ultimasClavesHist)
        assertEquals(listOf(clave(5), clave(4), clave(3)), e.anclas.toList())
    }

    @Test fun conHeapCriticoNoAvanzaNadaYDevuelveDiferido() {
        val e = Escenario()
        e.anclas.addAll(listOf("ancla-previa-1", "ancla-previa-2"))
        e.contador.set(7)
        val vistosPrevios = setOf(clave(100))
        e.vistos.addAll(vistosPrevios)

        val n = aplicar(e, (1..5).map { item(it) }) { Almacen.DIFERIDO }

        assertEquals(Almacen.DIFERIDO, n)
        assertEquals(listOf("ancla-previa-1", "ancla-previa-2"), e.anclas.toList())   // anclas intactas
        assertEquals(7, e.contador.get())                                              // contador intacto
        assertEquals(vistosPrevios, e.vistos.toSet())                                  // vistos como antes: la página no queda «vista»
    }

    @Test fun laMismaPaginaDiferidaSePuedeVolverAMezclarEntera() {
        val e = Escenario()
        val pagina = (1..4).map { item(it) }
        assertEquals(Almacen.DIFERIDO, aplicar(e, pagina) { Almacen.DIFERIDO })
        // el heap se recupera: la misma página llega otra vez y NO se descarta como duplicada
        val n = aplicar(e, pagina) { it.size }
        assertEquals(4, n)
        assertEquals(2, e.llamadas)
        assertEquals(4, e.ultimosItems.size)
        assertEquals(4, e.contador.get())
    }

    @Test fun alDiferirSoloSeSueltanLasClavesDeEstaPaginaNoLasDeAntes() {
        val e = Escenario()
        e.vistos.add(clave(1))                       // ya vista en una página anterior
        val pagina = listOf(item(1), item(2))        // la 1 se filtra como duplicada; solo la 2 va a mezclar
        val n = aplicar(e, pagina) { assertEquals(listOf(clave(2)), it.map { x -> Almacen.claveHistorial(x.url, x.esMusica) }); Almacen.DIFERIDO }
        assertEquals(Almacen.DIFERIDO, n)
        assertEquals(setOf(clave(1)), e.vistos.toSet())
    }

    @Test fun laMezclaRecibeUnaCopiaDeLasAnclasActualesYNoLasMuta() {
        val e = Escenario()
        e.anclas.addAll(listOf("a1", "a2"))
        aplicar(e, listOf(item(9))) { 1 }
        assertEquals(listOf("a1", "a2"), e.ultimasAnclasRecibidas)     // las de antes de esta página
        assertEquals(listOf(clave(9)), e.anclas.toList())              // y ahora las de esta
    }

    @Test fun unaPaginaYaVistaNoLlamaALaMezclaNiTocaNada() {
        val e = Escenario()
        e.vistos.addAll(listOf(clave(1), clave(2)))
        e.anclas.add("a1"); e.contador.set(3)
        val n = aplicar(e, listOf(item(1), item(2))) { fail("no debe mezclar"); 0 }
        assertEquals(0, n)
        assertEquals(0, e.llamadas)
        assertEquals(listOf("a1"), e.anclas.toList()); assertEquals(3, e.contador.get())
    }

    @Test fun lasPaginasDeMusicaUsanLaClaveDeMusica() {
        val e = Escenario()
        val n = aplicar(e, listOf(item(1, musica = true))) { it.size }
        assertEquals(1, n)
        assertEquals(setOf(clave(1, musica = true)), e.vistos.toSet())
        assertNotEquals(clave(1, musica = false), clave(1, musica = true))
    }
}
