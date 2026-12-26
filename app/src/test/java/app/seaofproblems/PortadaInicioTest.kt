package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Test

class PortadaInicioTest {
    private fun video(id: String) = ItemLista(id, null, 10L, null, id)
    private fun fila(vararg ids: String) = video("fila").copy(estante = "shorts", hijos = ids.map { video(it) })

    @Test fun agrupaSinDuplicarYConservaElOrden() {
        val datos = listOf(fila("x","y"), fila("y","z"), video("1"), video("2"), video("3"), video("4"))
        val salida = ordenarInicio(datos)
        assertEquals(listOf("1","2","3","fila","4"), salida.map { it.url })
        assertEquals(listOf("x","y","z"), salida[3].hijos.map { it.url })
    }

    @Test fun sinVideosNoInventaPortada() {
        assertEquals(listOf(fila("x")), ordenarInicio(listOf(fila("x"))))
        assertEquals(emptyList<ItemLista>(), ordenarInicio(emptyList()))
    }
}
