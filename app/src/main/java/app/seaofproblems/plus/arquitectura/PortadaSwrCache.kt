package app.seaofproblems.plus.arquitectura

import android.content.Context
import androidx.core.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Estado de una lectura SWR (muestra caché útil aunque esté vieja mientras se actualiza). */
enum class EstadoSwr {
    FRESCO,
    OBSOLETO_UTIL,
    VACIO,
    INCOMPATIBLE
}

/** Metadatos verificables de una instantánea SWR. */
data class CabeceraSwr(
    val esquemaVersion: Int,
    val appVersionCode: Int,
    val perfilId: String,
    val generacion: Long,
    val guardadoMs: Long
)

data class ResultadoSwr<T>(
    val estado: EstadoSwr,
    val datos: T? = null,
    val edadMs: Long = 0L
)

/**
 * Núcleo puro de caché SWR con contador de generación:
 *  - Si el usuario cierra sesión o cambia de perfil mientras un guardado lento está en vuelo,
 *    la generación aumenta y el guardado atrasado se descarta en silencio sin resucitar datos.
 *  - Una copia válida pero caducada se entrega como [EstadoSwr.OBSOLETO_UTIL] para pintar al instante
 *    sin mostrar pantallas vacías ni parpadeos de esqueleto.
 */
class AlmacenSwr<T>(
    private val esquemaVersion: Int,
    private val maxAgeMs: Long = 30L * 60_000L,
    private val maxElementos: Int = 16
) {
    private val generacion = AtomicLong(1L)

    @Volatile
    private var snapshotCabecera: CabeceraSwr? = null

    @Volatile
    private var snapshotDatos: T? = null

    fun generacionActual(): Long = generacion.get()

    @Synchronized
    fun limpiar(): Long {
        snapshotCabecera = null
        snapshotDatos = null
        return generacion.incrementAndGet()
    }

    @Synchronized
    fun evaluar(
        cabecera: CabeceraSwr?,
        datos: T?,
        appVersionCodeActual: Int,
        perfilIdActual: String,
        ahoraMs: Long
    ): ResultadoSwr<T> {
        if (cabecera == null || datos == null) return ResultadoSwr(EstadoSwr.VACIO)
        if (cabecera.esquemaVersion != esquemaVersion ||
            cabecera.appVersionCode != appVersionCodeActual ||
            cabecera.perfilId != perfilIdActual
        ) {
            return ResultadoSwr(EstadoSwr.INCOMPATIBLE)
        }
        val edad = (ahoraMs - cabecera.guardadoMs).coerceAtLeast(0L)
        return if (edad <= maxAgeMs) {
            ResultadoSwr(EstadoSwr.FRESCO, datos, edad)
        } else {
            ResultadoSwr(EstadoSwr.OBSOLETO_UTIL, datos, edad)
        }
    }

    @Synchronized
    fun confirmarGuardado(genOrigen: Long, cabecera: CabeceraSwr, datos: T): Boolean {
        if (genOrigen != generacion.get()) return false
        snapshotCabecera = cabecera
        snapshotDatos = datos
        return true
    }

    @Synchronized
    fun leerMemoria(appVersionCodeActual: Int, perfilIdActual: String, ahoraMs: Long): ResultadoSwr<T> =
        evaluar(snapshotCabecera, snapshotDatos, appVersionCodeActual, perfilIdActual, ahoraMs)

    fun <E> recortarEstantes(lista: List<E>): List<E> =
        if (lista.size <= maxElementos) lista else lista.subList(0, maxElementos)
}

/**
 * Persistencia atómica en disco para la instantánea de portada de SOP Open.
 * Vive en `filesDir/sop_plus_swr/`, totalmente separada de PRO y AVANZADO.
 */
class ArchivoSwrPortada(
    context: Context,
    private val nombreArchivo: String = "portada_lab_v1.json",
    private val appVersionCode: Int,
    esquemaVersion: Int = 1,
    maxAgeMs: Long = 30L * 60_000L,
    maxEstantes: Int = 16
) {
    private val dir = File(context.applicationContext.filesDir, "sop_plus_swr")
    private val archivo = AtomicFile(File(dir, nombreArchivo))
    val almacen = AlmacenSwr<String>(esquemaVersion, maxAgeMs, maxEstantes)

    @Synchronized
    fun leer(perfilId: String, ahoraMs: Long = System.currentTimeMillis()): ResultadoSwr<String> {
        val enRam = almacen.leerMemoria(appVersionCode, perfilId, ahoraMs)
        if (enRam.estado == EstadoSwr.FRESCO || enRam.estado == EstadoSwr.OBSOLETO_UTIL) return enRam
        return try {
            if (!archivo.baseFile.isFile) return ResultadoSwr(EstadoSwr.VACIO)
            val json = JSONObject(String(archivo.readFully(), Charsets.UTF_8))
            val cab = CabeceraSwr(
                esquemaVersion = json.optInt("esquema", -1),
                appVersionCode = json.optInt("versionCode", -1),
                perfilId = json.optString("perfil", ""),
                generacion = json.optLong("gen", 0L),
                guardadoMs = json.optLong("guardadoMs", 0L)
            )
            val payload = json.optString("payload", "")
            val res = almacen.evaluar(cab, payload.takeIf { it.isNotEmpty() }, appVersionCode, perfilId, ahoraMs)
            if (res.estado == EstadoSwr.FRESCO || res.estado == EstadoSwr.OBSOLETO_UTIL) {
                almacen.confirmarGuardado(almacen.generacionActual(), cab, payload)
            }
            res
        } catch (_: Throwable) {
            ResultadoSwr(EstadoSwr.INCOMPATIBLE)
        }
    }

    @Synchronized
    fun guardar(
        genOrigen: Long,
        perfilId: String,
        payloadJson: String,
        ahoraMs: Long = System.currentTimeMillis()
    ): Boolean {
        val cab = CabeceraSwr(
            esquemaVersion = 1,
            appVersionCode = appVersionCode,
            perfilId = perfilId,
            generacion = genOrigen,
            guardadoMs = ahoraMs
        )
        if (!almacen.confirmarGuardado(genOrigen, cab, payloadJson)) return false
        return try {
            dir.mkdirs()
            val env = JSONObject()
                .put("esquema", cab.esquemaVersion)
                .put("versionCode", cab.appVersionCode)
                .put("perfil", cab.perfilId)
                .put("gen", cab.generacion)
                .put("guardadoMs", cab.guardadoMs)
                .put("payload", payloadJson)
            val stream = archivo.startWrite()
            try {
                stream.write(env.toString().toByteArray(Charsets.UTF_8))
                stream.flush()
                archivo.finishWrite(stream)
                true
            } catch (t: Throwable) {
                archivo.failWrite(stream)
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Synchronized
    fun borrar(): Long {
        val g = almacen.limpiar()
        try { archivo.delete() } catch (_: Throwable) {}
        return g
    }
}
