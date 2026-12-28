package app.seaofproblems

import android.annotation.SuppressLint
import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/**
 * Pieza 2: ejecutor oculto de la VM de BotGuard en WebView.
 *
 * - Sin interfaz visible: WebView creado con applicationContext, nunca añadido a una ventana.
 * - Ciclo de vida mínimo para cajas RK3518 de 128 MB: se crea solo al generar token, bloquea
 *   imágenes de red, desactiva DOM storage persistente y se destruye inmediatamente al terminar.
 * - Mide memoria Java y nativa antes, durante y después de destruir el WebView.
 */
object BotGuardWebView {

    private const val TAG = "PoTokenBG"
    private const val TIMEOUT_MS = 15_000L

    data class MedicionMemoria(
        val antesHeapKb: Long,
        val picoHeapKb: Long,
        val despuesHeapKb: Long,
        val antesNativoKb: Long,
        val picoNativoKb: Long,
        val despuesNativoKb: Long,
        val duracionMs: Long
    )

    data class Resultado(
        val visitorPoToken: String,
        val videoPoToken: String,
        val medicion: MedicionMemoria
    )

    @Volatile
    var ultimaMedicion: MedicionMemoria? = null
        private set

    private fun heapUsadoKb(): Long {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / 1024L
    }

    private fun nativoKb(): Long = Debug.getNativeHeapAllocatedSize() / 1024L

    /**
     * Ejecuta la VM de BotGuard en un WebView oculto:
     * 1) Carga el intérprete [interpreterUrl] y toma el snapshot del [program] con [globalName].
     * 2) Invoca [intercambiarPorIntegridad] en segundo plano para obtener el `integrityToken` (GenerateIT).
     * 3) Acuña dentro de la misma VM los poTokens para [visitorData] y [videoId].
     * 4) Destruye el WebView y registra la medición de memoria.
     */
    fun ejecutar(
        context: Context,
        interpreterUrl: String,
        program: String,
        globalName: String,
        visitorData: String,
        videoId: String?,
        userAgentOverride: String? = null,
        intercambiarPorIntegridad: (botguardResponse: String) -> String
    ): Resultado {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "BotGuardWebView no debe bloquear el hilo principal"
        }

        val inicioMs = System.currentTimeMillis()
        val antesHeap = heapUsadoKb()
        val antesNativo = nativoKb()
        var picoHeap = antesHeap
        var picoNativo = antesNativo

        val snapshotLatch = CountDownLatch(1)
        val mintLatch = CountDownLatch(1)
        val snapshotRef = AtomicReference<String?>(null)
        val errorRef = AtomicReference<String?>(null)
        val visitorPotRef = AtomicReference<String?>(null)
        val videoPotRef = AtomicReference<String?>(null)
        val webViewRef = AtomicReference<WebView?>(null)

        val mainHandler = Handler(Looper.getMainLooper())
        val puente = object {
            @JavascriptInterface
            fun onSnapshot(resp: String?) {
                if (resp.isNullOrBlank()) {
                    errorRef.compareAndSet(null, "BotGuard devolvió snapshot vacío")
                } else {
                    snapshotRef.set(resp)
                }
                snapshotLatch.countDown()
            }

            @JavascriptInterface
            fun onMinted(visitorPot: String?, videoPot: String?) {
                visitorPotRef.set(visitorPot)
                videoPotRef.set(videoPot)
                mintLatch.countDown()
            }

            @JavascriptInterface
            fun onError(msg: String?) {
                Log.w(TAG, "BotGuardWebView onError: $msg")
                errorRef.compareAndSet(null, msg?.ifBlank { "Error JS en BotGuard" } ?: "Error JS en BotGuard")
                snapshotLatch.countDown()
                mintLatch.countDown()
            }
        }

        val html = construirHtml(interpreterUrl, program, globalName)

        try {
            mainHandler.post {
                try {
                    val wv = crearWebViewOculto(context.applicationContext, puente, errorRef, snapshotLatch, userAgentOverride)
                    webViewRef.set(wv)
                    wv.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
                } catch (t: Throwable) {
                    errorRef.compareAndSet(null, "WebView no disponible: ${t.message ?: t.javaClass.simpleName}")
                    snapshotLatch.countDown()
                }
            }

            if (!snapshotLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw IllegalStateException("Tiempo agotado esperando snapshot de BotGuard (${TIMEOUT_MS}ms)")
            }
            errorRef.get()?.let { throw IllegalStateException(it) }

            picoHeap = maxOf(picoHeap, heapUsadoKb())
            picoNativo = maxOf(picoNativo, nativoKb())

            val bgResponse = snapshotRef.get()
                ?: throw IllegalStateException("BotGuard no produjo respuesta de snapshot")

            // Paso GenerateIT en hilo de red (no bloquea el WebView ni el hilo principal)
            val integrityToken = intercambiarPorIntegridad(bgResponse)
            if (integrityToken.isBlank()) {
                throw IllegalStateException("GenerateIT devolvió integrityToken vacío")
            }

            // Acuñar poToken de visitante y de video dentro de la misma VM
            val itJson = JSONObject.quote(integrityToken)
            val visJson = JSONObject.quote(visitorData)
            val vidJson = JSONObject.quote(videoId ?: "")
            mainHandler.post {
                val wv = webViewRef.get()
                if (wv == null) {
                    errorRef.compareAndSet(null, "WebView se cerró antes de acuñar poToken")
                    mintLatch.countDown()
                } else {
                    wv.evaluateJavascript("window.__sopMint($itJson, $visJson, $vidJson);", null)
                }
            }

            if (!mintLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw IllegalStateException("Tiempo agotado acuñando poToken en BotGuard (${TIMEOUT_MS}ms)")
            }
            errorRef.get()?.let { throw IllegalStateException(it) }

            picoHeap = maxOf(picoHeap, heapUsadoKb())
            picoNativo = maxOf(picoNativo, nativoKb())

            val visPot = visitorPotRef.get().orEmpty()
            val vidPot = videoPotRef.get().orEmpty().ifEmpty { visPot }
            if (visPot.isBlank()) {
                throw IllegalStateException("BotGuard acuñó un poToken de visitante vacío")
            }

            val despuesHeap = heapUsadoKb()
            val despuesNativo = nativoKb()
            val med = MedicionMemoria(
                antesHeapKb = antesHeap,
                picoHeapKb = picoHeap,
                despuesHeapKb = despuesHeap,
                antesNativoKb = antesNativo,
                picoNativoKb = picoNativo,
                despuesNativoKb = despuesNativo,
                duracionMs = System.currentTimeMillis() - inicioMs
            )
            ultimaMedicion = med
            Log.w(
                TAG,
                "BotGuard OK en ${med.duracionMs}ms · heapKB=${med.antesHeapKb}->${med.picoHeapKb}->${med.despuesHeapKb} · nativoKB=${med.antesNativoKb}->${med.picoNativoKb}->${med.despuesNativoKb}"
            )
            return Resultado(visitorPoToken = visPot, videoPoToken = vidPot, medicion = med)
        } finally {
            val liberarLatch = CountDownLatch(1)
            mainHandler.post {
                try {
                    webViewRef.getAndSet(null)?.let { wv ->
                        wv.stopLoading()
                        wv.removeJavascriptInterface("SopBotGuard")
                        wv.loadUrl("about:blank")
                        wv.clearHistory()
                        wv.removeAllViews()
                        wv.destroy()
                    }
                } catch (_: Throwable) {
                } finally {
                    liberarLatch.countDown()
                }
            }
            try {
                liberarLatch.await(1500L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            }
            val despuesHeap = heapUsadoKb()
            val despuesNativo = nativoKb()
            if (ultimaMedicion == null) {
                ultimaMedicion = MedicionMemoria(
                    antesHeapKb = antesHeap,
                    picoHeapKb = picoHeap,
                    despuesHeapKb = despuesHeap,
                    antesNativoKb = antesNativo,
                    picoNativoKb = picoNativo,
                    despuesNativoKb = despuesNativo,
                    duracionMs = System.currentTimeMillis() - inicioMs
                )
            }
        }
    }

    /** Ejecuta el desafío de reproducción (`ENGAGEMENT_TYPE_PLAYBACK`) y devuelve la respuesta `r1a`. */
    fun atestarReproduccion(
        context: Context,
        interpreterUrl: String,
        program: String,
        globalName: String,
        atrChallenge: String
    ): String {
        check(Looper.myLooper() != Looper.getMainLooper())
        val latch = CountDownLatch(1)
        val resRef = AtomicReference<String?>(null)
        val errRef = AtomicReference<String?>(null)
        val wvRef = AtomicReference<WebView?>(null)
        val mainHandler = Handler(Looper.getMainLooper())

        val puente = object {
            @JavascriptInterface
            fun onSnapshot(resp: String?) {
                resRef.set(resp)
                latch.countDown()
            }

            @JavascriptInterface
            fun onError(msg: String?) {
                errRef.compareAndSet(null, msg ?: "Error JS en atestación")
                latch.countDown()
            }
        }
        val urlSegura = if (interpreterUrl.startsWith("//")) "https:$interpreterUrl" else interpreterUrl
        val progJson = JSONObject.quote(program)
        val globJson = JSONObject.quote(globalName)
        val atrJson = JSONObject.quote(atrChallenge)
        val html = """
            <!DOCTYPE html><html><head><meta charset="utf-8"></head><body>
            <script src="$urlSegura" onerror="SopBgAtt.onError('script')"></script>
            <script>
            (function(){
              try{
                var vm=window[$globJson];
                if(!vm||typeof vm.a!=='function'){SopBgAtt.onError('vm');return;}
                vm.a($progJson,function(fn){
                  if(typeof fn!=='function'){SopBgAtt.onError('fn');return;}
                  fn(function(resp){SopBgAtt.onSnapshot(resp||'');},[{atr_challenge:$atrJson}]);
                },true,undefined,function(){},[[],[]]);
              }catch(e){SopBgAtt.onError('ex');}
            })();
            </script></body></html>
        """.trimIndent()

        try {
            mainHandler.post {
                try {
                    val wv = WebView(context.applicationContext)
                    wv.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = false
                        loadsImagesAutomatically = false
                        blockNetworkImage = true
                        cacheMode = WebSettings.LOAD_DEFAULT
                        userAgentString = PoTokenPropio.userAgentUnificado()
                    }
                    wv.addJavascriptInterface(puente, "SopBgAtt")
                    wvRef.set(wv)
                    wv.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
                } catch (_: Throwable) {
                    latch.countDown()
                }
            }
            latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return resRef.get().orEmpty()
        } finally {
            val done = CountDownLatch(1)
            mainHandler.post {
                try {
                    wvRef.getAndSet(null)?.let { wv ->
                        wv.stopLoading()
                        wv.removeJavascriptInterface("SopBgAtt")
                        wv.loadUrl("about:blank")
                        wv.clearHistory()
                        wv.removeAllViews()
                        wv.destroy()
                    }
                } catch (_: Throwable) {
                } finally {
                    done.countDown()
                }
            }
            try { done.await(1500L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        }
    }

    /**
     * Acuñador reutilizable en WebView oculto (solo activo con `-PensayoMweb=true`):
     * se prepara en segundo plano al arrancar, guarda la función `minter` viva en memoria
     * y si es rechazado se descarta entero (WebView destruido y estado limpio).
     */
    object AcunadorBotGuard {
        private val cerrojoUso = Any()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var webView: WebView? = null
        @Volatile private var visitorDataGuardado: String? = null
        @Volatile private var expiraEnMs: Long = 0L
        @Volatile private var listo: Boolean = false
        private val mintLatchRef = AtomicReference<CountDownLatch?>(null)
        private val visPotRef = AtomicReference<String?>(null)
        private val vidPotRef = AtomicReference<String?>(null)
        private val errRef = AtomicReference<String?>(null)

        fun estaListo(ahoraMs: Long = System.currentTimeMillis()): Boolean =
            listo && webView != null && !visitorDataGuardado.isNullOrBlank() && ahoraMs < (expiraEnMs - PoTokenGestor.MARGEN_EXPIRACION_MS)

        fun visitorDataActual(): String? = visitorDataGuardado.takeIf { estaListo() }

        fun preparar(
            context: Context,
            interpreterUrl: String,
            program: String,
            globalName: String,
            visitorData: String,
            userAgent: String,
            intercambiarPorIntegridad: (botguardResponse: String) -> Pair<String, Long>
        ): Boolean = synchronized(cerrojoUso) {
            check(Looper.myLooper() != Looper.getMainLooper()) {
                "AcunadorBotGuard.preparar no debe ejecutarse en el hilo principal"
            }
            descartarInterno()
            val snapshotLatch = CountDownLatch(1)
            val initLatch = CountDownLatch(1)
            val snapshotRef = AtomicReference<String?>(null)
            val initErrRef = AtomicReference<String?>(null)
            val puente = object {
                @JavascriptInterface
                fun onSnapshot(resp: String?) {
                    if (resp.isNullOrBlank()) initErrRef.compareAndSet(null, "BotGuard devolvió snapshot vacío")
                    else snapshotRef.set(resp)
                    snapshotLatch.countDown()
                }
                @JavascriptInterface
                fun onInitOk() { initLatch.countDown() }
                @JavascriptInterface
                fun onMinted(visitorPot: String?, videoPot: String?) {
                    visPotRef.set(visitorPot)
                    vidPotRef.set(videoPot)
                    mintLatchRef.get()?.countDown()
                }
                @JavascriptInterface
                fun onError(msg: String?) {
                    val m = msg?.ifBlank { "Error JS en BotGuard" } ?: "Error JS en BotGuard"
                    initErrRef.compareAndSet(null, m)
                    errRef.compareAndSet(null, m)
                    snapshotLatch.countDown()
                    initLatch.countDown()
                    mintLatchRef.get()?.countDown()
                }
            }
            val html = construirHtml(interpreterUrl, program, globalName)
            return try {
                mainHandler.post {
                    try {
                        val wv = crearWebViewOculto(context.applicationContext, puente, initErrRef, snapshotLatch, userAgent)
                        // El intérprete se carga sin compartir las cookies del navegador.
                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse {
                                val url = request.url
                                val host = url.host.orEmpty()
                                if (url.scheme == "https" && (host == "www.google.com" || host == "www.youtube.com" ||
                                        host.endsWith(".gstatic.com")) && request.method == "GET") {
                                    try {
                                        val req = okhttp3.Request.Builder().url(url.toString()).header("User-Agent", userAgent).build()
                                        app.seaofproblems.data.Http.cliente.newCall(req).execute().use { r ->
                                            if (r.isSuccessful) return android.webkit.WebResourceResponse(
                                                "application/javascript", "UTF-8", r.peekBody(2097152).byteStream())
                                        }
                                    } catch (_: Exception) { }
                                }
                                return android.webkit.WebResourceResponse("text/plain", "UTF-8", null)
                            }
                        }
                        webView = wv
                        wv.loadDataWithBaseURL("https://sop.invalid", html, "text/html", "UTF-8", null)
                    } catch (t: Throwable) {
                        initErrRef.compareAndSet(null, "WebView no disponible: ${t.message ?: t.javaClass.simpleName}")
                        snapshotLatch.countDown()
                    }
                }
                if (!snapshotLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    throw IllegalStateException("Tiempo agotado esperando snapshot de acuñador")
                }
                initErrRef.get()?.let { throw IllegalStateException(it) }
                val bgResponse = snapshotRef.get() ?: throw IllegalStateException("Snapshot vacío")
                val (integrityToken, ttlSeg) = intercambiarPorIntegridad(bgResponse)
                if (integrityToken.isBlank()) throw IllegalStateException("GenerateIT vacío")
                val itJson = JSONObject.quote(integrityToken)
                mainHandler.post {
                    val wv = webView
                    if (wv == null) {
                        initErrRef.compareAndSet(null, "Acuñador cerrado")
                        initLatch.countDown()
                    } else {
                        wv.evaluateJavascript("window.__sopInitMinter($itJson);", null)
                    }
                }
                if (!initLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    throw IllegalStateException("Tiempo agotado preparando acuñador")
                }
                initErrRef.get()?.let { throw IllegalStateException(it) }
                visitorDataGuardado = visitorData
                expiraEnMs = System.currentTimeMillis() + (ttlSeg.coerceAtLeast(120L) * 1000L)
                listo = true
                true
            } catch (t: Throwable) {
                Log.w(TAG, "AcunadorBotGuard.preparar falló: ${t.message}")
                descartarInterno()
                false
            }
        }

        fun acunar(videoId: String): Pair<String, String>? = synchronized(cerrojoUso) {
            if (!estaListo()) return null
            val wv = webView ?: return null
            val vis = visitorDataGuardado ?: return null
            val latch = CountDownLatch(1)
            visPotRef.set(null)
            vidPotRef.set(null)
            errRef.set(null)
            mintLatchRef.set(latch)
            val visJson = JSONObject.quote(vis)
            val vidJson = JSONObject.quote(videoId)
            return try {
                mainHandler.post {
                    try {
                        wv.evaluateJavascript("window.__sopMintSaved($visJson, $vidJson);", null)
                    } catch (t: Throwable) {
                        errRef.compareAndSet(null, t.message ?: "Error al evaluar acuñador")
                        latch.countDown()
                    }
                }
                if (!latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) return null
                if (errRef.get() != null) return null
                val vp = visPotRef.get().orEmpty()
                val dp = vidPotRef.get().orEmpty().ifEmpty { vp }
                if (vp.isBlank()) null else (vp to dp)
            } catch (_: Throwable) {
                null
            } finally {
                mintLatchRef.set(null)
            }
        }

        fun descartar() = synchronized(cerrojoUso) { descartarInterno() }

        private fun descartarInterno() {
            listo = false
            visitorDataGuardado = null
            expiraEnMs = 0L
            mintLatchRef.getAndSet(null)?.countDown()
            val wvViejo = webView
            webView = null
            if (wvViejo == null) return
            val liberar = CountDownLatch(1)
            mainHandler.post {
                try {
                    wvViejo.stopLoading()
                    wvViejo.removeJavascriptInterface("SopBotGuard")
                    wvViejo.loadUrl("about:blank")
                    wvViejo.clearHistory()
                    wvViejo.removeAllViews()
                    wvViejo.destroy()
                } catch (_: Throwable) {
                } finally {
                    liberar.countDown()
                }
            }
            try { liberar.await(1500L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun crearWebViewOculto(
        appContext: Context,
        puente: Any,
        errorRef: AtomicReference<String?>,
        snapshotLatch: CountDownLatch,
        userAgentOverride: String? = null
    ): WebView {
        val wv = WebView(appContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            loadsImagesAutomatically = false
            blockNetworkImage = true
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = userAgentOverride?.takeIf { it.isNotBlank() } ?: PoTokenPropio.USER_AGENT_WEB
        }
        wv.addJavascriptInterface(puente, "SopBotGuard")
        wv.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    errorRef.compareAndSet(null, "Error cargando entorno BotGuard (${error?.errorCode})")
                    snapshotLatch.countDown()
                }
            }
        }
        return wv
    }

    private fun construirHtml(interpreterUrl: String, program: String, globalName: String): String {
        val urlSegura = if (interpreterUrl.startsWith("//")) "https:$interpreterUrl" else interpreterUrl
        val progJson = JSONObject.quote(program)
        val globJson = JSONObject.quote(globalName)
        return """
            <!DOCTYPE html>
            <html>
            <head><meta charset="utf-8"></head>
            <body>
            <script src="$urlSegura" onerror="SopBotGuard.onError('No se pudo cargar el script BotGuard')"></script>
            <script>
            (function() {
              var webPoSignalOutput = [];
              var program = $progJson;
              var globalName = $globJson;

              function b64ToU8(b64) {
                var norm = b64.replace(/-/g, '+').replace(/_/g, '/');
                while (norm.length % 4 !== 0) norm += '=';
                var bin = atob(norm);
                var arr = new Uint8Array(bin.length);
                for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                return arr;
              }

              function u8ToB64Url(u8) {
                var bin = '';
                for (var i = 0; i < u8.length; i++) bin += String.fromCharCode(u8[i]);
                return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
              }

              function utf8ToU8(str) {
                return new TextEncoder().encode(str);
              }

              window.__sopInitMinter = async function(integrityTokenB64) {
                try {
                  var getMinter = webPoSignalOutput[0];
                  if (typeof getMinter !== 'function') {
                    SopBotGuard.onError('BotGuard no entregó función minter (len=' + webPoSignalOutput.length + ')');
                    return;
                  }
                  var minter = await getMinter(b64ToU8(integrityTokenB64));
                  if (typeof minter !== 'function') {
                    SopBotGuard.onError('BotGuard no inicializó minter');
                    return;
                  }
                  window.__sopMinter = minter;
                  if (SopBotGuard.onInitOk) SopBotGuard.onInitOk();
                } catch (e) {
                  SopBotGuard.onError('Fallo al inicializar minter: ' + (e && e.message ? e.message : e));
                }
              };

              window.__sopMintSaved = async function(visitorData, videoId) {
                try {
                  var minter = window.__sopMinter;
                  if (typeof minter !== 'function') {
                    SopBotGuard.onError('Minter guardado no disponible');
                    return;
                  }
                  var visBytes = await minter(utf8ToU8(visitorData));
                  var visPot = u8ToB64Url(visBytes);
                  var vidPot = visPot;
                  if (videoId && videoId.length > 0) {
                    var vidBytes = await minter(utf8ToU8(videoId));
                    vidPot = u8ToB64Url(vidBytes);
                  }
                  SopBotGuard.onMinted(visPot, vidPot);
                } catch (e) {
                  SopBotGuard.onError('Fallo al acuñar desde minter guardado: ' + (e && e.message ? e.message : e));
                }
              };

              window.__sopMint = async function(integrityTokenB64, visitorData, videoId) {
                try {
                  var getMinter = webPoSignalOutput[0];
                  if (typeof getMinter !== 'function') {
                    var infoOut = 'len=' + webPoSignalOutput.length;
                    SopBotGuard.onError('BotGuard no entregó función minter (' + infoOut + ')');
                    return;
                  }
                  var minter = await getMinter(b64ToU8(integrityTokenB64));
                  if (typeof minter !== 'function') {
                    SopBotGuard.onError('BotGuard no inicializó minter');
                    return;
                  }
                  window.__sopMinter = minter;
                  var visBytes = await minter(utf8ToU8(visitorData));
                  var visPot = u8ToB64Url(visBytes);
                  var vidPot = visPot;
                  if (videoId && videoId.length > 0) {
                    var vidBytes = await minter(utf8ToU8(videoId));
                    vidPot = u8ToB64Url(vidBytes);
                  }
                  SopBotGuard.onMinted(visPot, vidPot);
                } catch (e) {
                  SopBotGuard.onError('Fallo al acuñar poToken: ' + (e && e.message ? e.message : e));
                }
              };

              try {
                var vm = window[globalName];
                if (!vm || typeof vm.a !== 'function') {
                  SopBotGuard.onError('VM BotGuard no inicializada (' + globalName + ')');
                  return;
                }
                vm.a(program, function(asyncSnapshotFn) {
                  if (typeof asyncSnapshotFn !== 'function') {
                    SopBotGuard.onError('BotGuard no inicializó snapshot (' + typeof asyncSnapshotFn + ')');
                    return;
                  }
                  asyncSnapshotFn(function(resp) {
                    SopBotGuard.onSnapshot(resp || '');
                  }, [{}, undefined, webPoSignalOutput, undefined]);
                }, true, undefined, function() {}, [[], []]);
              } catch (e) {
                SopBotGuard.onError('Excepción en VM BotGuard: ' + (e && e.message ? e.message : e));
              }
            })();
            </script>
            </body>
            </html>
        """.trimIndent()
    }
}
