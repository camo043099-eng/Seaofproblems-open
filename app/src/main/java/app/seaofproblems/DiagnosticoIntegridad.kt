package app.seaofproblems

import java.io.File

/** Solo admite categorías cerradas. Nunca devuelve texto procedente de la respuesta. */
internal object MotivoIntegridad {
    private val categorias=listOf(
        "API_KEY_SERVICE_BLOCKED","API_KEY_HTTP_REFERRER_BLOCKED","API_KEY_ANDROID_APP_BLOCKED",
        "API_KEY_IP_ADDRESS_BLOCKED","API_KEY_INVALID","API_KEY_EXPIRED","SERVICE_DISABLED",
        "CONSUMER_INVALID","ACCESS_TOKEN_SCOPE_INSUFFICIENT","RATE_LIMIT_EXCEEDED",
        "QUOTA_EXCEEDED","BILLING_DISABLED","UNAUTHENTICATED","RESOURCE_EXHAUSTED","PERMISSION_DENIED",
        "ACCESS_DENIED","IAM_PERMISSION_DENIED","ACCESS_TOKEN_EXPIRED","CREDENTIALS_MISSING","API_KEY_NOT_FOUND",
        "SERVICE_NOT_VISIBLE","CONSUMER_SUSPENDED","LOCATION_POLICY_VIOLATED"
    )
    const val LIMITE=8192L

    /** Desescapa solo delimitadores. No deserializa objetos o listas de profundidad desconocida. */
    private fun delimitadores(s:String):String {
        var actual=s.replace("\\u0022","\"")
        repeat(3) {
            val siguiente=actual.replace("\\\"","\"").replace("\\\\","\\")
            if(siguiente==actual) return actual
            actual=siguiente
        }
        return actual
    }

    fun resumir(texto:String, truncado:Boolean=false):String {
        val s=texto.take(LIMITE.toInt()).removePrefix("\uFEFF").trimStart().removePrefix(")]}'").trimStart()
        val etiqueta=clasificar(s)
        return if(truncado || texto.length>LIMITE) etiqueta+"_truncado" else etiqueta
    }

    private fun clasificar(s:String):String {
        if(s.isBlank()) return "sin_cuerpo"
        if(s.startsWith("<")) return "html"
        val normal=delimitadores(s).uppercase(java.util.Locale.ROOT)
        val tipo=when(s.first()) {
            '{' -> "objeto"
            '[' -> "lista"
            else -> "texto"
        }
        val exactas=categorias.filter { normal.contains("\"$it\"") }
        if(exactas.isNotEmpty()) return tipo+"_"+exactas.joinToString("_")
        val motivo=when {
            "REQUESTS TO THIS API" in normal && "ARE BLOCKED" in normal -> "servicio_bloqueado"
            "API KEY NOT VALID" in normal -> "clave_invalida"
            "UNREGISTERED CALLERS" in normal -> "cliente_no_registrado"
            "AUTHENTICATION IS REQUIRED" in normal || "LOGIN REQUIRED" in normal -> "autenticacion_requerida"
            "INSUFFICIENT AUTHENTICATION SCOPES" in normal -> "alcance_insuficiente"
            "CALLER DOES NOT HAVE PERMISSION" in normal -> "solicitante_sin_permiso"
            "PERMISSION DENIED" in normal -> "permiso_denegado"
            "ACCESS DENIED" in normal -> "acceso_denegado"
            "INVALID ARGUMENT" in normal -> "argumento_invalido"
            "QUOTA EXCEEDED" in normal -> "cuota_excedida"
            "REFERER" in normal && "BLOCKED" in normal -> "origen_bloqueado"
            else -> "sin_motivo_reconocido"
        }
        return tipo+"_"+motivo
    }
}

/** Una marca local de un solo uso habilita la observación pasiva del primer vídeo. */
internal object DiagnosticoIntegridad {
    private var video:String?=null
    private var inicio=0L
    private var archivo:File?=null
    private var total=0

    @Synchronized fun abrir(id:String,dir:File?):TrazaSesion? {
        if(dir==null || id.isBlank()) return null
        if(video==null && File(dir,"medir-sesion.una").delete()) {
            inicio=android.os.SystemClock.elapsedRealtime()
            video=id
            total=0
            archivo=File(dir,"medir-sesion.txt").also { it.writeText("") }
        }
        if(video!=null && android.os.SystemClock.elapsedRealtime()-inicio>30000) {
            video=null
            archivo=null
        }
        if(id!=video || total>=6) return null
        total++
        return TrazaSesion()
    }
    @Synchronized fun registrar(t:TrazaSesion,emitido:Boolean) {
        archivo?.appendText(t.resumen()+" proveedor="+(if(emitido) "con_token" else "sin_token")+"\n")
    }
}
