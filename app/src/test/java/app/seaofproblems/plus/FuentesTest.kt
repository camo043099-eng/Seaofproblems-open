package app.seaofproblems.plus

import org.junit.Assert.*
import org.junit.Test

class FuentesTest {
    private val fuente = Fuente("uno", "Biblioteca", "https://example.org/")
    private val original = Grabacion("Atardecer", "Música de prueba", 211, "TEST01")

    @Test fun cuarentenaEsPersistente() {
        val conDos = fuente.resultado(false).resultado(false)
        assertTrue(conDos.disponible)
        val bloqueada = conDos.resultado(false)
        assertFalse(bloqueada.disponible)
        assertEquals(bloqueada, bloqueada.resultado(true))
        assertTrue(bloqueada.copy(fallos = 0).disponible)
    }

    @Test fun recuperacionAntesDelLimite() {
        assertEquals(fuente, fuente.resultado(false).resultado(true))
    }

    @Test fun apagarNoCambiaLosPermisos() {
        val inactiva = fuente.copy(activa = false, buscar = false)
        assertFalse(inactiva.disponible)
        assertEquals(inactiva, inactiva.resultado(false))
        assertFalse(inactiva.copy(activa = true).buscar)
    }

    @Test fun validaDuracionYAutor() {
        assertTrue(original.coincide(original.copy(seg = 214, artista = "MUSICA DE PRUEBA")))
        assertFalse(original.coincide(original.copy(seg = 215)))
        assertFalse(original.coincide(original.copy(seg = 0)))
        assertFalse(original.coincide(original.copy(artista = "")))
    }

    @Test fun descartaMuestrasYVersionesDistintas() {
        assertFalse(original.coincide(original.copy(muestra = true)))
        assertFalse(original.coincide(original.copy(isrc = "TEST02")))
        assertFalse(original.coincide(original.copy(titulo = "Atardecer (Live)")))
        assertFalse(original.coincide(original.copy(titulo = "Atardecer Remix")))
    }
}
