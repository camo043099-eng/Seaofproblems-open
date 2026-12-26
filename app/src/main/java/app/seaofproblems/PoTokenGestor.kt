package app.seaofproblems

/**
 * Pieza 2: gestor puro (sin clases de Android) de caché, expiración y renovación ante 403
 * para los poTokens propios de SOP.
 *
 * - Mantiene caché del token de integridad / sesión hasta que expire (con margen de seguridad).
 * - Mantiene caché LRU acotada por videoId para evitar invocar el WebView repetidamente.
 * - Ante HTTP 403 invalida el token del video y, si persiste, fuerza renovación completa de integridad.
 * - Si la generación falla, registra la causa real en español (sin culpar la red del usuario) y
 *   devuelve null para que SOP continúe funcionando sin token.
 */
class PoTokenGestor(
    private val ahora: () -> Long = { System.currentTimeMillis() },
    private val topeVideos: Int = 64
) {
    data class TokenMinteado(
        val visitorData: String,
        val playerRequestPoToken: String,
        val streamingDataPoToken: String,
        val expiraEnMs: Long
    )

    companion object {
        const val TTL_POR_DEFECTO_SEG = 6 * 3600L
        const val MARGEN_EXPIRACION_MS = 60_000L
        const val UMBRAL_403_INTEGRIDAD = 2
        const val MAX_REINTENTOS_ACUNADOR = 3
    }

    private val cerrojo = Any()
    private val cacheVideos = object : LinkedHashMap<String, TokenMinteado>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TokenMinteado>?): Boolean =
            size > topeVideos
    }

    @Volatile
    var tokenSesion: TokenMinteado? = null
        private set

    @Volatile
    var ultimoErrorReal: String? = null
        private set

    @Volatile
    private var fallos403Seguidos = 0

    @Volatile
    private var integridadExpiraEnMs = 0L

    private fun vigente(t: TokenMinteado?): Boolean {
        if (t == null) return false
        return ahora() < (t.expiraEnMs - MARGEN_EXPIRACION_MS)
    }

    /**
     * Devuelve un token vigente para [videoId] (o de sesión si está vacío), generando uno nuevo
     * mediante [generador] solo si no existe en caché o ya expiró.
     * Si [generador] falla, guarda la causa real en [ultimoErrorReal] y devuelve null.
     */
    fun obtener(
        videoId: String,
        generador: (String) -> TokenMinteado?
    ): TokenMinteado? {
        val clave = videoId.trim()
        synchronized(cerrojo) {
            if (clave.isNotEmpty()) {
                val enCache = cacheVideos[clave]
                if (vigente(enCache)) return enCache
                cacheVideos.remove(clave)
            } else if (vigente(tokenSesion)) {
                return tokenSesion
            }
        }

        return synchronized(cerrojo) {
            if (clave.isNotEmpty()) {
                val enCache = cacheVideos[clave]
                if (vigente(enCache)) return@synchronized enCache
            } else if (vigente(tokenSesion)) {
                return@synchronized tokenSesion
            }

            try {
                val nuevo = generador(clave)
                if (nuevo == null) {
                    if (ultimoErrorReal.isNullOrBlank()) {
                        ultimoErrorReal = "El generador de poToken devolvió vacío"
                    }
                    return@synchronized null
                }
                ultimoErrorReal = null
                fallos403Seguidos = 0
                integridadExpiraEnMs = nuevo.expiraEnMs
                if (clave.isNotEmpty()) {
                    cacheVideos[clave] = nuevo
                }
                if (tokenSesion == null || !vigente(tokenSesion)) {
                    tokenSesion = nuevo
                }
                nuevo
            } catch (t: Throwable) {
                ultimoErrorReal = describirError(t)
                null
            }
        }
    }

    /** Registra un fallo explícito externo (por ejemplo, timeout o falta de WebView). */
    fun registrarError(causa: String) {
        ultimoErrorReal = causa.ifBlank { "Error desconocido al generar poToken" }
    }

    /**
     * Invalida el token tras recibir HTTP 403.
     * Borra la entrada del video afectado; tras [UMBRAL_403_INTEGRIDAD] rechazos seguidos
     * (o si [videoId] es nulo/vacío), limpia toda la caché para forzar nueva sesión BotGuard.
     */
    fun invalidarPor403(videoId: String?) {
        synchronized(cerrojo) {
            fallos403Seguidos++
            val clave = videoId?.trim().orEmpty()
            if (clave.isNotEmpty()) {
                cacheVideos.remove(clave)
            }
            if (clave.isEmpty() || fallos403Seguidos >= UMBRAL_403_INTEGRIDAD) {
                cacheVideos.clear()
                tokenSesion = null
                integridadExpiraEnMs = 0L
                fallos403Seguidos = 0
            }
        }
    }

    /**
     * Invalida toda la sesión y caché de integridad de inmediato (p. ej. al descartar un acuñador rechazado).
     */
    fun invalidarSesionCompleta() {
        synchronized(cerrojo) {
            cacheVideos.clear()
            tokenSesion = null
            integridadExpiraEnMs = 0L
            fallos403Seguidos = 0
        }
    }

    /**
     * Obtiene un token permitiendo descartar el acuñador completo y re-acuñar desde uno nuevo
     * hasta [maxIntentos] veces ante rechazo, excepción o token vacío.
     */
    fun obtenerConReintentoAcunador(
        videoId: String,
        maxIntentos: Int = MAX_REINTENTOS_ACUNADOR,
        descartarAcunador: () -> Unit,
        alDescartar: (Int) -> Unit = {},
        generador: (String, Int) -> TokenMinteado?
    ): TokenMinteado? {
        val clave = videoId.trim()
        val tope = maxIntentos.coerceAtLeast(1)
        for (intento in 1..tope) {
            try {
                val nuevo = generador(clave, intento)
                if (nuevo != null) {
                    synchronized(cerrojo) {
                        ultimoErrorReal = null
                        fallos403Seguidos = 0
                        integridadExpiraEnMs = nuevo.expiraEnMs
                        if (clave.isNotEmpty()) cacheVideos[clave] = nuevo
                        tokenSesion = nuevo
                    }
                    return nuevo
                }
                ultimoErrorReal = "El acuñador devolvió vacío (intento $intento/$tope)"
            } catch (t: Throwable) {
                ultimoErrorReal = describirError(t)
            }
            invalidarSesionCompleta()
            descartarAcunador()
            alDescartar(intento)
        }
        return null
    }

    fun limpiar() {
        synchronized(cerrojo) {
            cacheVideos.clear()
            tokenSesion = null
            integridadExpiraEnMs = 0L
            fallos403Seguidos = 0
            ultimoErrorReal = null
        }
    }

    fun cantidadEnCache(): Int = synchronized(cerrojo) { cacheVideos.size }

    fun integridadVigente(): Boolean = synchronized(cerrojo) {
        ahora() < (integridadExpiraEnMs - MARGEN_EXPIRACION_MS)
    }

    private fun describirError(t: Throwable): String {
        val msg = t.message?.trim().orEmpty()
        return if (msg.isNotEmpty()) msg else "Fallo en BotGuard (${t.javaClass.simpleName})"
    }
}
