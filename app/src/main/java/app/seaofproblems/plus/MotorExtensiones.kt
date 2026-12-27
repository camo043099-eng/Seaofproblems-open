/*
 * Motor aislado para extensiones ZIP de audio (Qobuz, Lossless FLAC) en SOP Open.
 * Adaptado de UMtify (https://github.com/UjjalMallik/UMtify, ExtensionRuntime.kt + prelude.js)
 * y Orpheon (https://github.com/kota-zo/Orpheon) bajo GPL-3.0.
 * Copyright © 2026 SOP / UMtify contributors
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Nota técnica: Qobuz.zip y Lossless FLAC.zip usan la API síncrona `myspoti.*` de Orpheon,
 * por lo que se ejecutan en Mozilla Rhino 1.8.1 en modo interpretado, con `ClassShutter { false }`,
 * límite de instrucciones y lista blanca estricta de hosts declarados en el manifiesto.
 */
package app.seaofproblems.plus

import android.content.Context
import android.util.Base64
import okhttp3.Headers.Companion.toHeaders
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.Callable
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.LambdaFunction
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.ZipInputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal data class EntradaCurada(
    val key: String,
    val id: String,
    val name: String,
    val version: String,
    val bundledAsset: String
)

internal data class PaqueteExtension(
    val id: String,
    val name: String,
    val version: String,
    val main: String,
    val script: String,
    val actions: Set<String>,
    val hosts: Set<String>,
    val defaults: Map<String, Any?>
)

data class EstadoExtension(
    val instalada: Boolean,
    val version: String = "",
    val activa: Boolean = false,
    val motivo: String = "No instalada"
)

object MotorExtensiones {
    private const val PREFS_STORAGE = "sop_ext_storage_"
    private const val MAX_JS_BYTES = 2 * 1024 * 1024
    private const val MAX_HTTP_BODY_BYTES = 2 * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val HOOK_TIMEOUT_MS = 14_000L

    private val MAP_KEYS = mapOf(
        FuentesInternas.ID_QOBUZ to "qobuz",
        FuentesInternas.ID_LOSSLESS to "lossless-flac"
    )

    private val paquetes = ConcurrentHashMap<String, PaqueteExtension>()
    private val runtimes = ConcurrentHashMap<String, InstanciaExtension>()
    private val estados = ConcurrentHashMap<String, EstadoExtension>()
    @Volatile private var preludeCache: String? = null
    @Volatile private var catalogoCache: Map<String, EntradaCurada>? = null

    private val running = ThreadLocal<InstanciaExtension>()

    private class LimitedContext(f: ContextFactory) : org.mozilla.javascript.Context(f)

    private val factory = object : ContextFactory() {
        override fun makeContext(): org.mozilla.javascript.Context = LimitedContext(this).apply {
            isInterpretedMode = true
            languageVersion = org.mozilla.javascript.Context.VERSION_ES6
            instructionObserverThreshold = 5_000
            setMaximumInterpreterStackDepth(800)
            setClassShutter { false }
        }

        override fun observeInstructionCount(cx: org.mozilla.javascript.Context, instructionCount: Int) {
            val inst = running.get() ?: return
            if (System.nanoTime() > inst.deadline || Thread.currentThread().isInterrupted) {
                throw TimeLimitError()
            }
        }
    }

    private class TimeLimitError : Error("time limit")

    fun estado(ctx: Context, fuenteId: String): EstadoExtension {
        estados[fuenteId]?.let { return it }
        val key = MAP_KEYS[fuenteId] ?: return EstadoExtension(false, motivo = "Extensión no registrada")
        val entrada = cargarCatalogo(ctx)[key]
            ?: return EstadoExtension(false, motivo = "No encontrada en curated-catalog.json")
        return EstadoExtension(
            instalada = true,
            version = entrada.version,
            activa = true,
            motivo = "Instalada · v${entrada.version} · lista para consultar"
        )
    }

    fun consultar(
        ctx: Context,
        fuenteId: String,
        titulo: String,
        artista: String,
        durSeg: Long
    ): Pair<FlujoVerificado?, String> {
        val key = MAP_KEYS[fuenteId] ?: return null to "$fuenteId: sin extensión asociada"
        val inst = try {
            obtenerRuntime(ctx, fuenteId, key)
        } catch (e: Throwable) {
            val msg = "No activa (${e.message ?: "error al cargar extensión"})"
            estados[fuenteId] = EstadoExtension(false, activa = false, motivo = msg)
            return null to msg
        }

        val artistaLimpio = artista.trim().removeSuffix(" - Topic").removeSuffix("VEVO").trim()
        val payload = JSONObject()
            .put("title", titulo)
            .put("artist", artistaLimpio)
            .put("durationMs", if (durSeg > 0L) durSeg * 1000L else 0L)
            .put("duration", if (durSeg > 0L) durSeg else 0L)
            .put("quality", "high")
            .put("budgetMs", HOOK_TIMEOUT_MS)
            .toString()

        return try {
            val raw = inst.callHook("audio-source", payload, HOOK_TIMEOUT_MS)
                ?: return null to "${inst.paquete.name}: sin resultado"
            val obj = runCatching { JSONObject(raw) }.getOrNull()
                ?: return null to "${inst.paquete.name}: respuesta inválida"
            val streamUrl = obj.optString("url").takeIf { it.startsWith("https://") }
                ?: run {
                    val reason = obj.optString("reason").ifBlank { obj.optString("error") }.ifBlank { "sin URL de audio" }
                    return null to "${inst.paquete.name}: $reason"
                }

            val candTitle = obj.optString("title")
            val candArtist = obj.optString("artist")
            val candDurMs = obj.optLong("durationMs", 0L).takeIf { it > 0L }
                ?: obj.optLong("duration", 0L).let { if (it in 1..2000) it * 1000L else it }.takeIf { it > 0L }
            val candDurSeg = candDurMs?.div(1000L)

            if (candTitle.isNotBlank() && candArtist.isNotBlank() && candDurSeg != null && durSeg > 0L) {
                if (!FuentesInternas.coincidePista(titulo, artista, durSeg, candTitle, candArtist, candDurSeg)) {
                    return null to "${inst.paquete.name}: candidato descartado por coincidencia estricta"
                }
            }

            val headers = mutableMapOf<String, String>()
            obj.optJSONObject("headers")?.let { h ->
                val it = h.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    headers[k] = h.optString(k)
                }
            }

            val codecDecl = obj.optString("codec").uppercase(Locale.ROOT)
            val mimeDecl = obj.optString("mimeType").lowercase(Locale.ROOT)
            val esFlacDeclarado = codecDecl.contains("FLAC") || mimeDecl.contains("flac")
            val bitsDecl = obj.optInt("bitDepth", 0).takeIf { it in 8..32 }
            val srDecl = obj.optInt("sampleRate", 0).takeIf { it > 0 }?.let { if (it < 1000) it * 1000 else it }
            val brDecl = obj.optInt("bitrate", 0).takeIf { it > 0 }?.let { if (it > 10_000) it / 1000 else it }
            val origenEtiqueta = obj.optString("source").ifBlank { inst.paquete.name }

            val verif = if (esFlacDeclarado) {
                VerificadorFlujo.probar(streamUrl, fuenteId, origenEtiqueta, durSeg, toleranciaSeg = 4L, cabecerasExtra = headers)
            } else null

            if (esFlacDeclarado && verif?.esFlacReal != true)
                return null to "FLAC sin cabecera y duración verificadas"
            val flujo = verif ?: FlujoVerificado(
                url = streamUrl,
                fuenteId = fuenteId,
                fuenteNombre = inst.paquete.name,
                mimeType = mimeDecl.ifBlank { if (esFlacDeclarado) "audio/flac" else "audio/mp4" },
                codec = codecDecl.ifBlank { if (esFlacDeclarado) "FLAC" else "AAC" },
                bitsPorMuestra = bitsDecl,
                frecuenciaHz = srDecl,
                canales = 2,
                duracionMs = candDurMs ?: if (durSeg > 0L) durSeg * 1000L else null,
                esLossless = false,
                esFlacReal = verif?.esFlacReal == true,
                resumen = buildString {
                    append(codecDecl.ifBlank { if (esFlacDeclarado) "FLAC" else "AAC" })
                    val spec = listOfNotNull(
                        bitsDecl?.let { "$it bits" },
                        srDecl?.let { AnalizadorFlacLab.formatearFrecuencia(it) },
                        brDecl?.let { "$it kbps" }
                    ).joinToString(" · ")
                    if (spec.isNotBlank()) append(" · $spec")
                    append(" · $origenEtiqueta")
                },
                bitrateKbps = brDecl
            )
            estados[fuenteId] = EstadoExtension(
                instalada = true,
                version = inst.paquete.version,
                activa = true,
                motivo = "Activa · v${inst.paquete.version} · devolviendo audio"
            )
            flujo to "OK"
        } catch (e: Throwable) {
            val motivo = "${inst.paquete.name}: ${e.message ?: "error de ejecución"}"
            estados[fuenteId] = EstadoExtension(
                instalada = true,
                version = inst.paquete.version,
                activa = true,
                motivo = "Activa · último fallo: ${e.message?.take(60) ?: "sin respuesta"}"
            )
            null to motivo
        }
    }

    private fun obtenerRuntime(ctx: Context, fuenteId: String, key: String): InstanciaExtension {
        runtimes[fuenteId]?.let { return it }
        synchronized(this) {
            runtimes[fuenteId]?.let { return it }
            val entrada = cargarCatalogo(ctx)[key]
                ?: throw IllegalStateException("No existe '$key' en curated-catalog.json")
            val paquete = paquetes.getOrPut(fuenteId) { leerPaquete(ctx, entrada) }
            val prelude = preludeCache ?: ctx.assets.open("extensions/prelude.js").bufferedReader().use { it.readText() }
                .also { preludeCache = it }
            val inst = InstanciaExtension(ctx.applicationContext, paquete, prelude)
            inst.start()
            runtimes[fuenteId] = inst
            estados[fuenteId] = EstadoExtension(true, paquete.version, true, "Activa · v${paquete.version}")
            return inst
        }
    }

    private fun cargarCatalogo(ctx: Context): Map<String, EntradaCurada> {
        catalogoCache?.let { return it }
        return synchronized(this) {
            catalogoCache?.let { return it }
            val txt = ctx.assets.open("extensions/curated-catalog.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(txt).optJSONArray("entries") ?: JSONArray()
            val mapa = LinkedHashMap<String, EntradaCurada>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val key = o.optString("key")
                val asset = o.optString("bundledAsset")
                if (key.isBlank() || asset.isBlank()) continue
                mapa[key] = EntradaCurada(
                    key = key,
                    id = o.optString("id"),
                    name = o.optString("name"),
                    version = o.optString("version"),
                    bundledAsset = asset
                )
            }
            catalogoCache = mapa
            mapa
        }
    }

    private fun leerPaquete(ctx: Context, entrada: EntradaCurada): PaqueteExtension {
        var manifestBytes: ByteArray? = null
        val archivos = HashMap<String, ByteArray>()
        ctx.assets.open("extensions/${entrada.bundledAsset}").use { raw ->
            ZipInputStream(raw).use { zip ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val e = zip.nextEntry ?: break
                    val nombre = e.name
                    if (nombre.isBlank() || nombre.contains("..") || nombre.contains("\\")) continue
                    val out = ByteArrayOutputStream()
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= 4 * 1024 * 1024) { "ZIP excede 4 MiB" }
                        out.write(buf, 0, n)
                    }
                    if (nombre == "manifest.json") {
                        require(out.size() <= MAX_MANIFEST_BYTES) { "manifest.json demasiado grande" }
                        manifestBytes = out.toByteArray()
                    } else if (nombre.endsWith(".js")) {
                        require(out.size() <= MAX_JS_BYTES) { "script demasiado grande" }
                        archivos[nombre] = out.toByteArray()
                    }
                }
            }
        }
        val m = JSONObject(String(requireNotNull(manifestBytes) { "Sin manifest.json" }, Charsets.UTF_8))
        val main = m.getString("main")
        val scriptBytes = requireNotNull(archivos[main]) { "No se encontró $main" }
        val acciones = HashSet<String>()
        val hosts = HashSet<String>()
        val acts = m.optJSONArray("actions") ?: JSONArray()
        for (i in 0 until acts.length()) {
            val a = acts.optJSONObject(i) ?: continue
            val nom = a.optString("name")
            if (nom.isNotBlank()) acciones += nom
            if (nom == "network") {
                val hs = a.optJSONArray("hosts") ?: JSONArray()
                for (j in 0 until hs.length()) {
                    hs.optString(j).lowercase(Locale.ROOT).takeIf { it.isNotBlank() }?.let { hosts += it }
                }
            }
        }
        val defaults = HashMap<String, Any?>()
        val sets = m.optJSONArray("settings") ?: JSONArray()
        for (i in 0 until sets.length()) {
            val s = sets.optJSONObject(i) ?: continue
            val k = s.optString("key")
            if (k.isNotBlank() && s.has("default")) defaults[k] = s.opt("default")
        }
        return PaqueteExtension(
            id = m.getString("id"),
            name = m.optString("name", entrada.name),
            version = m.optString("version", entrada.version),
            main = main,
            script = String(scriptBytes, Charsets.UTF_8),
            actions = acciones,
            hosts = hosts,
            defaults = defaults
        )
    }

    internal fun hostPermitido(patrones: Set<String>, host: String): Boolean {
        val h = host.lowercase(Locale.ROOT)
        return patrones.any { p ->
            when {
                p == "*" -> true
                p.startsWith("*.") -> {
                    val suf = p.removePrefix("*.")
                    h == suf || h.endsWith(".$suf")
                }
                else -> h == p
            }
        }
    }

    private class InstanciaExtension(
        private val ctx: Context,
        val paquete: PaqueteExtension,
        private val prelude: String
    ) {
        private val prefs = ctx.getSharedPreferences(PREFS_STORAGE + paquete.id.replace(Regex("[^a-zA-Z0-9._-]"), "_"), Context.MODE_PRIVATE)
        private val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "sop-ext-${paquete.id}").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }
        private var scope: ScriptableObject? = null
        @Volatile var deadline: Long = Long.MAX_VALUE

        fun start() {
            val task = executor.submit<Unit> {
                running.set(this)
                deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(12_000L)
                val cx = factory.enterContext()
                try {
                    val s = cx.initSafeStandardObjects(null, false)
                    ScriptableObject.putProperty(s, "__host", crearHostObj(cx, s))
                    cx.compileString(prelude, "prelude.js", 1, null).exec(cx, s)
                    cx.compileString(paquete.script, paquete.main, 1, null).exec(cx, s)
                    scope = s
                } finally {
                    deadline = Long.MAX_VALUE
                    org.mozilla.javascript.Context.exit()
                }
            }
            task.get(15_000L, TimeUnit.MILLISECONDS)
        }

        fun callHook(hookName: String, inputJson: String, timeoutMs: Long): String? {
            val task = executor.submit<String?> {
                running.set(this)
                deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                val cx = factory.enterContext()
                try {
                    val s = scope ?: throw IllegalStateException("Extensión no iniciada")
                    val fn = ScriptableObject.getProperty(s, "__dispatch") as Callable
                    val out = fn.call(cx, s, s, arrayOf("hook", hookName, inputJson))
                    if (out == null || out is Undefined) null else org.mozilla.javascript.Context.toString(out)
                } finally {
                    deadline = Long.MAX_VALUE
                    org.mozilla.javascript.Context.exit()
                }
            }
            return try {
                task.get(timeoutMs + 1_000L, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                task.cancel(true)
                throw IllegalStateException("tiempo agotado")
            }
        }

        private fun crearHostObj(cx: org.mozilla.javascript.Context, s: Scriptable): ScriptableObject {
            val obj = cx.newObject(s) as ScriptableObject
            fun fn(name: String, body: (Array<out Any?>) -> Any?) {
                val f = LambdaFunction(s, name, 0) { _, _, _, args ->
                    body(args) ?: Undefined.instance
                }
                ScriptableObject.putProperty(obj, name, f)
            }
            fun str(args: Array<out Any?>, i: Int) = if (i < args.size && args[i] != null && args[i] !is Undefined) {
                org.mozilla.javascript.Context.toString(args[i])
            } else ""

            fn("locale") { Locale.getDefault().toLanguageTag() }
            fn("info") {
                JSONObject()
                    .put("id", paquete.id)
                    .put("name", paquete.name)
                    .put("version", paquete.version)
                    .put("attest", false)
                    .toString()
            }
            fn("mayProvide") { true }
            fn("mayListen") { false }
            fn("http") { args -> ejecutarHttpJson(str(args, 0)) }
            fn("httpAll") { args ->
                val list = runCatching { JSONArray(str(args, 0)) }.getOrElse { JSONArray() }
                val out = JSONArray()
                val n = minOf(list.length(), 4)
                for (i in 0 until n) {
                    val item = list.optJSONObject(i)
                    if (item == null) {
                        out.put(JSONObject().put("error", "petición inválida"))
                    } else {
                        out.put(runCatching { JSONObject(ejecutarHttpJson(item.toString())) }
                            .getOrElse { JSONObject().put("error", it.message ?: "error") })
                    }
                }
                out.toString()
            }
            fn("storageGet") { args -> prefs.getString(str(args, 0), null) }
            fn("storageSet") { args ->
                val k = str(args, 0)
                val v = str(args, 1)
                if (k.isNotBlank() && v.length <= 512 * 1024) prefs.edit().putString(k, v).apply()
                null
            }
            fn("storageRemove") { args -> prefs.edit().remove(str(args, 0)).apply(); null }
            fn("setting") { args ->
                val k = str(args, 0)
                val v = paquete.defaults[k]
                if (v == null) null else JSONObject.wrap(v)?.let {
                    if (it is String) JSONObject.quote(it) else it.toString()
                }
            }
            fn("nowPlaying") { "null" }
            fn("control") { false }
            fn("notify") { null }
            fn("timeLeft") {
                val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (deadline == Long.MAX_VALUE) -1 else left.coerceAtLeast(0L)
            }
            fn("sourceRace") { "null" }
            fn("authOpen") { false }
            fn("attestEnroll") { "null" }
            fn("attestPublicKey") { "null" }
            fn("attestSign") { "" }
            fn("attestReset") { null }
            fn("whenOnline") { null }
            fn("refresh") { null }
            fn("pagePost") { null }
            fn("log") { null }
            fn("util") { args -> ejecutarUtil(str(args, 0), str(args, 1)) }
            return obj
        }

        private fun ejecutarHttpJson(raw: String): String {
            return try {
                val reqObj = JSONObject(raw)
                val urlStr = reqObj.getString("url")
                val uri = URI(urlStr)
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                val host = uri.host?.lowercase(Locale.ROOT)
                if (scheme != "https" || host.isNullOrBlank()) {
                    return JSONObject().put("status", 0).put("body", "Solo HTTPS permitido").put("headers", JSONObject()).toString()
                }
                if (!hostPermitido(paquete.hosts, host)) {
                    return JSONObject().put("status", 403).put("body", "Host no declarado en manifest: $host").put("headers", JSONObject()).toString()
                }
                val method = reqObj.optString("method", "GET").uppercase(Locale.ROOT)
                val headersMap = LinkedHashMap<String, String>()
                reqObj.optJSONObject("headers")?.let { h ->
                    val keys = h.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        headersMap[k] = h.optString(k)
                    }
                }
                val timeoutMs = reqObj.optInt("timeout", 6_000).coerceIn(300, 12_000)
                val bodyStr = if (reqObj.has("body") && !reqObj.isNull("body")) reqObj.optString("body") else null
                val body = when (method) {
                    "POST", "PUT", "PATCH" -> (bodyStr ?: "").toRequestBody(
                        (headersMap.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value ?: "application/json")
                            .toMediaTypeOrNull()
                    )
                    else -> null
                }
                val client = VerificadorFlujo.httpSeguro.newBuilder()
                    .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .callTimeout(timeoutMs.toLong() + 1_000L, TimeUnit.MILLISECONDS)
                    .build()
                val req = Request.Builder()
                    .url(urlStr)
                    .headers(headersMap.toHeaders())
                    .method(method, body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    val bytes = resp.body?.source()?.let { src ->
                        src.request(MAX_HTTP_BODY_BYTES.toLong())
                        src.buffer.readByteArray(minOf(src.buffer.size, MAX_HTTP_BODY_BYTES.toLong()))
                    } ?: ByteArray(0)
                    val outHeaders = JSONObject()
                    for (name in resp.headers.names()) {
                        outHeaders.put(name.lowercase(Locale.ROOT), resp.headers[name].orEmpty())
                    }
                    JSONObject()
                        .put("status", resp.code)
                        .put("body", String(bytes, Charsets.UTF_8))
                        .put("headers", outHeaders)
                        .toString()
                }
            } catch (e: Throwable) {
                JSONObject()
                    .put("status", 0)
                    .put("body", e.message ?: "error de red")
                    .put("headers", JSONObject())
                    .toString()
            }
        }

        private fun ejecutarUtil(op: String, input: String): String = when (op) {
            "sleep" -> {
                val ms = input.toLongOrNull()?.coerceIn(0L, 2_000L) ?: 0L
                if (ms > 0L) Thread.sleep(ms)
                ""
            }
            "base64Encode" -> Base64.encodeToString(input.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            "base64Decode" -> String(Base64.decode(input, Base64.DEFAULT), Charsets.UTF_8)
            "md5" -> hex(MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8)))
            "sha1" -> hex(MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8)))
            "sha256" -> hex(MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8)))
            "hmacSha256" -> {
                val key = input.substringBefore('\u0000')
                val text = input.substringAfter('\u0000')
                val mac = Mac.getInstance("HmacSHA256").apply {
                    init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
                }
                hex(mac.doFinal(text.toByteArray(Charsets.UTF_8)))
            }
            else -> throw ScriptRuntime.constructError("Error", "unknown util $op")
        }

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    }
}
