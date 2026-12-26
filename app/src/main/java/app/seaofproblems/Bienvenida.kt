package app.seaofproblems

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Bienvenida (instalación nueva, una sola vez, antes de pedir nombre) y Novedades (una vez por oleada).
 * Son presentaciones HTML locales (assets/presentacion/, copia de diseno/bienvenida-novedades/html/) a pantalla completa en un
 * WebView sin red, sin almacenamiento y sin acceso a archivos: solo el asset propio y su JS. La paginación y las animaciones viven
 * en el HTML; la app solo recibe «terminó» o «saltó» por el puente [SOPApp].
 */
object Bienvenida {
    /** Identificador de la oleada de novedades. Se cambia SOLO cuando hay novedades nuevas que contar.
     *  Cada edición tiene su presentación (la de AVANZADO está en avanzado/assets): quien pasa de PRO a AVANZADO ve también la suya. */
    private val NOVEDADES_ID = "4.0"

    /** Las imágenes de la presentación de novedades (assets/presentacion/novedades/). */
    private const val IMAGENES = "file:///android_asset/presentacion/novedades/"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("bienvenida", Context.MODE_PRIVATE)

    fun bienvenidaVista(ctx: Context) = prefs(ctx).getBoolean("vista", false)
    fun novedadesPendientes(ctx: Context) = false
    private fun marcarBienvenida(ctx: Context) { prefs(ctx).edit().putBoolean("vista", true).apply() }
    private fun marcarNovedades(ctx: Context) { prefs(ctx).edit().putString("novedades_vista", NOVEDADES_ID).apply() }

    /** Instalación nueva: se muestra la bienvenida y se dan por vistas también las novedades (todo es nuevo para esa persona). */
    fun mostrarBienvenida(act: Activity, alCerrar: () -> Unit) {
        mostrar(act, "bienvenida") { marcarBienvenida(act); marcarNovedades(act); alCerrar() }
    }

    /** Reabrir desde el Perfil: no cambia lo ya visto. */
    fun reabrirBienvenida(act: Activity) { mostrar(act, "bienvenida") { } }

    fun mostrarNovedades(act: Activity, alCerrar: () -> Unit = {}) {
        mostrar(act, "novedades") { marcarNovedades(act); alCerrar() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun mostrar(act: Activity, pagina: String, alCerrar: () -> Unit) {
        if (act.isFinishing) return
        val claro = pagina != "novedades"
        val fondo = Color.parseColor(if (claro) "#DCEBF7" else "#050C26")

        val dlg = DialogoTv(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        dlg.setCancelable(true)
        var cerrado = false
        var web: WebView? = null
        fun cerrar() {
            if (cerrado) return
            cerrado = true
            try { dlg.dismiss() } catch (_: Exception) {}
            try { web?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() } } catch (_: Exception) {}
            web = null
            alCerrar()
        }
        dlg.setOnCancelListener { cerrar() }

        val raiz = FrameLayout(act).apply { setBackgroundColor(fondo) }
        ViewCompat.setOnApplyWindowInsetsListener(raiz) { v, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom); ins
        }

        val wv = WebView(act)
        web = wv
        wv.setBackgroundColor(fondo)
        wv.overScrollMode = android.view.View.OVER_SCROLL_NEVER
        wv.isVerticalScrollBarEnabled = false
        wv.settings.apply {
            javaScriptEnabled = true            // solo el JS propio del asset
            domStorageEnabled = false
            allowFileAccess = false             // no se lee nada del teléfono (los assets se sirven aparte)
            allowContentAccess = false
            blockNetworkLoads = true            // sin red (y el filtro de abajo solo deja pasar los assets de la presentación)
            // Sin blockNetworkImage: en el WebView apaga todas las imágenes, también las de los assets (las tarjetas 4.0 salían vacías)
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportZoom(false)
            builtInZoomControls = false
        }
        wv.addJavascriptInterface(object {
            @JavascriptInterface fun termino() { act.runOnUiThread { cerrar() } }
            @JavascriptInterface fun salto() { act.runOnUiThread { cerrar() } }
        }, "SOPApp")
        // Solo se sirve el asset de la presentación: cualquier otra petición se bloquea
        val permitido = "file:///android_asset/presentacion/$pagina.html"
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (request.url.toString().substringBefore('?').let { it == permitido || it == "file:///android_asset/presentacion/icono.png" ||
                        (it.startsWith(IMAGENES) && it.endsWith(".webp") && !it.contains("..")) }) null
                else WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            // TV: foco visible en los botones de la presentación y el botón principal ya enfocado (centro del control = pulsar)
            override fun onPageFinished(view: WebView, url: String?) {
                if (!Tv.esTv(act)) return
                val js = "(function(){if(!document.getElementById('sop-tv')){var s=document.createElement('style');s.id='sop-tv';" +
                    "s.textContent='button:focus{outline:4px solid #5B54C7!important;outline-offset:4px;transform:scale(1.05)}';document.head.appendChild(s);}" +
                    "var c=document.getElementById('cta')||document.querySelector('button');if(c&&c.offsetParent!==null)c.focus();})()"
                for (ms in longArrayOf(0, 700, 2000, 4000)) view.postDelayed({ try { view.evaluateJavascript(js, null) } catch (_: Throwable) {} }, ms)
            }
        }
        raiz.addView(wv, FrameLayout.LayoutParams(-1, -1))
        dlg.setContentView(raiz)
        dlg.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            statusBarColor = Color.TRANSPARENT; navigationBarColor = Color.TRANSPARENT
            WindowCompat.getInsetsController(this, decorView).apply { isAppearanceLightStatusBars = claro; isAppearanceLightNavigationBars = claro }
        }
        wv.loadUrl("$permitido?tema=" + if (claro) "claro" else "oscuro")
        dlg.show()
    }
}
