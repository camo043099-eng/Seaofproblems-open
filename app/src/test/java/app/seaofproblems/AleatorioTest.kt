package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class AleatorioTest {
    private fun c(t: String, a: String) = ItemLista(t, a, 200, null, "u:$t", esMusica = true)
    @Test fun cola_de_10_desde_una_concreta() {
        val base = c("Base", "Ado")
        val resto = listOf(c("r1", "Zeta"), c("r2", "Yoasobi"), c("r3", "Ado"), c("r4", "Quien"), c("r5", "Eve"), c("r6", "Ado"), c("r7", "Otro"), c("r8", "Yoasobi"), c("r9", "Nadie"))
        // en el historial local, Yoasobi y Eve suenan junto a Ado
        val hist = listOf(c("h1", "Ado"), c("h2", "Yoasobi"), c("h3", "Eve"), c("h4", "Lejos"), c("h5", "Lejos2"), c("h6", "Lejos3"), c("h7", "Lejos4"))
        val cola = listOf(base) + AleatorioInteligente.ordenar(base, resto, hist, java.util.Random(7))
        println("COLA: " + cola.joinToString(" | ") { it.canal ?: "" })
        assertEquals(10, cola.size)
        assertEquals(listOf("Ado", "Ado"), cola.drop(1).take(2).map { it.canal })
        assertTrue(cola.drop(3).take(3).all { it.canal in setOf("Yoasobi", "Eve") })
    }
}
