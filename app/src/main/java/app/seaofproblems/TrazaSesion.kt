package app.seaofproblems

internal class TrazaSesion {
    var versionMovil:String?=null
    var evento:String?=null
    var visitante:String?=null
    private val eventos=mutableListOf<String>()
    fun paso(nombre:String) { eventos.add(nombre) }
    fun http(codigo:Int) = paso("http_"+codigo)
    fun fallo(e:Exception) {
        val m=e.message.orEmpty()
        paso(when {
            e is java.net.SocketTimeoutException -> "tiempo_red"
            e is java.io.IOException -> "transporte"
            e is org.json.JSONException -> "json_invalido"
            m.contains("no devolvió visitorData") -> "sin_visitante"
            m.startsWith("BotGuard Create sin") -> "respuesta_incompleta"
            m.startsWith("BotGuard Create devolvió") -> "formato_create"
            m.startsWith("No se pudo obtener la clave pública") -> "configuracion_ausente"
            m.startsWith("No se pudo cargar el script") -> "script_no_cargado"
            m.startsWith("VM BotGuard no inicializada") -> "vm_no_inicializada"
            m.startsWith("Excepción en VM") -> "error_vm"
            m.startsWith("BotGuard no entregó") -> if(m.contains("len=0")) "funcion_ausente_vacia" else "funcion_ausente"
            m.startsWith("BotGuard no inicializó") -> "inicializacion_fallida"
            m.startsWith("Fallo al acuñar") -> "emision_fallida"
            m.startsWith("WebView no disponible") -> "webview_no_disponible"
            m.startsWith("Tiempo agotado") -> "tiempo_webview"
            m.startsWith("BotGuard GenerateIT sin") -> "sin_integridad"
            m.contains("(HTTP ") -> "http_rechazado"
            else -> "error_local"
        })
    }
    fun resumen()=eventos.joinToString(" ")
}
