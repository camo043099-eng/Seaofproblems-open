/*
 * Fish — motor de audio de SOP / Sea Of Problems.
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.seaofproblems

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** Un filtro paramétrico: frecuencia Hz, ganancia dB, Q y tipo (0 pico, 1 estante grave, 2 estante agudo), como en Onda. */
data class FiltroEq(val f: Double, val g: Double, val q: Double, val t: Int) {
    val codigo get() = codigoTipo(t)
    companion object {
        fun codigoTipo(t: Int): String = when (t) {
            1 -> "LSC"; 2 -> "HSC"; 3 -> "LP"; 4 -> "HP"; 5 -> "NO"; else -> "PK"
        }
    }
}

/** Todos los ajustes de audio de Onda que actúan sobre la señal (NucleoEq + Reverb), en una foto inmutable. */
data class AjustesAudio(
    val encendido: Boolean = false,
    val filtros: List<FiltroEq> = emptyList(),   // lo que el ecualizador (10 / 31 / paramétrico) ya convirtió a filtros
    val preampDb: Double = 0.0,                  // ganancia previa (Onda: -24..+12)
    val grave: Double = 0.0, val agudo: Double = 0.0, val balance: Double = 0.0,   // tono en dB (±12) y balance (-1..1)
    val tfG: Double = 120.0, val tqG: Double = 0.7, val tfA: Double = 6000.0, val tqA: Double = 0.7,
    val ancho: Double = 0.0,                     // 0..1
    val realce: Double = 0.0,                    // 0 apagado; 0,10 suave; 0,18 medio
    val crossfeed: Double = 0.0,                 // 0..0,6
    val mono: Boolean = false,
    val fase: Boolean = false,
    val revMezcla: Double = 0.0, val revTam: Double = 0.5, val revAmort: Double = 0.5, val revPreMs: Double = 0.0
)

/**
 * Ecualizador y mejoras de audio portados de Onda (NucleoEq.java, Reverb.java, EqProcesador.java, eqpro.js, player.js, MotorPlugin.java).
 * Onda no usa android.media.audiofx para esto: tiene su propio motor en coma flotante, así que aquí va igual, como AudioProcessor
 * dentro de la cadena de audio de ExoPlayer (sin depender del audioSessionId).
 */
object Ecualizador {
    val BANDAS10 = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    val ISO31 = doubleArrayOf(
        20.0, 25.0, 31.5, 40.0, 50.0, 63.0, 80.0, 100.0, 125.0, 160.0, 200.0, 250.0, 315.0, 400.0, 500.0, 630.0,
        800.0, 1000.0, 1250.0, 1600.0, 2000.0, 2500.0, 3150.0, 4000.0, 5000.0, 6300.0, 8000.0, 10000.0, 12500.0, 16000.0, 20000.0
    )
    const val MAX_FILTROS = 32

    // Presets de Onda (player.js), solo para 10 bandas
    val PRESETS: LinkedHashMap<String, FloatArray> = linkedMapOf(
        "Plano" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Bajos" to floatArrayOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Voces" to floatArrayOf(-2f, -2f, -1f, 1f, 3f, 4f, 3f, 1f, 0f, -1f),
        "Rock" to floatArrayOf(4f, 3f, 2f, 0f, -1f, -1f, 1f, 3f, 4f, 5f),
        "Electrónica" to floatArrayOf(5f, 4f, 1f, 0f, -2f, 2f, 1f, 1f, 4f, 5f),
        "Clásica" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, -2f, -2f, -2f, -4f),
        "Agudos" to floatArrayOf(-2f, -1f, 0f, 0f, 0f, 1f, 3f, 5f, 6f, 6f),
        // Para la familia: «Claro» realza voces y brillo; «Suave» recorta graves y agudos duros (escucha larga o bajita)
        "Claro" to floatArrayOf(-1f, -1f, 0f, 1f, 2f, 3f, 3f, 3f, 2f, 1f),
        "Suave" to floatArrayOf(1f, 1f, 0f, 0f, 0f, -1f, -2f, -3f, -3f, -4f)
    )

    @UnstableApi
    val procesador = EqProcesador()

    @Volatile var normalizar = true             // Parte 36: «Normalizar volumen» (por perfil; activado por defecto)
    /** Fija la ganancia ReplayGain según los metadatos del elemento (track / álbum / inteligente + anti-recorte); sin ellos o apagado, usa preamplificación segura. */
    fun fijarRg(item: androidx.media3.common.MediaItem?, enColaAlbum: Boolean = false) {
        val x = item?.mediaMetadata?.extras
        EqProcesador.rgLineal = if (!normalizar) {
            1.0
        } else {
            EqAvanzado.gananciaRgLineal(
                trackGainDb = x?.takeIf { it.containsKey("rgGainDb") }?.getDouble("rgGainDb"),
                trackPeak = x?.takeIf { it.containsKey("rgPeak") }?.getDouble("rgPeak"),
                albumGainDb = x?.takeIf { it.containsKey("rgAlbumGainDb") }?.getDouble("rgAlbumGainDb"),
                albumPeak = x?.takeIf { it.containsKey("rgAlbumPeak") }?.getDouble("rgAlbumPeak"),
                modo = EqAvanzado.rgModo,
                preampNoTagDb = EqAvanzado.rgPreampNoTagDb,
                antiRecorte = EqAvanzado.rgAntiRecorte,
                enColaAlbum = enColaAlbum
            )
        }
    }

    /** Claves del perfil («ajustes») de «Volumen estable», «Voces claras» y «Volumen de noche» (SOP). */
    const val VOLUMEN_ESTABLE = "volumen_estable"
    const val VOCES_CLARAS = "voces_claras"
    const val VOLUMEN_NOCHE = "volumen_noche"
    const val HORA_NOCHE_INICIO = 22
    const val HORA_NOCHE_FIN = 7

    /**
     * Indica si la hora dada ([hora] 0..23, [minuto] 0..59) está dentro del horario nocturno
     * (22:00 a 07:00): activo desde las 22:00 hasta las 06:59; a las 07:00 se desactiva.
     */
    fun enHorarioNocturno(hora: Int, minuto: Int = 0): Boolean {
        val h = ((hora % 24) + 24) % 24
        @Suppress("UNUSED_VARIABLE") val m = minuto.coerceIn(0, 59)
        return h >= HORA_NOCHE_INICIO || h < HORA_NOCHE_FIN
    }

    /** Indica si [calendario] (por defecto, la hora local actual) cae dentro del horario nocturno 22:00–07:00. */
    fun enHorarioNocturno(calendario: java.util.Calendar = java.util.Calendar.getInstance()): Boolean =
        enHorarioNocturno(calendario.get(java.util.Calendar.HOUR_OF_DAY), calendario.get(java.util.Calendar.MINUTE))

    
    fun volumenNocheActivo(ajustes: SharedPreferences): Boolean =
        ajustes.getBoolean(VOLUMEN_NOCHE, false)

    /** Indica si «Volumen de noche» aplica en este momento (SOLO AVANZADO, opción encendida y horario 22:00–07:00). */
    fun volumenNocheAplicando(ajustes: SharedPreferences, hora: Int, minuto: Int = 0): Boolean =
        volumenNocheActivo(ajustes) && enHorarioNocturno(hora, minuto)

    /** Indica si «Volumen de noche» aplica para [calendario] (SOLO AVANZADO, opción encendida y horario 22:00–07:00). */
    fun volumenNocheAplicando(ajustes: SharedPreferences, calendario: java.util.Calendar = java.util.Calendar.getInstance()): Boolean =
        volumenNocheActivo(ajustes) && enHorarioNocturno(calendario)

    
    fun cargarSonidoAvanzado(ajustes: SharedPreferences) {
        EqProcesador.estable = ajustes.getBoolean(VOLUMEN_ESTABLE, false)
        EqProcesador.voces = ajustes.getBoolean(VOCES_CLARAS, false)
        val nocheHab = volumenNocheActivo(ajustes)
        EqProcesador.nocheAuto = nocheHab
        EqProcesador.noche = nocheHab && enHorarioNocturno()
    }

    /** Variante determinista de [cargarSonidoAvanzado] para evaluar «Volumen de noche» con una hora explícita. */
    fun cargarSonidoAvanzado(ajustes: SharedPreferences, hora: Int, minuto: Int = 0) {
        EqProcesador.estable = ajustes.getBoolean(VOLUMEN_ESTABLE, false)
        EqProcesador.voces = ajustes.getBoolean(VOCES_CLARAS, false)
        EqProcesador.nocheAuto = false
        EqProcesador.noche = volumenNocheAplicando(ajustes, hora, minuto)
    }

    /** Variante determinista de [cargarSonidoAvanzado] para evaluar «Volumen de noche» con un [Calendar] explícito. */
    fun cargarSonidoAvanzado(ajustes: SharedPreferences, calendario: java.util.Calendar) {
        EqProcesador.estable = ajustes.getBoolean(VOLUMEN_ESTABLE, false)
        EqProcesador.voces = ajustes.getBoolean(VOCES_CLARAS, false)
        EqProcesador.nocheAuto = false
        EqProcesador.noche = volumenNocheAplicando(ajustes, calendario)
    }

    /**
     * Activa o desactiva «Volumen de noche» desde Ajustes y actualiza el motor al momento.
     * En PRO (![false]) queda siempre apagado.
     */
    fun fijarVolumenNoche(ajustes: SharedPreferences, activo: Boolean): Boolean {
        val valor = activo
        ajustes.edit().putBoolean(VOLUMEN_NOCHE, valor).apply()
        cargarSonidoAvanzado(ajustes)
        return valor
    }

    @Volatile var encendido = false
    @Volatile var modo = "grafico"              // grafico | param
    @Volatile var nb = 10                       // 10 o 31 (en modo grafico)
    @Volatile var preset: String? = "Plano"
    @Volatile var porSalida = false             // «Un ecualizador por salida» (en Onda: eqSalida, apagado de fábrica)
    @Volatile var ruta = "altavoz"
    @Volatile var nombreSalida = ""
    val bandas = FloatArray(10)
    val g31 = FloatArray(31)
    var filtros: MutableList<FiltroEq> = mutableListOf()
    @Volatile var preamp = 0.0
    @Volatile var grave = 0.0
    @Volatile var agudo = 0.0
    @Volatile var balance = 0.0
    @Volatile var tfG = 120.0
    @Volatile var tqG = 0.7
    @Volatile var tfA = 6000.0
    @Volatile var tqA = 0.7
    @Volatile var ancho = 0.0
    @Volatile var realce = 0.0
    @Volatile var crossfeed = 0.0
    @Volatile var mono = false
    @Volatile var fase = false
    @Volatile var revMezcla = 0.0
    @Volatile var revTam = 0.5
    @Volatile var revAmort = 0.5
    @Volatile var revPre = 0.0

    fun nombreRuta(): String = when (ruta) {
        "bluetooth" -> "Bluetooth" + if (nombreSalida.isNotEmpty()) " ($nombreSalida)" else ""
        "usb" -> "USB" + if (nombreSalida.isNotEmpty()) " ($nombreSalida)" else ""
        "cable" -> "Audífonos con cable"
        else -> "Altavoz del teléfono"
    }

    fun etiquetasBandas(): List<String> = (if (nb == 31) ISO31 else BANDAS10).map { etiquetaHz(it) }

    fun etiquetaHz(v: Double): String =
        if (v >= 1000) "${if (v % 1000 == 0.0) (v / 1000).toInt().toString() else (v / 1000).toString()} kHz"
        else "${if (v % 1 == 0.0) v.toInt().toString() else v.toString()} Hz"

    fun gananciasActuales(): FloatArray = if (nb == 31) g31 else bandas

    /** Filtros de Onda (eqpro.js filtrosGrafico): 10 bandas = Q 1,1 con estantes en los extremos; 31 = Q 4,32 todos picos. */
    fun filtrosDelGrafico(): List<FiltroEq> =
        if (nb == 31) ISO31.mapIndexed { i, f -> FiltroEq(f, g31[i].toDouble(), 4.32, 0) }
        else BANDAS10.mapIndexed { i, f -> FiltroEq(f, bandas[i].toDouble(), 1.1, if (i == 0) 1 else if (i == 9) 2 else 0) }

    fun filtrosActuales(): List<FiltroEq> = if (modo == "param") filtros else filtrosDelGrafico()

    @UnstableApi
    private fun empujar() {
        val eqActivoEfectivo = encendido && !(EqAvanzado.sinEqEnAltavoz && ruta == "altavoz")
        procesador.fijar(
            AjustesAudio(
                eqActivoEfectivo, filtrosActuales().take(MAX_FILTROS), preamp, grave, agudo, balance, tfG, tqG, tfA, tqA,
                ancho, realce, crossfeed, mono, fase, revMezcla, revTam, revAmort, revPre
            )
        )
    }

    /** Guarda y aplica preferencias de EQ avanzado (solo AVANZADO). */
    fun guardarAvanzado(prefs: SharedPreferences) {
        prefs.edit()
            .putFloat("u_virt", EqAvanzado.virtualizer.toFloat())
            .putFloat("u_bass", EqAvanzado.bassBoost.toFloat())
            .putBoolean("u_hires", EqAvanzado.hiResBypass)
            .putBoolean("u_sineq_alt", EqAvanzado.sinEqEnAltavoz)
            .putBoolean("u_realce_auto", EqAvanzado.realceAutoBitrate)
            .putInt("u_rg_modo", EqAvanzado.rgModo)
            .putFloat("u_rg_preamp", EqAvanzado.rgPreampNoTagDb.toFloat())
            .putBoolean("u_rg_clip", EqAvanzado.rgAntiRecorte)
            .putBoolean("u_dvc", EqAvanzado.dvcActivo)
            .putInt("u_vol_pasos", EqAvanzado.pasosVolumen)
            .apply()
        empujar()
    }

    fun cargarAvanzado(prefs: SharedPreferences) {
        EqAvanzado.virtualizer = prefs.getFloat("u_virt", 0f).toDouble().coerceIn(0.0, 1.0)
        EqAvanzado.bassBoost = prefs.getFloat("u_bass", 0f).toDouble().coerceIn(0.0, 1.0)
        EqAvanzado.hiResBypass = prefs.getBoolean("u_hires", false)
        EqAvanzado.sinEqEnAltavoz = prefs.getBoolean("u_sineq_alt", false)
        EqAvanzado.realceAutoBitrate = prefs.getBoolean("u_realce_auto", false)
        EqAvanzado.rgModo = prefs.getInt("u_rg_modo", EqAvanzado.RG_PISTA).coerceIn(0, 3)
        EqAvanzado.rgPreampNoTagDb = prefs.getFloat("u_rg_preamp", 0f).toDouble().coerceIn(-12.0, 12.0)
        EqAvanzado.rgAntiRecorte = prefs.getBoolean("u_rg_clip", true)
        EqAvanzado.dvcActivo = prefs.getBoolean("u_dvc", false)
        EqAvanzado.pasosVolumen = prefs.getInt("u_vol_pasos", 30).let { if (it == 50 || it == 100) it else 30 }
        empujar()
    }

    // Misma detección de ruta que Onda (MotorPlugin.anunciarRuta)
    fun detectarRuta(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val salidas = try { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) } catch (_: Exception) { return false }
        fun esBt(x: Int) = x == 7 || x == 8 || x == 26 || x == 27 || x == 30
        val bt = salidas.any { esBt(it.type) }
        val cable = salidas.any { it.type == 3 || it.type == 4 }
        val usb = salidas.any { it.type == 11 || it.type == 22 }
        val nueva = if (bt) "bluetooth" else if (usb) "usb" else if (cable) "cable" else "altavoz"
        var nombre = ""
        for (d in salidas) {
            val x = d.type
            if ((bt && esBt(x)) || (!bt && usb && (x == 11 || x == 22)) || (!bt && !usb && cable && (x == 3 || x == 4))) {
                val n = d.productName?.toString()
                if (!n.isNullOrEmpty()) { nombre = n; break }
            }
        }
        val cambio = nueva != ruta || nombre != nombreSalida
        ruta = nueva
        nombreSalida = nombre
        return cambio
    }

    private fun detectarPreset(): String? =
        if (modo != "grafico" || nb != 10) null
        else PRESETS.entries.firstOrNull { e -> e.value.indices.all { abs(e.value[it] - bandas[it]) < 0.01f } }?.key

    // ---- (de)serialización: todo el estado de audio va junto, tanto por perfil como por salida ----
    private fun aJson(): JSONObject = JSONObject()
        .put("modo", modo).put("nb", nb)
        .put("b", JSONArray(bandas.map { it.toDouble() })).put("g31", JSONArray(g31.map { it.toDouble() }))
        .put("f", JSONArray(filtros.map { JSONArray().put(it.f).put(it.g).put(it.q).put(it.t) }))
        .put("pre", preamp).put("grave", grave).put("agudo", agudo).put("bal", balance)
        .put("tfg", tfG).put("tqg", tqG).put("tfa", tfA).put("tqa", tqA)
        .put("ancho", ancho).put("realce", realce).put("cf", crossfeed).put("mono", mono).put("fase", fase)
        .put("rm", revMezcla).put("rt", revTam).put("ra", revAmort).put("rp", revPre)

    private fun deJson(o: JSONObject) {
        modo = if (o.optString("modo") == "param") "param" else "grafico"
        nb = if (o.optInt("nb", 10) == 31) 31 else 10
        o.optJSONArray("b")?.let { a -> for (i in 0 until 10) bandas[i] = a.optDouble(i, 0.0).toFloat().coerceIn(-12f, 12f) }
        o.optJSONArray("g31")?.let { a -> for (i in 0 until 31) g31[i] = a.optDouble(i, 0.0).toFloat().coerceIn(-12f, 12f) }
        val fl = mutableListOf<FiltroEq>()
        o.optJSONArray("f")?.let { a ->
            for (i in 0 until min(a.length(), MAX_FILTROS)) {
                val r = a.optJSONArray(i) ?: continue
                val t = r.optInt(3, 0)
                fl.add(FiltroEq(r.optDouble(0, 1000.0).coerceIn(15.0, 20000.0), r.optDouble(1, 0.0).coerceIn(-18.0, 18.0), r.optDouble(2, 1.0).coerceIn(0.1, 18.0), if (t in 1..5) t else 0))
            }
        }
        filtros = fl
        preamp = o.optDouble("pre", 0.0).coerceIn(-24.0, 12.0)
        grave = o.optDouble("grave", 0.0).coerceIn(-12.0, 12.0); agudo = o.optDouble("agudo", 0.0).coerceIn(-12.0, 12.0)
        balance = o.optDouble("bal", 0.0).coerceIn(-1.0, 1.0)
        tfG = o.optDouble("tfg", 120.0).coerceIn(30.0, 400.0); tqG = o.optDouble("tqg", 0.7).coerceIn(0.3, 2.0)
        tfA = o.optDouble("tfa", 6000.0).coerceIn(2000.0, 16000.0); tqA = o.optDouble("tqa", 0.7).coerceIn(0.3, 2.0)
        ancho = o.optDouble("ancho", 0.0).coerceIn(0.0, 1.0); realce = o.optDouble("realce", 0.0).coerceIn(0.0, 0.3)
        crossfeed = o.optDouble("cf", 0.0).coerceIn(0.0, 0.6)
        mono = o.optBoolean("mono", false); fase = o.optBoolean("fase", false)
        revMezcla = o.optDouble("rm", 0.0).coerceIn(0.0, 1.0); revTam = o.optDouble("rt", 0.5).coerceIn(0.0, 1.0)
        revAmort = o.optDouble("ra", 0.5).coerceIn(0.0, 1.0); revPre = o.optDouble("rp", 0.0).coerceIn(0.0, 200.0)
        preset = detectarPreset()
    }

    @UnstableApi
    private fun aplicarPerfilDeSalida(prefs: SharedPreferences) {
        if (!porSalida) return
        val perfiles = try { JSONObject(prefs.getString("perfiles", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        perfiles.optJSONObject(ruta)?.let { deJson(it) }
    }

    private fun guardarPerfilDeSalida(prefs: SharedPreferences) {
        if (!porSalida) return
        val perfiles = try { JSONObject(prefs.getString("perfiles", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        perfiles.put(ruta, aJson())
        prefs.edit().putString("perfiles", perfiles.toString()).apply()
    }

    /** Lee el estado del perfil activo (prefsDe("ecualizador")), detecta la salida y lo aplica. */
    @UnstableApi
    fun cargar(prefs: SharedPreferences, ctx: Context) {
        encendido = prefs.getBoolean("encendido", false)
        porSalida = prefs.getBoolean("porSalida", false)
        val json = try { JSONObject(prefs.getString("estado", null) ?: "{}") } catch (_: Exception) { JSONObject() }
        if (!json.has("b") && prefs.contains("bandas")) {  // formato de la primera versión
            val v = prefs.getString("bandas", null)?.split(",")?.mapNotNull { it.toFloatOrNull() }
            val w = prefs.getString("g31", null)?.split(",")?.mapNotNull { it.toFloatOrNull() }
            json.put("nb", prefs.getInt("nb", 10))
            json.put("b", JSONArray((v ?: emptyList()).map { it.toDouble() }))
            json.put("g31", JSONArray((w ?: emptyList()).map { it.toDouble() }))
        }
        deJson(json)
        detectarRuta(ctx)
        aplicarPerfilDeSalida(prefs)
        cargarAvanzado(prefs)
        empujar()
    }

    @UnstableApi
    fun guardar(prefs: SharedPreferences) {
        prefs.edit().putBoolean("encendido", encendido).putBoolean("porSalida", porSalida).putString("estado", aJson().toString()).apply()
        guardarPerfilDeSalida(prefs)
    }

    /** Cambia cualquier ajuste y lo aplica y guarda (lo usan los controles de la hoja). */
    @UnstableApi
    fun cambiar(prefs: SharedPreferences, accion: () -> Unit) {
        accion()
        preset = detectarPreset()
        empujar(); guardar(prefs)
    }

    /** La salida de audio cambió: se repite la detección y, si procede, se restaura el perfil de esa salida. */
    @UnstableApi
    fun alCambiarSalida(ctx: Context, prefs: SharedPreferences): Boolean {
        val cambio = detectarRuta(ctx)
        if (cambio) {
            aplicarPerfilDeSalida(prefs)
            empujar()
            prefs.edit().putString("estado", aJson().toString()).apply()
        }
        return cambio
    }

    @UnstableApi fun encender(on: Boolean, prefs: SharedPreferences) = cambiar(prefs) { encendido = on }
    @UnstableApi fun usarNb(n: Int, prefs: SharedPreferences) = cambiar(prefs) { modo = "grafico"; nb = if (n == 31) 31 else 10 }
    @UnstableApi fun ponerPorSalida(on: Boolean, prefs: SharedPreferences) { porSalida = on; guardar(prefs) }
    @UnstableApi fun usarPreset(nombre: String, prefs: SharedPreferences) {
        val p = PRESETS[nombre] ?: return
        cambiar(prefs) { modo = "grafico"; nb = 10; for (i in 0 until 10) bandas[i] = p[i] }
    }
    @UnstableApi fun ponerBanda(i: Int, db: Float, prefs: SharedPreferences) = cambiar(prefs) {
        modo = "grafico"
        val v = db.coerceIn(-12f, 12f)
        if (nb == 31) { if (i in 0 until 31) g31[i] = v } else { if (i in 0 until 10) bandas[i] = v }
    }

    // ---- Importar / exportar perfiles AutoEQ y Equalizer APO (eqpro.js: leerAutoEQ / aTextoAutoEQ) ----
    /** «Preamp: -6.1 dB» y «Filter 1: ON PK Fc 105 Hz Gain 3.4 dB Q 0.70». Devuelve (filtros, preamp, ignorados). */
    fun leerAutoEQ(texto: String): Triple<List<FiltroEq>, Double, Int> {
        val res = mutableListOf<FiltroEq>()
        var pre = 0.0
        var ignorados = 0
        val rePre = Regex("""preamp\s*:\s*(-?[0-9.]+)\s*db""", RegexOption.IGNORE_CASE)
        val reF = Regex("""filter\s*\d*\s*:\s*(on|off)\s+(\w+)\s+fc\s+([0-9.]+)\s*hz(?:\s+gain\s+(-?[0-9.]+)\s*db)?(?:\s+q\s+([0-9.]+))?""", RegexOption.IGNORE_CASE)
        for (linea in texto.lines()) {
            rePre.find(linea)?.let { pre = it.groupValues[1].toDoubleOrNull() ?: 0.0; return@let }
            val m = reF.find(linea) ?: continue
            if (m.groupValues[1].equals("off", true)) continue
            val tipo = when (m.groupValues[2].uppercase()) { "PK", "PEQ" -> 0; "LSC", "LS", "LSQ" -> 1; "HSC", "HS", "HSQ" -> 2; "LP", "LPQ" -> 3; "HP", "HPQ" -> 4; "NO", "NOTCH" -> 5; else -> -1 }
            if (tipo < 0) { ignorados++; continue }
            val frecuencia = m.groupValues[3].toDoubleOrNull()
            if (frecuencia == null || !frecuencia.isFinite()) { ignorados++; continue }
            res.add(
                FiltroEq(
                    frecuencia.coerceIn(15.0, 20000.0),
                    (m.groupValues[4].toDoubleOrNull() ?: 0.0).coerceIn(-18.0, 18.0),
                    (m.groupValues[5].toDoubleOrNull() ?: (if (tipo == 0) 1.0 else 0.7)).coerceIn(0.1, 18.0),
                    tipo
                )
            )
        }
        return Triple(res.take(MAX_FILTROS), pre.coerceIn(-24.0, 12.0), ignorados)
    }

    fun aTextoAutoEQ(): String {
        val sb = StringBuilder("Preamp: ${"%.1f".format(java.util.Locale.US, preamp)} dB\n")
        filtrosActuales().filter { it.t in 3..5 || abs(it.g) >= 0.01 }.forEachIndexed { i, f ->
            val t = f.codigo
            sb.append("Filter ${i + 1}: ON $t Fc ${java.util.Locale.US.let { l -> "%.1f".format(l, f.f) }} Hz Gain ${"%.1f".format(java.util.Locale.US, f.g)} dB Q ${"%.2f".format(java.util.Locale.US, f.q)}\n")
        }
        return sb.toString()
    }

    @UnstableApi
    fun aplicarPerfilAutoEQ(fl: List<FiltroEq>, pre: Double, prefs: SharedPreferences) = cambiar(prefs) {
        filtros = fl.toMutableList(); preamp = pre; modo = "param"; encendido = true
    }
}

/** Reverberación estilo Freeverb con preretardo (Reverb.java de Onda). */
private class Reverb {
    private val PEINE = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
    private val PASO = intArrayOf(556, 441, 341, 225)
    private val DESF = 23
    private val GAN_ENTRADA = 0.015
    private val ESCALA_SALIDA = 3.0
    @Volatile var mezcla = 0.0; @Volatile var tamano = 0.5; @Volatile var amort = 0.5; @Volatile var preMs = 0.0
    private var hz = 44100
    private var canales = 2
    private var peine: Array<Array<DoubleArray>>? = null
    private var idxPeine = Array(0) { IntArray(0) }
    private var filtro = Array(0) { DoubleArray(0) }
    private var paso: Array<Array<DoubleArray>> = emptyArray()
    private var idxPaso = Array(0) { IntArray(0) }
    private var pre = Array(0) { DoubleArray(0) }
    private var idxPre = 0
    private var tamPre = 0

    fun configurar(hz0: Int, canales0: Int) {
        hz = max(8000, hz0); canales = max(1, min(2, canales0))
        fun esc(m: Int) = max(1, (m * hz / 44100.0).roundToInt())
        peine = Array(canales) { c -> Array(PEINE.size) { i -> DoubleArray(esc(PEINE[i]) + if (c == 1) esc(DESF) else 0) } }
        idxPeine = Array(canales) { IntArray(PEINE.size) }
        filtro = Array(canales) { DoubleArray(PEINE.size) }
        paso = Array(canales) { c -> Array(PASO.size) { i -> DoubleArray(esc(PASO[i]) + if (c == 1) esc(DESF) else 0) } }
        idxPaso = Array(canales) { IntArray(PASO.size) }
        tamPre = (0.25 * hz).toInt() + 2
        pre = Array(canales) { DoubleArray(tamPre) }
        idxPre = 0
    }
    fun activo() = mezcla > 0.001
    fun reiniciar() {
        peine?.forEach { c -> c.forEach { it.fill(0.0) } }
        paso.forEach { c -> c.forEach { it.fill(0.0) } }
        pre.forEach { it.fill(0.0) }
        filtro.forEach { it.fill(0.0) }
        idxPre = 0
    }
    fun procesar(x: FloatArray, n: Int, C: Int) {
        val pe = peine ?: return
        if (C > 2 || C != canales || !activo()) return
        val m = mezcla
        val fb = 0.7 + tamano * 0.28
        val damp = amort * 0.4
        val retardo = (preMs * hz / 1000.0).roundToInt()
        var k = 0
        while (k + C - 1 < n) {
            for (c in 0 until C) {
                val inp = x[k + c].toDouble()
                val p = pre[c]; p[idxPre] = inp
                val ent = if (retardo <= 0) inp else p[(idxPre - retardo + tamPre) % tamPre]
                val entrada = ent * GAN_ENTRADA
                var salida = 0.0
                for (i in PEINE.indices) {
                    val b = pe[c][i]; val j = idxPeine[c][i]
                    val y = b[j]
                    filtro[c][i] = y * (1 - damp) + filtro[c][i] * damp
                    b[j] = entrada + filtro[c][i] * fb
                    idxPeine[c][i] = (j + 1) % b.size
                    salida += y
                }
                for (i in PASO.indices) {
                    val b = paso[c][i]; val j = idxPaso[c][i]
                    val bo = b[j]
                    val t = salida
                    salida = -t + bo
                    b[j] = t + bo * 0.5
                    idxPaso[c][i] = (j + 1) % b.size
                }
                x[k + c] = ((1 - m) * inp + m * salida * ESCALA_SALIDA).toFloat()
            }
            idxPre = (idxPre + 1) % tamPre
            k += C
        }
    }
}

/**
 * Procesador de Media3 con el núcleo de Onda (NucleoEq.procesar): 32 filtros de usuario + graves + agudos (tono), ganancia previa con
 * margen automático, realce de MP3, ancho estéreo, balance, reverb, mono, crossfeed, inversión de fase, limitador suave y entrada suave.
 * Acepta PCM de 16/24/32 bits o flotante y entrega flotante de 32 bits (16 bits solo como recurso de emergencia, igual que Onda).
 */
@UnstableApi
class EqProcesador : BaseAudioProcessor() {
    companion object {
        @Volatile var salida16 = false
        /** Parte 36: ganancia lineal de ReplayGain de la pista que suena (1.0 = ninguna); etapa de ganancia al inicio de la cadena. */
        @Volatile var rgLineal = 1.0
        @Volatile var entradaTxt = ""
        @Volatile var salidaTxt = ""
        @Volatile var bloques = 0L
        private const val MAXF = 32
        private const val SLOTS = MAXF + 2

        /**
         * SOP (bloque 2 + Punto 8): «Volumen estable» iguala lo fuerte y lo bajo dentro de lo que suena (un anuncio o una
         * explosión no suben de golpe; un diálogo bajo se oye), «Voces claras» realza las voces del centro sobre la música
         * y los efectos, y «Volumen de noche» (22:00–07:00) pone un techo bajo con compresión/ataque rápido manteniendo audible
         * el diálogo suave. Los pone [Ecualizador.cargarSonidoAvanzado] desde el perfil; apagados por defecto y en PRO, siempre.
         */
        @Volatile var estable = false
        @Volatile var voces = false
        @Volatile var noche = false
        @Volatile internal var nocheAuto = false
        /** Lo que el nivelador subió o bajó (dB) desde la última lectura de [leerEstable], para el vigía. */
        @Volatile private var estableMin = 0.0
        @Volatile private var estableMax = 0.0
        @Volatile private var estableVisto = false
        /** Devuelve el tramo de ganancia del nivelador desde la última lectura (min, max en dB) y lo vacía; null si no actuó. */
        fun leerEstable(): Pair<Double, Double>? {
            if (!estableVisto) return null
            val r = estableMin to estableMax
            estableVisto = false
            return r
        }

        // «Volumen estable»: nivel objetivo (media cuadrática) −18 dBFS; de −12 a +10 dB; por debajo de −50 dBFS no se sube
        private const val OBJETIVO = 0.125
        private const val GAN_MIN = 0.25
        private const val GAN_MAX = 3.16
        private const val PUERTA = 1e-5
        // «Volumen de noche»: techo bajo (~ −8,4 dBFS máx.) y ataque rápido (2 ms) manteniendo audible el diálogo suave
        internal const val NOC_PUERTA = 0.003
        internal const val NOC_UMBRAL_SUAVE = 0.09
        internal const val NOC_UMBRAL_ALTO = 0.17
        internal const val NOC_RATIO = 6.0
        internal const val NOC_TECHO_COMP = 0.27
        internal const val NOC_GAN_MIN = 0.15
        internal const val NOC_GAN_MAX = 2.0
        internal const val NOC_LIM_RODILLA = 0.32
        internal const val NOC_LIM_MARGEN = 0.06
        const val TECHO_NOCHE = NOC_LIM_RODILLA + NOC_LIM_MARGEN
        @Volatile private var cambioPendiente = false
        /** Avisa que cambia la pista (manual o por cola): pre-mide el arranque de la siguiente para evitar golpes de volumen al segundo 0. */
        fun alCambiarPista() { cambioPendiente = true }
    }

    @Volatile private var aj = AjustesAudio()
    @Volatile private var sucio = true
    private val rev = Reverb()
    private val medidor8 = EqAvanzado.Medidor8Bandas()
    private val coefBass = DoubleArray(5)
    private val estBass = Array(2) { DoubleArray(4) }
    private var bassHz = 0
    private var bassNivel = -1.0
    private var virBuf = FloatArray(1024)
    private var virIdx = 0
    private var bypassPuro = false
    private var esFlacActual = false

    fun fijarFuenteLossless(lossless: Boolean, bitrateKbps: Int) {
        esFlacActual = lossless
        EqAvanzado.bitrateActualKbps = bitrateKbps.coerceAtLeast(0)
    }

    private var hz = 44100
    private var canales = 2
    private var enc = C.ENCODING_PCM_16BIT
    private val coef = Array(SLOTS) { DoubleArray(5) }
    private var estado = Array(2) { Array(SLOTS) { DoubleArray(4) } }
    private var lineal = 1.0
    private var gAct = 1.0
    private var saltarGan = true
    private var rampa = 0
    private var rampaTot = 1
    private var pasaTodo = true
    private val hp = Array(2) { DoubleArray(4) }
    private val cfBajo = DoubleArray(2)
    private var cfK = 0.0
    private var tmp = FloatArray(0)
    // «Voces claras»: un realce ancho en 2,5 kHz y un poco menos de grave, solo sobre lo que está en el centro
    private val coefVoz = DoubleArray(5)
    private val coefVozGrave = DoubleArray(5)
    private val estVoz = DoubleArray(4)
    private val estVozGrave = DoubleArray(4)
    private var vozHz = 0
    // «Volumen estable»: detector de potencia (sube en 10 ms, baja en 0,6 s) y ganancia (baja en 30 ms, sube en 2,5 s)
    private var nivMs = 0.0
    private var nivGan = 1.0
    private var nivHz = 0
    private var kDetSube = 0.0
    private var kDetBaja = 0.0
    private var kGanBaja = 0.0
    private var kGanBajaRap = 0.0
    private var kGanSube = 0.0
    private var nivArranque = true
    private var nivVentana = 0
    // «Volumen de noche»: compresor/limitador rápido con techo bajo (22:00–07:00)
    private var nocEnv = 0.0
    private var nocGan = 1.0
    private var nocHz = 0
    private var kNocEnvSube = 0.0
    private var kNocEnvBaja = 0.0
    private var kNocGanBaja = 0.0
    private var kNocGanSube = 0.0
    private var nocArranque = true
    private var nocTick = 0

    private fun reiniciarNoche() {
        nocEnv = 0.0
        nocGan = 1.0
        nocArranque = true
        nocTick = 0
    }

    private fun reiniciarNivelador() {
        nivMs = 0.0
        nivGan = 1.0   // en silencio no atenúa; al primer bloque activo se ajusta antes de la muestra 0
        nivArranque = true
        nivVentana = max(1, hz / 4)   // ~250 ms de ataque rápido inicial para adaptarse sin golpes audibles
        reiniciarNoche()
    }

    internal fun prepararCambioParaTest(frecuenciaHz: Int = 44100) {
        hz = max(8000, frecuenciaHz)
        nivHz = 0
        nocHz = 0
        reiniciarNivelador()
    }

    fun fijar(a: AjustesAudio) {
        aj = a
        rev.mezcla = a.revMezcla.coerceIn(0.0, 1.0); rev.tamano = a.revTam.coerceIn(0.0, 1.0)
        rev.amort = a.revAmort.coerceIn(0.0, 1.0); rev.preMs = a.revPreMs.coerceIn(0.0, 200.0)
        sucio = true
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_24BIT && enc != C.ENCODING_PCM_32BIT && enc != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        hz = inputAudioFormat.sampleRate
        canales = max(1, inputAudioFormat.channelCount)
        entradaTxt = when (enc) {
            C.ENCODING_PCM_16BIT -> "PCM 16 bits"
            C.ENCODING_PCM_24BIT -> "PCM 24 bits"
            C.ENCODING_PCM_32BIT -> "PCM 32 bits"
            else -> "PCM flotante 32 bits"
        } + " · $hz Hz"
        val bits = when (enc) {
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
            else -> 16
        }
        bypassPuro = EqAvanzado.debeBypassHiRes(false, bits, hz, esFlacActual)
        EqAvanzado.bypassActivoAhora = bypassPuro
        EqAvanzado.bypassMotivoAhora = if (bypassPuro) "$bits bits · $hz Hz" else ""
        salidaTxt = if (bypassPuro) "Bypass puro ($bits bits · $hz Hz)" else if (salida16) "PCM 16 bits" else "PCM flotante 32 bits"
        estado = Array(canales) { Array(SLOTS) { DoubleArray(4) } }
        rev.configurar(hz, canales)
        medidor8.configurar(hz)
        for (h in estBass) h.fill(0.0); bassHz = 0; bassNivel = -1.0
        val virLen = max(256, (hz * 0.011).toInt()) // ~11 ms Haas decorrelación
        virBuf = FloatArray(virLen); virIdx = 0
        cfK = 1 - exp(-2 * PI * 700.0 / max(8000, hz))
        cfBajo.fill(0.0)
        for (h in hp) h.fill(0.0)
        estVoz.fill(0.0); estVozGrave.fill(0.0); vozHz = 0; nivHz = 0; nocHz = 0
        reiniciarNivelador()
        sucio = true
        rampa = max(1, hz / 80); rampaTot = rampa; saltarGan = true
        return if (bypassPuro) inputAudioFormat
        else AudioProcessor.AudioFormat(hz, canales, if (salida16) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_FLOAT)
    }

    override fun onFlush() {
        for (c in estado) for (b in c) b.fill(0.0)
        cfBajo.fill(0.0); for (h in hp) h.fill(0.0)
        estVoz.fill(0.0); estVozGrave.fill(0.0)
        for (h in estBass) h.fill(0.0)
        virBuf.fill(0f); virIdx = 0
        medidor8.reiniciar()
        rev.reiniciar()
        reiniciarNivelador()
        sucio = true
        rampa = max(1, hz / 80); rampaTot = rampa; saltarGan = true
    }

    private fun recalcular() {
        val a = aj
        var alguna = false
        for (i in 0 until SLOTS) {
            var fr: Double; var gd: Double; var qq: Double; var t: Int
            if (i < MAXF) {
                val fl = a.filtros.getOrNull(i)
                if (fl == null) { neutro(i); continue }
                fr = fl.f; gd = fl.g; qq = fl.q; t = fl.t
            } else if (i == MAXF) { fr = a.tfG; gd = a.grave; qq = a.tqG; t = 1 } else { fr = a.tfA; gd = a.agudo; qq = a.tqA; t = 2 }
            if ((!a.encendido && i < MAXF) || (t !in 3..5 && abs(gd) < 0.01) || fr >= hz / 2.0) { neutro(i); continue }
            alguna = true
            if (t in 3..5) {
                EqAvanzado.coefBiquad(FiltroEq.codigoTipo(t), fr, 0.0, qq, hz.toDouble()).copyInto(coef[i])
            } else calcular(i, fr, gd, qq, t)
        }
        // Margen automático (de Onda): se baja la ganancia lo que el ecualizador sube como máximo, para que los picos no se recorten
        var maxDb = 0.0
        if (alguna) {
            for (k in 0 until 240) {
                val f = 20 * 1000.0.pow(k / 239.0)
                if (f >= hz / 2.0) break
                val w = 2 * PI * f / hz
                val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
                var mag2 = 1.0
                for (i in 0 until SLOTS) {
                    val co = coef[i]
                    val nr = co[0] + co[1] * c1 + co[2] * c2
                    val ni = -(co[1] * s1 + co[2] * s2)
                    val dr = 1 + co[3] * c1 + co[4] * c2
                    val di = -(co[3] * s1 + co[4] * s2)
                    mag2 *= (nr * nr + ni * ni) / (dr * dr + di * di)
                }
                maxDb = max(maxDb, 10 * log10(mag2))
            }
        }
        lineal = 10.0.pow((a.preampDb.coerceIn(-24.0, 12.0) - min(9.0, maxDb)) / 20)
        pasaTodo = !alguna && abs(a.preampDb) < 0.001 && a.ancho < 0.001 && abs(a.balance) < 0.005 && !a.mono && !rev.activo()
        sucio = false
    }

    private fun neutro(i: Int) { coef[i][0] = 1.0; coef[i][1] = 0.0; coef[i][2] = 0.0; coef[i][3] = 0.0; coef[i][4] = 0.0 }

    private fun calcular(i: Int, fr: Double, gd: Double, qq: Double, tipo: Int) = biquad(coef[i], fr, gd, qq, tipo)

    /** «Audio EQ Cookbook» (R. Bristow-Johnson), igual que NucleoEq.calcular. tipo: 0 pico, 1 estante grave, 2 estante agudo */
    private fun biquad(co: DoubleArray, fr: Double, gd: Double, qq: Double, tipo: Int) {
        val A = 10.0.pow(gd / 40)
        val w = 2 * PI * fr / hz
        val cs = cos(w); val sn = sin(w)
        val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
        if (tipo != 0) {
            val S = 1.0
            val al = sn / 2 * sqrt((A + 1 / A) * (1 / S - 1) + 2)
            val r = 2 * sqrt(A) * al
            if (tipo == 1) {
                b0 = A * ((A + 1) - (A - 1) * cs + r); b1 = 2 * A * ((A - 1) - (A + 1) * cs); b2 = A * ((A + 1) - (A - 1) * cs - r)
                a0 = (A + 1) + (A - 1) * cs + r; a1 = -2 * ((A - 1) + (A + 1) * cs); a2 = (A + 1) + (A - 1) * cs - r
            } else {
                b0 = A * ((A + 1) + (A - 1) * cs + r); b1 = -2 * A * ((A - 1) + (A + 1) * cs); b2 = A * ((A + 1) + (A - 1) * cs - r)
                a0 = (A + 1) - (A - 1) * cs + r; a1 = 2 * ((A - 1) - (A + 1) * cs); a2 = (A + 1) - (A - 1) * cs - r
            }
        } else {
            val al = sn / (2 * qq)
            b0 = 1 + al * A; b1 = -2 * cs; b2 = 1 - al * A; a0 = 1 + al / A; a1 = -2 * cs; a2 = 1 - al / A
        }
        co[0] = b0 / a0; co[1] = b1 / a0; co[2] = b2 / a0; co[3] = a1 / a0; co[4] = a2 / a0
    }

    private fun limitar(v: Double): Double {
        val a = abs(v)
        if (a <= 0.92) return v
        val y = 0.92 + 0.08 * tanh((a - 0.92) / 0.08)
        return if (v < 0) -y else y
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (bypassPuro) {
            val rem = inputBuffer.remaining()
            if (rem == 0) return
            bloques++
            val out = replaceOutputBuffer(rem)
            out.put(inputBuffer)
            out.flip()
            return
        }
        val bytes = when (enc) { C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_24BIT -> 3; else -> 4 }
        val n = inputBuffer.remaining() / bytes
        if (n == 0) return
        bloques++
        if (tmp.size < n) tmp = FloatArray(n)
        val ent = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var p = inputBuffer.position()
        val t = tmp
        when (enc) {
            C.ENCODING_PCM_16BIT -> { for (i in 0 until n) { t[i] = ent.getShort(p) * (1f / 32768f); p += 2 } }
            C.ENCODING_PCM_24BIT -> { for (i in 0 until n) { val s = (ent.get(p).toInt() and 0xFF) or ((ent.get(p + 1).toInt() and 0xFF) shl 8) or (ent.get(p + 2).toInt() shl 16); t[i] = s * (1f / 8388608f); p += 3 } }
            C.ENCODING_PCM_32BIT -> { for (i in 0 until n) { t[i] = ent.getInt(p) * (1f / 2147483648f); p += 4 } }
            else -> { for (i in 0 until n) { t[i] = ent.getFloat(p); p += 4 } }
        }
        inputBuffer.position(inputBuffer.position() + n * bytes)
        val rg = rgLineal
        if (rg != 1.0) { val f = rg.toFloat(); for (i in 0 until n) t[i] *= f }
        procesar(t, n)
        if (rg != 1.0) for (i in 0 until n) t[i] = limitar(t[i].toDouble()).toFloat()   // la ganancia nunca recorta
        if (salida16) {
            val out = replaceOutputBuffer(n * 2)
            for (i in 0 until n) out.putShort(max(-32768, min(32767, (t[i] * 32767f).roundToInt())).toShort())
            out.flip()
        } else {
            val out = replaceOutputBuffer(n * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until n) out.putFloat(t[i])
            out.flip()
        }
    }

    /** NucleoEq.procesar de Onda. */
    private fun procesar(x: FloatArray, cuantas: Int) {
        if (sucio) recalcular()
        val a = aj
        if (saltarGan) { gAct = lineal; saltarGan = false }
        val kG = 1 - exp(-1.0 / (0.02 * max(8000, hz)))
        val C = canales
        val cruce = a.crossfeed > 0.001 && C == 2
        val fase = a.fase
        val mon = a.mono && C == 2
        val est = estable
        val voz = voces
        if (nocheAuto) {
            val frames = max(1, cuantas / C)
            if (nocTick <= 0) {
                noche = Ecualizador.enHorarioNocturno()
                nocTick = max(1, hz)
            } else {
                nocTick -= frames
            }
        }
        val noc = noche
        if (cambioPendiente) {
            cambioPendiente = false
            reiniciarNivelador()
            rampa = max(1, hz / 80); rampaTot = rampa; saltarGan = true
        }
        if (!est) {
            nivMs = 0.0; nivGan = 1.0; nivArranque = true; nivVentana = max(1, hz / 4)
        }
        if (!noc) {
            nocEnv = 0.0; nocGan = 1.0; nocArranque = true
        }
        val realceEf = EqAvanzado.realceEfectivo(a.realce, true)
        val virtEf = EqAvanzado.virtualizer
        val bassEf = EqAvanzado.bassBoost
        val dvcEf = if (EqAvanzado.dvcActivo) EqAvanzado.dvcGananciaLineal.coerceIn(0.0, 1.5) else 1.0
        if (pasaTodo && gAct == lineal && realceEf == 0.0 && virtEf < 0.005 && bassEf < 0.005 &&
            dvcEf == 1.0 && !cruce && !fase && !mon && !rev.activo() && a.balance == 0.0 && !est && !voz && !noc) {
            run {
                var k = 0
                while (k + C <= cuantas) {
                    val m = if (C >= 2) (x[k] + x[k + 1]) * 0.5 else x[k].toDouble()
                    medidor8.alimentar(m)
                    k += C
                }
            }
            rampa = 0; return
        }
        val g = lineal
        for (k in 0 until cuantas) {
            val c = k % C
            if (c == 0) { gAct += (g - gAct) * kG; if (abs(g - gAct) < 1e-7) gAct = g }
            var v = x[k] * gAct
            val est = estado[c]
            for (b in 0 until SLOTS) {
                val co = coef[b]
                if (co[1] == 0.0 && co[0] == 1.0 && co[2] == 0.0 && co[3] == 0.0 && co[4] == 0.0) continue
                val s = est[b]
                val y = co[0] * v + co[1] * s[0] + co[2] * s[1] - co[3] * s[2] - co[4] * s[3]
                s[1] = s[0]; s[0] = v; s[3] = s[2]; s[2] = y; v = y
            }
            if (realceEf > 0 && c < 2) {   // regenera brillo que el MP3 de poca calidad recortó (armónicos suaves de lo que sí quedó)
                val al = 1.0 / (1.0 + 2 * PI * 5000.0 / max(8000, hz))
                val h = hp[c]
                val e = al * (h[1] + v - h[0]); h[0] = v; h[1] = e
                val g2 = tanh(3 * e)
                val d = al * (h[3] + g2 - h[2]); h[2] = g2; h[3] = d
                v += realceEf * d
            }
            if (rampa > 0) { v *= 1.0 - rampa.toDouble() / rampaTot; if (c == C - 1) rampa-- }   // entrada suave de ~12 ms
            x[k] = v.toFloat()
        }
        if (bassEf > 0.005) {
            if (bassHz != hz || abs(bassNivel - bassEf) > 0.01) {
                biquad(coefBass, 85.0, bassEf.coerceIn(0.0, 1.0) * 9.0, 0.85, 1)
                bassHz = hz; bassNivel = bassEf
            }
            val co = coefBass
            for (k in 0 until cuantas) {
                val c = k % C
                if (c < 2) {
                    val s = estBass[c]
                    val v = x[k].toDouble()
                    val y = co[0] * v + co[1] * s[0] + co[2] * s[1] - co[3] * s[2] - co[4] * s[3]
                    s[1] = s[0]; s[0] = v; s[3] = s[2]; s[2] = y
                    x[k] = y.toFloat()
                }
            }
        }
        if (a.ancho > 0.001 && C == 2) {
            val lado = 1 + a.ancho
            var k = 0
            while (k + 1 < cuantas) { val m = (x[k] + x[k + 1]) / 2.0; val sd = (x[k] - x[k + 1]) / 2.0 * lado; x[k] = (m + sd).toFloat(); x[k + 1] = (m - sd).toFloat(); k += 2 }
        }
        if (virtEf > 0.005 && C == 2 && virBuf.isNotEmpty()) {
            val vMix = virtEf.coerceIn(0.0, 1.0) * 0.34
            val vLen = virBuf.size
            var k = 0
            while (k + 1 < cuantas) {
                val l = x[k]; val r = x[k + 1]
                val mid = (l + r) * 0.5f
                val side = (l - r) * 0.5f
                val delayed = virBuf[virIdx]
                virBuf[virIdx] = side
                virIdx++; if (virIdx >= vLen) virIdx = 0
                val sideEnv = (side * (1.0 + vMix * 0.65) + delayed * vMix).toFloat()
                x[k] = mid + sideEnv
                x[k + 1] = mid - sideEnv
                k += 2
            }
        }
        if (abs(a.balance) > 0.005 && C == 2) {
            val gi = min(1.0, 1 - a.balance).toFloat(); val gd2 = min(1.0, 1 + a.balance).toFloat()
            var k = 0
            while (k + 1 < cuantas) { x[k] *= gi; x[k + 1] *= gd2; k += 2 }
        }
        rev.procesar(x, cuantas, C)
        if (mon) { var k = 0; while (k + 1 < cuantas) { val m = (x[k] + x[k + 1]) * 0.5f; x[k] = m; x[k + 1] = m; k += 2 } }
        if (cruce) {
            val cf = a.crossfeed
            val norm = 1.0 / (1.0 + cf)
            var k = 0
            while (k + 1 < cuantas) {
                val l = x[k].toDouble(); val r = x[k + 1].toDouble()
                cfBajo[0] += cfK * (r - cfBajo[0])
                cfBajo[1] += cfK * (l - cfBajo[1])
                x[k] = ((l + cf * cfBajo[0]) * norm).toFloat()
                x[k + 1] = ((r + cf * cfBajo[1]) * norm).toFloat()
                k += 2
            }
        }
        if (fase) for (k in 0 until cuantas) x[k] = -x[k]
        if (voz) realzarVoces(x, cuantas, C)
        if (est) nivelar(x, cuantas, C)
        if (noc) comprimirNoche(x, cuantas, C)
        if (dvcEf != 1.0) { val df = dvcEf.toFloat(); for (k in 0 until cuantas) x[k] *= df }
        run {
            var k = 0
            while (k + C <= cuantas) {
                val m = if (C >= 2) (x[k] + x[k + 1]) * 0.5 else x[k].toDouble()
                medidor8.alimentar(m)
                k += C
            }
        }
        for (k in 0 until cuantas) x[k] = limitar(x[k].toDouble()).toFloat()
    }

    /**
     * «Voces claras»: los diálogos casi siempre van en el centro, así que se toma lo común a los dos canales, se le realza la
     * banda de la voz (2,5 kHz, ancho) y se le quita algo de grave, y solo esa diferencia se suma a los dos canales: lo que va
     * a los lados (la música, el ambiente) queda igual.
     */
    private fun realzarVoces(x: FloatArray, cuantas: Int, C: Int) {
        if (vozHz != hz) { biquad(coefVoz, 2500.0, 6.0, 0.8, 0); biquad(coefVozGrave, 180.0, -4.0, 0.7, 1); vozHz = hz }
        val a = coefVoz; val b = coefVozGrave; val s1 = estVoz; val s2 = estVozGrave
        var k = 0
        while (k + C - 1 < cuantas) {
            val m = if (C >= 2) (x[k] + x[k + 1]) * 0.5 else x[k].toDouble()
            val y = a[0] * m + a[1] * s1[0] + a[2] * s1[1] - a[3] * s1[2] - a[4] * s1[3]
            s1[1] = s1[0]; s1[0] = m; s1[3] = s1[2]; s1[2] = y
            val z = b[0] * y + b[1] * s2[0] + b[2] * s2[1] - b[3] * s2[2] - b[4] * s2[3]
            s2[1] = s2[0]; s2[0] = y; s2[3] = s2[2]; s2[2] = z
            val d = (z - m).toFloat()
            x[k] += d
            if (C >= 2) x[k + 1] += d
            k += C
        }
    }

    /**
     * «Volumen estable»: un nivelador lento. Mide la potencia de lo que suena (sube rápido, baja despacio) y lleva la ganancia
     * hacia el nivel objetivo: baja en centésimas de segundo cuando algo sube de golpe y sube en segundos cuando todo queda bajo,
     * sin pasar de −12 a +10 dB. En el silencio no sube nada. Al cambiar de pista pre-mide el primer bloque activo para no
     * empezar jamás por encima del objetivo (cero explosión inicial).
     */
    internal fun nivelar(x: FloatArray, cuantas: Int, C: Int) {
        if (nivHz != hz) {
            val f = max(8000, hz).toDouble()
            kDetSube = 1 - exp(-1.0 / (0.01 * f)); kDetBaja = 1 - exp(-1.0 / (0.6 * f))
            kGanBaja = 1 - exp(-1.0 / (0.03 * f)); kGanBajaRap = 1 - exp(-1.0 / (0.004 * f))
            kGanSube = 1 - exp(-1.0 / (2.5 * f))
            nivHz = hz
        }
        val inv = 1.0 / C
        if (nivArranque) {
            var sumAct = 0.0
            var framesAct = 0
            var j = 0
            while (j + C - 1 < cuantas) {
                var p = 0.0
                for (c in 0 until C) { val v = x[j + c].toDouble(); p += v * v }
                p *= inv
                if (p > PUERTA) { sumAct += p; framesAct++ }
                j += C
            }
            if (framesAct > 0) {
                val rmsBloque = sumAct / framesAct
                val quieroBloque = (OBJETIVO / sqrt(rmsBloque)).coerceIn(GAN_MIN, GAN_MAX)
                nivMs = rmsBloque
                nivGan = min(nivGan, min(1.0, quieroBloque))
                nivArranque = false
            }
        }
        var ms = nivMs
        var g = nivGan
        var gMin = g; var gMax = g
        var k = 0
        while (k + C - 1 < cuantas) {
            var p = 0.0
            for (c in 0 until C) { val v = x[k + c].toDouble(); p += v * v }
            p *= inv
            ms += (if (p > ms) kDetSube else kDetBaja) * (p - ms)
            if (ms > PUERTA) {
                val quiero = (OBJETIVO / sqrt(ms)).coerceIn(GAN_MIN, GAN_MAX)
                val kBaja = if (nivVentana > 0) kGanBajaRap else kGanBaja
                g += (if (quiero < g) kBaja else kGanSube) * (quiero - g)
            }
            if (nivVentana > 0) nivVentana--
            val gf = g.toFloat()
            for (c in 0 until C) x[k + c] *= gf
            if (g < gMin) gMin = g
            if (g > gMax) gMax = g
            k += C
        }
        nivMs = ms; nivGan = g
        val dMin = 20 * log10(gMin); val dMax = 20 * log10(gMax)
        if (!estableVisto) { estableMin = dMin; estableMax = dMax; estableVisto = true }
        else { if (dMin < estableMin) estableMin = dMin; if (dMax > estableMax) estableMax = dMax }
    }

    private fun limitarNoche(v: Double): Double {
        val a = abs(v)
        if (a <= NOC_LIM_RODILLA) return v
        val y = NOC_LIM_RODILLA + NOC_LIM_MARGEN * tanh((a - NOC_LIM_RODILLA) / NOC_LIM_MARGEN)
        return if (v < 0) -y else y
    }

    /**
     * «Volumen de noche» (22:00–07:00, SOLO AVANZADO): ataque rápido (2 ms) y techo máximo bajo (~0,38 / −8,4 dBFS)
     * para suavizar golpes, anuncios y explosiones repentinas sin aplastar el diálogo suave ni el silencio.
     */
    internal fun comprimirNoche(x: FloatArray, cuantas: Int, C: Int) {
        if (nocHz != hz) {
            val f = max(8000, hz).toDouble()
            kNocEnvSube = 1 - exp(-1.0 / (0.0015 * f))
            kNocEnvBaja = 1 - exp(-1.0 / (0.18 * f))
            kNocGanBaja = 1 - exp(-1.0 / (0.002 * f))
            kNocGanSube = 1 - exp(-1.0 / (0.5 * f))
            nocHz = hz
        }
        if (nocArranque) {
            var picoBloque = 0.0
            var j = 0
            while (j + C - 1 < cuantas) {
                for (c in 0 until C) picoBloque = max(picoBloque, abs(x[j + c].toDouble()))
                j += C
            }
            if (picoBloque > NOC_PUERTA) {
                nocEnv = picoBloque
                if (picoBloque > NOC_UMBRAL_ALTO) {
                    val obj = min(NOC_TECHO_COMP, NOC_UMBRAL_ALTO + (picoBloque - NOC_UMBRAL_ALTO) / NOC_RATIO)
                    nocGan = min(nocGan, (obj / picoBloque).coerceIn(NOC_GAN_MIN, 1.0))
                }
                nocArranque = false
            }
        }
        var env = nocEnv
        var g = nocGan
        var k = 0
        while (k + C - 1 < cuantas) {
            var pico = 0.0
            for (c in 0 until C) pico = max(pico, abs(x[k + c].toDouble()))
            env += (if (pico > env) kNocEnvSube else kNocEnvBaja) * (pico - env)
            if (env > NOC_PUERTA) {
                val quiero = when {
                    env > NOC_UMBRAL_ALTO -> {
                        val obj = min(NOC_TECHO_COMP, NOC_UMBRAL_ALTO + (env - NOC_UMBRAL_ALTO) / NOC_RATIO)
                        (obj / env).coerceIn(NOC_GAN_MIN, 1.0)
                    }
                    env < NOC_UMBRAL_SUAVE -> (NOC_UMBRAL_SUAVE / env).coerceIn(1.0, NOC_GAN_MAX)
                    else -> 1.0
                }
                g += (if (quiero < g) kNocGanBaja else kNocGanSube) * (quiero - g)
            }
            val gf = g.toFloat()
            for (c in 0 until C) x[k + c] = limitarNoche((x[k + c] * gf).toDouble()).toFloat()
            k += C
        }
        nocEnv = env
        nocGan = g
    }
}
