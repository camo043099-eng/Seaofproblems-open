package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Test

class MotivoIntegridadTest {
    @Test fun listaConErrorSerializado() {
        val texto="""[403,"{\"reason\":\"SERVICE_DISABLED\",\"dato\":\"privado\"}"]"""
        assertEquals(false,texto.contains("\"SERVICE_DISABLED\""))
        assertEquals("lista_SERVICE_DISABLED",MotivoIntegridad.resumir(texto))
    }
    @Test fun comillasUnicodeYProteccionJson() {
        val texto="\uFEFF)]}'\n"+"""[403,"{\u0022status\u0022:\u0022PERMISSION_DENIED\u0022}"]"""
        assertEquals("lista_PERMISSION_DENIED",MotivoIntegridad.resumir(texto))
    }
    @Test fun indicaLimiteSinInterpretarElResto() {
        val texto="["+" ".repeat(8191)+"\"SERVICE_DISABLED\"]"
        assertEquals("lista_sin_motivo_reconocido_truncado",MotivoIntegridad.resumir(texto))
        assertEquals("lista_permiso_denegado_truncado",MotivoIntegridad.resumir("""[403,"Permission denied"]""",true))
    }
    @Test fun unNumeroSueltoNoDeterminaLaCausa() {
        assertEquals("lista_sin_motivo_reconocido",MotivoIntegridad.resumir("""[7,403,"desconocido"]"""))
    }
    @Test fun noCoincideConSubcadenaDeIdentificador() {
        assertEquals("lista_sin_motivo_reconocido",MotivoIntegridad.resumir("""["prefijo_SERVICE_DISABLED"]"""))
    }
    @Test fun soloCategorias() {
        val s="""{"error":{"status":"PERMISSION_DENIED","details":[{"reason":"API_KEY_SERVICE_BLOCKED","metadata":{"id":"privado"}}]}}"""
        assertEquals("objeto_API_KEY_SERVICE_BLOCKED_PERMISSION_DENIED",MotivoIntegridad.resumir(s))
    }
    @Test fun formatoDeLista() {
        assertEquals("lista_solicitante_sin_permiso",MotivoIntegridad.resumir("""[403,"The caller does not have permission."]"""))
    }
    @Test fun separarPermisoGenericoDeAutenticacionExplicita() {
        assertEquals("lista_permiso_denegado",MotivoIntegridad.resumir("""[403,"Permission denied."]"""))
        assertEquals("lista_autenticacion_requerida",MotivoIntegridad.resumir("""[403,"Login required"]"""))
        assertEquals("lista_IAM_PERMISSION_DENIED",MotivoIntegridad.resumir("""[403,"IAM_PERMISSION_DENIED"]"""))
        assertEquals("lista_ACCESS_DENIED",MotivoIntegridad.resumir("""[7,"Permission denied on the service.",[["type.googleapis.com/google.rpc.ErrorInfo",["ACCESS_DENIED","googleapis.com",[["service","waa-pa.googleapis.com"]]]]]]"""))
    }
    @Test fun mensajeNoConocidoNoSeCopia() {
        assertEquals("lista_sin_motivo_reconocido",MotivoIntegridad.resumir("""[403,"privado"]"""))
        assertEquals("sin_cuerpo",MotivoIntegridad.resumir(""))
        assertEquals("html",MotivoIntegridad.resumir("<html>privado</html>"))
    }
}
