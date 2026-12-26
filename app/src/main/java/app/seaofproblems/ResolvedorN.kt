package app.seaofproblems

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import app.seaofproblems.data.Http
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Resolvedor propio del parámetro `n` en el aparato usando WebView y el script público del reproductor.
 * Cachea los resultados por versión de script y parámetro `n`, y destruye el WebView al terminar.
 */
internal object ResolvedorN {

    private const val TIMEOUT_MS = 12_000L
    private const val MAX_CACHE = 64

    internal data class SpecN(val fn: String, val xorSplit: Int, val xorEmpty: Int)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedScriptUrl: String? = null

    @Volatile
    private var cachedJsPatched: String? = null

    private val cacheN = ConcurrentHashMap<String, String>()

    fun inicializar(context: Context) {
        appContext = context.applicationContext
    }

    /** Extrae dinámicamente la función de transformación `n` y sus desplazamientos XOR desde `base.js`. */
    internal fun analizar(js: String): SpecN? {
        val dateIdx = js.indexOf("new Date(g.d[")
        if (dateIdx < 0) return null
        val windowStart = (dateIdx - 4000).coerceAtLeast(0)
        val prefix = js.substring(windowStart, dateIdx)
        val fnMatches = Regex("""([a-zA-Z0-9_$]+)=function\(([a-z]),([a-z]),([a-z])(?:,[a-z])*\)""").findAll(prefix).toList()
        val fnMatch = fnMatches.lastOrNull() ?: return null
        val fnName = fnMatch.groupValues[1]
        val paramC = fnMatch.groupValues[4]
        val bodyPrefix = prefix.substring(fnMatch.range.first)
        val splitRegex = Regex("""${Regex.escape(paramC)}\[g\.d\[[a-z]\^(\d+)\]\]\(g\.d\[[a-z]\^(\d+)\]\)""")
        val splitMatch = splitRegex.find(bodyPrefix) ?: return null
        val xorSplit = splitMatch.groupValues[1].toIntOrNull() ?: return null
        val xorEmpty = splitMatch.groupValues[2].toIntOrNull() ?: return null
        return SpecN(fnName, xorSplit, xorEmpty)
    }

    internal fun parchar(js: String, spec: SpecN): String? {
        val marker = "})(_yt_player);"
        val pos = js.lastIndexOf(marker)
        if (pos < 0) return null
        val hook = """
            g.__sopSolveN=function(val){
              try{
                var sp=g.d.indexOf("split"),em=g.d.indexOf("");
                if(sp<0||em<0)return val;
                var k1=sp^${spec.xorSplit},k2=em^${spec.xorEmpty};
                if(k1!==k2)return val;
                return ${spec.fn}(1,1^k1,val);
              }catch(e){return val;}
            };
        """.trimIndent().replace("\n", "")
        return js.substring(0, pos) + hook + js.substring(pos)
    }

    fun transformarUrl(url: String, scriptUrl: String? = PoTokenPropio.obtenerBaseJsUrl()): String {
        val uri = Uri.parse(url)
        val nVal = uri.getQueryParameter("n") ?: return url
        if (nVal.isBlank() || scriptUrl.isNullOrBlank()) return url
        val cacheKey = "$scriptUrl|$nVal"
        cacheN[cacheKey]?.let { solved -> return reemplazarParamN(url, nVal, solved) }

        val ctx = appContext ?: return url
        val jsPatched = obtenerJsParchado(scriptUrl) ?: return url
        val solved = ejecutarEnWebView(ctx, jsPatched, nVal)
        if (solved.isNullOrBlank() || solved == nVal) return url
        if (cacheN.size >= MAX_CACHE) cacheN.clear()
        cacheN[cacheKey] = solved
        return reemplazarParamN(url, nVal, solved)
    }

    internal fun reemplazarParamN(url: String, viejo: String, nuevo: String): String {
        val encViejo = java.net.URLEncoder.encode(viejo, "UTF-8").replace("+", "%20")
        val encNuevo = java.net.URLEncoder.encode(nuevo, "UTF-8").replace("+", "%20")
        val regex = Regex("""([?&]n=)${Regex.escape(encViejo)}(&|$)""")
        val m = regex.find(url)
        if (m != null) {
            return url.replaceRange(m.range, "${m.groupValues[1]}$encNuevo${m.groupValues[2]}")
        }
        val regexRaw = Regex("""([?&]n=)${Regex.escape(viejo)}(&|$)""")
        val mRaw = regexRaw.find(url) ?: return url
        return url.replaceRange(mRaw.range, "${mRaw.groupValues[1]}$encNuevo${mRaw.groupValues[2]}")
    }

    @Synchronized
    private fun obtenerJsParchado(scriptUrl: String): String? {
        if (cachedScriptUrl == scriptUrl && cachedJsPatched != null) return cachedJsPatched
        val req = Request.Builder().url(scriptUrl).header("User-Agent", PoTokenPropio.USER_AGENT_WEB).get().build()
        val js = Http.cliente.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        val spec = analizar(js) ?: return null
        val patched = parchar(js, spec) ?: return null
        cachedScriptUrl = scriptUrl
        cachedJsPatched = patched
        cacheN.clear()
        return patched
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ejecutarEnWebView(context: Context, jsPatched: String, nVal: String): String? {
        check(Looper.myLooper() != Looper.getMainLooper())
        val latch = CountDownLatch(1)
        val resRef = AtomicReference<String?>(null)
        val wvRef = AtomicReference<WebView?>(null)
        val mainHandler = Handler(Looper.getMainLooper())

        val puente = object {
            @JavascriptInterface
            fun onResult(res: String?) {
                resRef.set(res)
                latch.countDown()
            }
        }
        val nQuote = JSONObject.quote(nVal)
        val html = """
            <!DOCTYPE html><html><head><meta charset="utf-8"></head><body>
            <script>$jsPatched</script>
            <script>
            (function(){
              try{
                var fn=window._yt_player&&window._yt_player.__sopSolveN;
                SopN.onResult(typeof fn==='function'?String(fn($nQuote)):null);
              }catch(e){SopN.onResult(null);}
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
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        userAgentString = PoTokenPropio.USER_AGENT_WEB
                    }
                    wv.addJavascriptInterface(puente, "SopN")
                    wvRef.set(wv)
                    wv.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
                } catch (_: Throwable) {
                    latch.countDown()
                }
            }
            latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return resRef.get()
        } finally {
            val done = CountDownLatch(1)
            mainHandler.post {
                try {
                    wvRef.getAndSet(null)?.let { wv ->
                        wv.stopLoading()
                        wv.removeJavascriptInterface("SopN")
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
}
