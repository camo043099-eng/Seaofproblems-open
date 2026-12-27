package app.seaofproblems

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Funciones avanzadas de audio para SOP (sin marcas de terceros en UI):
 * - Envolvente (Virtualizer M/S + retardo breve de sala)
 * - Refuerzo de graves (BassBoost dinámico sub-grave)
 * - Hi-Res puro (bypass directo para FLAC/PCM ≥ 24 bits)
 * - ReplayGain fino (Apagado / Pista / Álbum / Inteligente + preamplificación + anti-recorte)
 * - Realce automático según bitrate real
 * - Medidor de energía de 8 bandas (sin asignaciones en hilo de audio)
 * - Curva de respuesta de frecuencia calculada en dB (20 Hz .. 20 kHz)
 * - «Sin EQ en altavoz»
 */
object EqAvanzado {
    const val RG_OFF = 0
    const val RG_PISTA = 1
    const val RG_ALBUM = 2
    const val RG_INTELIGENTE = 3

    val FRECS_8_BANDAS = doubleArrayOf(60.0, 170.0, 350.0, 700.0, 1400.0, 3000.0, 6000.0, 12000.0)
    val ETIQUETAS_8_BANDAS = arrayOf("60", "170", "350", "700", "1.4k", "3k", "6k", "12k")

    @Volatile var virtualizer: Double = 0.0
    @Volatile var bassBoost: Double = 0.0
    @Volatile var hiResBypass: Boolean = false
    @Volatile var sinEqEnAltavoz: Boolean = false
    @Volatile var realceAutoBitrate: Boolean = false
    @Volatile var bitrateActualKbps: Int = 0
    @Volatile var rgModo: Int = RG_PISTA
    @Volatile var rgPreampNoTagDb: Double = 0.0
    @Volatile var rgAntiRecorte: Boolean = true
    @Volatile var dvcActivo: Boolean = false
    @Volatile var dvcGananciaLineal: Double = 1.0
    @Volatile var pasosVolumen: Int = 30
    @Volatile var bypassActivoAhora: Boolean = false
    @Volatile var bypassMotivoAhora: String = ""

    /** Energía normalizada [0..1] por cada una de las 8 bandas (escrita en hilo de audio, leída en UI). */
    val energia8 = FloatArray(8)

    /** Calcula el realce armónico efectivo según bitrate si `realceAutoBitrate` está activo. */
    fun realcePorBitrate(bitrateKbps: Int): Double = when {
        bitrateKbps <= 0 -> 0.0
        bitrateKbps < 128 -> 0.18
        bitrateKbps < 256 -> 0.10
        else -> 0.0
    }

    /** Devuelve el realce efectivo que debe usar el procesador. */
    fun realceEfectivo(realceManual: Double, esAvanzado: Boolean): Double =
        if (esAvanzado && realceAutoBitrate) realcePorBitrate(bitrateActualKbps) else realceManual

    /**
     * Decide si el procesador entra en bypass puro Hi-Res:
     * activo solo en AVANZADO, con interruptor `hiResBypass` encendido y entrada ≥ 24 bits (o float con tasa ≥ 48 kHz).
     */
    fun debeBypassHiRes(
        esAvanzado: Boolean,
        bitsPorMuestra: Int,
        sampleRateHz: Int,
        esFlacOLossless: Boolean
    ): Boolean {
        if (!esAvanzado || !hiResBypass) return false
        return bitsPorMuestra >= 24 || (esFlacOLossless && sampleRateHz >= 48_000)
    }

    /**
     * Calcula la ganancia lineal ReplayGain según modo fino (pista / álbum / inteligente)
     * con preamplificación para pistas sin etiqueta y protección contra recorte.
     */
    fun gananciaRgLineal(
        trackGainDb: Double?,
        trackPeak: Double?,
        albumGainDb: Double?,
        albumPeak: Double?,
        modo: Int,
        preampNoTagDb: Double,
        antiRecorte: Boolean,
        enColaAlbum: Boolean = false
    ): Double {
        if (modo == RG_OFF) return 1.0
        val (gainDb, peak) = when (modo) {
            RG_ALBUM -> if (albumGainDb != null) albumGainDb to albumPeak else trackGainDb to trackPeak
            RG_INTELIGENTE -> if (enColaAlbum && albumGainDb != null) albumGainDb to albumPeak else trackGainDb to trackPeak
            else -> trackGainDb to trackPeak
        }
        val db = gainDb ?: preampNoTagDb.coerceIn(-12.0, 12.0)
        var lin = 10.0.pow(db.coerceIn(-24.0, 18.0) / 20.0)
        if (antiRecorte && peak != null && peak > 0.0) {
            val techo = 0.99 / peak
            if (lin > techo) lin = techo
        }
        return lin.coerceIn(0.05, 4.0)
    }

    /**
     * Calcula el ángulo/ganancia en dB de un filtro biquad RBJ (coef = [b0, b1, b2, a1, a2]) en la frecuencia [freqHz].
     */
    fun magnitudBiquadDb(coef: DoubleArray, freqHz: Double, sampleRateHz: Double): Double {
        if (coef.size < 5 || sampleRateHz <= 0.0) return 0.0
        val w = 2.0 * PI * freqHz / sampleRateHz
        val cw1 = cos(w); val sw1 = sin(w)
        val cw2 = cos(2.0 * w); val sw2 = sin(2.0 * w)
        val numRe = coef[0] + coef[1] * cw1 + coef[2] * cw2
        val numIm = -(coef[1] * sw1 + coef[2] * sw2)
        val denRe = 1.0 + coef[3] * cw1 + coef[4] * cw2
        val denIm = -(coef[3] * sw1 + coef[4] * sw2)
        val num2 = numRe * numRe + numIm * numIm
        val den2 = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-18)
        return 10.0 * log10((num2 / den2).coerceAtLeast(1e-12))
    }

    /**
     * Coeficientes RBJ biquad normalizados [b0, b1, b2, a1, a2] para peaking, low-shelf o high-shelf.
     */
    fun coefBiquad(tipo: String, freqHz: Double, gainDb: Double, q: Double, sr: Double): DoubleArray {
        val f = freqHz.coerceIn(20.0, sr * 0.45)
        val w0 = 2.0 * PI * f / sr
        val cw = cos(w0); val sw = sin(w0)
        val a = 10.0.pow(gainDb / 40.0)
        val qq = q.coerceIn(0.1, 18.0)
        val alpha = sw / (2.0 * qq)
        val b0: Double; val b1: Double; val b2: Double
        val a0: Double; val a1: Double; val a2: Double
        when (tipo) {
            "LP", "HP", "NO" -> {
                a0 = 1.0 + alpha
                a1 = -2.0 * cw
                a2 = 1.0 - alpha
                b0 = when (tipo) {
                    "LP" -> (1.0 - cw) / 2.0
                    "HP" -> (1.0 + cw) / 2.0
                    else -> 1.0
                }
                b1 = when (tipo) {
                    "LP" -> 1.0 - cw
                    "HP" -> -(1.0 + cw)
                    else -> -2.0 * cw
                }
                b2 = b0
            }
            "LSC" -> {
                val s = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1) - (a - 1) * cw + s)
                b1 = 2 * a * ((a - 1) - (a + 1) * cw)
                b2 = a * ((a + 1) - (a - 1) * cw - s)
                a0 = (a + 1) + (a - 1) * cw + s
                a1 = -2 * ((a - 1) + (a + 1) * cw)
                a2 = (a + 1) + (a - 1) * cw - s
            }
            "HSC" -> {
                val s = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1) + (a - 1) * cw + s)
                b1 = -2 * a * ((a - 1) + (a + 1) * cw)
                b2 = a * ((a + 1) + (a - 1) * cw - s)
                a0 = (a + 1) - (a - 1) * cw + s
                a1 = 2 * ((a - 1) - (a + 1) * cw)
                a2 = (a + 1) - (a - 1) * cw - s
            }
            else -> {
                b0 = 1 + alpha * a
                b1 = -2 * cw
                b2 = 1 - alpha * a
                a0 = 1 + alpha / a
                a1 = -2 * cw
                a2 = 1 - alpha / a
            }
        }
        return doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /**
     * Evalúa la curva de respuesta combinada en dB en [puntos] frecuencias logarítmicas (20 Hz .. 20 kHz).
     */
    fun calcularCurvaRespuesta(
        bandasFreq: DoubleArray,
        bandasGainDb: FloatArray,
        preampDb: Double,
        graveDb: Double,
        graveFreq: Double,
        agudoDb: Double,
        agudoFreq: Double,
        bassBoost01: Double,
        filtrosExtra: List<Triple<String, DoubleArray, Double>> = emptyList(),
        puntos: Int = 96,
        sr: Double = 48000.0
    ): FloatArray {
        val out = FloatArray(puntos)
        val coefs = ArrayList<DoubleArray>()
        val nB = min(bandasFreq.size, bandasGainDb.size)
        val q = if (nB >= 20) 4.3 else 1.41
        for (i in 0 until nB) {
            val g = bandasGainDb[i].toDouble()
            if (abs(g) > 0.05) coefs += coefBiquad("PK", bandasFreq[i], g, q, sr)
        }
        if (abs(graveDb) > 0.05) coefs += coefBiquad("LSC", graveFreq, graveDb, 0.707, sr)
        if (abs(agudoDb) > 0.05) coefs += coefBiquad("HSC", agudoFreq, agudoDb, 0.707, sr)
        if (bassBoost01 > 0.01) coefs += coefBiquad("LSC", 85.0, bassBoost01.coerceIn(0.0, 1.0) * 9.0, 0.85, sr)
        for ((tipo, params, gain) in filtrosExtra) {
            if (params.size >= 2 && (abs(gain) > 0.05 || tipo == "LP" || tipo == "HP" || tipo == "NO")) {
                coefs += coefBiquad(tipo, params[0], gain, params[1], sr)
            }
        }
        val logMin = log10(20.0)
        val logMax = log10(20000.0)
        for (i in 0 until puntos) {
            val frac = i.toDouble() / max(1, puntos - 1)
            val f = 10.0.pow(logMin + frac * (logMax - logMin))
            var db = preampDb
            for (c in coefs) db += magnitudBiquadDb(c, f, sr)
            out[i] = db.coerceIn(-24.0, 24.0).toFloat()
        }
        return out
    }

    /**
     * Analizador ligero de energía de 8 bandas (filtros resonadores biquad simples, cero asignaciones por bloque).
     */
    class Medidor8Bandas {
        private var srAct = 0
        private val coefs = Array(8) { DoubleArray(5) }
        private val est = Array(8) { DoubleArray(2) } // DF2T z1, z2
        private val acc = DoubleArray(8)
        private var muestras = 0
        private var ventana = 1024

        fun configurar(sampleRateHz: Int) {
            val sr = sampleRateHz.coerceAtLeast(8000)
            if (sr == srAct) return
            srAct = sr
            ventana = (sr / 25).coerceIn(256, 4096) // ~40 ms
            for (b in 0 until 8) {
                val f = FRECS_8_BANDAS[b].coerceIn(20.0, sr * 0.45)
                val w0 = 2.0 * PI * f / sr
                val cw = cos(w0); val sw = sin(w0)
                val q = 1.6
                val alpha = sw / (2.0 * q)
                val a0 = 1.0 + alpha
                coefs[b][0] = alpha / a0
                coefs[b][1] = 0.0
                coefs[b][2] = -alpha / a0
                coefs[b][3] = -2.0 * cw / a0
                coefs[b][4] = (1.0 - alpha) / a0
                est[b][0] = 0.0; est[b][1] = 0.0; acc[b] = 0.0
            }
            muestras = 0
        }

        fun reiniciar() {
            for (b in 0 until 8) {
                est[b][0] = 0.0; est[b][1] = 0.0; acc[b] = 0.0
            }
            muestras = 0
        }

        fun alimentar(mono: Double) {
            if (srAct == 0) configurar(48000)
            for (b in 0 until 8) {
                val c = coefs[b]
                val s = est[b]
                val y = c[0] * mono + s[0]
                s[0] = c[1] * mono - c[3] * y + s[1]
                s[1] = c[2] * mono - c[4] * y
                acc[b] += y * y
            }
            muestras++
            if (muestras >= ventana) {
                val inv = 1.0 / muestras
                for (b in 0 until 8) {
                    val rms = sqrt(acc[b] * inv)
                    // Escala perceptual logarítmica -52 dBFS .. -4 dBFS -> 0..1
                    val db = 20.0 * log10(rms.coerceAtLeast(1e-6))
                    val norm = ((db + 52.0) / 48.0).coerceIn(0.0, 1.0).toFloat()
                    val prev = energia8[b]
                    energia8[b] = if (norm >= prev) norm else prev * 0.78f + norm * 0.22f
                    acc[b] = 0.0
                }
                muestras = 0
            }
        }
    }

    /** Ajusta un valor discreto en 30/50/100 pasos lineales. */
    fun cuantizarVolumen(fraccion: Float, pasos: Int): Float {
        val p = pasos.coerceIn(10, 100)
        return (Math.round(fraccion.coerceIn(0f, 1f) * p).toFloat() / p.toFloat()).coerceIn(0f, 1f)
    }

    /** Devuelve los puntos de texto para mostrar el panel «Información de audio». */
    fun formatearInfoAudio(
        entrada: String,
        salida: String,
        bloques: Long,
        codec: String,
        bitrateKbps: Int,
        rutaNombre: String,
        dacResumen: String,
        rgResumen: String,
        bypassActivo: Boolean,
        bypassMotivo: String,
        audioDelayMs: Int,
        subDelayMs: Int,
        sessionId: Int,
        dvcActivo: Boolean,
        pasosVol: Int
    ): String = buildString {
        appendLine("Entrada: ${entrada.ifBlank { "—" }}")
        appendLine("Salida DSP: ${salida.ifBlank { "—" }}")
        if (codec.isNotBlank()) appendLine("Códec: $codec")
        if (bitrateKbps > 0) appendLine("Tasa de bits: $bitrateKbps kbps")
        appendLine("Ruta activa: ${rutaNombre.ifBlank { "—" }}")
        if (dacResumen.isNotBlank()) appendLine("DAC / salida: $dacResumen")
        appendLine("Hi-Res puro: " + if (bypassActivo) "Activo ($bypassMotivo)" else if (hiResBypass) "En espera (fuente no 24 bits)" else "Desactivado")
        if (rgResumen.isNotBlank()) appendLine("ReplayGain: $rgResumen")
        appendLine("Desfase audio / subtítulos: ${DesfaseLocal.formatoMs(audioDelayMs)} / ${DesfaseLocal.formatoMs(subDelayMs)}")
        appendLine("Volumen directo (DVC): " + (if (dvcActivo) "Activo ($pasosVol pasos)" else "Estándar del sistema"))
        appendLine("Sesión de efectos: ${if (sessionId > 0) sessionId else "—"} · Bloques procesados: $bloques")
    }.trimEnd()
}
