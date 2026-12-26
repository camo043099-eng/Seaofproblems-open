package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Test

class TrazaSesionTest {
    @Test fun falloPosteriorConservaFaseSinFiltrarDatos() {
        val t=TrazaSesion()
        t.visitante="valor-no-publicable"
        t.paso("visitor_id")
        t.http(200)
        t.paso("webview")
        t.fallo(IllegalStateException("Excepción en VM BotGuard: privado"))
        assertEquals("visitor_id http_200 webview error_vm",t.resumen())
    }
    @Test fun falloDesconocidoNoSeConfundeConSesion() {
        val t=TrazaSesion()
        t.fallo(IllegalStateException("privado"))
        assertEquals("error_local",t.resumen())
    }
}
