package app.seaofproblems

/**
 * Pieza C1: coordinador de recuperación ante fallos de fuente (HTTP 403/410 URL caducada y pérdida
 * de red) compartido por PRO y AVANZADO.
 *
 * Orden exigido:
 * 1) Si no hay red: usar almacén sin conexión si existe en música; si no, reportar red (nunca «url caducada»).
 * 2) Con red ante URL caducada: pedir dirección fresca con reintentos acotados (máximo 2, con espera corta)
 *    conservando posición, cola, calidad/techo, subtítulos, velocidad y letra.
 * 3) Si la dirección fresca no salva: en música probar otra ruta de audio y luego almacén; en video
 *    descartar variante HLS fija/auto, bajar calidad en silencio respetando techo de rendimiento (1080p)
 *    y como último recurso usar flujo progresivo.
 * 4) Solo cuando todas las rutas fallan se avisa y se registra error; toda recuperación exitosa queda
 *    silenciosa para el usuario y no genera reporte de error.
 */
object RecuperacionFuente {

    const val MAX_REINTENTOS_URL_CADUCADA = 2
    const val ESPERA_REINTENTO_MS = 450L
    const val REINICIO_TRAS_SONAR_MS = 25_000L

    private val ESCALONES_CALIDAD = listOf(1080, 720, 480, 360, 240)

    enum class Paso403 {
        SIN_RED_ALMACEN,
        SIN_RED_ERROR,
        REFRESCAR_URL,
        OTRA_RUTA_MUSICA,
        ALMACEN_MUSICA,
        DESCARTAR_HLS,
        BAJAR_CALIDAD_SILENCIOSA,
        FLUJO_PROGRESIVO,
        SIN_SALIDA
    }

    data class Decision403(
        val paso: Paso403,
        val esperaMs: Long = 0L,
        val nuevaAlturaVideo: Int? = null
    )

    /** Calcula la siguiente altura más baja permitida por el techo (ej. 1080p en modo rendimiento). */
    fun siguienteAlturaSilenciosa(actualAltura: Int?, techoPermitido: Int?): Int? {
        val tope = techoPermitido ?: Int.MAX_VALUE
        val ref = actualAltura?.takeIf { it > 0 } ?: 1080
        return ESCALONES_CALIDAD.firstOrNull { it <= tope && it < ref }
    }

    fun planificarPaso403(
        esMusica: Boolean,
        hayRed: Boolean,
        intentosFrescaUsados: Int,
        tieneOtraRutaMusica: Boolean,
        tieneEnAlmacen: Boolean,
        tieneHlsFijadaOAuto: Boolean,
        actualAlturaVideo: Int?,
        techoPermitidoVideo: Int?,
        dashPropioDisponible: Boolean,
        progresivoYaIntentado: Boolean
    ): Decision403 {
        if (!hayRed) {
            return if (esMusica && tieneEnAlmacen) {
                Decision403(Paso403.SIN_RED_ALMACEN)
            } else {
                Decision403(Paso403.SIN_RED_ERROR)
            }
        }
        if (intentosFrescaUsados < MAX_REINTENTOS_URL_CADUCADA) {
            val espera = if (intentosFrescaUsados == 0) 0L else ESPERA_REINTENTO_MS
            return Decision403(Paso403.REFRESCAR_URL, esperaMs = espera)
        }
        if (esMusica) {
            if (tieneOtraRutaMusica) return Decision403(Paso403.OTRA_RUTA_MUSICA)
            if (tieneEnAlmacen) return Decision403(Paso403.ALMACEN_MUSICA)
            return Decision403(Paso403.SIN_SALIDA)
        }
        if (tieneHlsFijadaOAuto) return Decision403(Paso403.DESCARTAR_HLS)
        val bajada = siguienteAlturaSilenciosa(actualAlturaVideo, techoPermitidoVideo)
        if (bajada != null) return Decision403(Paso403.BAJAR_CALIDAD_SILENCIOSA, nuevaAlturaVideo = bajada)
        if (dashPropioDisponible && !progresivoYaIntentado) return Decision403(Paso403.FLUJO_PROGRESIVO)
        return Decision403(Paso403.SIN_SALIDA)
    }

    /**
     * Ejecuta la recuperación completa sobre una sesión simulable para verificar en pruebas unitarias
     * el orden exacto de pasos, preservación de estado, cero avisos al recuperarse y aviso único en fallo total.
     */
    data class EstadoSimulado(
        val esMusica: Boolean,
        var hayRed: Boolean = true,
        var posicionMs: Long = 0L,
        var cola: MutableList<String> = mutableListOf(),
        var colaIdx: Int = 0,
        var subtitulo: String? = null,
        var velocidad: Float = 1f,
        var letraActiva: Boolean = false,
        var alturaVideo: Int? = 1080,
        var techoVideo: Int? = 1080,
        var tieneHls: Boolean = false,
        var dashPropio: Boolean = false,
        var progresivoIntentado: Boolean = false,
        var tieneOtraRutaMusica: Boolean = false,
        var tieneEnAlmacen: Boolean = false
    )

    fun simularRecuperacion(
        estado: EstadoSimulado,
        refrescarSalva: (Int) -> Boolean,
        otraRutaMusicaSalva: () -> Boolean = { false },
        almacenSalva: () -> Boolean = { false },
        descartarHlsSalva: () -> Boolean = { false },
        bajarCalidadSalva: (Int) -> Boolean = { false },
        progresivoSalva: () -> Boolean = { false }
    ): ResultSimulado {
        var intentosFresca = 0
        val historial = mutableListOf<Paso403>()
        while (true) {
            val d = planificarPaso403(
                esMusica = estado.esMusica,
                hayRed = estado.hayRed,
                intentosFrescaUsados = intentosFresca,
                tieneOtraRutaMusica = estado.tieneOtraRutaMusica,
                tieneEnAlmacen = estado.tieneEnAlmacen,
                tieneHlsFijadaOAuto = estado.tieneHls,
                actualAlturaVideo = estado.alturaVideo,
                techoPermitidoVideo = estado.techoVideo,
                dashPropioDisponible = estado.dashPropio,
                progresivoYaIntentado = estado.progresivoIntentado
            )
            historial.add(d.paso)
            when (d.paso) {
                Paso403.SIN_RED_ALMACEN -> {
                    if (almacenSalva()) return ResultSimulado(recuperado = true, pasos = historial, erroresReportados = 0)
                    estado.tieneEnAlmacen = false
                }
                Paso403.SIN_RED_ERROR -> {
                    return ResultSimulado(recuperado = false, pasos = historial, erroresReportados = 1, motivoFinal = FalloFuente.RED)
                }
                Paso403.REFRESCAR_URL -> {
                    intentosFresca++
                    if (refrescarSalva(intentosFresca)) {
                        return ResultSimulado(recuperado = true, pasos = historial, erroresReportados = 0)
                    }
                }
                Paso403.OTRA_RUTA_MUSICA -> {
                    estado.tieneOtraRutaMusica = false
                    if (otraRutaMusicaSalva()) {
                        return ResultSimulado(recuperado = true, pasos = historial, erroresReportados = 0)
                    }
                }
                Paso403.ALMACEN_MUSICA -> {
                    estado.tieneEnAlmacen = false
                    if (almacenSalva()) {
                        return ResultSimulado(recuperado = true, pasos = historial, erroresReportados = 0)
                    }
                }
                Paso403.DESCARTAR_HLS -> {
                    estado.tieneHls = false
                    if (descartarHlsSalva()) {
                        return ResultSimulado(recuperado = true, pasos = historial, erroresReportados = 0)
                    }
                }
                Paso403.BAJAR_CALIDAD_SILENCIOSA -> {
                    val h = d.nuevaAlturaVideo!!
                    estado.alturaVideo = h
                    if (bajarCalidadSalva(h)) {
                        return ResultSimulado(recuperado = true, pasos = historial, erroresReportados = 0)
                    }
                }
                Paso403.FLUJO_PROGRESIVO -> {
                    estado.progresivoIntentado = true
                    if (progresivoSalva()) {
                        return ResultSimulado(recuperado = true, pasos = historial, erroresReportados = 0)
                    }
                }
                Paso403.SIN_SALIDA -> {
                    return ResultSimulado(recuperado = false, pasos = historial, erroresReportados = 1, motivoFinal = FalloFuente.URL_CADUCADA)
                }
            }
        }
    }

    data class ResultSimulado(
        val recuperado: Boolean,
        val pasos: List<Paso403>,
        val erroresReportados: Int,
        val motivoFinal: String? = null
    )

    /** Determina si una excepción corresponde a un rechazo HTTP de la fuente (403/410/429). */
    fun esRechazoFuente(t: Throwable): Boolean {
        var c: Throwable? = t
        var pasos = 0
        while (c != null && pasos < 8) {
            val msg = c.message.orEmpty()
            if (msg.contains("403") || msg.contains("410") || msg.contains("429") ||
                msg.contains("Forbidden", ignoreCase = true) ||
                msg.contains("ReCaptcha", ignoreCase = true)
            ) {
                return true
            }
            c = c.cause
            pasos++
        }
        return false
    }

    /**
     * Ejecuta una búsqueda (p. ej. música) reintentando automáticamente hasta [maxReintentos] veces
     * solo si falla por rechazo de la fuente (403/429). Errores de otro tipo no se reintentan.
     */
    fun <T> ejecutarBusquedaConReintento(
        permitirReintento: Boolean,
        maxReintentos: Int = MAX_REINTENTOS_URL_CADUCADA,
        esRechazo: (Throwable) -> Boolean = ::esRechazoFuente,
        esperar: (Long) -> Unit = { ms -> try { Thread.sleep(ms) } catch (_: InterruptedException) {} },
        alReintentar: (Int, Throwable) -> Unit = { _, _ -> },
        bloque: () -> T
    ): T {
        var intento = 0
        while (true) {
            try {
                return bloque()
            } catch (e: Throwable) {
                if (!permitirReintento || intento >= maxReintentos || !esRechazo(e)) throw e
                intento++
                alReintentar(intento, e)
                esperar(ESPERA_REINTENTO_MS * intento)
            }
        }
    }

    /** Mensaje claro en español al agotar reintentos, sin culpar la conexión del usuario. */
    fun mensajeErrorFinal(causaRealToken: String?, reintentosHechos: Int = MAX_REINTENTOS_URL_CADUCADA): String {
        val sufijoCausa = causaRealToken?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return if (reintentosHechos > 0) {
            "La fuente rechazó la reproducción tras $reintentosHechos reintentos$sufijoCausa. Prueba otro video o intenta más tarde."
        } else {
            "Este contenido no está disponible ahora$sufijoCausa. Prueba más tarde."
        }
    }
}
