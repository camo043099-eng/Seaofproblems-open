package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class PaqueteInterfazTest {
    @Test fun cortaConservaPendientesSinDupliSOP() {
        val texto = CuentaGoogle.faltantesTrasPasadaCorta("listas, historial", listOf("historial", "música"))
        assertEquals("listas, historial, música", texto)
        assertEquals("historial", CuentaGoogle.faltantesTrasPasadaCorta(null, listOf("historial")))
    }

    @Test fun diferidaPrevaleceSobreLaMarcaDeUnaPasadaAnterior() {
        val hechas = setOf("historial", "musica_hist", "listas")
        assertEquals(setOf("listas", "historial"), CuentaGoogle.seccionesReanudables(hechas, setOf("musica_hist")))
        assertEquals(setOf("listas"), CuentaGoogle.seccionesReanudables(hechas, setOf("historial", "musica_hist")))
        assertEquals(3, hechas.size)
    }

    @Test fun tresCambiosConcurrentesNoConfirmanLaMezcla() {
        var lectura = 0
        val item = ItemLista("t", "c", 10L, "", "https://example.invalid/v")
        val n = Almacen.mezclarEn({ "[]".padEnd(3 + lectura++) }, { fail("No debe sobrescribir") }, listOf(item))
        assertEquals(Almacen.DIFERIDO, n)
    }

    @Test fun loteInterrumpidoSeReofreceSinDuplicarElPrefijo() {
        var texto = "[]"
        val items = (1..3).map { ItemLista("t", "c", 10L, "", "https://example.invalid/$it") }
        fun pasada(fallar: Boolean) = Almacen.aplicarLoteRemoto {
            items.forEachIndexed { i, item ->
                if (fallar && i == 1) throw IllegalStateException()
                Almacen.mezclarEn({ texto }, { texto = it }, listOf(item))
            }
            true
        }
        assertFalse(pasada(true))
        assertFalse(Almacen.desdeRemoto())
        assertTrue(pasada(false))
        assertTrue(pasada(false))
        assertEquals(3, org.json.JSONArray(texto).length())
    }

    @Test fun recibirNoSilenciaAlHiloLocal() {
        assertFalse(Almacen.aplicarLoteRemoto {
            assertTrue(Almacen.desdeRemoto())
            val local = FutureTask<Boolean> { Almacen.desdeRemoto() }
            Thread(local).start()
            assertFalse(local.get(3, TimeUnit.SECONDS))
            false
        })
        assertFalse(Almacen.desdeRemoto())
    }

    @Test fun diagnosticoSeparaFasesYNoAdjuntaMensajesOriginales() {
        val error = java.io.IOException("detalle-solo-local")
        val a = FalloFuente.envolver(error, "búsqueda", "terminal")
        val b = FalloFuente.envolver(error, "apertura de audio", "copia local disponible")
        assertNotEquals(FalloFuente.claveGrupo(a.message!!, ""), FalloFuente.claveGrupo(b.message!!, ""))
        assertFalse(a.stackTraceToString().contains("detalle-solo-local"))
    }
}
