package app.seaofproblems

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.UnrecoverableKeyException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Vínculo OPCIONAL con la cuenta de Google de la persona (por perfil Sea). La cuenta Sea sigue siendo la sesión de verdad.
 *
 *  · La sesión (cookies) vive SOLO en el teléfono: archivo en noBackupFilesDir (nunca entra a respaldos), cifrado con AES-256-GCM en Android Keystore, jamás se sube a ningún servidor.
 *  · Importar es de una sola dirección (Google → Sea) y solo LEE; lo importado pasa a ser dato de Sea.
 *  · El espejo (Sea → cuenta) solo escribe con el vínculo activo Y el interruptor encendido.
 *
 * Todo es bloqueante: se llama desde hilos secundarios. Ningún fallo se propaga como excepción hacia la interfaz.
 */
object CuentaGoogle {
    private const val UA = "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"
    private const val VERSION_WEB_DEFECTO = "2.20261125.01.00"
    private const val VERSION_MUSICA_DEFECTO = "1.20261125.01.00"
    @Volatile private var versionWebActual = VERSION_WEB_DEFECTO
    @Volatile private var ultimaRevisionHuellaMs = 0L
    private val candadoHuella = Any()
    private val candadoSesion = Any()
    private const val ALIAS_LLAVE = "sop_sesion"
    private const val PROVEEDOR_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMACION_AES = "AES/GCM/NoPadding"
    private const val BITS_TAG_GCM = 128
    private val MAGIA_CIFRADO = byteArrayOf(0x53, 0x4F, 0x50, 0x31, 0x01) // "SOP1" + v1
    private const val CANAL_VINCULO = "VinculoCuentaChannel"
    private const val ID_NOTI_VINCULO = 7002
    private val handlerNoti by lazy { Handler(Looper.getMainLooper()) }
    private var ocultarNotiRunnable: Runnable? = null
    private val perfilesVinculando = ConcurrentHashMap.newKeySet<String>()
    private val perfilesSincronizando = ConcurrentHashMap.newKeySet<String>()
    private val generacionCuenta = ConcurrentHashMap<String, AtomicInteger>()
    private fun generacionActual(perfil: String) = generacionCuenta.computeIfAbsent(perfil) { AtomicInteger(0) }.get()
    private fun subirGeneracion(perfil: String) { generacionCuenta.computeIfAbsent(perfil) { AtomicInteger(0) }.incrementAndGet() }
    fun estaVinculando(perfil: String) = perfilesVinculando.contains(perfil)
    fun estaSincronizando(perfil: String) = perfilesSincronizando.contains(perfil)

    enum class FaseSync { INACTIVA, WAVE1, WAVE2, COMPLETADO, PARCIAL, ERROR }

    data class EstadoSync(
        val perfil: String,
        val enCurso: Boolean,
        val fase: FaseSync,
        val historial: Int = 0,
        val megusta: Int = 0,
        val vermastarde: Int = 0,
        val suscripciones: Int = 0,
        val listas: Int = 0,
        val musica: Int = 0,
        val faltantes: List<String> = emptyList(),
        val cancelado: Boolean = false,
        val caducada: Boolean = false,
        val mensaje: String = ""
    ) {
        fun textoProgreso(): String {
            val partes = ArrayList<String>()
            if (historial > 0) partes.add("historial $historial")
            if (megusta > 0) partes.add("me gusta $megusta")
            if (vermastarde > 0) partes.add("ver más tarde $vermastarde")
            if (suscripciones > 0) partes.add("suscripciones $suscripciones")
            if (listas > 0) partes.add("listas $listas")
            if (musica > 0) partes.add("música $musica")
            return if (partes.isEmpty()) "Trayendo tus datos" else "Trayendo tus datos · " + partes.joinToString(" · ")
        }

        fun textoResumenConteos(): String {
            val partes = ArrayList<String>()
            if (historial > 0) partes.add("historial $historial")
            if (megusta > 0) partes.add("me gusta $megusta")
            if (vermastarde > 0) partes.add("ver más tarde $vermastarde")
            if (suscripciones > 0) partes.add("suscripciones $suscripciones")
            if (listas > 0) partes.add("listas $listas")
            if (musica > 0) partes.add("música $musica")
            return partes.joinToString(" · ")
        }
    }

    internal class ControlCancelacion {
        val cancelado = AtomicBoolean(false)
        val llamadas = ConcurrentHashMap.newKeySet<Call>()
        fun cancelar() {
            cancelado.set(true)
            for (c in llamadas) {
                try { c.cancel() } catch (_: Throwable) {}
            }
        }
    }

    private val controlesSync = ConcurrentHashMap<String, ControlCancelacion>()
    private val estadosSync = ConcurrentHashMap<String, EstadoSync>()
    private val observadoresSync = CopyOnWriteArrayList<(EstadoSync) -> Unit>()
    private val candadoNotifUi = Any()
    private var ultimaNotifUiMs = 0L
    private var notifUiPendiente: Runnable? = null

    fun estadoSync(perfil: String): EstadoSync? = estadosSync[perfil]

    fun registrarObservadorSync(obs: (EstadoSync) -> Unit) {
        observadoresSync.addIfAbsent(obs)
    }

    fun quitarObservadorSync(obs: (EstadoSync) -> Unit) {
        observadoresSync.remove(obs)
    }

    private fun publicarEstadoSync(estado: EstadoSync, inmediato: Boolean = false) {
        estadosSync[estado.perfil] = estado
        if (observadoresSync.isEmpty()) return
        val ahora = System.currentTimeMillis()
        synchronized(candadoNotifUi) {
            notifUiPendiente?.let { handlerNoti.removeCallbacks(it) }
            notifUiPendiente = null
            if (inmediato || !estado.enCurso || ahora - ultimaNotifUiMs >= 250L) {
                ultimaNotifUiMs = ahora
                handlerNoti.post {
                    val actual = estadosSync[estado.perfil] ?: estado
                    for (obs in observadoresSync) try { obs(actual) } catch (_: Throwable) {}
                }
            } else {
                val r = Runnable {
                    synchronized(candadoNotifUi) { ultimaNotifUiMs = System.currentTimeMillis() }
                    val actual = estadosSync[estado.perfil] ?: estado
                    for (obs in observadoresSync) try { obs(actual) } catch (_: Throwable) {}
                }
                notifUiPendiente = r
                handlerNoti.postDelayed(r, 250L)
            }
        }
    }

    fun cancelarSincronizacion(perfil: String) {
        controlesSync[perfil]?.cancelar()
    }

    fun infoParcial(ctx: Context, perfil: String): String? {
        val p = prefs(ctx, perfil)
        if (!p.getBoolean("sync_parcial", false)) return null
        return p.getString("sync_faltantes", null)?.takeIf { it.isNotBlank() } ?: "pendiente"
    }

    const val ACCION_CANCELAR_SYNC = "app.seaofproblems.CANCELAR_SYNC"

    // La sincronización rutinaria es discreta: su estado vive en Perfil, sin cartel ni notificación.
    // Solo un error real (p. ej. no poder vincular) usa notificarVinculo.
    private fun cancelarNotificacionVinculo(ctx: Context) {
        handlerNoti.post {
            ocultarNotiRunnable?.let { handlerNoti.removeCallbacks(it) }
            ocultarNotiRunnable = null
            try { NotificationManagerCompat.from(ctx).cancel(ID_NOTI_VINCULO) } catch (_: Throwable) {}
        }
    }

    private fun notificarVinculo(
        ctx: Context,
        titulo: String,
        progreso: Int,
        indeterminado: Boolean,
        enCurso: Boolean,
        autoOcultarMs: Long = 0L,
        detalle: String? = null,
        perfilCancelar: String? = null,
        maxProgreso: Int = 3
    ) {
        handlerNoti.post {
            ocultarNotiRunnable?.let { handlerNoti.removeCallbacks(it) }
            ocultarNotiRunnable = null
            try {
                val nm = NotificationManagerCompat.from(ctx)
                if (!nm.areNotificationsEnabled()) return@post
                if (Build.VERSION.SDK_INT >= 26) {
                    val m = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    m.createNotificationChannel(
                        NotificationChannel(CANAL_VINCULO, "Vínculo de tu cuenta", NotificationManager.IMPORTANCE_DEFAULT).apply {
                            setSound(null, null)
                            enableVibration(false)
                        }
                    )
                }
                val abrir = Intent(ctx, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pi = PendingIntent.getActivity(ctx, ID_NOTI_VINCULO, abrir, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val icono = when {
                    enCurso -> R.drawable.ic_op_recargar
                    autoOcultarMs > 0L -> R.drawable.ic_op_ok
                    else -> R.drawable.ic_op_alerta
                }
                val b = NotificationCompat.Builder(ctx, CANAL_VINCULO)
                    .setSmallIcon(icono)
                    .setContentTitle(titulo)
                    .setOnlyAlertOnce(true)
                    .setOngoing(enCurso)
                    .setAutoCancel(!enCurso)
                    .setContentIntent(pi)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                if (!detalle.isNullOrBlank()) {
                    b.setContentText(detalle)
                    b.setStyle(NotificationCompat.BigTextStyle().bigText(detalle))
                }
                if (enCurso && !perfilCancelar.isNullOrBlank()) {
                    val cancelarInt = Intent(ctx, SyncCancelarReceiver::class.java).apply {
                        action = ACCION_CANCELAR_SYNC
                        putExtra("perfil", perfilCancelar)
                    }
                    val piCancelar = PendingIntent.getBroadcast(
                        ctx, ID_NOTI_VINCULO + 1, cancelarInt,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    b.addAction(0, "Cancelar", piCancelar)
                }
                if (enCurso) b.setProgress(maxProgreso, progreso, indeterminado) else b.setProgress(0, 0, false)
                @Suppress("MissingPermission") nm.notify(ID_NOTI_VINCULO, b.build())
                if (autoOcultarMs > 0L) {
                    val r = Runnable {
                        try { NotificationManagerCompat.from(ctx).cancel(ID_NOTI_VINCULO) } catch (_: Throwable) {}
                    }
                    ocultarNotiRunnable = r
                    handlerNoti.postDelayed(r, autoOcultarMs)
                }
            } catch (_: Throwable) {}
        }
    }
    private const val ORIGEN = "https://www.youtube.com"
    private val JSON = "application/json".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()

    // ---------------------------------------------------------------- caja cifrada en Android Keystore (solo en el teléfono)
    private fun obtenerLlave(crearSiFalta: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(PROVEEDOR_KEYSTORE).apply { load(null) }
        val existente = try { ks.getKey(ALIAS_LLAVE, null) as? SecretKey } catch (_: Throwable) { null }
        if (existente != null) return existente
        if (!crearSiFalta) return null
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVEEDOR_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS_LLAVE,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    private fun borrarLlaveKeystore() {
        try {
            val ks = KeyStore.getInstance(PROVEEDOR_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(ALIAS_LLAVE)) ks.deleteEntry(ALIAS_LLAVE)
        } catch (_: Throwable) {}
    }

    private fun cifrar(textoPlano: String): ByteArray? {
        if (textoPlano.isBlank()) return null
        val planoBytes = textoPlano.toByteArray(Charsets.UTF_8)
        fun intentar(llave: SecretKey): ByteArray {
            val cipher = Cipher.getInstance(TRANSFORMACION_AES)
            cipher.init(Cipher.ENCRYPT_MODE, llave)
            val iv = cipher.iv
            val cuerpo = cipher.doFinal(planoBytes)
            val out = ByteArray(MAGIA_CIFRADO.size + 1 + iv.size + cuerpo.size)
            System.arraycopy(MAGIA_CIFRADO, 0, out, 0, MAGIA_CIFRADO.size)
            out[MAGIA_CIFRADO.size] = iv.size.toByte()
            System.arraycopy(iv, 0, out, MAGIA_CIFRADO.size + 1, iv.size)
            System.arraycopy(cuerpo, 0, out, MAGIA_CIFRADO.size + 1 + iv.size, cuerpo.size)
            return out
        }
        return try {
            val llave = obtenerLlave(crearSiFalta = true) ?: return null
            try {
                intentar(llave)
            } catch (_: InvalidKeyException) {
                borrarLlaveKeystore()
                val nueva = obtenerLlave(crearSiFalta = true) ?: return null
                intentar(nueva)
            }
        } catch (_: Throwable) {
            null
        } finally {
            planoBytes.fill(0)
        }
    }

    private fun esFormatoCifrado(datos: ByteArray): Boolean {
        if (datos.size <= MAGIA_CIFRADO.size + 1) return false
        for (i in MAGIA_CIFRADO.indices) {
            if (datos[i] != MAGIA_CIFRADO[i]) return false
        }
        return true
    }

    private fun descifrar(datos: ByteArray): String? {
        if (!esFormatoCifrado(datos)) return null
        val ivLen = datos[MAGIA_CIFRADO.size].toInt() and 0xFF
        val inicioIv = MAGIA_CIFRADO.size + 1
        val inicioCuerpo = inicioIv + ivLen
        if (ivLen !in 12..32 || datos.size <= inicioCuerpo + (BITS_TAG_GCM / 8)) return null
        val iv = datos.copyOfRange(inicioIv, inicioCuerpo)
        val cuerpo = datos.copyOfRange(inicioCuerpo, datos.size)
        var planoBytes: ByteArray? = null
        return try {
            val llave = obtenerLlave(crearSiFalta = false) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMACION_AES)
            cipher.init(Cipher.DECRYPT_MODE, llave, GCMParameterSpec(BITS_TAG_GCM, iv))
            planoBytes = cipher.doFinal(cuerpo)
            String(planoBytes, Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (e: Throwable) {
            if (e is InvalidKeyException || e is UnrecoverableKeyException || e is KeyStoreException) {
                borrarLlaveKeystore()
            }
            null
        } finally {
            planoBytes?.fill(0)
        }
    }

    private fun pareceTextoPlanoCookies(datos: ByteArray): Boolean {
        if (datos.isEmpty()) return false
        for (b in datos) {
            val u = b.toInt() and 0xFF
            if (u != 0x09 && (u < 0x20 || u == 0x7F)) return false
        }
        val s = String(datos, Charsets.UTF_8)
        return s.contains('=') && s.isNotBlank()
    }

    private fun sobrescribirYBorrar(f: File) {
        try {
            if (f.exists()) {
                val len = f.length().coerceIn(0L, 1024L * 1024L).toInt()
                if (len > 0) {
                    try {
                        FileOutputStream(f, false).use { out ->
                            out.write(ByteArray(len))
                            out.fd.sync()
                        }
                    } catch (_: Throwable) {}
                }
                f.delete()
            }
        } catch (_: Throwable) {}
    }

    private fun escribirCifrado(f: File, datos: ByteArray, sobrescribirPrevio: Boolean = false): Boolean {
        return try {
            val tmp = File(f.parentFile, "${f.name}.tmp")
            FileOutputStream(tmp, false).use { out ->
                out.write(datos)
                out.fd.sync()
            }
            if (sobrescribirPrevio && f.exists()) {
                sobrescribirYBorrar(f)
            }
            if (!tmp.renameTo(f)) {
                FileOutputStream(f, false).use { out ->
                    out.write(datos)
                    out.fd.sync()
                }
                tmp.delete()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun limpiarSesionCorrupta(ctx: Context, perfil: String, f: File = archivoSesion(ctx, perfil)) {
        sobrescribirYBorrar(f)
        sobrescribirYBorrar(File(f.parentFile, "${f.name}.tmp"))
        if (f == archivoSesion(ctx, perfil)) marcarCaducada(ctx, perfil)
    }

    /** Lee la sesión solo en memoria; si aún está en texto plano, la migra cifrada y sobrescribe/borra el plano; si está corrupta, limpia con gracia. */
    private fun leerODescifrarInterno(ctx: Context, perfil: String, f: File = archivoSesion(ctx, perfil)): String? {
        if (!f.exists() || f.length() == 0L) return null
        val bytes = try { f.readBytes() } catch (_: Throwable) { return null }
        if (bytes.isEmpty()) return null
        if (esFormatoCifrado(bytes)) {
            val descifrada = descifrar(bytes)
            if (descifrada == null) limpiarSesionCorrupta(ctx, perfil, f)
            return descifrada
        }
        if (!pareceTextoPlanoCookies(bytes)) {
            limpiarSesionCorrupta(ctx, perfil, f)
            return null
        }
        val textoPlano = String(bytes, Charsets.UTF_8)
        val cifrados = cifrar(textoPlano)
        if (cifrados == null || descifrar(cifrados) != textoPlano) {
            limpiarSesionCorrupta(ctx, perfil, f)
            return null
        }
        if (!escribirCifrado(f, cifrados, sobrescribirPrevio = true)) {
            limpiarSesionCorrupta(ctx, perfil, f)
            return null
        }
        return textoPlano
    }

    private fun migrarSesionesPlanas(ctx: Context) {
        synchronized(candadoSesion) {
            val dir = try { ctx.noBackupFilesDir } catch (_: Throwable) { return }
            val tmps = dir.listFiles { f -> f.isFile && f.name.startsWith("sesion_") && f.name.endsWith(".dat.tmp") } ?: emptyArray()
            for (tmp in tmps) {
                val dat = File(dir, tmp.name.removeSuffix(".tmp"))
                if (!dat.exists() || dat.length() == 0L) {
                    val b = try { tmp.readBytes() } catch (_: Throwable) { null }
                    if (b != null && esFormatoCifrado(b) && descifrar(b) != null) {
                        tmp.renameTo(dat)
                    } else {
                        sobrescribirYBorrar(tmp)
                    }
                } else {
                    sobrescribirYBorrar(tmp)
                }
            }
            val archivos = dir.listFiles { f -> f.isFile && f.name.startsWith("sesion_") && f.name.endsWith(".dat") && !f.name.contains("__cta_") } ?: return
            for (f in archivos) {
                val perfil = f.name.removePrefix("sesion_").removeSuffix(".dat")
                if (perfil.isNotBlank()) leerODescifrarInterno(ctx, perfil, f)
            }
        }
    }

    // ---------------------------------------------------------------- sesión (solo en el teléfono)
    private fun archivoSesion(ctx: Context, perfil: String) = File(ctx.noBackupFilesDir, "sesion_$perfil.dat")
    private fun prefs(ctx: Context, perfil: String) = Almacen.prefs(ctx, perfil, "vinculo")

    fun vinculada(ctx: Context, perfil: String) = synchronized(candadoSesion) {
        archivoSesion(ctx, perfil).let { it.exists() && it.length() > 0 }
    }
    private fun cookies(ctx: Context, perfil: String): String? = synchronized(candadoSesion) {
        leerODescifrarInterno(ctx, perfil)
    }

    fun caducada(ctx: Context, perfil: String) = prefs(ctx, perfil).getBoolean("caducada", false)
    fun nombre(ctx: Context, perfil: String): String? = prefs(ctx, perfil).getString("nombre", null)

    /** Identidad estable de la cuenta activa (huella, sin secreto): ámbito de sincronización. */
    fun idCuentaActiva(ctx: Context, perfil: String): String? {
        if (!vinculada(ctx, perfil)) return null
        // La pref la escriben activar/registrar al guardar la sesión: leerla evita descifrar
        // con Keystore en cada llamada (esto se pide desde la UI y en cada cambio de sync).
        prefs(ctx, perfil).getString("cuenta_activa", null)?.takeIf { it.isNotBlank() }?.let { return it }
        return idDeCookies(cookies(ctx, perfil))
    }
    fun foto(ctx: Context, perfil: String): String? = prefs(ctx, perfil).getString("foto", null)
    fun ultimaSync(ctx: Context, perfil: String) = prefs(ctx, perfil).getLong("ultima_sync", 0L)

    // ---------------------------------------------------------------- varias cuentas Google por perfil
    // La cuenta ACTIVA vive donde siempre (sesion_<perfil>.dat): todo el resto de la app sigue igual.
    // Las demás quedan guardadas cifradas en sesion_<perfil>__cta_<id>.dat y el registro (nombre/foto)
    // en las prefs del vínculo. Cambiar de cuenta solo intercambia archivos: no borra datos, perfiles
    data class CuentaGuardada(val id: String, val nombre: String?, val foto: String?, val activa: Boolean)

    private fun archivoCuenta(ctx: Context, perfil: String, id: String) =
        File(ctx.noBackupFilesDir, "sesion_${perfil}__cta_$id.dat")

    /** Identidad estable de una sesión sin guardar el secreto: huella del SAPISID. */
    private fun idDeCookies(cabecera: String?): String? {
        val sid = cabecera?.let { parsearCookies(it)["SAPISID"] ?: parsearCookies(it)["__Secure-3PAPISID"] ?: parsearCookies(it)["__Secure-1PAPISID"] }
            ?: return null
        return MessageDigest.getInstance("SHA-256").digest(sid.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun leerRegistro(ctx: Context, perfil: String): MutableList<CuentaGuardada> {
        val lista = mutableListOf<CuentaGuardada>()
        try {
            val arr = JSONArray(prefs(ctx, perfil).getString("cuentas_json", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                lista.add(CuentaGuardada(o.getString("id"), o.optString("nombre").ifBlank { null },
                    o.optString("foto").ifBlank { null }, false))
            }
        } catch (_: Throwable) {}
        return lista
    }

    private fun guardarRegistro(ctx: Context, perfil: String, lista: List<CuentaGuardada>, activaId: String?) {
        val arr = JSONArray()
        for (c in lista) arr.put(JSONObject().put("id", c.id).put("nombre", c.nombre ?: "").put("foto", c.foto ?: ""))
        prefs(ctx, perfil).edit().putString("cuentas_json", arr.toString())
            .putString("cuenta_activa", activaId).apply()
    }

    /** Registra la sesión activa en la lista (migra sola la cuenta que ya existía antes de esta función). */
    fun registrarCuentaActiva(ctx: Context, perfil: String, nombreCuenta: String? = null, fotoCuenta: String? = null) {
        if (!vinculada(ctx, perfil)) return
        if (nombreCuenta == null && fotoCuenta == null) {
            val activaId = prefs(ctx, perfil).getString("cuenta_activa", null)
            if (!activaId.isNullOrBlank() && leerRegistro(ctx, perfil).any { it.id == activaId }) return
        }
        val id = idDeCookies(cookies(ctx, perfil)) ?: prefs(ctx, perfil).getString("cuenta_activa", null) ?: return
        val lista = leerRegistro(ctx, perfil)
        val nom = nombreCuenta ?: nombre(ctx, perfil)
        val fot = fotoCuenta ?: foto(ctx, perfil)
        val i = lista.indexOfFirst { it.id == id }
        if (i >= 0) lista[i] = lista[i].copy(nombre = nom ?: lista[i].nombre, foto = fot ?: lista[i].foto)
        else lista.add(CuentaGuardada(id, nom, fot, true))
        guardarRegistro(ctx, perfil, lista, id)
    }

    /** Todas las cuentas guardadas de este perfil, la activa marcada. */
    fun cuentas(ctx: Context, perfil: String): List<CuentaGuardada> {
        registrarCuentaActiva(ctx, perfil)
        val activaId = prefs(ctx, perfil).getString("cuenta_activa", null)
        return leerRegistro(ctx, perfil)
            .filter { it.id == activaId || archivoCuenta(ctx, perfil, it.id).let { f -> f.exists() && f.length() > 0 } }
            .map { it.copy(activa = it.id == activaId) }
    }

    /** Archiva la sesión activa en su casilla antes de que otra cuenta ocupe su lugar. */
    private fun archivarSesionActual(ctx: Context, perfil: String, cookiesNuevas: String? = null) {
        synchronized(candadoSesion) {
            val actual = leerODescifrarInterno(ctx, perfil) ?: return
            val id = idDeCookies(actual) ?: return
            if (cookiesNuevas != null && idDeCookies(cookiesNuevas) == id) return  // es la misma cuenta
            val cifrados = cifrar(actual) ?: return
            if (escribirCifrado(archivoCuenta(ctx, perfil, id), cifrados)) {
                val lista = leerRegistro(ctx, perfil)
                if (lista.none { it.id == id }) {
                    lista.add(CuentaGuardada(id, nombre(ctx, perfil), foto(ctx, perfil), false))
                    guardarRegistro(ctx, perfil, lista, prefs(ctx, perfil).getString("cuenta_activa", null))
                }
            }
        }
    }


    // Datos que nacen de la cuenta vinculada: se guardan por cuenta, nunca se mezclan al cambiar.
    private val BASES_CUENTA = listOf("historial", "megusta", "ver_mas_tarde", "listas_sea",
        "canales_seguidos", "feed_cuenta", "seguidos_feed", "seguidos_visto")
    private val CLAVES_SYNC_CUENTA = listOf("sync_parcial", "sync_faltantes", "sync_cancelado_manual",
        "sync_secciones_hechas", "sync_listas_hechas", "ultima_sync", "ultima_completa", "nombre_aplicado", "foto_aplicada")

    private fun copiarPrefs(origen: android.content.SharedPreferences, destino: android.content.SharedPreferences) {
        if (origen.all == destino.all) return   // ya está igual: no reescribir ni fsync
        val e = destino.edit().clear()
        for ((k, v) in origen.all) when (v) {
            is String -> e.putString(k, v)
            is Boolean -> e.putBoolean(k, v)
            is Long -> e.putLong(k, v)
            is Int -> e.putInt(k, v)
            is Float -> e.putFloat(k, v)
            is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
        }
        e.commit()
    }

    /** Archiva los datos de [desdeId] en su casilla y restaura los de [haciaId] (vacío si nunca sincronizó). */
    private fun cambiarDatosCuenta(ctx: Context, perfil: String, desdeId: String?, haciaId: String?) {
        if (desdeId == haciaId) return
        cancelarSincronizacion(perfil)
        subirGeneracion(perfil)
        synchronized(Almacen.CANDADO_HISTORIAL) {
        synchronized(Almacen.CANDADO_PLANAS) {
        synchronized(Almacen.CANDADO_LISTAS) {
            // Las 8 bases se copian en paralelo (cada commit es un fsync; en serie el cambio
            // tardaba segundos con historiales grandes). Los candados se mantienen todo el rato,
            // así ninguna sincronización escribe en medio ni se mezclan cuentas.
            val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "sop-cambio-datos").apply { isDaemon = true } }
            try {
                val latch = CountDownLatch(BASES_CUENTA.size)
                for (base in BASES_CUENTA) pool.execute {
                    try {
                        val actual = Almacen.prefs(ctx, perfil, base)
                        if (desdeId != null) copiarPrefs(actual, Almacen.prefs(ctx, perfil, "${base}__cta_$desdeId"))
                        if (haciaId != null) copiarPrefs(Almacen.prefs(ctx, perfil, "${base}__cta_$haciaId"), actual)
                        else if (actual.all.isNotEmpty()) actual.edit().clear().commit()
                    } finally { latch.countDown() }
                }
                latch.await()
            } finally { pool.shutdown() }
            val v = prefs(ctx, perfil)
            if (desdeId != null) {
                val casilla = Almacen.prefs(ctx, perfil, "vinculo__cta_$desdeId").edit().clear()
                for (k in CLAVES_SYNC_CUENTA) when (val valor = v.all[k]) {
                    is String -> casilla.putString(k, valor)
                    is Boolean -> casilla.putBoolean(k, valor)
                    is Long -> casilla.putLong(k, valor)
                    is Set<*> -> casilla.putStringSet(k, valor.filterIsInstance<String>().toSet())
                }
                casilla.commit()
            }
            val destino = if (haciaId != null) Almacen.prefs(ctx, perfil, "vinculo__cta_$haciaId") else null
            val e = v.edit()
            for (k in CLAVES_SYNC_CUENTA) {
                e.remove(k)
                when (val valor = destino?.all?.get(k)) {
                    is String -> e.putString(k, valor)
                    is Boolean -> e.putBoolean(k, valor)
                    is Long -> e.putLong(k, valor)
                    is Set<*> -> e.putStringSet(k, valor.filterIsInstance<String>().toSet())
                }
            }
            e.commit()
        } } }
        estadosSync.remove(perfil)
    }

    /** Cambia a otra cuenta guardada sin borrar nada: archiva la actual y pone la elegida como activa. */
    fun activarCuenta(ctx: Context, perfil: String, id: String): Boolean {
        val destino = cuentas(ctx, perfil).firstOrNull { it.id == id } ?: return false
        if (destino.activa) return true
        val fDestino = archivoCuenta(ctx, perfil, id)
        if (!fDestino.exists() || fDestino.length() == 0L) return false
        val desdeId = prefs(ctx, perfil).getString("cuenta_activa", null)?.takeIf { it.isNotBlank() }
            ?: idDeCookies(cookies(ctx, perfil))
        // Una sola descifrada para verificar que la sesión guardada sirve; el intercambio en sí
        // copia los bytes ya cifrados (antes: descifrar+cifrar la saliente y la entrante, 4
        // operaciones Keystore y 2 fsync por cambio).
        val cabeceraDestino = synchronized(candadoSesion) { leerODescifrarInterno(ctx, perfil, fDestino) } ?: return false
        if (idDeCookies(cabeceraDestino) != id) return false
        val fActual = archivoSesion(ctx, perfil)
        val bytesActual = if (desdeId != null && fActual.exists()) try { fActual.readBytes() } catch (_: Throwable) { null } else null
        if (desdeId != null && bytesActual != null && esFormatoCifrado(bytesActual)) {
            synchronized(candadoSesion) { escribirCifrado(archivoCuenta(ctx, perfil, desdeId), bytesActual) }
            val lista = leerRegistro(ctx, perfil)
            if (lista.none { it.id == desdeId }) {
                lista.add(CuentaGuardada(desdeId, nombre(ctx, perfil), foto(ctx, perfil), false))
                guardarRegistro(ctx, perfil, lista, desdeId)
            }
        } else {
            archivarSesionActual(ctx, perfil)
        }
        cambiarDatosCuenta(ctx, perfil, desdeId, id)
        val ok = synchronized(candadoSesion) {
            val bytes = try { fDestino.readBytes() } catch (_: Throwable) { null }
            if (bytes != null && esFormatoCifrado(bytes)) escribirCifrado(fActual, bytes)
            else {
                val cifrados = cifrar(cabeceraDestino) ?: return@synchronized false
                escribirCifrado(fActual, cifrados)
            }
        }
        if (!ok) return false
        prefs(ctx, perfil).edit()
            .putString("nombre", destino.nombre ?: "")
            .putString("foto", destino.foto ?: "")
            .putBoolean("caducada", false)
            .apply()
        guardarRegistro(ctx, perfil, leerRegistro(ctx, perfil), id)
        // Programar trabajos y arrancar la recepción no deben retrasar el cambio en pantalla.
        Thread({
            try { programar(ctx) } catch (_: Throwable) {}
            try { Edicion.iniciarSync(ctx) } catch (_: Throwable) {} // nuevo ámbito: recepción inmediata de esa cuenta
        }, "sop-cambio-cuenta-post").apply { isDaemon = true }.start()
        return true
    }

    // Cambiar de cuenta copia las bases de datos de la cuenta (historial/listas/suscripciones, con
    // commit a disco) y descifra sesiones: en el hilo principal eso es el ANR al tocar el selector.
    // Va en un hilo serial de fondo; el resultado vuelve al hilo principal.
    private val ejecutorCambioCuenta = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sop-cambio-cuenta").apply { isDaemon = true }
    }
    private val perfilesCambiando = ConcurrentHashMap.newKeySet<String>()
    fun estaCambiandoCuenta(perfil: String) = perfilesCambiando.contains(perfil)

    fun activarCuentaAsync(ctx: Context, perfil: String, id: String, alTerminar: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        if (!perfilesCambiando.add(perfil)) { handlerNoti.post { alTerminar(false) }; return }
        ejecutorCambioCuenta.execute {
            val ok = try { activarCuenta(app, perfil, id) } catch (t: Throwable) {
                android.util.Log.e("CuentaGoogle", "Fallo al cambiar de cuenta", t); false
            } finally { perfilesCambiando.remove(perfil) }
            handlerNoti.post { alTerminar(ok) }
        }
    }

    /** Sesión activa lista para pasarla, cifrada, a la TV vinculada (control remoto AVANZADO). Nunca va en claro por la red. */
    fun exportarSesionActivaParaTv(ctx: Context, perfil: String): JSONObject? {
        if (!vinculada(ctx, perfil) || caducada(ctx, perfil)) return null
        val cabecera = cookies(ctx, perfil) ?: return null
        val id = idDeCookies(cabecera) ?: return null
        registrarCuentaActiva(ctx, perfil)
        return JSONObject().put("id", id).put("nombre", nombre(ctx, perfil) ?: "")
            .put("foto", foto(ctx, perfil) ?: "").put("cookies", cabecera)
    }

    /**
     * Recibe en la TV la misma cuenta que el celular acaba de activar. La cuenta que la TV tenía queda
     * archivada en su selector (no se borra nada: datos y perfiles intactos) y la recibida
     * pasa a activa, así historial y control remoto trabajan sobre la misma cuenta en ambos aparatos.
     */
    fun importarSesionDesdeCelular(ctx: Context, perfil: String, datos: JSONObject): Boolean {
        val cabecera = datos.optString("cookies")
        if (cabecera.isBlank() || cabecera.length > 32768 || !pareceTextoPlanoCookies(cabecera.toByteArray(Charsets.UTF_8))) return false
        val id = idDeCookies(cabecera) ?: return false
        if (datos.optString("id").isNotBlank() && datos.optString("id") != id) return false
        val desdeId = idDeCookies(cookies(ctx, perfil)) ?: prefs(ctx, perfil).getString("cuenta_activa", null)
        archivarSesionActual(ctx, perfil, cabecera)
        cambiarDatosCuenta(ctx, perfil, desdeId, id)
        if (!guardarSesion(ctx, perfil, cabecera)) return false
        prefs(ctx, perfil).edit()
            .putString("nombre", datos.optString("nombre").take(120))
            .putString("foto", datos.optString("foto").take(500))
            .putBoolean("caducada", false)
            .apply()
        registrarCuentaActiva(ctx, perfil, datos.optString("nombre").ifBlank { null }, datos.optString("foto").ifBlank { null })
        try { programar(ctx) } catch (_: Throwable) {}
        try { Edicion.iniciarSync(ctx) } catch (_: Throwable) {}
        return true
    }

    /** Quita una cuenta guardada (no la activa). */
    fun quitarCuenta(ctx: Context, perfil: String, id: String) {
        if (prefs(ctx, perfil).getString("cuenta_activa", null) == id) return
        synchronized(candadoSesion) { sobrescribirYBorrar(archivoCuenta(ctx, perfil, id)) }
        guardarRegistro(ctx, perfil, leerRegistro(ctx, perfil).filter { it.id != id },
            prefs(ctx, perfil).getString("cuenta_activa", null))
    }

    fun sesionParaReproducir(ctx: Context): Pair<String, String>? {
        val perfil = try {
            ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"
        } catch (_: Throwable) { "principal" }
        if (!vinculada(ctx, perfil) || caducada(ctx, perfil)) return null
        val c = cookies(ctx, perfil) ?: return null
        val sid = Regex("(?:^|;\\s*)(?:SAPISID|__Secure-3PAPISID|__Secure-1PAPISID)=([^;]+)").find(c)?.groupValues?.get(1) ?: return null
        val ts = System.currentTimeMillis() / 1000
        val hash = MessageDigest.getInstance("SHA-1").digest("$ts $sid $ORIGEN".toByteArray()).joinToString("") { "%02x".format(it) }
        val auth = "SAPISIDHASH ${ts}_$hash"
        return Pair(c, auth)
    }

    // Interruptores del menú Sincronización: qué traer (todos activos por defecto) y el espejo (apagado por defecto)
    val PARTES = listOf("cuenta" to "Cuenta", "historial" to "Historial", "suscripciones" to "Suscripciones", "megusta" to "Me gusta", "vermastarde" to "Ver más tarde", "listas" to "Listas", "musica" to "Música")
    fun parteActiva(ctx: Context, perfil: String, clave: String) = prefs(ctx, perfil).getBoolean("traer_$clave", true)
    fun fijarParte(ctx: Context, perfil: String, clave: String, v: Boolean) { prefs(ctx, perfil).edit().putBoolean("traer_$clave", v).apply() }
    fun historialPausado(ctx: Context, perfil: String) = prefs(ctx, perfil).getBoolean("historial_pausado", false)
    fun fijarHistorialPausado(ctx: Context, perfil: String, v: Boolean) { prefs(ctx, perfil).edit().putBoolean("historial_pausado", v).apply() }
    fun espejoActivo(ctx: Context, perfil: String) = vinculada(ctx, perfil) && prefs(ctx, perfil).getBoolean("espejo", true)
    fun fijarEspejo(ctx: Context, perfil: String, v: Boolean) { prefs(ctx, perfil).edit().putBoolean("espejo", v).apply() }

    /** Borra la sesión del teléfono por completo (archivo, cookies del visor web y cola del espejo). Lo ya importado se queda en Sea. */
    fun desvincular(ctx: Context, perfil: String) {
        synchronized(candadoSesion) {
            val f = archivoSesion(ctx, perfil)
            sobrescribirYBorrar(f)
            sobrescribirYBorrar(File(f.parentFile, "${f.name}.tmp"))
        }
        try { File(ctx.noBackupFilesDir, "espejo_$perfil.json").delete() } catch (_: Exception) {}
        try { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() } catch (_: Throwable) {}
        try { WebView(ctx).apply { clearCache(true); clearHistory(); destroy() }; android.webkit.WebStorage.getInstance().deleteAllData() } catch (_: Throwable) {}
        prefs(ctx, perfil).edit().remove("caducada").remove("espejo").remove("revalidado_en").apply()
        // Sale solo la cuenta activa del registro; si quedan otras guardadas, la primera pasa a activa.
        val activaId = prefs(ctx, perfil).getString("cuenta_activa", null)
        val restantes = leerRegistro(ctx, perfil).filter { it.id != activaId }
        guardarRegistro(ctx, perfil, restantes, null)
        restantes.firstOrNull()?.let { activarCuenta(ctx, perfil, it.id) }
    }

    /**
     * Guarda la sesión ya validada. Si el cifrado o la escritura fallan, la sesión anterior queda intacta
     * (antes se borraba: cambiar de cuenta y fallar dejaba el perfil sin ninguna sesión). Devuelve si guardó.
     */
    private fun guardarSesion(ctx: Context, perfil: String, cabecera: String): Boolean {
        synchronized(candadoSesion) {
            val f = archivoSesion(ctx, perfil)
            val cifrados = cifrar(cabecera) ?: return false
            return escribirCifrado(f, cifrados)
        }
    }

    // E-018: una sesión que deja de responder no es un fallo de SOP: se marca, el contenido sigue sin cuenta y no va al
    private fun marcarCaducada(ctx: Context, perfil: String) {
        prefs(ctx, perfil).edit().putBoolean("caducada", true).apply()
    }

    private const val REVALIDAR_CADA_MS = 3_600_000L

    /**
     * E-018: con la sesión marcada como muerta, una prueba silenciosa como mucho una vez por hora (desde los trabajos de fondo).
     * Si la cuenta vuelve a responder con la sesión iniciada, se quita la marca. Devuelve si quedó viva.
     */
    fun revalidarSiCaducada(ctx: Context, perfil: String): Boolean {
        if (!vinculada(ctx, perfil) || !caducada(ctx, perfil)) return false
        val p = prefs(ctx, perfil)
        val ahora = System.currentTimeMillis()
        if (ahora - p.getLong("revalidado_en", 0L) < REVALIDAR_CADA_MS) return false
        p.edit().putLong("revalidado_en", ahora).apply()
        return try {
            val s = Sesion(ctx, perfil)
            val j = s.post("browse", JSONObject().put("browseId", "FEwhat_to_watch"))
            val ok = j != null && !s.caducada && sesionActivaEnRespuesta(j)
            if (ok) p.edit().putBoolean("caducada", false).apply()
            ok
        } catch (_: Throwable) { false }
    }

    private fun parsearCookies(cabecera: String?): LinkedHashMap<String, String> {
        val mapa = LinkedHashMap<String, String>()
        if (cabecera.isNullOrBlank()) return mapa
        for (parte in cabecera.split(';')) {
            val p = parte.trim()
            val eq = p.indexOf('=')
            if (eq > 0) {
                val nombre = p.substring(0, eq).trim()
                val valor = p.substring(eq + 1).trim()
                if (nombre.isNotEmpty()) mapa[nombre] = valor
            }
        }
        return mapa
    }

    private fun fusionarCadenaCookies(actual: String, setCookies: List<String>): Pair<String, Boolean> {
        val mapa = parsearCookies(actual)
        var cambio = false
        for (cabecera in setCookies) {
            val par = cabecera.substringBefore(';').trim()
            val eq = par.indexOf('=')
            if (eq <= 0) continue
            val nombre = par.substring(0, eq).trim()
            val valor = par.substring(eq + 1).trim()
            if (nombre.isEmpty()) continue
            val attrs = cabecera.substringAfter(';', "").lowercase()
            val expirada = Regex("(?:^|;)\\s*max-age\\s*=\\s*0\\b").containsMatchIn(attrs) ||
                Regex("(?:^|;)\\s*expires\\s*=[^;]*\\b1970\\b").containsMatchIn(attrs)
            if (expirada) {
                if (mapa.remove(nombre) != null) cambio = true
            } else if (mapa[nombre] != valor) {
                mapa[nombre] = valor
                cambio = true
            }
        }
        if (!cambio || mapa.isEmpty()) return actual to false
        return mapa.entries.joinToString("; ") { "${it.key}=${it.value}" } to true
    }

    private fun fusionarCookies(ctx: Context, perfil: String, setCookies: List<String>): String? {
        if (setCookies.isEmpty()) return null
        synchronized(candadoSesion) {
            val f = archivoSesion(ctx, perfil)
            val actual = leerODescifrarInterno(ctx, perfil, f) ?: return null
            val (nuevo, cambio) = fusionarCadenaCookies(actual, setCookies)
            if (!cambio) return actual
            val cifrados = cifrar(nuevo)
            if (cifrados == null || !escribirCifrado(f, cifrados)) {
                return actual
            }
            return nuevo
        }
    }

    private fun refrescarHuella() {
        synchronized(candadoHuella) {
            val ahora = System.currentTimeMillis()
            if (ahora - ultimaRevisionHuellaMs < 60_000L) return
            ultimaRevisionHuellaMs = ahora
            try {
                val req = Request.Builder()
                    .url("$ORIGEN/?app=desktop&persist_app=0")
                    .header("User-Agent", UA)
                    .build()
                http.newCall(req).execute().use { r ->
                    if (r.isSuccessful) {
                        val html = r.body?.string() ?: ""
                        val v = Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"(2\\.[^\"]+)\"").find(html)?.groupValues?.get(1)
                            ?: Regex("\"clientVersion\"\\s*:\\s*\"(2\\.[^\"]+)\"").find(html)?.groupValues?.get(1)
                        if (!v.isNullOrBlank()) versionWebActual = v
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    // ---------------------------------------------------------------- inicio de sesión en una vista web DENTRO de la app
    @SuppressLint("SetJavaScriptEnabled")
    fun abrirInicioSesion(act: Activity, perfil: String, guardarAlValidar: Boolean = true, alTerminar: (Boolean, String?) -> Unit) {
        val dlg = DialogoTv(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val raiz = FrameLayout(act).apply { setBackgroundColor(Color.WHITE) }
        val wv = WebView(act)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var cerrado = false
        var validando = false
        var lecturaAnterior: Map<String, String>? = null
        var intentosEstabilidad = 0
        var comprobarEstabilidad: Runnable? = null

        fun cancelarComprobacion() {
            comprobarEstabilidad?.let { handler.removeCallbacks(it) }
            comprobarEstabilidad = null
            lecturaAnterior = null
            intentosEstabilidad = 0
        }

        fun terminar(ok: Boolean, cookiesValidadas: String? = null) {
            if (cerrado) return
            cerrado = true
            cancelarComprobacion()
            try { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() } catch (_: Throwable) {}
            try { raiz.removeView(wv); wv.destroy() } catch (_: Throwable) {}
            try { dlg.dismiss() } catch (_: Throwable) {}
            alTerminar(ok, cookiesValidadas)
        }

        val avisoValidando = android.widget.TextView(act).apply {
            text = "Validando sesión…"; setTextColor(androidx.core.content.ContextCompat.getColor(act, R.color.mar_texto)); textSize = 15f
            visibility = android.view.View.GONE
            val d = act.resources.displayMetrics.density
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            background = Estilo.placa(act, Estilo.lechoso(0xEB), radioDp = 4f, intensidadSombra = 1.15f)
        }

        // En la TV, la página de la fuente que se abre al terminar de entrar (y que se queda unos segundos mientras se valida la
        // sesión) nunca se ve: la tapa una pantalla de SOP con su aviso (SOP, 2026-12-07: «al vincular se muestra la interfaz
        // de yt tv web, eso es lo que quiero quitar»). El teléfono sigue igual.
        val enTv = Tv.esTv(act)
        val tapa = android.view.View(act).apply {
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(act, R.color.mar_fondo))
            visibility = android.view.View.GONE
            isClickable = true
        }
        fun esDeLaFuente(url: String?): Boolean {
            val host = try { android.net.Uri.parse(url ?: return false).host?.lowercase() } catch (_: Throwable) { null } ?: return false
            return host == "youtube.com" || host.endsWith(".youtube.com")
        }
        fun tapar() {
            if (!enTv || tapa.visibility == android.view.View.VISIBLE) return
            tapa.visibility = android.view.View.VISIBLE
            avisoValidando.visibility = android.view.View.VISIBLE
        }

        fun tieneSapisid(c: String) = c.contains("SAPISID=") || c.contains("__Secure-3PAPISID=") || c.contains("__Secure-1PAPISID=")

        fun esPaginaPrincipal(url: String?): Boolean {
            val uri = try { android.net.Uri.parse(url ?: return false) } catch (_: Throwable) { return false }
            val host = uri.host?.lowercase() ?: return false
            val path = uri.path ?: ""
            return (host == "www.youtube.com" || host == "m.youtube.com") && (path.isEmpty() || path == "/")
        }

        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.userAgentString = UA
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)

        fun iniciarValidacion(cabecera: String) {
            if (cerrado || validando) return
            validando = true
            cancelarComprobacion()
            try { cm.flush() } catch (_: Throwable) {}
            val appCtx = act.applicationContext
            avisoValidando.visibility = android.view.View.VISIBLE
            Thread {
                // La sesión nueva se valida SOLO en memoria: la guardada (la cuenta anterior) no se sobrescribe
                // ni se marca caducada hasta que la nueva responde con la sesión iniciada. Si no valida o la
                // persona cancela, todo sigue como estaba: cambiar/agregar cuenta nunca borra datos ni la sesión.
                val s = Sesion(appCtx, perfil, cabecera)
                val j = s.post("browse", JSONObject().put("browseId", "FEwhat_to_watch"))
                var ok = j != null && !s.caducada && sesionActivaEnRespuesta(j)
                if (ok && guardarAlValidar) {
                    archivarSesionActual(appCtx, perfil, s.cookieActual())
                    ok = guardarSesion(appCtx, perfil, s.cookieActual())
                    if (ok) registrarCuentaActiva(appCtx, perfil)
                    if (ok) {
                        prefs(appCtx, perfil).edit().putBoolean("caducada", false).apply()
                        try { programar(appCtx) } catch (_: Throwable) {}
                    }
                }
                act.runOnUiThread {
                    if (cerrado) return@runOnUiThread
                    if (!ok && !act.isFinishing && !act.isDestroyed) {
                        android.widget.Toast.makeText(act, "La sesión no validó, inténtalo de nuevo", android.widget.Toast.LENGTH_LONG).show()
                    }
                    terminar(ok, if (ok) s.cookieActual() else null)
                }
            }.start()
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                if (esDeLaFuente(url)) tapar()
                if (!validando) cancelarComprobacion()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (cerrado || validando) return
                if (!esPaginaPrincipal(url) || view.progress < 100) return
                val c = cm.getCookie(ORIGEN) ?: return
                if (!tieneSapisid(c)) return
                cancelarComprobacion()
                lecturaAnterior = parsearCookies(c)
                intentosEstabilidad = 0
                val tarea = object : Runnable {
                    override fun run() {
                        if (cerrado || validando) return
                        val actualStr = cm.getCookie(ORIGEN)
                        if (actualStr != null && tieneSapisid(actualStr)) {
                            val mapaActual = parsearCookies(actualStr)
                            if (lecturaAnterior != null && mapaActual == lecturaAnterior) {
                                iniciarValidacion(actualStr)
                                return
                            }
                            lecturaAnterior = mapaActual
                            if (++intentosEstabilidad >= 10) {
                                iniciarValidacion(actualStr)
                                return
                            }
                        }
                        handler.postDelayed(this, 500L)
                    }
                }
                comprobarEstabilidad = tarea
                handler.postDelayed(tarea, 500L)
            }
        }
        raiz.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        raiz.addView(tapa, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        raiz.addView(avisoValidando, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        val cerrar = android.widget.TextView(act).apply {
            text = "Cancelar"; setTextColor(androidx.core.content.ContextCompat.getColor(act, R.color.mar_texto)); textSize = 14f
            setPadding((14 * act.resources.displayMetrics.density).toInt(), (8 * act.resources.displayMetrics.density).toInt(), (14 * act.resources.displayMetrics.density).toInt(), (8 * act.resources.displayMetrics.density).toInt())
            background = Estilo.placa(act, Estilo.lechoso(0xE6), radioDp = 3f, intensidadSombra = 1.1f)
            setOnClickListener { terminar(false) }
        }
        raiz.addView(cerrar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (24 * act.resources.displayMetrics.density).toInt() })
        dlg.setContentView(raiz)
        dlg.setOnCancelListener { terminar(false) }
        dlg.show()
        // Agregar/cambiar de cuenta: el visor web arranca limpio (sin cookies ni almacenamiento de la cuenta
        // anterior, que si no entra sola y no deja elegir otra). Esto NO toca la sesión guardada del perfil
        // ni ningún dato de Sea: esa solo se reemplaza si la cuenta nueva valida (ver iniciarValidacion).
        // Se espera a que el borrado termine antes de cargar, para que la página no herede cookies a medias.
        try { wv.clearCache(true); wv.clearHistory(); android.webkit.WebStorage.getInstance().deleteAllData() } catch (_: Throwable) {}
        var loginCargado = false
        val cargarLogin = Runnable {
            if (!cerrado && !loginCargado) {
                loginCargado = true
                wv.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&hl=es-419&continue=https%3A%2F%2Fwww.youtube.com%2F")
            }
        }
        try {
            cm.removeAllCookies { handler.post(cargarLogin) }
            cm.flush()
            // Si el aviso de borrado nunca llega, cargar igual a los 2 s antes que dejar la pantalla en blanco.
            handler.postDelayed({ if (!cerrado && wv.url == null) cargarLogin.run() }, 2000L)
        } catch (_: Throwable) {
            cargarLogin.run()
        }
    }

    internal data class RespRed(
        val json: JSONObject?,
        val codigoHttp: Int = 0,
        val retryAfterMs: Long = 0L,
        val caducada: Boolean = false
    ) {
        val ok: Boolean get() = json != null && !caducada
        val esLimiteOTransitorio: Boolean get() = !caducada && (codigoHttp == 429 || codigoHttp == 503 || codigoHttp == 502 || codigoHttp == 504 || codigoHttp >= 500 || codigoHttp == 0)
    }

    // ---------------------------------------------------------------- cliente de la API interna (misma que usa la página web)
    class Sesion(val ctx: Context, val perfil: String, private val cookiesEnMemoria: String? = null) {
        @Volatile var caducada = false
        @Volatile private var cookie = cookiesEnMemoria ?: cookies(ctx, perfil) ?: ""
        fun cookieActual(): String = cookie
        private fun sapisid(c: String): String? = Regex("(?:^|;\\s*)(?:SAPISID|__Secure-3PAPISID|__Secure-1PAPISID)=([^;]+)").find(c)?.groupValues?.get(1)

        private val ORIGEN_MUSICA = "https://music.youtube.com"

        internal fun cabeceraAuthPublica(c: String): String? = cabeceraAuth(c)

        private fun cabeceraAuth(c: String): String? {
            val sid = sapisid(c) ?: return null
            val ts = System.currentTimeMillis() / 1000
            val hash = MessageDigest.getInstance("SHA-1").digest("$ts $sid $ORIGEN".toByteArray()).joinToString("") { "%02x".format(it) }
            return "SAPISIDHASH ${ts}_$hash"
        }

        private fun cabeceraAuthMusica(c: String): String? {
            val sid = sapisid(c) ?: return null
            val ts = System.currentTimeMillis() / 1000
            val hash = MessageDigest.getInstance("SHA-1").digest("$ts $sid $ORIGEN_MUSICA".toByteArray()).joinToString("") { "%02x".format(it) }
            return "SAPISIDHASH ${ts}_$hash"
        }

        private fun contexto(version: String) = JSONObject().put("client", JSONObject()
            .put("clientName", "WEB").put("clientVersion", version).put("hl", "es-419").put("gl", "CO")
            .put("userAgent", UA)).put("user", JSONObject().put("lockedSafetyMode", false))

        private fun contextoMusica() = JSONObject().put("client", JSONObject()
            .put("clientName", "WEB_REMIX").put("clientVersion", VERSION_MUSICA_DEFECTO).put("hl", "es-419").put("gl", "CO")
            .put("userAgent", UA)).put("user", JSONObject().put("lockedSafetyMode", false))

        private fun recogerCookies(r: okhttp3.Response) {
            val cadena = ArrayList<okhttp3.Response>()
            var cur: okhttp3.Response? = r
            while (cur != null) { cadena.add(cur); cur = cur.priorResponse }
            val lista = ArrayList<String>()
            for (i in cadena.size - 1 downTo 0) lista.addAll(cadena[i].headers("Set-Cookie"))
            if (lista.isNotEmpty()) {
                if (cookiesEnMemoria != null) {
                    cookie = fusionarCadenaCookies(cookie, lista).first
                } else {
                    fusionarCookies(ctx, perfil, lista)?.let { cookie = it }
                }
            }
        }

        internal fun postDetalle(
            punto: String,
            cuerpo: JSONObject,
            cancelacion: ControlCancelacion? = null
        ): RespRed = try {
            fun parseRetry(r: okhttp3.Response): Long =
                r.header("Retry-After")?.trim()?.toLongOrNull()?.let { (it * 1000L).coerceIn(1_000L, 60_000L) } ?: 0L

            fun ejecutar(version: String): okhttp3.Response? {
                if (cancelacion?.cancelado?.get() == true) return null
                val cActual = cookie
                val auth = cabeceraAuth(cActual) ?: return null
                val payload = JSONObject(cuerpo.toString()).put("context", contexto(version))
                val req = Request.Builder().url("$ORIGEN/youtubei/v1/$punto?prettyPrint=false")
                    .header("Cookie", cActual).header("Authorization", auth).header("X-Goog-AuthUser", "0")
                    .header("Origin", ORIGEN).header("X-Origin", ORIGEN).header("User-Agent", UA)
                    .header("X-Youtube-Client-Name", "1").header("X-Youtube-Client-Version", version)
                    .post(payload.toString().toRequestBody(JSON)).build()
                val call = http.newCall(req)
                cancelacion?.llamadas?.add(call)
                return try {
                    call.execute()
                } finally {
                    cancelacion?.llamadas?.remove(call)
                }
            }

            fun procesar(r: okhttp3.Response): RespRed {
                if (r.isSuccessful) recogerCookies(r)
                if (r.code == 401 || r.code == 403) {
                    caducada = true
                    return RespRed(null, r.code, parseRetry(r), caducada = true)
                }
                if (!r.isSuccessful) {
                    return RespRed(null, r.code, parseRetry(r), caducada = false)
                }
                val bodyStr = r.body?.string() ?: return RespRed(null, r.code, 0L, false)
                val j = JSONObject(bodyStr)
                // Una sesión caducada responde como visitante: «logged_in» = 0 en los datos de servicio
                if (punto == "browse" && visitante(j)) {
                    caducada = true
                    return RespRed(null, r.code, 0L, caducada = true)
                }
                return RespRed(j, r.code, 0L, false)
            }

            if (cancelacion?.cancelado?.get() == true) {
                RespRed(null, 0, 0L, false)
            } else {
                val resp1 = ejecutar(versionWebActual)
                if (resp1 == null) {
                    if (cancelacion?.cancelado?.get() != true && cabeceraAuth(cookie) == null) caducada = true
                    RespRed(null, 0, 0L, caducada = caducada)
                } else {
                    var reintentar403 = false
                    val res1 = resp1.use { r ->
                        if (r.code == 403) {
                            reintentar403 = true
                            RespRed(null, 403, 0L, false)
                        } else {
                            procesar(r)
                        }
                    }
                    if (reintentar403 && cancelacion?.cancelado?.get() != true) {
                        refrescarHuella()
                        val resp2 = ejecutar(versionWebActual)
                        if (resp2 == null) {
                            if (cancelacion?.cancelado?.get() != true && cabeceraAuth(cookie) == null) caducada = true
                            RespRed(null, 0, 0L, caducada = caducada)
                        } else {
                            resp2.use { r2 -> procesar(r2) }
                        }
                    } else {
                        res1
                    }
                }
            }
        } catch (_: Throwable) {
            RespRed(null, 0, 0L, caducada = false)
        }

        /** POST a un punto de la API interna; null si falla. Si la sesión ya no vale, marca [caducada]. */
        fun post(punto: String, cuerpo: JSONObject): JSONObject? = postDetalle(punto, cuerpo).json

        internal fun postMusicDetalle(
            punto: String,
            cuerpo: JSONObject,
            cancelacion: ControlCancelacion? = null
        ): RespRed = try {
            val cInicial = cookie
            val authMus = cabeceraAuthMusica(cInicial)
            if (authMus == null) {
                RespRed(null, 0, 0L, caducada = true)
            } else {
                fun llamar(origenHdr: String, authHdr: String): RespRed {
                    if (cancelacion?.cancelado?.get() == true) return RespRed(null, 0, 0L, false)
                    val cActual = cookie
                    val payload = JSONObject(cuerpo.toString()).put("context", contextoMusica())
                    val req = Request.Builder().url("$ORIGEN_MUSICA/youtubei/v1/$punto?prettyPrint=false")
                        .header("Cookie", cActual).header("Authorization", authHdr).header("X-Goog-AuthUser", "0")
                        .header("Origin", origenHdr).header("X-Origin", origenHdr).header("User-Agent", UA)
                        .header("X-Youtube-Client-Name", "67").header("X-Youtube-Client-Version", VERSION_MUSICA_DEFECTO)
                        .header("Referer", "https://music.youtube.com/")
                        .post(payload.toString().toRequestBody(JSON)).build()
                    val call = http.newCall(req)
                    cancelacion?.llamadas?.add(call)
                    return try {
                        call.execute().use { r ->
                            val retryMs = r.header("Retry-After")?.trim()?.toLongOrNull()
                                ?.let { (it * 1000L).coerceIn(1_000L, 60_000L) } ?: 0L
                            if (!r.isSuccessful) {
                                val err = try { r.body?.string()?.take(200) } catch (_: Throwable) { "" }
                                android.util.Log.w("CuentaGoogle", "postMusic $punto con $origenHdr HTTP ${r.code}: $err")
                                RespRed(null, r.code, retryMs, false)
                            } else {
                                recogerCookies(r)
                                val j = JSONObject(r.body?.string() ?: return@use RespRed(null, r.code, 0L, false))
                                RespRed(j, r.code, 0L, false)
                            }
                        }
                    } finally {
                        cancelacion?.llamadas?.remove(call)
                    }
                }
                val r1 = llamar(ORIGEN_MUSICA, authMus)
                if (r1.ok || cancelacion?.cancelado?.get() == true || r1.codigoHttp == 429 || r1.codigoHttp >= 500) r1
                else cabeceraAuth(cookie)?.let { llamar(ORIGEN, it) } ?: r1
            }
        } catch (e: Throwable) {
            android.util.Log.e("CuentaGoogle", "Error en postMusic $punto", e)
            RespRed(null, 0, 0L, false)
        }

        /** POST a YouTube Music (WEB_REMIX); null si falla. Con reintento usando cabecera de YouTube si la de Music es rechazada. */
        fun postMusic(punto: String, cuerpo: JSONObject): JSONObject? = postMusicDetalle(punto, cuerpo).json

        /**
         * POST a `/youtubei/v1/browse` con el contexto TVHTML5 de la página y las cookies de la cuenta (sin que entren al WebView).
         * Devuelve el cuerpo JSON tal cual sin guardarlo ni parsearlo entero en memoria; null si falla o caducó.
         */
        fun postTv(cuerpoJson: String): String? {
            return try {
                val cActual = cookie
                val auth = cabeceraAuth(cActual) ?: return null
                val payload = JSONObject(cuerpoJson)
                val cli = payload.optJSONObject("context")?.optJSONObject("client")
                cli?.remove("visitorData")
                val ver = cli?.optString("clientVersion")?.takeIf { it.isNotBlank() } ?: "7.20261206.19.00"
                val ua = cli?.optString("userAgent")?.takeIf { it.isNotBlank() } ?: UA
                val req = Request.Builder().url("$ORIGEN/youtubei/v1/browse?prettyPrint=false")
                    .header("Cookie", cActual).header("Authorization", auth).header("X-Goog-AuthUser", "0")
                    .header("Origin", ORIGEN).header("X-Origin", ORIGEN).header("Referer", "$ORIGEN/tv")
                    .header("User-Agent", ua)
                    .header("X-Youtube-Client-Name", "7").header("X-Youtube-Client-Version", ver)
                    .post(payload.toString().toRequestBody(JSON)).build()
                http.newCall(req).execute().use { r ->
                    if (r.isSuccessful) recogerCookies(r)
                    if (r.code == 401 || r.code == 403) { caducada = true; return null }
                    if (!r.isSuccessful) return null
                    val body = r.body?.string() ?: return null
                    val idx = body.indexOf("\"logged_in\"")
                    if (idx >= 0) {
                        val win = body.substring(maxOf(0, idx - 30), minOf(body.length, idx + 40))
                        if (win.contains("\"0\"")) { caducada = true; return null }
                    }
                    body
                }
            } catch (_: Throwable) { null }
        }
    }

    private fun sesionActivaEnRespuesta(j: JSONObject): Boolean {
        var dentro = false
        recorrer(j) { _, v, p ->
            if (!dentro && (v == "logged_in" || p.optString("key") == "logged_in") && p.has("value") && p.optString("value") == "1") {
                dentro = true
            }
        }
        return dentro
    }

    private fun visitante(j: JSONObject): Boolean {
        var visto = false; var dentro = false
        recorrer(j) { _, v, p -> if (v == "logged_in" || (p.optString("key") == "logged_in")) { if (p.has("value")) { visto = true; if (p.optString("value") == "1") dentro = true } } }
        return visto && !dentro
    }

    // ---------------------------------------------------------------- lectura de respuestas (recorrido genérico del JSON)
    private fun recorrer(n: Any?, f: (String, Any?, JSONObject) -> Unit) {
        when (n) {
            is JSONObject -> { for (k in n.keys()) { val v = n.opt(k); f(k, v, n); recorrer(v, f) } }
            is JSONArray -> for (i in 0 until n.length()) recorrer(n.opt(i), f)
        }
    }

    private fun texto(o: JSONObject?): String? {
        o ?: return null
        o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        o.optString("content").takeIf { it.isNotBlank() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return null
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text") ?: "" }.takeIf { it.isNotBlank() }
    }

    private fun duracionDe(s: String?): Long {
        s ?: return 0L
        val p = s.trim().split(":").mapNotNull { it.toLongOrNull() }
        if (p.isEmpty() || p.size != s.trim().split(":").size) return 0L
        return p.fold(0L) { a, b -> a * 60 + b }
    }

    private fun mejorMiniatura(o: JSONObject?): String? {
        val t = o?.optJSONArray("thumbnails") ?: return null
        val u = t.optJSONObject(t.length() - 1)?.optString("url") ?: return null
        return (if (u.startsWith("//")) "https:$u" else u).takeIf { it.isNotBlank() }
    }

    fun urlVideo(id: String) = "https://www.youtube.com/watch?v=$id"
    fun urlCanal(id: String) = "https://www.youtube.com/channel/$id"
    fun idVideo(url: String) = Regex("[?&]v=([\\w-]{11})").find(url)?.groupValues?.get(1) ?: Regex("youtu\\.be/([\\w-]{11})").find(url)?.groupValues?.get(1)
    fun idCanal(url: String) = Regex("/channel/(UC[\\w-]{22})").find(url)?.groupValues?.get(1)

    class Pagina<T>(val items: List<T>, val continuacion: String?)

    private fun continuacion(j: JSONObject): String? {
        var t: String? = null
        recorrer(j) { k, v, _ -> if (t == null && k == "continuationCommand" && v is JSONObject) t = v.optString("token").takeIf { it.isNotBlank() } }
        return t
    }

    /** URL del canal dueño del video: el primer browseId «UC…» dentro de los datos del autor (o de todo el renderer si no hay). */
    private fun canalUrlDe(v: JSONObject): String? {
        var id: String? = null
        val zonas = listOfNotNull(v.optJSONObject("ownerText"), v.optJSONObject("longBylineText"), v.optJSONObject("shortBylineText"), v.optJSONObject("metadata"), v.optJSONObject("channelThumbnailSupportedRenderers"))
        for (z in zonas) {
            recorrer(z) { k, x, _ -> if (id == null && k == "browseId" && x is String && x.startsWith("UC") && x.length == 24) id = x }
            if (id != null) break
        }
        return id?.let { urlCanal(it) }
    }

    /** Foto del canal incluida en la propia respuesta (88 px del video clásico, o el avatar del formato nuevo). */
    private fun avatarDe(v: JSONObject): String? {
        var url: String? = null
        recorrer(v) { k, x, _ ->
            if (url != null || x !is JSONObject) return@recorrer
            if (k == "channelThumbnailWithLinkRenderer") url = mejorMiniatura(x.optJSONObject("thumbnail"))
            else if (k == "avatarViewModel") {
                val src = x.optJSONObject("image")?.optJSONArray("sources")
                val u = src?.optJSONObject(src.length() - 1)?.optString("url")?.takeIf { it.isNotBlank() }
                if (u != null) url = if (u.startsWith("//")) "https:$u" else u
            }
        }
        return url
    }

    /**
     * Señales estructurales de Short en la respuesta JSON de la fuente (sin consultar la red, ni usar duración ni título — Regla 4).
     */
    internal fun esShortPorMetadatos(v: JSONObject): Boolean {
        val s = v.toString()
        return s.contains("\"/shorts/") ||
            s.contains("\"reelWatchEndpoint\"") ||
            s.contains("\"WEB_PAGE_TYPE_SHORTS\"") ||
            s.contains("\"TIME_STATUS_STYLE_SHORTS\"") ||
            s.contains("\"overlayStyle\":\"SHORTS\"") ||
            s.contains("\"YOUTUBE_SHORTS_BRAND_24\"")
    }

    internal fun leerVideos(j: JSONObject): List<ItemLista> {
        val out = ArrayList<ItemLista>()
        recorrer(j) { k, v, _ ->
            if (v is JSONObject && (k == "videoRenderer" || k == "playlistVideoRenderer" || k == "compactVideoRenderer")) {
                val id = v.optString("videoId").takeIf { it.length == 11 } ?: return@recorrer
                val titulo = texto(v.optJSONObject("title")) ?: return@recorrer
                val canal = texto(v.optJSONObject("ownerText")) ?: texto(v.optJSONObject("shortBylineText")) ?: texto(v.optJSONObject("longBylineText"))
                val dur = v.optString("lengthSeconds").toLongOrNull() ?: duracionDe(texto(v.optJSONObject("lengthText")))
                val esShort = esShortPorMetadatos(v)
                val u = if (esShort) "https://www.youtube.com/shorts/$id" else urlVideo(id)
                out.add(ItemLista(titulo, canal, dur, mejorMiniatura(v.optJSONObject("thumbnail")), u, avatarUrl = avatarDe(v), canalUrl = canalUrlDe(v), esShortMarca = esShort))
            } else if (v is JSONObject && k == "lockupViewModel" && v.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                val id = v.optString("contentId").takeIf { it.length == 11 } ?: return@recorrer
                val md = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                val titulo = texto(md?.optJSONObject("title")) ?: return@recorrer
                val esShort = esShortPorMetadatos(v)
                val u = if (esShort) "https://www.youtube.com/shorts/$id" else urlVideo(id)
                out.add(ItemLista(titulo, null, 0L, null, u, avatarUrl = avatarDe(v), canalUrl = canalUrlDe(v), esShortMarca = esShort))
            } else if (v is JSONObject && (k == "reelItemRenderer" || k == "shortsLockupViewModel")) {
                val id = v.optString("videoId").takeIf { it.length == 11 }
                    ?: v.optString("entityId").takeIf { it.length == 11 }
                    ?: return@recorrer
                val titulo = texto(v.optJSONObject("headline")) ?: texto(v.optJSONObject("title")) ?: "Short"
                out.add(ItemLista(titulo, null, 0L, mejorMiniatura(v.optJSONObject("thumbnail")), "https://www.youtube.com/shorts/$id", esShortMarca = true))
            }
        }
        return out.distinctBy { it.url }
    }

    /** Los videos de la página «Suscripciones» de YouTube de la cuenta vinculada, en el mismo orden que ahí (sin Shorts). null si no hay cuenta o falló. */
    /**
     * E-045: los videos de una lista de la cuenta (también las privadas, como «LL»), con los Shorts marcados; null sin cuenta.
     * Con [cookies] (la sesión que la TV tiene iniciada en su página) se leen con esas, solo en memoria: no se guardan.
     */
    fun videosDeLista(ctx: Context, perfil: String, listaId: String, paginas: Int = 4, cookies: String? = null,
                      marcarShorts: Boolean = true): List<ItemLista>? {
        if (cookies == null && !vinculada(ctx, perfil)) return null
        val s = Sesion(ctx, perfil, cookies)
        val id = if (listaId.startsWith("VL")) listaId else "VL$listaId"
        return paginar(s, id, paginas) { leerVideos(it) }?.let { if (marcarShorts) ShortsDetector.enriquecerListaSync(ctx, it) else it }
    }

    /**
     * E-046: la cola de un mix («RD…»: el Supermix, Mi mix, la radio de una canción) tal como la ve la cuenta. Un mix no es una
     * lista que se pueda leer entera: es la cola que arma el reproductor para esa cuenta, y sin la sesión sale otro mix distinto.
     * [videoId] es lo pulsado (si la orden trae solo el mix, va sin él).
     */
    fun colaDeMix(ctx: Context, perfil: String, listaId: String, videoId: String?, cookies: String? = null): List<ItemLista>? {
        if (cookies == null && !vinculada(ctx, perfil)) return null
        val s = Sesion(ctx, perfil, cookies)
        val limpioId = listaId.removePrefix("VL")
        val cuerpo = JSONObject().put("playlistId", limpioId)
        if (!videoId.isNullOrBlank()) cuerpo.put("videoId", videoId)
        val j = s.post("next", cuerpo)
        val out = ArrayList<ItemLista>()
        if (j != null) {
            recorrer(j) { k, v, _ ->
                if (v is JSONObject && k == "playlistPanelVideoRenderer") {
                    val id = v.optString("videoId").takeIf { it.length == 11 } ?: return@recorrer
                    val titulo = texto(v.optJSONObject("title")) ?: return@recorrer
                    val canal = texto(v.optJSONObject("shortBylineText")) ?: texto(v.optJSONObject("longBylineText"))
                    out.add(ItemLista(titulo, canal, duracionDe(texto(v.optJSONObject("lengthText"))), mejorMiniatura(v.optJSONObject("thumbnail")),
                        urlVideo(id), canalUrl = canalUrlDe(v)))
                }
            }
        }
        if (out.isEmpty() || (!videoId.isNullOrBlank() && out.none { idVideo(it.url) == videoId })) {
            val browseId = if (listaId.startsWith("VL")) listaId else "VL$limpioId"
            val jb = s.post("browse", JSONObject().put("browseId", browseId))
            if (jb != null) {
                val bOut = leerVideos(jb)
                if (bOut.isNotEmpty() && (videoId.isNullOrBlank() || bOut.any { idVideo(it.url) == videoId })) {
                    return bOut.distinctBy { it.url }
                }
                if (out.isEmpty() && bOut.isNotEmpty()) return bOut.distinctBy { it.url }
            }
        }
        return out.distinctBy { it.url }.takeIf { it.isNotEmpty() }
    }

    fun suscripcionesFeed(ctx: Context, perfil: String, paginas: Int = 4): List<ItemLista>? {
        if (!vinculada(ctx, perfil) || !parteActiva(ctx, perfil, "suscripciones")) return null
        val s = Sesion(ctx, perfil)
        val res = paginar(s, "FEsubscriptions", paginas) { leerSuscripciones(it) }
        if (res == null && s.caducada) marcarCaducada(ctx, perfil)
        return res?.distinctBy { it.url }
    }

    private fun leerSuscripciones(j: JSONObject): List<ItemLista> {
        val out = ArrayList<ItemLista>()
        recorrer(j) { k, v, _ ->
            if (v is JSONObject && k == "videoRenderer") {
                val id = v.optString("videoId").takeIf { it.length == 11 } ?: return@recorrer
                val titulo = texto(v.optJSONObject("title")) ?: return@recorrer
                val canal = texto(v.optJSONObject("ownerText")) ?: texto(v.optJSONObject("shortBylineText")) ?: texto(v.optJSONObject("longBylineText"))
                val dur = v.optString("lengthSeconds").toLongOrNull() ?: duracionDe(texto(v.optJSONObject("lengthText")))
                if (v.toString().contains("/shorts/")) return@recorrer
                val directo = v.toString().contains("BADGE_STYLE_TYPE_LIVE_NOW")
                out.add(ItemLista(titulo, canal, if (directo) 0L else dur, mejorMiniatura(v.optJSONObject("thumbnail")), urlVideo(id),
                    avatarUrl = avatarDe(v), canalUrl = canalUrlDe(v), fechaTexto = texto(v.optJSONObject("publishedTimeText")), esDirecto = directo))
            } else if (v is JSONObject && k == "lockupViewModel" && v.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                val id = v.optString("contentId").takeIf { it.length == 11 } ?: return@recorrer
                val md = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return@recorrer
                val titulo = texto(md.optJSONObject("title")) ?: return@recorrer
                val filas = md.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
                fun parte(f: Int, p: Int) = filas?.optJSONObject(f)?.optJSONArray("metadataParts")?.optJSONObject(p)?.optJSONObject("text")?.optString("content")?.takeIf { it.isNotBlank() }
                out.add(ItemLista(titulo, parte(0, 0), 0L, primeraFuente(v.optJSONObject("contentImage"), true), urlVideo(id),
                    avatarUrl = avatarDe(v), canalUrl = canalUrlDe(v), fechaTexto = parte(1, 1)))
            }
        }
        return out
    }

    class PaginaInicio(val items: List<ItemLista>, val continuacion: String?)

    private fun primeraFuente(n: Any?, ultima: Boolean): String? {
        var u: String? = null
        recorrer(n) { k, x, _ ->
            if (u == null && k == "sources" && x is JSONArray && x.length() > 0)
                u = x.optJSONObject(if (ultima) x.length() - 1 else 0)?.optString("url")?.takeIf { it.isNotBlank() }
        }
        return u?.let { if (it.startsWith("//")) "https:$it" else it }
    }

    /**
     * Pide una parte del Inicio de TV (`FEwhat_to_watch`, chip o continuación) con la sesión cifrada de la cuenta,
     * sin meter cookies al WebView ni guardar la respuesta en memoria. null si no hay sesión, caducó o falló.
     */
    fun browseTv(ctx: Context, perfil: String, cuerpoJson: String): String? {
        if (!vinculada(ctx, perfil) || caducada(ctx, perfil)) return null
        val s = Sesion(ctx, perfil)
        val res = s.postTv(cuerpoJson)
        if (res == null && s.caducada) marcarCaducada(ctx, perfil)
        return res
    }

    /**
     * Página principal de la cuenta vinculada, EN EL ORDEN de la fuente (sin mezclar ni filtrar).
     * Los videos van como tarjetas; los Shorts, en filas verticales (estante «shorts»). [token] pide la continuación.
     * null = no se pudo leer (sin sesión válida o sin red): quien llama decide el respaldo.
     */
    fun inicioCuenta(ctx: Context, perfil: String, token: String? = null): PaginaInicio? {
        if (!vinculada(ctx, perfil)) return null
        val s = Sesion(ctx, perfil)
        val res = inicioCuentaConSesion(s, token)
        if (res == null && s.caducada) marcarCaducada(ctx, perfil)
        return res
    }

    private fun inicioCuentaConSesion(s: Sesion, token: String? = null): PaginaInicio? {
        val cuerpo = if (token == null) JSONObject().put("browseId", "FEwhat_to_watch") else JSONObject().put("continuation", token)
        val j = s.post("browse", cuerpo) ?: return null
        if (token == null && visitante(j)) { s.caducada = true; return null }
        val out = ArrayList<ItemLista>()
        var cortos = ArrayList<ItemLista>()
        var estantes = 0
        val vistos = HashSet<String>()
        fun vaciar() {
            if (cortos.size >= 3) out.add(ItemLista("Shorts", null, 0L, null, "sea://estante/cuenta/${token?.takeLast(8) ?: "p"}/${estantes++}", estante = "shorts", hijos = cortos.toList()))
            cortos = ArrayList()
        }
        fun corto(v: JSONObject) {
            var id: String? = null
            recorrer(v) { k, x, _ -> if (id == null && k == "videoId" && x is String && x.length == 11) id = x }
            val vid = id ?: v.optString("entityId").removePrefix("shorts-shelf-item-").takeIf { it.length == 11 } ?: return
            if (!vistos.add(vid)) return
            val titulo = texto(v.optJSONObject("overlayMetadata")?.optJSONObject("primaryText")) ?: texto(v.optJSONObject("headline")) ?: "Short"
            cortos.add(ItemLista(titulo, null, 0L, primeraFuente(v.optJSONObject("thumbnailViewModel") ?: v.optJSONObject("thumbnail"), false), "https://www.youtube.com/shorts/$vid", esShortMarca = true))
        }
        fun video(v: JSONObject) {
            if (v.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return
            val id = v.optString("contentId").takeIf { it.length == 11 } ?: return
            val md = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return
            val titulo = texto(md.optJSONObject("title")) ?: return
            if (!vistos.add(id)) return
            val filas = md.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
            fun parte(f: Int, p: Int) = filas?.optJSONObject(f)?.optJSONArray("metadataParts")?.optJSONObject(p)?.optJSONObject("text")?.optString("content")?.takeIf { it.isNotBlank() }
            var insignia: String? = null
            recorrer(v.optJSONObject("contentImage")) { k, x, _ -> if (insignia == null && k == "thumbnailBadgeViewModel" && x is JSONObject) insignia = x.optString("text").takeIf { it.isNotBlank() } }
            val directo = insignia?.let { it.contains("VIVO", true) || it.contains("LIVE", true) } == true || (parte(1, 0)?.contains("viendo", true) == true)
            vaciar()
            out.add(ItemLista(titulo, parte(0, 0), if (directo) 0L else duracionDe(insignia), primeraFuente(v.optJSONObject("contentImage"), true), urlVideo(id),
                avatarUrl = avatarDe(v), fechaTexto = if (directo) null else parte(1, 1), esDirecto = directo, canalUrl = canalUrlDe(v)))
        }
        fun caminar(n: Any?) {
            when (n) {
                is JSONObject -> for (k in n.keys()) {
                    val v = n.opt(k)
                    if (k == "adSlotRenderer" || k == "promotedSparklesWebRenderer" || k == "feedNudgeRenderer") continue
                    if (v is JSONObject && k == "lockupViewModel") { video(v); continue }
                    if (v is JSONObject && k == "videoRenderer") { leerVideos(JSONObject().put("videoRenderer", v)).firstOrNull()?.let { if (vistos.add(idVideo(it.url) ?: it.url)) { vaciar(); out.add(it) } }; continue }
                    if (v is JSONObject && (k == "shortsLockupViewModel" || k == "reelItemRenderer")) { corto(v); continue }
                    if (v is JSONObject && k == "richShelfRenderer") { vaciar(); caminar(v); vaciar(); continue }
                    caminar(v)
                }
                is JSONArray -> for (i in 0 until n.length()) caminar(n.opt(i))
            }
        }
        caminar(j)
        vaciar()
        var tk: String? = null
        recorrer(j) { k, v, _ -> if (tk == null && k == "continuationItemRenderer" && v is JSONObject) tk = continuacion(v) }
        android.util.Log.i("InicioCuenta", "pág=${if (token == null) "1ª" else "continuación"} videos=${out.count { it.estante == null }} filasShorts=${out.count { it.estante != null }} shorts=${out.sumOf { it.hijos.size }} sigue=${tk != null}")
        out.take(10).forEachIndexed { i, it -> android.util.Log.i("InicioCuenta", "#${i + 1} ${if (it.estante != null) "[fila Shorts x${it.hijos.size}]" else it.titulo.take(60) + " | " + (it.canal ?: "-")}") }
        return PaginaInicio(out, tk)
    }

    private fun leerCanciones(j: JSONObject): List<ItemLista> {
        val out = ArrayList<ItemLista>()
        recorrer(j) { k, v, _ ->
            if (v is JSONObject && k == "musicResponsiveListItemRenderer") {
                var vid = v.optJSONObject("playlistItemData")?.optString("videoId")
                if (vid.isNullOrEmpty()) {
                    recorrer(v) { k2, v2, _ ->
                        if (vid.isNullOrEmpty() && (k2 == "videoId" || k2 == "contentId") && v2 is String && v2.length == 11) {
                            vid = v2
                        }
                    }
                }
                val id = vid?.takeIf { it.length == 11 } ?: return@recorrer
                var titulo: String? = null
                var canal: String? = null
                val cols = v.optJSONArray("flexColumns")
                if (cols != null && cols.length() > 0) {
                    titulo = texto(cols.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
                    if (cols.length() > 1) {
                        canal = texto(cols.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
                    }
                }
                if (titulo == null) titulo = texto(v.optJSONObject("title")) ?: return@recorrer
                val dur = duracionDe(texto(v.optJSONObject("lengthText")))
                val thumb = mejorMiniatura(v.optJSONObject("thumbnail"))
                out.add(ItemLista(titulo, canal, dur, thumb, urlVideo(id), esMusica = true))
            } else if (v is JSONObject && (k == "videoRenderer" || k == "playlistVideoRenderer" || k == "compactVideoRenderer")) {
                val id = v.optString("videoId").takeIf { it.length == 11 } ?: return@recorrer
                val titulo = texto(v.optJSONObject("title")) ?: return@recorrer
                val canal = texto(v.optJSONObject("ownerText")) ?: texto(v.optJSONObject("shortBylineText")) ?: texto(v.optJSONObject("longBylineText"))
                val dur = v.optString("lengthSeconds").toLongOrNull() ?: duracionDe(texto(v.optJSONObject("lengthText")))
                out.add(ItemLista(titulo, canal, dur, mejorMiniatura(v.optJSONObject("thumbnail")), urlVideo(id), esMusica = true))
            }
        }
        return out.distinctBy { it.url }
    }


    /** Día real (inicio del día) que nombra una sección del historial de la cuenta: Hoy/Ayer/día de la
     *  semana/fecha, en español o inglés. 0 si el título no nombra ningún día. */
    internal fun fechaSeccionHistorial(titulo: String?, ahora: Long = System.currentTimeMillis()): Long {
        val crudo = titulo?.trim()?.lowercase(java.util.Locale.ROOT) ?: return 0L
        if (crudo.isBlank()) return 0L
        val t = java.text.Normalizer.normalize(crudo, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        fun inicioDia(cal: java.util.Calendar): Long = cal.apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        fun haceDias(n: Int): Long = inicioDia(java.util.Calendar.getInstance().apply {
            timeInMillis = ahora; add(java.util.Calendar.DAY_OF_YEAR, -n)
        })
        when {
            t == "hoy" || t == "today" -> return haceDias(0)
            t == "ayer" || t == "yesterday" -> return haceDias(1)
            t.contains("semana pasada") || t.contains("last week") -> return haceDias(7)
            t.contains("esta semana") || t.contains("this week") -> return haceDias(3)
            t.contains("mes pasado") || t.contains("last month") -> return inicioDia(java.util.Calendar.getInstance().apply {
                timeInMillis = ahora; add(java.util.Calendar.MONTH, -1); set(java.util.Calendar.DAY_OF_MONTH, 1)
            })
            t.contains("este mes") || t.contains("this month") -> return maxOf(
                inicioDia(java.util.Calendar.getInstance().apply { timeInMillis = ahora; set(java.util.Calendar.DAY_OF_MONTH, 1) }),
                haceDias(14))
            t == "antes" || t.contains("earlier") || t.contains("older") || t.contains("hace mas") -> return haceDias(60)
        }
        val diasSemana = mapOf(
            "domingo" to java.util.Calendar.SUNDAY, "sunday" to java.util.Calendar.SUNDAY,
            "lunes" to java.util.Calendar.MONDAY, "monday" to java.util.Calendar.MONDAY,
            "martes" to java.util.Calendar.TUESDAY, "tuesday" to java.util.Calendar.TUESDAY,
            "miercoles" to java.util.Calendar.WEDNESDAY, "wednesday" to java.util.Calendar.WEDNESDAY,
            "jueves" to java.util.Calendar.THURSDAY, "thursday" to java.util.Calendar.THURSDAY,
            "viernes" to java.util.Calendar.FRIDAY, "friday" to java.util.Calendar.FRIDAY,
            "sabado" to java.util.Calendar.SATURDAY, "saturday" to java.util.Calendar.SATURDAY)
        diasSemana[t]?.let { objetivo ->
            val hoyDow = java.util.Calendar.getInstance().apply { timeInMillis = ahora }
                .get(java.util.Calendar.DAY_OF_WEEK)
            var diff = (hoyDow - objetivo + 7) % 7
            if (diff == 0) diff = 7   // la sección con el día de hoy de la semana pasada
            return haceDias(diff)
        }
        val meses = mapOf(
            "ene" to 0, "jan" to 0, "feb" to 1, "mar" to 2, "abr" to 3, "apr" to 3,
            "may" to 4, "jun" to 5, "jul" to 6, "ago" to 7, "aug" to 7, "sep" to 8,
            "set" to 8, "oct" to 9, "nov" to 10, "dic" to 11, "dec" to 11)
        fun fecha(dia: Int, mes: Int, anio: Int?): Long {
            if (dia !in 1..31 || mes !in 0..11) return 0L
            val cal = java.util.Calendar.getInstance().apply {
                timeInMillis = ahora
                if (anio != null) set(java.util.Calendar.YEAR, anio)
                set(java.util.Calendar.MONTH, mes); set(java.util.Calendar.DAY_OF_MONTH, dia)
            }
            var ms = inicioDia(cal)
            if (anio == null && ms > haceDias(0)) {
                cal.add(java.util.Calendar.YEAR, -1); ms = inicioDia(cal)
            }
            return ms
        }
        Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").find(t)?.let { m ->
            return fecha(m.groupValues[3].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[1].toInt())
        }
        Regex("(\\d{1,2}) de ([a-z]+)(?: de (\\d{4}))?").find(t)?.let { m ->
            meses[m.groupValues[2].take(3)]?.let { mes ->
                return fecha(m.groupValues[1].toInt(), mes, m.groupValues[3].toIntOrNull())
            }
        }
        Regex("([a-z]+)\\.? (\\d{1,2})(?:,? (\\d{4}))?").find(t)?.let { m ->
            meses[m.groupValues[1].take(3)]?.let { mes ->
                return fecha(m.groupValues[2].toInt(), mes, m.groupValues[3].toIntOrNull())
            }
        }
        Regex("(\\d{1,2}) ([a-z]+)\\.?(?: (\\d{4}))?").find(t)?.let { m ->
            meses[m.groupValues[2].take(3)]?.let { mes ->
                return fecha(m.groupValues[1].toInt(), mes, m.groupValues[3].toIntOrNull())
            }
        }
        Regex("(\\d{1,2})/(\\d{1,2})/(\\d{4})").find(t)?.let { m ->
            return fecha(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt())
        }
        return 0L
    }

    private fun tituloSeccion(v: JSONObject): String? {
        texto(v.optJSONObject("title"))?.let { return it }
        val header = v.optJSONObject("header") ?: return null
        var out: String? = null
        recorrer(header) { k, x, _ -> if (out == null && k == "title" && x is JSONObject) out = texto(x) }
        return out
    }

    /** Historial de la cuenta conservando la fecha de cada sección (Hoy/Ayer/…): sin esto, todo lo
     *  importado se sellaba con la hora de importación y salía como visto hoy. */
    private fun leerHistorialConFechas(j: JSONObject, musica: Boolean): List<ItemLista> {
        val clavesSeccion = setOf("itemSectionRenderer", "musicShelfRenderer", "musicCarouselShelfRenderer",
            "shelfRenderer", "richShelfRenderer")
        val clavesItem = if (musica)
            setOf("musicResponsiveListItemRenderer", "videoRenderer", "playlistVideoRenderer", "compactVideoRenderer")
        else
            setOf("videoRenderer", "playlistVideoRenderer", "compactVideoRenderer", "lockupViewModel",
                "reelItemRenderer", "shortsLockupViewModel")
        val out = ArrayList<ItemLista>()
        val vistos = HashSet<String>()
        fun caminar(n: Any?, fecha: Long) {
            when (n) {
                is JSONObject -> for (k in n.keys()) {
                    val v = n.opt(k)
                    if (v is JSONObject && k in clavesItem) {
                        val items = if (musica) leerCanciones(JSONObject().put(k, v)) else leerVideos(JSONObject().put(k, v))
                        for (it in items) if (vistos.add(it.url)) out.add(if (fecha > 0L) it.copy(vistoMs = fecha) else it)
                    } else if (v is JSONObject && k in clavesSeccion) {
                        caminar(v, fechaSeccionHistorial(tituloSeccion(v)).takeIf { it > 0L } ?: fecha)
                    } else caminar(v, fecha)
                }
                is JSONArray -> for (i in 0 until n.length()) caminar(n.opt(i), fecha)
            }
        }
        caminar(j, 0L)
        return out.ifEmpty { if (musica) leerCanciones(j) else leerVideos(j) }
    }

    /** Canciones sueltas de las filas de la portada de música: tarjetas con un videoId de reproducción directa (no álbumes ni listas). */
    private fun leerCancionesPortada(j: JSONObject): List<ItemLista> {
        val out = ArrayList<ItemLista>(leerCanciones(j))
        recorrer(j) { k, v, _ ->
            if (v is JSONObject && k == "musicTwoRowItemRenderer") {
                val id = v.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf { it.length == 11 } ?: return@recorrer
                val titulo = texto(v.optJSONObject("title")) ?: return@recorrer
                val canal = texto(v.optJSONObject("subtitle"))
                val miniatura = v.optJSONObject("thumbnailRenderer")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")
                out.add(ItemLista(titulo, canal, 0L, mejorMiniatura(miniatura), urlVideo(id), esMusica = true))
            }
        }
        return out.distinctBy { it.url }
    }

    /** Portada de música de la cuenta vinculada (lo que la cuenta recomienda hoy). null si no hay sesión o no respondió. */
    fun inicioMusica(ctx: Context, perfil: String): List<ItemLista>? {
        if (!vinculada(ctx, perfil) || caducada(ctx, perfil) || !parteActiva(ctx, perfil, "musica")) return null
        val s = Sesion(ctx, perfil)
        val l = paginarMusica(s, "FEmusic_home", 3) { leerCancionesPortada(it) }
        return l?.takeIf { it.isNotEmpty() }
    }

    private fun leerListasMusica(j: JSONObject): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        recorrer(j) { k, v, _ ->
            if (v is JSONObject && (k == "musicTwoRowItemRenderer" || k == "musicResponsiveListItemRenderer" || k == "gridPlaylistRenderer" || k == "playlistRenderer")) {
                var pid: String? = v.optString("playlistId").takeIf { it.isNotBlank() }
                if (pid.isNullOrBlank()) {
                    recorrer(v) { k2, v2, _ ->
                        if (pid.isNullOrBlank() && k2 == "playlistId" && v2 is String && v2.isNotBlank()) pid = v2
                    }
                }
                val id = pid ?: return@recorrer
                val titulo = texto(v.optJSONObject("title")) ?: "Lista de música"
                out.add(id to titulo)
            }
        }
        return out.filter { it.first != "LM" && it.first != "VLLM" && it.first != "SE" }.distinctBy { it.first }
    }

    private fun leerCanales(j: JSONObject): List<ItemLista> {
        val out = ArrayList<ItemLista>()
        recorrer(j) { k, v, _ ->
            if (v is JSONObject && k == "channelRenderer") {
                val id = v.optString("channelId").takeIf { it.startsWith("UC") } ?: return@recorrer
                val nombre = texto(v.optJSONObject("title")) ?: return@recorrer
                out.add(ItemLista(nombre, nombre, 0L, null, urlCanal(id), avatarUrl = mejorMiniatura(v.optJSONObject("thumbnail"))))
            }
        }
        return out.distinctBy { it.url }
    }

    private fun leerListas(j: JSONObject): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        recorrer(j) { k, v, _ ->
            if (v is JSONObject && (k == "gridPlaylistRenderer" || k == "playlistRenderer")) {
                val id = v.optString("playlistId").takeIf { it.isNotBlank() } ?: return@recorrer
                out.add(id to (texto(v.optJSONObject("title")) ?: "Lista"))
            } else if (v is JSONObject && k == "lockupViewModel" && v.optString("contentType") == "LOCKUP_CONTENT_TYPE_PLAYLIST") {
                val id = v.optString("contentId").takeIf { it.isNotBlank() } ?: return@recorrer
                val t = texto(v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")?.optJSONObject("title")) ?: "Lista"
                out.add(id to t)
            }
        }
        return out.filter { it.first != "LL" && it.first != "WL" && it.first != "HL" }.distinctBy { it.first }
    }

    /** Recorre las páginas de un punto «browse» (hasta [maxPaginas]) aplicando [leer] a cada respuesta. */
    private fun <T> paginar(s: Sesion, browseId: String, maxPaginas: Int, leer: (JSONObject) -> List<T>): List<T>? {
        val acumulado = ArrayList<T>()
        var j = s.post("browse", JSONObject().put("browseId", browseId)) ?: return null
        var n = 0
        while (true) {
            acumulado.addAll(leer(j))
            val c = continuacion(j)
            if (c == null || ++n >= maxPaginas) break
            j = s.post("browse", JSONObject().put("continuation", c)) ?: break
        }
        return acumulado
    }

    /** Recorre las páginas de YouTube Music (WEB_REMIX). */
    private fun <T> paginarMusica(s: Sesion, browseId: String, maxPaginas: Int, leer: (JSONObject) -> List<T>): List<T>? {
        val acumulado = ArrayList<T>()
        var j = s.postMusic("browse", JSONObject().put("browseId", browseId)) ?: return null
        var n = 0
        while (true) {
            acumulado.addAll(leer(j))
            val c = continuacion(j)
            if (c == null || ++n >= maxPaginas) break
            j = s.postMusic("browse", JSONObject().put("continuation", c)) ?: break
        }
        return acumulado
    }

    /**
     * Identificadores (URL) de TODAS las canciones que la cuenta marcó «me gusta» en la biblioteca de música.
     * null si no se pudo leer entera (sin sesión, error o más páginas de las permitidas): en ese caso nadie debe decidir nada con el resultado.
     */
    fun cancionesGustadas(ctx: Context, perfil: String): Set<String>? {
        if (!vinculada(ctx, perfil) || caducada(ctx, perfil)) return null
        val s = Sesion(ctx, perfil)
        var j = s.postMusic("browse", JSONObject().put("browseId", "VLLM")) ?: return null
        val urls = HashSet<String>()
        var n = 0
        while (true) {
            leerCanciones(j).forEach { urls.add(it.url) }
            val c = continuacion(j) ?: break
            if (++n >= 300) return null
            j = s.postMusic("browse", JSONObject().put("continuation", c)) ?: return null
        }
        return urls
    }

    // ---------------------------------------------------------------- importación (Google → Sea), solo lectura
    class Informe(
        var nuevos: Int = 0,
        val partesNuevos: LinkedHashMap<String, Int> = LinkedHashMap(),
        var fallos: MutableList<String> = ArrayList(),
        var caducada: Boolean = false,
        var parcial: Boolean = false,
        var cancelado: Boolean = false
    ) {
        fun resumenPartes(): String =
            partesNuevos.filter { it.value > 0 }.entries.joinToString(", ") { "${it.key}: ${it.value}" }
    }

    internal data class PaginaCruda<T>(val items: List<T>, val continuacion: String?)

    internal class ResultadoPaginacion(
        val completado: Boolean,
        val caducada: Boolean = false,
        val paginasLeidas: Int = 0
    )

    private class PrimeraOleada(
        val cuentaMenuOk: Boolean,
        val cuentaNombre: String?,
        val cuentaFoto: String?,
        val canales: PaginaCruda<ItemLista>?,
        val historial: PaginaCruda<ItemLista>?,
        val meGusta: PaginaCruda<ItemLista>?,
        val verDespues: PaginaCruda<ItemLista>?,
        val listasIdx: PaginaCruda<Pair<String, String>>?,
        val musGusta: PaginaCruda<ItemLista>?,
        val musHist: PaginaCruda<ItemLista>?,
        val musListasIdx: PaginaCruda<Pair<String, String>>?,
        val inicioCuenta: PaginaInicio?,
        val fotoBytes: ByteArray?,
        val caducada: Boolean
    )

    /**
     * Cuántas lecturas de la cuenta van a la vez. Cada página es un JSON de 1–2 MB que se arma entero en memoria (varias veces su
     * tamaño), así que con 7 a la vez un aparato con poca memoria se queda sin ella: en la TV de SOP (128 MB), la app se cerró
     * a mitad de «Vinculando tu cuenta…» (OutOfMemoryError, 2026-12-07). Por debajo de 256 MB van de una en una (tarda más, la
     * memoria no se llena); el teléfono de 256 MB o más sigue con concurrencia acotada (3 en segunda oleada).
     */
    private fun lecturasALaVez(ctx: Context): Int = try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        if (am.isLowRamDevice || am.memoryClass < 256) 1 else 7
    } catch (_: Throwable) { 7 }

    private fun concurrenciaOleada2(ctx: Context): Int = if (lecturasALaVez(ctx) <= 1) 1 else 3

    private fun dormirConCancelacion(ms: Long, cancelado: () -> Boolean) {
        var restante = ms
        while (restante > 0L && !cancelado()) {
            val paso = minOf(restante, 200L)
            try { Thread.sleep(paso) } catch (_: InterruptedException) { break }
            restante -= paso
        }
    }

    private fun pedirPrimeraPaginaConReintento(
        cancelacion: ControlCancelacion?,
        pedir: () -> RespRed
    ): RespRed {
        var r = pedir()
        var intento = 0
        while (!r.ok && r.esLimiteOTransitorio && intento < 3 && cancelacion?.cancelado?.get() != true) {
            intento++
            val espera = if (r.retryAfterMs > 0L) r.retryAfterMs else 900L * intento
            dormirConCancelacion(espera) { cancelacion?.cancelado?.get() == true }
            if (cancelacion?.cancelado?.get() != true) r = pedir()
        }
        return r
    }

    internal fun <T> paginarStreaming(
        tokenInicial: String?,
        paginaInicial: Int,
        maxPaginas: Int,
        pedir: (String?) -> RespRed,
        extraer: (JSONObject) -> PaginaCruda<T>,
        alPagina: (List<T>) -> Unit,
        cancelado: () -> Boolean,
        abortarPorRed: () -> Boolean,
        registrarFallo: (RespRed) -> Boolean,
        resetearFallos: () -> Unit,
        esperarSiPausa: () -> Unit,
        dormir: (Long) -> Unit
    ): ResultadoPaginacion {
        var token = tokenInicial
        var pag = paginaInicial
        var leidas = 0
        while (pag < maxPaginas) {
            if (cancelado() || abortarPorRed()) {
                return ResultadoPaginacion(completado = false, paginasLeidas = leidas)
            }
            esperarSiPausa()
            if (cancelado() || abortarPorRed()) {
                return ResultadoPaginacion(completado = false, paginasLeidas = leidas)
            }
            var resp = pedir(token)
            if (resp.caducada) return ResultadoPaginacion(completado = false, caducada = true, paginasLeidas = leidas)
            var intento = 0
            while (!resp.ok && resp.esLimiteOTransitorio && intento < 3 && !cancelado() && !abortarPorRed()) {
                intento++
                val espera = if (resp.retryAfterMs > 0L) resp.retryAfterMs else 1_200L * intento
                dormir(espera)
                if (!cancelado() && !abortarPorRed()) resp = pedir(token)
                if (resp.caducada) return ResultadoPaginacion(completado = false, caducada = true, paginasLeidas = leidas)
            }
            if (!resp.ok) {
                registrarFallo(resp)
                return ResultadoPaginacion(completado = false, paginasLeidas = leidas)
            }
            resetearFallos()
            val j = resp.json ?: run {
                registrarFallo(resp)
                return ResultadoPaginacion(completado = false, paginasLeidas = leidas)
            }
            val cruda = extraer(j)
            alPagina(cruda.items)
            leidas++
            pag++
            token = cruda.continuacion
            if (token == null) return ResultadoPaginacion(completado = true, paginasLeidas = leidas)
        }
        return ResultadoPaginacion(completado = true, paginasLeidas = leidas)
    }

    private const val FLUJO_RECOLECTAR = "vinculando o sincronizando la cuenta: leyendo sus datos"

    private fun recolectarPrimeraOleada(
        ctx: Context,
        perfil: String,
        s: Sesion,
        conInicioCuenta: Boolean,
        cancelacion: ControlCancelacion?
    ): PrimeraOleada {
        VigiaMemoria.entrar(FLUJO_RECOLECTAR)
        fun activa(c: String) = parteActiva(ctx, perfil, c)
        val pool = Executors.newFixedThreadPool(lecturasALaVez(ctx))
        fun <T> adelantar(f: () -> T?): java.util.concurrent.Future<T?> =
            pool.submit(java.util.concurrent.Callable<T?> { try { f() } catch (_: Throwable) { null } })

        fun <T> primeraPagina(browseId: String, music: Boolean = false, leer: (JSONObject) -> List<T>): PaginaCruda<T>? {
            val cuerpo = JSONObject().put("browseId", browseId)
            val r = pedirPrimeraPaginaConReintento(cancelacion) {
                if (music) s.postMusicDetalle("browse", cuerpo, cancelacion) else s.postDetalle("browse", cuerpo, cancelacion)
            }
            val j = r.json ?: return null
            if (!r.ok) return null
            return PaginaCruda(leer(j), continuacion(j))
        }

        val fCuenta = if (activa("cuenta")) adelantar {
            pedirPrimeraPaginaConReintento(cancelacion) { s.postDetalle("account/account_menu", JSONObject(), cancelacion) }.json
        } else null
        val fSub = if (activa("suscripciones")) adelantar { primeraPagina("FEchannels") { leerCanales(it) } } else null
        val fHist = if (activa("historial")) adelantar { primeraPagina("FEhistory") { leerHistorialConFechas(it, false) } } else null
        val fGusta = if (activa("megusta")) adelantar { primeraPagina("VLLL") { leerVideos(it) } } else null
        val fTarde = if (activa("vermastarde")) adelantar { primeraPagina("VLWL") { leerVideos(it) } } else null
        val fListas = if (activa("listas")) adelantar { primeraPagina("FEplaylist_aggregation") { leerListas(it) } } else null
        val fMusGusta = if (activa("musica")) adelantar { primeraPagina("VLLM", music = true) { leerCanciones(it) } } else null
        val fMusHist = if (activa("musica")) adelantar { primeraPagina("FEmusic_history", music = true) { leerHistorialConFechas(it, true) } } else null
        val fMusListas = if (activa("musica")) adelantar { primeraPagina("FEmusic_library_landing", music = true) { leerListasMusica(it) } } else null
        val fInicio = if (conInicioCuenta) adelantar { inicioCuentaConSesion(s, null) } else null

        var cuentaNombre: String? = null
        var cuentaFoto: String? = null
        var cuentaOk = false
        try {
            if (activa("cuenta")) {
                val j = fCuenta?.get()
                if (j != null) {
                    cuentaOk = true
                    recorrer(j) { k, v, _ ->
                        if (cuentaNombre == null && k == "accountName" && v is JSONObject) cuentaNombre = texto(v)
                        if (cuentaFoto == null && k == "accountPhoto" && v is JSONObject) cuentaFoto = mejorMiniatura(v)
                    }
                }
            }
        } catch (e: Throwable) {
            android.util.Log.e("CuentaGoogle", "Fallo al sincronizar cuenta", e)
        }

        val fotoBytes = if (conInicioCuenta && !cuentaFoto.isNullOrBlank() &&
            !prefs(ctx, perfil).getBoolean("foto_propia", false) &&
            prefs(ctx, perfil).getString("foto_aplicada", null) != cuentaFoto
        ) {
            try {
                http.newCall(Request.Builder().url(cuentaFoto!!).build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.bytes() else null
                }
            } catch (_: Throwable) { null }
        } else null

        val canales = try { fSub?.get() } catch (_: Throwable) { null }
        val historial = try { fHist?.get() } catch (_: Throwable) { null }
        val meGusta = try { fGusta?.get() } catch (_: Throwable) { null }
        val verDespues = try { fTarde?.get() } catch (_: Throwable) { null }
        val listasIdx = try { fListas?.get() } catch (_: Throwable) { null }
        val musGusta = try { fMusGusta?.get() } catch (_: Throwable) { null }
        val musHist = try { fMusHist?.get() } catch (_: Throwable) { null }
        val musListasIdx = try { fMusListas?.get() } catch (_: Throwable) { null }
        val inicio = try { fInicio?.get() } catch (_: Throwable) { null }
        pool.shutdown()

        VigiaMemoria.salir(FLUJO_RECOLECTAR)
        return PrimeraOleada(
            cuentaMenuOk = cuentaOk,
            cuentaNombre = cuentaNombre,
            cuentaFoto = cuentaFoto,
            canales = canales,
            historial = historial,
            meGusta = meGusta,
            verDespues = verDespues,
            listasIdx = listasIdx,
            musGusta = musGusta,
            musHist = musHist,
            musListasIdx = musListasIdx,
            inicioCuenta = inicio,
            fotoBytes = fotoBytes,
            caducada = s.caducada
        )
    }

    private fun idDedup(url: String) = ShortsDetector.idVideo(url) ?: url

    private fun <T> filtrarDeduplicado(
        items: List<T>,
        vistos: MutableSet<String>,
        claveDe: (T) -> String
    ): List<T> {
        if (items.isEmpty()) return emptyList()
        val out = ArrayList<T>(items.size)
        for (it in items) {
            val k = claveDe(it)
            if (k.isNotBlank() && vistos.add(k)) out.add(it)
        }
        return out
    }

    private fun ultimasAnclas(items: List<ItemLista>, max: Int = 3): List<String> =
        items.takeLast(max).asReversed().map { idDedup(it.url) }

    private fun ultimasClavesHist(items: List<ItemLista>, max: Int = 3): List<String> =
        items.takeLast(max).asReversed().map { Almacen.claveHistorial(it.url, it.esMusica) }

    /** Devuelve a [vistos] las claves de [items] (deshace lo que [filtrarDeduplicado] marcó como visto en esta página). */
    private fun soltarVistos(items: List<ItemLista>, vistos: MutableSet<String>) {
        for (it in items) vistos.remove(Almacen.claveHistorial(it.url, it.esMusica))
    }

    /**
     * Aplica una página de historial de la segunda oleada. Devuelve cuántas entradas nuevas entraron o [Almacen.DIFERIDO].
     * Si [mezclar] difiere (heap crítico) NO se avanza nada: ni las claves vistas, ni las anclas, ni el contador; así la
     * misma página puede volver a ofrecerse y mezclarse entera, y nunca queda una sección «hecha» sin haberse mezclado.
     */
    internal fun aplicarPaginaHistorial(
        raw: List<ItemLista>,
        vistos: MutableSet<String>,
        anclas: MutableList<String>,
        contador: AtomicInteger,
        mezclar: (List<ItemLista>, List<String>) -> Int
    ): Int {
        val items = filtrarDeduplicado(raw, vistos) { Almacen.claveHistorial(it.url, it.esMusica) }
        if (items.isEmpty()) return 0
        val previas = synchronized(anclas) { anclas.toList() }
        val n = mezclar(items, previas)
        if (n == Almacen.DIFERIDO) {
            soltarVistos(items, vistos)
            return Almacen.DIFERIDO
        }
        synchronized(anclas) {
            anclas.clear()
            anclas.addAll(ultimasClavesHist(items))
        }
        contador.addAndGet(items.size)
        return n
    }

    internal fun seccionesReanudables(hechas: Set<String>, diferidas: Set<String>) = hechas - diferidas

    internal fun faltantesTrasPasadaCorta(previas: String?, nuevas: List<String>) =
        (previas.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() } + nuevas)
            .distinct().joinToString(", ")

    private class ContextoOleada2(
        val ctx: Context,
        val perfil: String,
        val s: Sesion,
        val ola1: PrimeraOleada,
        val paginas: Int,
        val mostrarNotificacion: Boolean,
        val control: ControlCancelacion,
        val inf: Informe,
        val generacion: Int = 0,
        val cuentaId: String? = null
    ) {
        val conCuenta = AtomicInteger(if (ola1.cuentaMenuOk) 1 else 0)
        val conHistorial = AtomicInteger(0)
        val conMeGusta = AtomicInteger(0)
        val conVerTarde = AtomicInteger(0)
        val conSuscripciones = AtomicInteger(0)
        val conListas = AtomicInteger(0)
        val conMusica = AtomicInteger(0)
        val faltantes = ConcurrentHashMap.newKeySet<String>()
        val seccionesHechas = ConcurrentHashMap.newKeySet<String>()
        val listasHechas = ConcurrentHashMap.newKeySet<String>()
        val anclasHist = java.util.Collections.synchronizedList(ArrayList<String>())
        val anclasMusHist = java.util.Collections.synchronizedList(ArrayList<String>())
        val anclasMeGusta = java.util.Collections.synchronizedList(ArrayList<String>())
        val anclasMusGusta = java.util.Collections.synchronizedList(ArrayList<String>())
        val anclasVerTarde = java.util.Collections.synchronizedList(ArrayList<String>())
        val anclasCanales = java.util.Collections.synchronizedList(ArrayList<String>())
        val vistosHist = ConcurrentHashMap.newKeySet<String>()
        val vistosMusHist = ConcurrentHashMap.newKeySet<String>()
        val vistosMeGusta = ConcurrentHashMap.newKeySet<String>()
        val vistosMusGusta = ConcurrentHashMap.newKeySet<String>()
        val vistosVerTarde = ConcurrentHashMap.newKeySet<String>()
        val vistosCanales = ConcurrentHashMap.newKeySet<String>()
        val listasEncoladas = ConcurrentHashMap.newKeySet<String>()
        /** Secciones (por su claveHecha) cuya mezcla se difirió por heap crítico: no se dan por hechas y quedan como faltante. */
        val diferidas = ConcurrentHashMap.newKeySet<String>()

        fun estadoActual(fase: FaseSync, enCurso: Boolean, msg: String = ""): EstadoSync {
            val falt = faltantesOrdenadas()
            return EstadoSync(
                perfil = perfil,
                enCurso = enCurso,
                fase = fase,
                historial = conHistorial.get(),
                megusta = conMeGusta.get(),
                vermastarde = conVerTarde.get(),
                suscripciones = conSuscripciones.get(),
                listas = conListas.get(),
                musica = conMusica.get(),
                faltantes = falt,
                cancelado = control.cancelado.get(),
                caducada = s.caducada || inf.caducada,
                mensaje = msg
            )
        }

        fun faltantesOrdenadas(): List<String> {
            val orden = listOf("cuenta", "suscripciones", "historial", "me gusta", "ver más tarde", "listas", "música")
            val present = faltantes.toSet()
            return orden.filter { it in present } + present.filter { it !in orden }
        }
    }

    private fun aplicarPrimeraOleada(
        ctx: Context,
        perfil: String,
        ola1: PrimeraOleada,
        alSeguir: (List<ItemLista>) -> Int,
        alHistorial: (List<ItemLista>) -> Int,
        c2: ContextoOleada2
    ) {
        if (generacionActual(perfil) != c2.generacion) return  // se cambió de cuenta: estos datos ya no van aquí
        val inf = c2.inf
        fun activa(c: String) = parteActiva(ctx, perfil, c)

        // 1. Cuenta
        if (activa("cuenta")) {
            if (!ola1.cuentaMenuOk) {
                inf.fallos.add("cuenta")
                c2.faltantes.add("cuenta")
            } else {
                c2.seccionesHechas.add("cuenta")
                if (ola1.cuentaNombre != null) {
                    prefs(ctx, perfil).edit().putString("nombre", ola1.cuentaNombre).putString("foto", ola1.cuentaFoto ?: "").apply()
                    inf.partesNuevos["Cuenta"] = 1
                } else {
                    inf.partesNuevos["Cuenta"] = 0
                }
            }
        }

        // 2. Suscripciones (página 1)
        if (activa("suscripciones")) {
            val p1 = ola1.canales
            if (p1 == null) {
                inf.fallos.add("suscripciones")
                c2.faltantes.add("suscripciones")
            } else {
                val items = filtrarDeduplicado(p1.items, c2.vistosCanales) { it.url }
                val n = alSeguir(items)
                if (items.isNotEmpty()) c2.anclasCanales.addAll(items.takeLast(3).asReversed().map { it.url })
                c2.conSuscripciones.addAndGet(items.size)
                inf.partesNuevos["Suscripciones"] = n
                inf.nuevos += n
                if (p1.continuacion == null) c2.seccionesHechas.add("suscripciones")
            }
        }

        // 3. Música (página 1, antes del historial general para que los videos queden arriba en «Todo»)
        if (activa("musica")) {
            var nMusica = 0
            var exitoMusica = false
            val lm = ola1.musGusta
            android.util.Log.i("SyncMusica", "VLLM p1 -> ${lm?.items?.size ?: "SIN RESPUESTA"}")
            if (lm != null) {
                exitoMusica = true
                val items = filtrarDeduplicado(lm.items.map { it.copy(esMusica = true) }, c2.vistosMusGusta) { idDedup(it.url) }
                nMusica += Almacen.agregarLote(ctx, perfil, Almacen.ME_GUSTA, items)
                if (items.isNotEmpty()) c2.anclasMusGusta.addAll(ultimasAnclas(items))
                c2.conMusica.addAndGet(items.size)
            }
            val mh = ola1.musHist
            android.util.Log.i("SyncMusica", "FEmusic_history p1 -> ${mh?.items?.size ?: "SIN RESPUESTA"}")
            if (mh != null) {
                exitoMusica = true
                val items = filtrarDeduplicado(mh.items.map { it.copy(esMusica = true) }, c2.vistosMusHist) { Almacen.claveHistorial(it.url, true) }
                val n = alHistorial(items)
                if (n == Almacen.DIFERIDO) {
                    // Heap crítico: no se mezcló. Nada avanza; la sección queda pendiente y se reanuda en la siguiente sincronización.
                    soltarVistos(items, c2.vistosMusHist)
                    c2.diferidas.add("musica_hist")
                    c2.faltantes.add("música")
                } else {
                    nMusica += n
                    if (items.isNotEmpty()) c2.anclasMusHist.addAll(ultimasClavesHist(items))
                    c2.conMusica.addAndGet(items.size)
                }
            }
            val ml = ola1.musListasIdx
            android.util.Log.i("SyncMusica", "FEmusic_library_landing p1 -> ${ml?.items?.size ?: "SIN RESPUESTA"}")
            if (ml != null) {
                exitoMusica = true
                for ((id, nombre) in ml.items) {
                    Almacen.fusionarLista(ctx, perfil, id, nombre, emptyList())
                }
            }
            if (!exitoMusica) {
                inf.fallos.add("música")
                c2.faltantes.add("música")
            } else {
                inf.partesNuevos["Música"] = nMusica
                inf.nuevos += nMusica
            }
        }

        // 4. Historial (página 1)
        if (activa("historial")) {
            val p1 = ola1.historial
            if (p1 == null) {
                inf.fallos.add("historial")
                c2.faltantes.add("historial")
            } else {
                val items = filtrarDeduplicado(p1.items, c2.vistosHist) { Almacen.claveHistorial(it.url, it.esMusica) }
                val n = alHistorial(items)
                if (n == Almacen.DIFERIDO) {
                    // Heap crítico: no se mezcló. Nada avanza; la sección queda pendiente y se reanuda en la siguiente sincronización.
                    soltarVistos(items, c2.vistosHist)
                    c2.diferidas.add("historial")
                    c2.faltantes.add("historial")
                } else {
                    if (items.isNotEmpty()) c2.anclasHist.addAll(ultimasClavesHist(items))
                    c2.conHistorial.addAndGet(items.size)
                    inf.partesNuevos["Historial"] = n
                    inf.nuevos += n
                    if (p1.continuacion == null) c2.seccionesHechas.add("historial")
                }
            }
        }

        // 5. Me gusta (página 1)
        if (activa("megusta")) {
            val p1 = ola1.meGusta
            if (p1 == null) {
                inf.fallos.add("me gusta")
                c2.faltantes.add("me gusta")
            } else {
                val items = filtrarDeduplicado(p1.items, c2.vistosMeGusta) { idDedup(it.url) }
                val n = Almacen.agregarLote(ctx, perfil, Almacen.ME_GUSTA, items)
                if (items.isNotEmpty()) c2.anclasMeGusta.addAll(ultimasAnclas(items))
                c2.conMeGusta.addAndGet(items.size)
                inf.partesNuevos["Me gusta"] = n
                inf.nuevos += n
                if (p1.continuacion == null) c2.seccionesHechas.add("megusta")
            }
        }

        // 6. Ver más tarde (página 1)
        if (activa("vermastarde")) {
            val p1 = ola1.verDespues
            if (p1 == null) {
                inf.fallos.add("ver más tarde")
                c2.faltantes.add("ver más tarde")
            } else {
                val items = filtrarDeduplicado(p1.items, c2.vistosVerTarde) { idDedup(it.url) }
                val n = Almacen.agregarLote(ctx, perfil, Almacen.VER_DESPUES, items)
                if (items.isNotEmpty()) c2.anclasVerTarde.addAll(ultimasAnclas(items))
                c2.conVerTarde.addAndGet(items.size)
                inf.partesNuevos["Ver más tarde"] = n
                inf.nuevos += n
                if (p1.continuacion == null) c2.seccionesHechas.add("vermastarde")
            }
        }

        // 7. Índice de listas (página 1)
        if (activa("listas")) {
            val idx = ola1.listasIdx
            if (idx == null) {
                inf.fallos.add("listas")
                c2.faltantes.add("listas")
            } else {
                for ((id, nombre) in idx.items) {
                    Almacen.fusionarLista(ctx, perfil, id, nombre, emptyList())
                }
                inf.partesNuevos["Listas"] = 0
            }
        }
    }

    private fun ejecutarSegundaOleada(c2: ContextoOleada2) {
        val ctx = c2.ctx
        val perfil = c2.perfil
        val s = c2.s
        val p = prefs(ctx, perfil)
        val ola1 = c2.ola1
        val maxPag = c2.paginas.coerceAtLeast(1)
        fun activa(c: String) = parteActiva(ctx, perfil, c)

        val esParcialPrevio = p.getBoolean("sync_parcial", false)
        val hechasPrevias = if (esParcialPrevio) p.getStringSet("sync_secciones_hechas", emptySet()) ?: emptySet() else emptySet()
        val listasHechasPrevias = if (esParcialPrevio) p.getStringSet("sync_listas_hechas", emptySet()) ?: emptySet() else emptySet()
        c2.seccionesHechas.addAll(seccionesReanudables(hechasPrevias, c2.diferidas))
        c2.listasHechas.addAll(listasHechasPrevias)

        val control = c2.control
        val fallosSeguidos = AtomicInteger(0)
        val abortarPorRed = AtomicBoolean(false)
        val throttled = AtomicBoolean(false)
        val pausaHasta = AtomicLong(0L)

        fun registrarFalloRed(resp: RespRed): Boolean {
            val n = fallosSeguidos.incrementAndGet()
            val esLimite = resp.retryAfterMs > 0L || resp.codigoHttp == 429 || resp.codigoHttp == 503
            if (esLimite || n >= 3) throttled.set(true)
            val espera = if (resp.retryAfterMs > 0L) resp.retryAfterMs
            else if (esLimite) (2000L shl minOf(3, n - 1)).coerceAtMost(20_000L)
            else 0L
            if (espera > 0L) pausaHasta.updateAndGet { prev -> maxOf(prev, System.currentTimeMillis() + espera) }
            if (n >= 5) {
                abortarPorRed.set(true)
                return true
            }
            return false
        }

        fun resetearFallosRed() { fallosSeguidos.set(0) }

        fun esperarSiPausa() {
            val esperar = pausaHasta.get() - System.currentTimeMillis()
            if (esperar > 0L) dormirConCancelacion(esperar.coerceAtMost(30_000L)) { control.cancelado.get() || abortarPorRed.get() }
        }

        fun notificarProgreso() {
            // Solo Perfil: nada de cartel global ni notificación del sistema por traer datos.
            publicarEstadoSync(c2.estadoActual(FaseSync.WAVE2, enCurso = true))
        }

        // Cola de tareas de la segunda oleada con concurrencia acotada
        class TareaOleada(val etiquetaFallo: String, val ejecutar: () -> Unit)
        val cola = LinkedBlockingQueue<TareaOleada>()
        val pendientes = AtomicInteger(0)
        val pendientesPorEtiqueta = ConcurrentHashMap<String, AtomicInteger>()

        fun genVigente() = generacionActual(perfil) == c2.generacion

        fun encolar(etiqueta: String, block: () -> Unit) {
            pendientesPorEtiqueta.computeIfAbsent(etiqueta) { AtomicInteger(0) }.incrementAndGet()
            pendientes.incrementAndGet()
            cola.offer(TareaOleada(etiqueta) {
                try {
                    if (!genVigente()) {
                        c2.faltantes.add(etiqueta)
                    } else if (!control.cancelado.get() && !abortarPorRed.get()) {
                        block()
                    } else {
                        c2.faltantes.add(etiqueta)
                    }
                } finally {
                    pendientesPorEtiqueta[etiqueta]?.decrementAndGet()
                    pendientes.decrementAndGet()
                }
            })
        }

        fun sumarParte(nombre: String, delta: Int) {
            if (delta <= 0) return
            synchronized(c2.inf) {
                c2.inf.partesNuevos[nombre] = (c2.inf.partesNuevos[nombre] ?: 0) + delta
                c2.inf.nuevos += delta
            }
        }

        fun <T> continuarSeccion(
            etiquetaFallo: String,
            claveHecha: String,
            tokenInicial: String?,
            music: Boolean = false,
            leer: (JSONObject) -> List<T>,
            alPagina: (List<T>) -> Unit
        ) {
            if (claveHecha in c2.diferidas) {
                // Su primera página se difirió por heap crítico: no se da por hecha ni se sigue paginando.
                c2.faltantes.add(etiquetaFallo)
                return
            }
            if (tokenInicial == null || claveHecha in c2.seccionesHechas) {
                c2.seccionesHechas.add(claveHecha)
                return
            }
            encolar(etiquetaFallo) {
                val res = paginarStreaming(
                    tokenInicial = tokenInicial,
                    paginaInicial = 1,
                    maxPaginas = maxPag,
                    pedir = { tk ->
                        val cuerpo = JSONObject().put("continuation", tk)
                        if (music) s.postMusicDetalle("browse", cuerpo, control) else s.postDetalle("browse", cuerpo, control)
                    },
                    extraer = { j -> PaginaCruda(leer(j), continuacion(j)) },
                    alPagina = { items ->
                        if (genVigente()) { alPagina(items); notificarProgreso() }
                    },
                    cancelado = { control.cancelado.get() || claveHecha in c2.diferidas },
                    abortarPorRed = { abortarPorRed.get() },
                    registrarFallo = ::registrarFalloRed,
                    resetearFallos = ::resetearFallosRed,
                    esperarSiPausa = ::esperarSiPausa,
                    dormir = { ms -> dormirConCancelacion(ms) { control.cancelado.get() || abortarPorRed.get() } }
                )
                if (res.caducada) c2.inf.caducada = true
                if (res.completado && !control.cancelado.get() && claveHecha !in c2.diferidas) c2.seccionesHechas.add(claveHecha)
                else c2.faltantes.add(etiquetaFallo)
            }
        }

        fun encolarListaVideo(id: String, nombre: String, esMusica: Boolean) {
            val clavePref = (if (esMusica) "m:" else "v:") + id
            if (!c2.listasEncoladas.add(clavePref) || clavePref in c2.listasHechas) return
            val etiqueta = if (esMusica) "música" else "listas"
            val browseId = if (id.startsWith("VL")) id else "VL$id"
            val vistosLista = HashSet<String>()
            encolar(etiqueta) {
                val res = paginarStreaming(
                    tokenInicial = null,
                    paginaInicial = 0,
                    maxPaginas = maxPag,
                    pedir = { tk ->
                        val cuerpo = if (tk == null) JSONObject().put("browseId", browseId) else JSONObject().put("continuation", tk)
                        if (esMusica) s.postMusicDetalle("browse", cuerpo, control) else s.postDetalle("browse", cuerpo, control)
                    },
                    extraer = { j -> PaginaCruda(if (esMusica) leerCanciones(j) else leerVideos(j), continuacion(j)) },
                    alPagina = { crudos ->
                      if (genVigente()) {
                        val mapeados = if (esMusica) crudos.map { it.copy(esMusica = true) } else crudos
                        val dedup = filtrarDeduplicado(mapeados, vistosLista) { idDedup(it.url) }
                        if (dedup.isNotEmpty()) {
                            val n = Almacen.fusionarLista(ctx, perfil, id, nombre, dedup)
                            if (esMusica) {
                                c2.conMusica.addAndGet(dedup.size)
                                sumarParte("Música", n)
                            } else {
                                c2.conListas.addAndGet(dedup.size)
                                sumarParte("Listas", n)
                            }
                            notificarProgreso()
                        }
                      }
                    },
                    cancelado = { control.cancelado.get() },
                    abortarPorRed = { abortarPorRed.get() },
                    registrarFallo = ::registrarFalloRed,
                    resetearFallos = ::resetearFallosRed,
                    esperarSiPausa = ::esperarSiPausa,
                    dormir = { ms -> dormirConCancelacion(ms) { control.cancelado.get() || abortarPorRed.get() } }
                )
                if (res.caducada) c2.inf.caducada = true
                if (res.completado && !control.cancelado.get()) c2.listasHechas.add(clavePref)
                else c2.faltantes.add(etiqueta)
            }
        }

        // Encolar secciones restantes
        if (activa("suscripciones") && ola1.canales != null) {
            continuarSeccion("suscripciones", "suscripciones", ola1.canales.continuacion, leer = ::leerCanales) { raw ->
                val items = filtrarDeduplicado(raw, c2.vistosCanales) { it.url }
                if (items.isNotEmpty()) {
                    val anclas = synchronized(c2.anclasCanales) { c2.anclasCanales.toList() }
                    val n = fusionarCanalesSeguidos(ctx, perfil, items, anclas)
                    synchronized(c2.anclasCanales) {
                        c2.anclasCanales.clear()
                        c2.anclasCanales.addAll(items.takeLast(3).asReversed().map { it.url })
                    }
                    c2.conSuscripciones.addAndGet(items.size)
                    sumarParte("Suscripciones", n)
                }
            }
        }

        if (activa("historial") && ola1.historial != null) {
            continuarSeccion("historial", "historial", ola1.historial.continuacion, leer = { leerHistorialConFechas(it, false) }) { raw ->
                val n = aplicarPaginaHistorial(raw, c2.vistosHist, c2.anclasHist, c2.conHistorial) { items, anclas ->
                    Almacen.mezclarHistorial(ctx, perfil, items, antesDeClaves = anclas)
                }
                if (n == Almacen.DIFERIDO) c2.diferidas.add("historial") else sumarParte("Historial", n)
            }
        }

        if (activa("megusta") && ola1.meGusta != null) {
            continuarSeccion("me gusta", "megusta", ola1.meGusta.continuacion, leer = ::leerVideos) { raw ->
                val items = filtrarDeduplicado(raw, c2.vistosMeGusta) { idDedup(it.url) }
                if (items.isNotEmpty()) {
                    val anclas = synchronized(c2.anclasMeGusta) { c2.anclasMeGusta.toList() }
                    val n = Almacen.agregarLote(ctx, perfil, Almacen.ME_GUSTA, items, despuesDeIds = anclas)
                    synchronized(c2.anclasMeGusta) {
                        c2.anclasMeGusta.clear()
                        c2.anclasMeGusta.addAll(ultimasAnclas(items))
                    }
                    c2.conMeGusta.addAndGet(items.size)
                    sumarParte("Me gusta", n)
                }
            }
        }

        if (activa("vermastarde") && ola1.verDespues != null) {
            continuarSeccion("ver más tarde", "vermastarde", ola1.verDespues.continuacion, leer = ::leerVideos) { raw ->
                val items = filtrarDeduplicado(raw, c2.vistosVerTarde) { idDedup(it.url) }
                if (items.isNotEmpty()) {
                    val anclas = synchronized(c2.anclasVerTarde) { c2.anclasVerTarde.toList() }
                    val n = Almacen.agregarLote(ctx, perfil, Almacen.VER_DESPUES, items, despuesDeIds = anclas)
                    synchronized(c2.anclasVerTarde) {
                        c2.anclasVerTarde.clear()
                        c2.anclasVerTarde.addAll(ultimasAnclas(items))
                    }
                    c2.conVerTarde.addAndGet(items.size)
                    sumarParte("Ver más tarde", n)
                }
            }
        }

        if (activa("listas") && ola1.listasIdx != null) {
            for ((id, nombre) in ola1.listasIdx.items) {
                encolarListaVideo(id, nombre, esMusica = false)
            }
            if (ola1.listasIdx.continuacion != null) {
                continuarSeccion("listas", "listas_idx", ola1.listasIdx.continuacion, leer = ::leerListas) { nuevasListas ->
                    for ((id, nombre) in nuevasListas) {
                        Almacen.fusionarLista(ctx, perfil, id, nombre, emptyList())
                        encolarListaVideo(id, nombre, esMusica = false)
                    }
                }
            }
        }

        if (activa("musica")) {
            ola1.musGusta?.let { mg ->
                continuarSeccion("música", "musica_gusta", mg.continuacion, music = true, leer = ::leerCanciones) { raw ->
                    val items = filtrarDeduplicado(raw.map { it.copy(esMusica = true) }, c2.vistosMusGusta) { idDedup(it.url) }
                    if (items.isNotEmpty()) {
                        val anclas = synchronized(c2.anclasMusGusta) { c2.anclasMusGusta.toList() }
                        val n = Almacen.agregarLote(ctx, perfil, Almacen.ME_GUSTA, items, despuesDeIds = anclas)
                        synchronized(c2.anclasMusGusta) {
                            c2.anclasMusGusta.clear()
                            c2.anclasMusGusta.addAll(ultimasAnclas(items))
                        }
                        c2.conMusica.addAndGet(items.size)
                        sumarParte("Música", n)
                    }
                }
            }
            ola1.musHist?.let { mh ->
                continuarSeccion("música", "musica_hist", mh.continuacion, music = true, leer = { leerHistorialConFechas(it, true) }) { raw ->
                    val n = aplicarPaginaHistorial(raw.map { it.copy(esMusica = true) }, c2.vistosMusHist, c2.anclasMusHist, c2.conMusica) { items, anclas ->
                        Almacen.mezclarHistorial(ctx, perfil, items, antesDeClaves = anclas)
                    }
                    if (n == Almacen.DIFERIDO) c2.diferidas.add("musica_hist") else sumarParte("Música", n)
                }
            }
            ola1.musListasIdx?.let { ml ->
                for ((id, nombre) in ml.items) {
                    encolarListaVideo(id, nombre, esMusica = true)
                }
                if (ml.continuacion != null) {
                    continuarSeccion("música", "musica_listas_idx", ml.continuacion, music = true, leer = ::leerListasMusica) { nuevasListas ->
                        for ((id, nombre) in nuevasListas) {
                            Almacen.fusionarLista(ctx, perfil, id, nombre, emptyList())
                            encolarListaVideo(id, nombre, esMusica = true)
                        }
                    }
                }
            }
        }

        if (pendientes.get() > 0) {
            notificarProgreso()
            val nHilos = concurrenciaOleada2(ctx)
            val latch = CountDownLatch(nHilos)
            val pool = Executors.newFixedThreadPool(nHilos) { r ->
                Thread({ try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}; r.run() }, "sync-oleada2")
            }
            for (w in 0 until nHilos) {
                pool.execute {
                    try {
                        while (pendientes.get() > 0 && !control.cancelado.get() && !abortarPorRed.get()) {
                            if (throttled.get() && w > 0) break
                            val tarea = cola.poll(120, TimeUnit.MILLISECONDS) ?: continue
                            tarea.ejecutar()
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            try { latch.await() } catch (_: InterruptedException) {}
            pool.shutdown()

            // Cualquier tarea que quedó en cola por cancelación o corte de red se anota en faltantes
            while (true) {
                val sobra = cola.poll() ?: break
                c2.faltantes.add(sobra.etiquetaFallo)
            }
        }

        val falt = c2.faltantesOrdenadas()
        if (!genVigente()) {
            // Se cambió de cuenta a mitad: nada de esta sincronización toca los datos ni el estado
            // de la cuenta nueva. Lo que faltó queda como parcial EN LA CASILLA de su cuenta, sin
            // marca de cancelación manual, para que se reanude sola al volver a ella.
            c2.inf.cancelado = true
            c2.inf.parcial = true
            c2.inf.fallos.clear(); c2.inf.fallos.addAll(falt)
            val duena = c2.cuentaId
            if (duena != null) {
                try {
                    Almacen.prefs(ctx, perfil, "vinculo__cta_$duena").edit()
                        .putBoolean("sync_parcial", true)
                        .putString("sync_faltantes", falt.ifEmpty { listOf("pendiente") }.joinToString(", "))
                        .putBoolean("sync_cancelado_manual", false)
                        .putStringSet("sync_secciones_hechas", c2.seccionesHechas.toSet())
                        .putStringSet("sync_listas_hechas", c2.listasHechas.toSet())
                        .putLong("ultima_sync", System.currentTimeMillis())
                        .apply()
                } catch (_: Throwable) {}
            }
            return
        }
        if (s.caducada || c2.inf.caducada) {
            marcarCaducada(ctx, perfil)
            c2.inf.caducada = true
        }
        c2.inf.fallos.clear()
        c2.inf.fallos.addAll(falt)
        c2.inf.cancelado = control.cancelado.get()
        c2.inf.parcial = falt.isNotEmpty() || c2.inf.cancelado

        val pEdit = p.edit()
        pEdit.putLong("ultima_sync", System.currentTimeMillis())
        if (!c2.inf.caducada) pEdit.putBoolean("caducada", false)

        if (!c2.inf.parcial) {
            pEdit.putBoolean("sync_parcial", false)
            pEdit.remove("sync_faltantes")
            pEdit.remove("sync_cancelado_manual")
            pEdit.remove("sync_secciones_hechas")
            pEdit.remove("sync_listas_hechas")
            if (maxPag >= 10) pEdit.putLong("ultima_completa", System.currentTimeMillis())
            pEdit.apply()

            val resumen = c2.estadoActual(FaseSync.COMPLETADO, enCurso = false).textoResumenConteos()
            val msg = if (resumen.isNotBlank()) "Sincronización completa · $resumen" else "Sincronización completa"
            publicarEstadoSync(c2.estadoActual(FaseSync.COMPLETADO, enCurso = false, msg = msg), inmediato = true)
            cancelarNotificacionVinculo(ctx)
        } else {
            pEdit.putBoolean("sync_parcial", true)
            pEdit.putString("sync_faltantes", falt.joinToString(", "))
            pEdit.putBoolean("sync_cancelado_manual", c2.inf.cancelado)
            pEdit.putStringSet("sync_secciones_hechas", c2.seccionesHechas.toSet())
            pEdit.putStringSet("sync_listas_hechas", c2.listasHechas.toSet())
            pEdit.apply()

            val faltaTxt = if (falt.isNotEmpty()) "Falta: ${falt.joinToString(", ")}. " else ""
            val msg = if (c2.inf.cancelado) {
                "Quedó una parte (cancelado). ${faltaTxt}Se completa en la siguiente sincronización."
            } else {
                "Quedó una parte por conexión. ${faltaTxt}Se completa en la siguiente sincronización."
            }
            // Parcial no es error real: se reanuda sola y Perfil lo muestra sin molestar.
            publicarEstadoSync(c2.estadoActual(FaseSync.PARCIAL, enCurso = false, msg = msg), inmediato = true)
            cancelarNotificacionVinculo(ctx)
        }
    }

    /** Fusiona canales seguidos por capas: los de la cuenta quedan primero en su orden y los locales previos permanecen debajo sin borrarse. */
    private val candadoCanales = Any()

    fun fusionarCanalesSeguidos(
        ctx: Context,
        perfil: String,
        canales: List<ItemLista>,
        despuesDeUrls: List<String> = emptyList()
    ): Int {
        if (canales.isEmpty()) return 0
        synchronized(candadoCanales) {
            val prefs = Almacen.prefs(ctx, perfil, "canales_seguidos")
            val actuales = try {
                val a = JSONArray(prefs.getString("lista", "[]"))
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            } catch (_: Exception) { emptyList() }

            if (despuesDeUrls.isEmpty()) {
                val previosPorUrl = LinkedHashMap<String, JSONObject>()
                for (o in actuales) {
                    val u = o.optString("url")
                    if (u.isNotBlank() && !previosPorUrl.containsKey(u)) previosPorUrl[u] = o
                }
                val arr = JSONArray()
                val vistos = HashSet<String>()
                var nuevos = 0
                for (c in canales) {
                    if (c.url.isBlank() || !vistos.add(c.url)) continue
                    val prev = previosPorUrl.remove(c.url)
                    if (prev == null) nuevos++
                    arr.put(JSONObject()
                        .put("url", c.url)
                        .put("nombre", c.titulo.ifBlank { prev?.optString("nombre") ?: "" })
                        .put("avatar", c.avatarUrl ?: prev?.optString("avatar") ?: ""))
                }
                for (o in previosPorUrl.values) arr.put(o)
                prefs.edit().putString("lista", arr.toString()).apply()
                return nuevos
            }

            val listaActual = actuales.toMutableList()
            val idxPorUrl = HashMap<String, Int>(listaActual.size * 2)
            for (i in listaActual.indices) {
                val u = listaActual[i].optString("url")
                if (u.isNotBlank() && !idxPorUrl.containsKey(u)) idxPorUrl[u] = i
            }
            val insertados = ArrayList<JSONObject>()
            val insVistos = HashSet<String>()
            var nuevos = 0
            for (c in canales) {
                if (c.url.isBlank() || !insVistos.add(c.url)) continue
                val pos = idxPorUrl[c.url]
                if (pos != null) {
                    val prev = listaActual[pos]
                    listaActual[pos] = JSONObject()
                        .put("url", c.url)
                        .put("nombre", c.titulo.ifBlank { prev.optString("nombre") })
                        .put("avatar", c.avatarUrl ?: prev.optString("avatar"))
                } else {
                    nuevos++
                    insertados.add(JSONObject()
                        .put("url", c.url)
                        .put("nombre", c.titulo)
                        .put("avatar", c.avatarUrl ?: ""))
                }
            }
            if (insertados.isNotEmpty()) {
                val ancla = despuesDeUrls.firstNotNullOfOrNull { idxPorUrl[it] }
                val out = JSONArray()
                if (ancla != null) {
                    for (i in 0..ancla) out.put(listaActual[i])
                    for (o in insertados) out.put(o)
                    for (i in (ancla + 1) until listaActual.size) out.put(listaActual[i])
                } else {
                    for (o in listaActual) out.put(o)
                    for (o in insertados) out.put(o)
                }
                prefs.edit().putString("lista", out.toString()).apply()
            } else {
                val out = JSONArray()
                for (o in listaActual) out.put(o)
                prefs.edit().putString("lista", out.toString()).apply()
            }
            return nuevos
        }
    }

    /**
     * Vinculación en dos oleadas:
     * 1) Primera oleada atómica: sesión, cuenta, suscripciones, Inicio y página 1 de historial, me gusta, ver más tarde y listas.
     *    En cuanto se aplica, entra de una a la app ([alFinalizar]) sin bloquear en miles de páginas ni en HEAD de Shorts.
     * 2) Segunda oleada automática en segundo plano: páginas 2..10 y listas completas página a página, con concurrencia acotada,
     *    progreso por sección, botón de cancelar y resultado parcial honesto. Después clasifica Shorts en segundo plano.
     */
    fun vincularYCompletar(
        ctx: Context,
        perfil: String,
        cookiesValidadas: String,
        alSeguir: (List<ItemLista>) -> Int,
        alHistorial: (List<ItemLista>) -> Int,
        alGuardarFoto: (ByteArray) -> Boolean,
        alFinalizar: (Boolean, PaginaInicio?) -> Unit
    ) {
        if (!perfilesVinculando.add(perfil)) return
        val appCtx = ctx.applicationContext
        val control = ControlCancelacion()
        controlesSync[perfil] = control
        cancelarNotificacionVinculo(appCtx)
        publicarEstadoSync(EstadoSync(perfil, enCurso = true, fase = FaseSync.WAVE1, mensaje = "Vinculando tu cuenta…"), inmediato = true)
        Thread({
            var exito = false
            var paginaInicio: PaginaInicio? = null
            var contexto2: ContextoOleada2? = null
            var caducadaError = false
            try {
                val s = Sesion(appCtx, perfil, cookiesValidadas)
                val ola1 = recolectarPrimeraOleada(appCtx, perfil, s, conInicioCuenta = true, cancelacion = control)
                caducadaError = ola1.caducada || s.caducada
                fun activa(c: String) = parteActiva(appCtx, perfil, c)
                val falloNoMusica =
                    ola1.caducada ||
                    ola1.inicioCuenta == null ||
                    (activa("cuenta") && !ola1.cuentaMenuOk) ||
                    (activa("suscripciones") && ola1.canales == null)
                val algunaActiva = PARTES.any { (c, _) -> activa(c) }
                val algunaOk = (activa("cuenta") && ola1.cuentaMenuOk) ||
                    (activa("suscripciones") && ola1.canales != null) ||
                    (activa("historial") && ola1.historial != null) ||
                    (activa("megusta") && ola1.meGusta != null) ||
                    (activa("vermastarde") && ola1.verDespues != null) ||
                    (activa("listas") && ola1.listasIdx != null) ||
                    (activa("musica") && (ola1.musGusta != null || ola1.musHist != null || ola1.musListasIdx != null))
                val musOk = !activa("musica") || ola1.musGusta != null || ola1.musHist != null || ola1.musListasIdx != null
                val soloMusicaActiva = activa("musica") && PARTES.none { (c, _) -> c != "musica" && activa(c) }
                val fallo = falloNoMusica || (algunaActiva && !algunaOk) || (soloMusicaActiva && !musOk)

                if (!fallo) {
                    val desdeId = idDeCookies(cookies(appCtx, perfil)) ?: prefs(appCtx, perfil).getString("cuenta_activa", null)
                    val haciaId = idDeCookies(s.cookieActual())
                    archivarSesionActual(appCtx, perfil, s.cookieActual())
                    cambiarDatosCuenta(appCtx, perfil, desdeId, haciaId)
                    guardarSesion(appCtx, perfil, s.cookieActual())
                    registrarCuentaActiva(appCtx, perfil, ola1.cuentaNombre, ola1.cuentaFoto)
                    prefs(appCtx, perfil).edit()
                        .putBoolean("caducada", false)
                        .putLong("ultima_sync", System.currentTimeMillis())
                        .putBoolean("sync_parcial", false)
                        .remove("sync_faltantes")
                        .remove("sync_cancelado_manual")
                        .remove("sync_secciones_hechas")
                        .remove("sync_listas_hechas")
                        .apply()
                    try { programar(appCtx) } catch (_: Throwable) {}
                    val c2 = ContextoOleada2(appCtx, perfil, s, ola1, paginas = 10, mostrarNotificacion = true, control = control, inf = Informe(),
                        generacion = generacionActual(perfil), cuentaId = haciaId)
                    aplicarPrimeraOleada(appCtx, perfil, ola1, alSeguir, alHistorial, c2)
                    if (ola1.fotoBytes != null && !ola1.cuentaFoto.isNullOrBlank()) {
                        if (alGuardarFoto(ola1.fotoBytes)) {
                            prefs(appCtx, perfil).edit().putString("foto_aplicada", ola1.cuentaFoto).apply()
                        }
                    }
                    try { vaciarCola(appCtx, perfil) } catch (_: Throwable) {}
                    paginaInicio = ola1.inicioCuenta
                    contexto2 = c2
                    exito = true
                }
            } catch (t: Throwable) {
                android.util.Log.e("CuentaGoogle", "Fallo en vincularYCompletar", t)
                exito = false
            } finally {
                perfilesVinculando.remove(perfil)
            }

            if (!exito || contexto2 == null) {
                controlesSync.remove(perfil, control)
                val msgError = if (caducadaError) "La sesión caducó: vuelve a vincular tu cuenta"
                else "No se pudo vincular tu cuenta · comprueba tu conexión e inténtalo de nuevo"
                notificarVinculo(appCtx, "No se pudo vincular tu cuenta", 0, indeterminado = false, enCurso = false, autoOcultarMs = 0L, detalle = msgError)
                publicarEstadoSync(EstadoSync(perfil, enCurso = false, fase = FaseSync.ERROR, caducada = caducadaError, mensaje = msgError), inmediato = true)
                alFinalizar(false, null)
                return@Thread
            }

            // Pieza 1: entra de una apenas la primera oleada está aplicada; la segunda oleada arranca sola en segundo plano
            val c2 = contexto2!!
            perfilesSincronizando.add(perfil)
            publicarEstadoSync(c2.estadoActual(FaseSync.WAVE2, enCurso = true, msg = c2.estadoActual(FaseSync.WAVE2, true).textoProgreso()), inmediato = true)
            alFinalizar(true, paginaInicio)

            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                try {
                    VigiaMemoria.entrar(FLUJO_RECOLECTAR)
                    ejecutarSegundaOleada(c2)
                } catch (t: Throwable) {
                    android.util.Log.e("CuentaGoogle", "Fallo en segunda oleada", t)
                    val msg = "Quedó una parte por un error al sincronizar. Se completa en la siguiente sincronización."
                    publicarEstadoSync(c2.estadoActual(FaseSync.PARCIAL, enCurso = false, msg = msg), inmediato = true)
                    cancelarNotificacionVinculo(appCtx)
                } finally {
                    VigiaMemoria.salir(FLUJO_RECOLECTAR)
                    perfilesSincronizando.remove(perfil)
                    controlesSync.remove(perfil, control)
                    // Pieza 3: clasificación de Shorts fuera de la ruta crítica, acotada y en segundo plano
                    if (!c2.inf.cancelado && !c2.inf.caducada) {
                        ShortsDetector.clasificarPendientesAsync(appCtx, perfil)
                    }
                }
            }, "sync-oleada2-$perfil").start()
        }, "sync-oleada1-$perfil").start()
    }

    /**
     * Trae datos de la cuenta usando la misma estrategia por página y soltando (primera oleada + segunda oleada si [paginas] > 1).
     */
    fun importar(
        ctx: Context,
        perfil: String,
        alSeguir: (List<ItemLista>) -> Int,
        alHistorial: (List<ItemLista>) -> Int,
        paginas: Int = 10,
        mostrarNotificacion: Boolean = false
    ): Informe {
        if (!vinculada(ctx, perfil)) return Informe()
        if (estaVinculando(perfil)) return Informe()
        if (paginas > 1 && !perfilesSincronizando.add(perfil)) return Informe()
        val appCtx = ctx.applicationContext
        cancelarNotificacionVinculo(appCtx)
        val genInicio = generacionActual(perfil)
        val control = ControlCancelacion()
        if (paginas > 1) controlesSync[perfil] = control
        val inf = Informe()
        try {
            val s = Sesion(appCtx, perfil)
            val ola1 = recolectarPrimeraOleada(appCtx, perfil, s, conInicioCuenta = false, cancelacion = if (paginas > 1) control else null)
            if (generacionActual(perfil) != genInicio) { inf.parcial = true; inf.cancelado = true; return inf }
            val c2 = ContextoOleada2(appCtx, perfil, s, ola1, paginas = paginas, mostrarNotificacion = mostrarNotificacion, control = control, inf = inf,
                generacion = genInicio, cuentaId = idCuentaActiva(appCtx, perfil))
            if (paginas > 1) {
                publicarEstadoSync(EstadoSync(perfil, enCurso = true, fase = FaseSync.WAVE1, mensaje = "Trayendo tus datos"), inmediato = true)
            }
            aplicarPrimeraOleada(appCtx, perfil, ola1, alSeguir, alHistorial, c2)
            if (paginas > 1) {
                VigiaMemoria.entrar(FLUJO_RECOLECTAR)
                try {
                    ejecutarSegundaOleada(c2)
                } finally {
                    VigiaMemoria.salir(FLUJO_RECOLECTAR)
                }
                if (!inf.cancelado && !inf.caducada) {
                    ShortsDetector.clasificarPendientesAsync(appCtx, perfil)
                }
            } else {
                if (s.caducada || ola1.caducada) {
                    marcarCaducada(appCtx, perfil)
                    inf.caducada = true
                } else if (c2.diferidas.isNotEmpty()) {
                    inf.parcial = true
                    val faltan = c2.faltantesOrdenadas()
                    for (parte in faltan) if (parte !in inf.fallos) inf.fallos.add(parte)
                    // No sellar la pasada corta ni borrar una pausa manual o pendientes anteriores.
                    if (generacionActual(perfil) == genInicio) {
                        val p = prefs(appCtx, perfil)
                        val hechas = p.getStringSet("sync_secciones_hechas", emptySet()).orEmpty()
                        p.edit().putBoolean("sync_parcial", true)
                            .putString("sync_faltantes", faltantesTrasPasadaCorta(p.getString("sync_faltantes", null), faltan))
                            .putStringSet("sync_secciones_hechas", seccionesReanudables(hechas, c2.diferidas))
                            .apply()
                    }
                } else if (inf.fallos.size < 7) {
                    prefs(appCtx, perfil).edit().putLong("ultima_sync", System.currentTimeMillis()).putBoolean("caducada", false).apply()
                }
            }
        } catch (t: Throwable) {
            android.util.Log.e("CuentaGoogle", "Fallo en importar", t)
            if (!inf.fallos.contains("todo")) inf.fallos.add("todo")
            inf.parcial = true
        } finally {
            if (paginas > 1) {
                perfilesSincronizando.remove(perfil)
                controlesSync.remove(perfil, control)
            }
        }
        return inf
    }

    // ---------------------------------------------------------------- espejo (Sea → cuenta): cola persistente, en segundo plano
    private const val INTERVALO_ESPEJO_MS = 60_000L
    private val candadoCola = Any()
    private val candadoCiclo = Any()
    private val handlerEspejo by lazy { Handler(Looper.getMainLooper()) }
    private val ejecutorEspejo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val espejoEnCurso = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var appCtxEspejo: Context? = null
    private var actividadActivaEspejo = false
    private var servicioActivoEspejo = false
    private var cicloEspejoProgramado = false

    private val tareaEspejo = object : Runnable {
        override fun run() {
            val c = synchronized(candadoCiclo) {
                cicloEspejoProgramado = false
                if (!actividadActivaEspejo && !servicioActivoEspejo) null else appCtxEspejo
            } ?: return
            sincronizarEspejoSiPendiente(c)
            traerNovedadesDeCuenta(c)
            synchronized(candadoCiclo) { programarSiguienteCicloEspejo() }
        }
    }

    private fun programarSiguienteCicloEspejo() {
        if ((!actividadActivaEspejo && !servicioActivoEspejo) || cicloEspejoProgramado) return
        cicloEspejoProgramado = true
        handlerEspejo.postDelayed(tareaEspejo, INTERVALO_ESPEJO_MS)
    }

    /** Arranca o mantiene vivo el ciclo automático de 1 min mientras la UI está activa y pone al día lo pendiente al abrir. */
    fun alAbrirActividadEspejo(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(candadoCiclo) {
            appCtxEspejo = app
            actividadActivaEspejo = true
            programarSiguienteCicloEspejo()
        }
        sincronizarEspejoSiPendiente(app)
    }

    fun alCerrarActividadEspejo() {
        synchronized(candadoCiclo) {
            actividadActivaEspejo = false
            if (!servicioActivoEspejo) {
                handlerEspejo.removeCallbacks(tareaEspejo)
                cicloEspejoProgramado = false
            }
        }
    }

    /** Mantiene vivo el ciclo automático de 1 min mientras el servicio de reproducción está activo. */
    fun alIniciarServicioEspejo(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(candadoCiclo) {
            appCtxEspejo = app
            servicioActivoEspejo = true
            programarSiguienteCicloEspejo()
        }
        sincronizarEspejoSiPendiente(app)
    }

    fun alDetenerServicioEspejo() {
        synchronized(candadoCiclo) {
            servicioActivoEspejo = false
            if (!actividadActivaEspejo) {
                handlerEspejo.removeCallbacks(tareaEspejo)
                cicloEspejoProgramado = false
            }
        }
    }

    private val entranteEnCurso = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * YouTube y YouTube Music → Sea, en silencio, cada 1 min (app abierta o reproduciendo) y cada 15 min con la app cerrada.
     * Modo ligero: solo la primera página de cada fuente (lo más reciente); deduplica, así que lo ya traído no se repite.
     */
    fun traerNovedadesDeCuenta(ctx: Context) {
        val app = ctx.applicationContext
        val perfiles = idsPerfiles(app).filter {
            vinculada(app, it) && !caducada(app, it) && !estaVinculando(it) && !estaSincronizando(it)
        }
        if (perfiles.isEmpty() || !entranteEnCurso.compareAndSet(false, true)) return
        ejecutorEspejo.execute {
            try {
                for (pid in perfiles) {
                    if (estaVinculando(pid) || estaSincronizando(pid)) continue
                    try {
                        val p = prefs(app, pid)
                        val recuperarParcial = p.getBoolean("sync_parcial", false) &&
                            !p.getBoolean("sync_cancelado_manual", false) &&
                            (System.currentTimeMillis() - ultimaSync(app, pid) >= 15_000L) &&
                            SinConexion.hayRed(app)
                        importar(app, pid,
                            alSeguir = { canales -> fusionarCanalesSeguidos(app, pid, canales) },
                            alHistorial = { vids -> Almacen.mezclarHistorial(app, pid, vids) },
                            paginas = if (recuperarParcial) 10 else 1,
                            mostrarNotificacion = recuperarParcial)
                    } catch (_: Throwable) {}
                }
            } finally { entranteEnCurso.set(false) }
        }
    }

    /** Sincroniza el espejo de forma silenciosa solo si hay cambios pendientes (cola vacía = cero red, cero batería). */
    fun sincronizarEspejoSiPendiente(ctx: Context) {
        val app = ctx.applicationContext
        val pendientes = idsPerfiles(app).filter { pid ->
            espejoActivo(app, pid) && !caducada(app, pid) && pendientesDeEnvio(app, pid) > 0
        }
        if (pendientes.isEmpty()) return
        if (!espejoEnCurso.compareAndSet(false, true)) return
        ejecutorEspejo.execute {
            try {
                for (pid in pendientes) {
                    if (!espejoActivo(app, pid) || caducada(app, pid)) continue
                    try { vaciarCola(app, pid) } catch (_: Throwable) {}
                }
            } finally {
                espejoEnCurso.set(false)
            }
        }
    }

    private fun archivoCola(ctx: Context, perfil: String) = File(ctx.noBackupFilesDir, "espejo_$perfil.json")

    private fun leerCola(ctx: Context, perfil: String): JSONArray = try { JSONArray(archivoCola(ctx, perfil).readText()) } catch (_: Exception) { JSONArray() }

    private fun claveOperacionCola(o: JSONObject) =
        "${o.optString("tipo")}|${o.optString("obj")}|${o.optBoolean("on")}|${o.optString("extra")}|${o.optLong("t")}"

    private val trabajoEspejo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "sop-espejo").apply { isDaemon = true }
    }

    /** Anota una operación: tipo + objetivo; la más reciente sobre el mismo objetivo manda (se descarta la anterior). */
    fun encolar(ctx: Context, perfil: String, tipo: String, objetivo: String, activar: Boolean, extra: String = "") {
        if (!espejoActivo(ctx, perfil)) return
        if (tipo == "vista" && historialPausado(ctx, perfil)) return
        synchronized(candadoCola) {
            val ant = leerCola(ctx, perfil)
            val nueva = JSONArray()
            for (i in 0 until ant.length()) {
                val o = ant.optJSONObject(i) ?: continue
                if (!(o.optString("tipo") == tipo && o.optString("obj") == objetivo)) nueva.put(o)
            }
            nueva.put(JSONObject().put("tipo", tipo).put("obj", objetivo).put("on", activar).put("extra", extra).put("t", System.currentTimeMillis()))
            try { archivoCola(ctx, perfil).writeText(nueva.toString()) } catch (_: Exception) {}
        }
        // Sincronización entre aparatos en vivo: historial/posición/me gusta salen ya, sin esperar al espejo.
        try {
            when (tipo) {
                "vista" -> {
                    val datos = datosHistorial(ctx, perfil, objetivo)
                    Edicion.registrarCambioSync(ctx, perfil, "historial", objetivo, datos.toString())
                    val posSeg = extra.split('&').firstNotNullOfOrNull {
                        it.removePrefix("posSeg=").toLongOrNull()
                    } ?: 0L
                    Edicion.registrarCambioSync(ctx, perfil, "posicion", objetivo,
                        JSONObject().put("id", objetivo).put("posSeg", posSeg).toString())
                }
                "megusta", "gusta", "like" -> Edicion.registrarCambioSync(
                    ctx, perfil, "megusta", objetivo, datosHistorial(ctx, perfil, objetivo).toString(), borrado = !activar)
                "vermastarde", "ver_mas_tarde", "despues" -> Edicion.registrarCambioSync(
                    ctx, perfil, "listas", "vermas:$objetivo", datosHistorial(ctx, perfil, objetivo).toString(), borrado = !activar)
            }
        } catch (_: Throwable) {}
        val app = ctx.applicationContext
        trabajoEspejo.execute { try { vaciarCola(app, perfil) } catch (_: Throwable) {} }
    }

    /** Datos del elemento tal como están en el historial local (título/canal/miniatura), o mínimos por id. */
    private fun datosHistorial(ctx: Context, perfil: String, id: String): JSONObject {
        try {
            val arr = JSONArray(Almacen.prefs(ctx, perfil, "historial").getString("lista", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("url").contains(id)) return o
            }
        } catch (_: Throwable) {}
        return JSONObject().put("url", "https://www.youtube.com/watch?v=$id")
    }

    /** Intenta vaciar la cola; lo que falla se queda para la siguiente sincronización. Nunca toca lo hecho en Sea. */
    fun vaciarCola(ctx: Context, perfil: String): Int {
        val cola = synchronized(candadoCola) {
            if (!espejoActivo(ctx, perfil)) return 0
            leerCola(ctx, perfil)
        }
        if (cola.length() == 0) return 0
        val s = Sesion(ctx, perfil)
        val enviadas = HashSet<String>()
        var hechas = 0
        val porTipo = LinkedHashMap<String, Int>()
        for (i in 0 until cola.length()) {
            val o = cola.optJSONObject(i) ?: continue
            val ok = try { aplicar(s, o) } catch (_: Throwable) { false }
            if (ok) {
                enviadas.add(claveOperacionCola(o))
                hechas++
                val nombre = when (o.optString("tipo")) {
                    "megusta" -> if (o.optBoolean("on")) "me gusta" else "me gusta quitados"
                    "seguir" -> if (o.optBoolean("on")) "canales seguidos" else "canales dejados de seguir"
                    "vermastarde" -> "ver más tarde"; "lista" -> "cambios en listas"; "vista" -> "vistas"; else -> "otros"
                }
                porTipo[nombre] = (porTipo[nombre] ?: 0) + 1
            }
        }
        if (s.caducada) marcarCaducada(ctx, perfil)
        if (enviadas.isNotEmpty()) {
            synchronized(candadoCola) {
                if (!espejoActivo(ctx, perfil)) return@synchronized
                val actual = leerCola(ctx, perfil)
                val resto = JSONArray()
                for (i in 0 until actual.length()) {
                    val o = actual.optJSONObject(i) ?: continue
                    if (claveOperacionCola(o) !in enviadas) resto.put(o)
                }
                try { archivoCola(ctx, perfil).writeText(resto.toString()) } catch (_: Exception) {}
            }
        }
        // Nada sale en silencio: queda escrito qué se envió a la cuenta y cuándo
        if (hechas > 0) prefs(ctx, perfil).edit().putString("ultimo_envio", porTipo.entries.joinToString(", ") { "${it.value} ${it.key}" }).putLong("ultimo_envio_hora", System.currentTimeMillis()).apply()
        return hechas
    }

    /** Lo que el espejo envió a la cuenta la última vez («3 vistas, 1 me gusta») y cuándo; null si nunca envió nada. */
    fun ultimoEnvio(ctx: Context, perfil: String): Pair<String, Long>? {
        val p = prefs(ctx, perfil)
        val t = p.getString("ultimo_envio", null) ?: return null
        return t to p.getLong("ultimo_envio_hora", 0L)
    }

    /** Cuántos cambios de Sea esperan para enviarse a la cuenta. */
    fun pendientesDeEnvio(ctx: Context, perfil: String): Int = synchronized(candadoCola) {
        if (espejoActivo(ctx, perfil)) leerCola(ctx, perfil).length() else 0
    }

    private fun aplicar(s: Sesion, o: JSONObject): Boolean {
        val obj = o.optString("obj"); val on = o.optBoolean("on")
        return when (o.optString("tipo")) {
            "megusta" -> s.post(if (on) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("videoId", obj))) != null
            "seguir" -> s.post(if (on) "subscription/subscribe" else "subscription/unsubscribe", JSONObject().put("channelIds", JSONArray().put(obj))) != null
            "vermastarde" -> s.post("browse/edit_playlist", JSONObject().put("playlistId", "WL").put("actions", JSONArray().put(
                if (on) JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", obj)
                else JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", obj)))) != null
            "lista" -> s.post("browse/edit_playlist", JSONObject().put("playlistId", o.optString("extra")).put("actions", JSONArray().put(
                if (on) JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", obj)
                else JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", obj)))) != null
            "vista" -> registrarVista(s, obj, parsearPosSeg(o.optString("extra")))
            else -> true
        }
    }

    internal fun parsearPosSeg(extra: String): Long =
        Regex("""posSeg=(\d+)""").find(extra)?.groupValues?.get(1)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

    internal fun construirUrlEstadistica(baseUrl: String, cpn: String, posSeg: Long, esWatchtime: Boolean): String {
        val sep = if (baseUrl.contains("?")) "&" else "?"
        val et = posSeg.coerceAtLeast(1L)
        return if (esWatchtime) {
            "${baseUrl}${sep}ver=2&cpn=$cpn&cmt=$posSeg&st=0&et=$et&state=paused"
        } else {
            "${baseUrl}${sep}ver=2&cpn=$cpn&cmt=$posSeg&st=0&et=$et"
        }
    }

    private fun enviarPingEstadistica(s: Sesion, url: String): Boolean = try {
        val c = s.cookieActual()
        val rb = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Origin", ORIGEN)
            .header("Referer", "$ORIGEN/")
        if (c.isNotBlank()) rb.header("Cookie", c)
        s.cabeceraAuthPublica(c)?.let { rb.header("Authorization", it) }
        http.newCall(rb.build()).execute().use { it.isSuccessful }
    } catch (_: Throwable) { false }

    // El historial de la cuenta vinculada se registra con cookies de sesión y posición actual (playback + watchtime).
    private fun registrarVista(s: Sesion, videoId: String, posSeg: Long = 0L): Boolean {
        val j = s.post("player", JSONObject().put("videoId", videoId).put("contentCheckOk", true).put("racyCheckOk", true)) ?: return false
        val pt = j.optJSONObject("playbackTracking") ?: return false
        val basePlay = pt.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl")?.takeIf { it.isNotBlank() }
        val baseWatch = pt.optJSONObject("videostatsWatchtimeUrl")?.optString("baseUrl")?.takeIf { it.isNotBlank() }
        if (basePlay == null && baseWatch == null) return false
        val cpn = (1..16).map { "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"[(Math.random() * 64).toInt()] }.joinToString("")
        var ok = false
        if (basePlay != null) ok = enviarPingEstadistica(s, construirUrlEstadistica(basePlay, cpn, posSeg, esWatchtime = false))
        if (baseWatch != null && (posSeg > 0L || !ok)) {
            val okW = enviarPingEstadistica(s, construirUrlEstadistica(baseWatch, cpn, posSeg, esWatchtime = true))
            ok = ok || okW
        }
        return ok
    }

    // ---------------------------------------------------------------- comentarios con el vínculo
    /** Publica un comentario nuevo en un video; true si la fuente lo aceptó. */
    fun comentar(ctx: Context, perfil: String, videoId: String, texto: String): Boolean {
        if (!vinculada(ctx, perfil) || texto.isBlank()) return false
        val s = Sesion(ctx, perfil)
        val r = s.post("next", JSONObject().put("videoId", videoId)) ?: return false
        var token: String? = null
        recorrer(r) { k, v, p ->
            if (token == null && k == "continuationCommand" && v is JSONObject && p.toString().contains("comment-item-section")) token = v.optString("token")
        }
        if (token == null) {   // sección de comentarios: el segundo continuationItemRenderer de la lista principal
            recorrer(r) { k, v, _ -> if (token == null && k == "itemSectionRenderer" && v is JSONObject && v.optString("sectionIdentifier") == "comment-item-section") token = continuacion(v) }
        }
        val t = token ?: return false
        val c = s.post("next", JSONObject().put("continuation", t)) ?: return false
        var params: String? = null
        recorrer(c) { k, v, _ -> if (params == null && k == "createCommentParams" && v is String) params = v }
        val p = params ?: return false
        val res = s.post("comment/create_comment", JSONObject().put("createCommentParams", p).put("commentText", texto))
        if (s.caducada) marcarCaducada(ctx, perfil)
        return res != null && (res.optJSONObject("actions") != null || res.toString().contains("createCommentAction") || res.optJSONArray("actions") != null)
    }

    // ---- comentarios en publicaciones de la comunidad (misma API, ficha FEpost_detail)
    private fun primeraContinuacion(j: JSONObject): String? {
        var tk: String? = null
        recorrer(j) { k, v, _ -> if (tk == null && k == "continuationCommand" && v is JSONObject) tk = v.optString("token").takeIf { it.isNotBlank() } }
        return tk
    }

    /** Comenta una publicación (params = los de su botón «Comentar»); true si la fuente lo aceptó. */
    fun comentarPublicacion(ctx: Context, perfil: String, params: String, texto: String): Boolean {
        if (!vinculada(ctx, perfil) || texto.isBlank()) return false
        val s = Sesion(ctx, perfil)
        val d = s.post("browse", JSONObject().put("browseId", "FEpost_detail").put("params", params)) ?: return false
        val c1 = s.post("browse", JSONObject().put("continuation", primeraContinuacion(d) ?: return false)) ?: return false
        var p: String? = null
        recorrer(c1) { k, v, _ -> if (p == null && k == "createCommentParams" && v is String) p = v }
        if (p == null) {
            val c2 = s.post("browse", JSONObject().put("continuation", primeraContinuacion(c1) ?: return false)) ?: return false
            recorrer(c2) { k, v, _ -> if (p == null && k == "createCommentParams" && v is String) p = v }
        }
        val cp = p ?: return false
        val res = s.post("comment/create_comment", JSONObject().put("createCommentParams", cp).put("commentText", texto))
        if (s.caducada) marcarCaducada(ctx, perfil)
        return res != null && (res.optJSONObject("actions") != null || res.optJSONArray("actions") != null || res.toString().contains("createCommentAction"))
    }

    /** Responde a un comentario (de primer nivel) de una publicación. */
    fun responderPublicacion(ctx: Context, perfil: String, params: String, comentarioId: String, texto: String): Boolean {
        if (!vinculada(ctx, perfil) || texto.isBlank() || comentarioId.isBlank()) return false
        val s = Sesion(ctx, perfil)
        val d = s.post("browse", JSONObject().put("browseId", "FEpost_detail").put("params", params)) ?: return false
        val c1 = s.post("browse", JSONObject().put("continuation", primeraContinuacion(d) ?: return false)) ?: return false
        var actual = primeraContinuacion(c1)
        var rp: String? = null
        val rx = Regex("\"createReplyParams\":\"([^\"]+)\"")
        var paginas = 0
        while (actual != null && rp == null && paginas < 8) {
            paginas++
            val c = s.post("browse", JSONObject().put("continuation", actual)) ?: return false
            val todo = c.toString()
            var pos = todo.indexOf(comentarioId)
            while (pos >= 0 && rp == null) {
                val m = rx.find(todo, maxOf(0, pos - 4000))
                if (m != null && kotlin.math.abs(m.range.first - pos) < 4000) rp = m.groupValues[1]
                pos = todo.indexOf(comentarioId, pos + 1)
            }
            if (rp != null) break
            var sig: String? = null
            recorrer(c) { k, v, _ -> if (k == "continuationItemRenderer" && v is JSONObject) sig = continuacion(v) ?: sig }
            actual = sig
        }
        val r = rp ?: return false
        val res = s.post("comment/create_comment_reply", JSONObject().put("createReplyParams", r).put("commentText", texto))
        if (s.caducada) marcarCaducada(ctx, perfil)
        return res != null && (res.optJSONArray("actions") != null || res.optJSONObject("actions") != null || res.toString().contains("createCommentReplyAction"))
    }

    /** Responde a un comentario: localiza su hilo en las páginas de comentarios y usa el parámetro de respuesta de ese hilo. */
    fun responder(ctx: Context, perfil: String, videoId: String, comentarioId: String, texto: String): Boolean {
        if (!vinculada(ctx, perfil) || texto.isBlank() || comentarioId.isBlank()) return false
        val s = Sesion(ctx, perfil)
        val r = s.post("next", JSONObject().put("videoId", videoId)) ?: return false
        var token: String? = null
        recorrer(r) { k, v, p ->
            if (token == null && k == "continuationCommand" && v is JSONObject && p.toString().contains("comment-item-section")) token = v.optString("token")
        }
        if (token == null) {
            recorrer(r) { k, v, _ -> if (token == null && k == "itemSectionRenderer" && v is JSONObject && v.optString("sectionIdentifier") == "comment-item-section") token = continuacion(v) }
        }
        var actual = token
        var params: String? = null
        var paginas = 0
        val rx = Regex("\"createReplyParams\":\"([^\"]+)\"")
        while (actual != null && params == null && paginas < 8) {
            paginas++
            val c = s.post("next", JSONObject().put("continuation", actual)) ?: return false
            recorrer(c) { k, v, _ ->
                if (params == null && v is JSONObject && (k == "commentThreadRenderer" || k == "commentThreadViewModel")) {
                    val txt = v.toString()
                    if (txt.contains(comentarioId)) params = rx.find(txt)?.groupValues?.get(1)
                }
            }
            if (params == null) {   // el parámetro puede venir en las mutaciones del marco, junto a la identidad del comentario
                val todo = c.toString()
                val pos = todo.indexOf(comentarioId)
                if (pos >= 0) params = rx.find(todo, maxOf(0, pos - 4000))?.takeIf { kotlin.math.abs(it.range.first - pos) < 4000 }?.groupValues?.get(1)
            }
            if (params != null) break
            var sig: String? = null
            recorrer(c) { k, v, _ -> if (k == "continuationItemRenderer" && v is JSONObject) sig = continuacion(v) ?: sig }
            actual = sig
        }
        val p = params ?: return false
        val res = s.post("comment/create_comment_reply", JSONObject().put("createReplyParams", p).put("commentText", texto))
        if (s.caducada) marcarCaducada(ctx, perfil)
        return res != null && (res.optJSONArray("actions") != null || res.toString().contains("createCommentReplyAction") || res.optJSONObject("actions") != null)
    }

    // ---------------------------------------------------------------- sincronización automática en segundo plano
    private fun idsPerfiles(ctx: Context): List<String> {
        val prefs = ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE)
        val listaStr = prefs.getString("lista", "[]") ?: "[]"
        val ids = mutableListOf("principal")
        try {
            val arr = JSONArray(listaStr)
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("id")?.let { ids.add(it) }
        } catch (_: Exception) {}
        return ids.distinct()
    }

    fun programar(ctx: Context) {
        if (true) return
        try { migrarSesionesPlanas(ctx) } catch (_: Throwable) {}
        TrabajoSync.programar(ctx)
        val r = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            "toque_sesion_google",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ToqueSesionWorker>(12, TimeUnit.HOURS).setConstraints(r).build()
        )
    }

    /** Toque periódico ligero (cada ~12 h) para refrescar cookies rotadas aunque no se abra la app. Silencioso. */
    fun toqueSesionFondo(ctx: Context) {
        for (pid in idsPerfiles(ctx)) {
            if (!vinculada(ctx, pid) || (caducada(ctx, pid) && !revalidarSiCaducada(ctx, pid))) continue
            try {
                val s = Sesion(ctx, pid)
                val j = s.post("browse", JSONObject().put("browseId", "FEwhat_to_watch"))
                if (s.caducada || (j != null && visitante(j))) marcarCaducada(ctx, pid)
            } catch (_: Throwable) {}
        }
    }

    fun sincronizarFondo(ctx: Context) {
        for (pid in idsPerfiles(ctx)) {
            if (!vinculada(ctx, pid) || (caducada(ctx, pid) && !revalidarSiCaducada(ctx, pid))) continue
            if (estaVinculando(pid) || estaSincronizando(pid)) continue
            try { vaciarCola(ctx, pid) } catch (_: Throwable) {}
            val p = prefs(ctx, pid)
            val ahora = System.currentTimeMillis()
            val u = ultimaSync(ctx, pid)
            val esParcial = p.getBoolean("sync_parcial", false)
            val canceladoManual = p.getBoolean("sync_cancelado_manual", false)
            val reanudarParcial = esParcial && (!canceladoManual || ahora - u > 10 * 60_000L)
            val tocaCompleta = ahora - p.getLong("ultima_completa", 0L) > 6 * 3600_000L
            if (reanudarParcial || ahora - u > 10 * 60_000L) {
                try {
                    val paginas = if (reanudarParcial || tocaCompleta) 10 else 1
                    importar(ctx, pid,
                        alSeguir = { canales -> fusionarCanalesSeguidos(ctx, pid, canales) },
                        alHistorial = { vids -> Almacen.mezclarHistorial(ctx, pid, vids) },
                        paginas = paginas,
                        mostrarNotificacion = reanudarParcial
                    )
                } catch (_: Throwable) {}
            }
        }
    }
}

class SyncCancelarReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == CuentaGoogle.ACCION_CANCELAR_SYNC) {
            val perfil = intent.getStringExtra("perfil") ?: return
            CuentaGoogle.cancelarSincronizacion(perfil)
        }
    }
}

class ToqueSesionWorker(val ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    override fun doWork(): Result {
        try { CuentaGoogle.toqueSesionFondo(ctx) } catch (_: Throwable) {}
        return Result.success()
    }
}
