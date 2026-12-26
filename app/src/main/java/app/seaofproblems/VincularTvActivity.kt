package app.seaofproblems

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Pieza V (solo teléfono): puerta interna «Vincular un TV» con la página de activación (`yt.be/activate`,
 * sesión persistente en WebView) y escáner QR propio en la app (`Camera2` + [QrLector]) que solicita
 * permiso de cámara únicamente al usarse.
 */
class VincularTvActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODO_ESCANER = "modo_escaner"
        private const val URL_ACTIVACION = "https://yt.be/activate"
        private const val UA_MOVIL =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"

        private fun hostPermitido(host: String): Boolean {
            val h = host.lowercase()
            return h == "yt.be" || h == "g.co" ||
                h == "youtube.com" || h.endsWith(".youtube.com") ||
                h == "google.com" || h.endsWith(".google.com") ||
                h.endsWith(".gstatic.com") || h.endsWith(".googleusercontent.com")
        }

        internal fun extraerUrlActivacion(raw: String): String? = extraerUrlActivacionTexto(raw)

        /** Versión pura (sin `android.net.Uri`) para validar y normalizar códigos o enlaces de activación en pruebas unitarias. */
        internal fun extraerUrlActivacionTexto(raw: String): String? {
            val s = raw.trim()
            if (s.isEmpty()) return null
            if (Regex("^[A-Z0-9]{3,4}-[A-Z0-9]{3,4}(?:-[A-Z0-9]{3,4})?$", RegexOption.IGNORE_CASE).matches(s)) {
                val cod = try { java.net.URLEncoder.encode(s.uppercase(), "UTF-8") } catch (_: Throwable) { s.uppercase() }
                return "$URL_ACTIVACION?user_code=$cod"
            }
            val u = try { java.net.URI(s) } catch (_: Throwable) { return null }
            val scheme = (u.scheme ?: "").lowercase()
            val host = (u.host ?: "").lowercase()
            val path = u.rawPath ?: ""
            if (scheme != "https" && scheme != "http") return null
            val esActivacion = (host == "yt.be" && path.startsWith("/activate")) ||
                ((host == "youtube.com" || host == "www.youtube.com" || host == "m.youtube.com" || host == "tv.youtube.com") &&
                    (path.contains("activate") || path.contains("qr/"))) ||
                ((host == "accounts.google.com" || host == "google.com" || host == "www.google.com") && path.contains("device"))
            if (!esActivacion) return null
            return if (scheme == "http") "https" + s.substring(4) else s
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var contenidoWeb: FrameLayout
    private lateinit var contenidoCam: FrameLayout
    private lateinit var contenedorPermiso: LinearLayout
    private lateinit var texturaCam: TextureView
    private lateinit var wv: WebView
    private lateinit var progreso: ProgressBar
    private lateinit var btnModo: TextView
    private lateinit var avisoConfirmacion: TextView

    private var modoEscaner = false
    private var yaConfirmado = false
    private var avisoQrAjenoEn = 0L

    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var camDevice: CameraDevice? = null
    private var camSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSize: Size = Size(640, 480)
    private var tamanosCam: List<Size> = emptyList()
    @Volatile private var generacionCam = 0
    private val analizando = AtomicBoolean(false)
    private var ultimoAnalisisEn = 0L

    private val pedirCamara = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) {
            contenedorPermiso.visibility = View.GONE
            iniciarCamaraSiLista()
        } else {
            mostrarEstadoSinPermiso()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun color(res: Int): Int = ContextCompat.getColor(this, res)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val fondo = color(R.color.mar_fondo)
        val texto = color(R.color.mar_texto)
        val suave = color(R.color.mar_texto_suave)
        val elevada = color(R.color.mar_elevada)
        val acento = color(R.color.mar_acento)
        val borde = color(R.color.mar_borde)

        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(fondo)
        }
        ViewCompat.setOnApplyWindowInsetsListener(raiz) { v, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            ins
        }

        // Barra superior de la casa
        val barra = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(elevada)
            setPadding(dp(8), dp(8), dp(12), dp(8))
        }
        val btnAtras = ImageView(this).apply {
            setImageResource(R.drawable.ic_op_chevron_izq)
            setColorFilter(texto)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { manejarAtras() }
        }
        barra.addView(btnAtras, LinearLayout.LayoutParams(dp(44), dp(44)))
        barra.addView(TextView(this).apply {
            text = "Vincular una pantalla"
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(texto)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })

        btnModo = TextView(this).apply {
            text = "Escanear QR"
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(acento)
            background = GradientDrawable().apply {
                setColor((acento and 0x00FFFFFF) or 0x1A000000)
                setStroke(dp(1), acento)
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { alternarModo(!modoEscaner) }
        }
        barra.addView(btnModo)
        raiz.addView(barra, LinearLayout.LayoutParams(-1, -2))
        raiz.addView(View(this).apply { setBackgroundColor(borde) }, LinearLayout.LayoutParams(-1, 1))

        val pila = FrameLayout(this)

        // Capa WebView (yt.be/activate con sesión persistente)
        contenidoWeb = FrameLayout(this)
        wv = WebView(this).apply {
            setBackgroundColor(fondo)
            with(settings) {
                javaScriptEnabled = true
                domStorageEnabled = true
                userAgentString = UA_MOVIL
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progreso.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                    progreso.progress = newProgress
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val h = request.url.host ?: return true
                    return !hostPermitido(h)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    CookieManager.getInstance().flush()
                    programarRevisionConfirmacion()
                }
            }
        }
        contenidoWeb.addView(wv, FrameLayout.LayoutParams(-1, -1))
        progreso = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(acento)
        }
        contenidoWeb.addView(progreso, FrameLayout.LayoutParams(-1, dp(3), Gravity.TOP))

        avisoConfirmacion = TextView(this).apply {
            text = "Pantalla vinculada. Volviendo a tu cuenta…"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(acento)
                cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(20), dp(14), dp(20), dp(14))
            visibility = View.GONE
        }
        contenidoWeb.addView(avisoConfirmacion, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(24)
        })
        pila.addView(contenidoWeb, FrameLayout.LayoutParams(-1, -1))

        // Capa cámara QR propia dentro de la app
        contenidoCam = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        texturaCam = TextureView(this)
        contenidoCam.addView(texturaCam, FrameLayout.LayoutParams(-1, -1))

        val visor = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(3), Color.WHITE)
                cornerRadius = dp(18).toFloat()
            }
        }
        contenidoCam.addView(visor, FrameLayout.LayoutParams(dp(230), dp(230), Gravity.CENTER))
        contenidoCam.addView(TextView(this).apply {
            text = "Apunta al código QR en la tu pantalla"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0x99000000.toInt())
                cornerRadius = dp(14).toFloat()
            }
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(40)
        })

        contenedorPermiso = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(fondo)
            setPadding(dp(28), dp(28), dp(28), dp(28))
            visibility = View.GONE
        }
        contenedorPermiso.addView(TextView(this).apply {
            text = "Permiso de cámara necesario"
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(texto)
            gravity = Gravity.CENTER
        })
        contenedorPermiso.addView(TextView(this).apply {
            text = "La cámara se usa solo aquí para leer el código QR del televisor, o puedes escribir el código a mano."
            textSize = 14f
            setTextColor(suave)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(20) })
        contenedorPermiso.addView(TextView(this).apply {
            text = "Permitir cámara"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(acento); cornerRadius = dp(22).toFloat() }
            setPadding(dp(24), dp(12), dp(24), dp(12))
            setOnClickListener { pedirCamara.launch(Manifest.permission.CAMERA) }
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(12) })
        contenedorPermiso.addView(TextView(this).apply {
            text = "Escribir el código"
            textSize = 14f
            setTextColor(acento)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { alternarModo(false) }
        })
        contenidoCam.addView(contenedorPermiso, FrameLayout.LayoutParams(-1, -1))
        pila.addView(contenidoCam, FrameLayout.LayoutParams(-1, -1))

        raiz.addView(pila, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(raiz)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { manejarAtras() }
        })

        wv.loadUrl(URL_ACTIVACION)
        val abrirEscaner = intent.getBooleanExtra(EXTRA_MODO_ESCANER, false)
        alternarModo(abrirEscaner)
    }

    private fun manejarAtras() {
        when {
            modoEscaner -> alternarModo(false)
            wv.canGoBack() -> wv.goBack()
            else -> finish()
        }
    }

    private fun alternarModo(escaner: Boolean) {
        modoEscaner = escaner
        if (escaner) {
            btnModo.text = "Escribir código"
            contenidoWeb.visibility = View.GONE
            contenidoCam.visibility = View.VISIBLE
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                contenedorPermiso.visibility = View.GONE
                iniciarCamaraSiLista()
            } else {
                contenedorPermiso.visibility = View.VISIBLE
                pedirCamara.launch(Manifest.permission.CAMERA)
            }
        } else {
            cerrarCamara()
            btnModo.text = "Escanear QR"
            contenidoCam.visibility = View.GONE
            contenidoWeb.visibility = View.VISIBLE
        }
    }

    private fun mostrarEstadoSinPermiso() {
        contenedorPermiso.visibility = View.VISIBLE
    }

    // ---------- Escáner QR propio (Camera2) ----------

    private fun iniciarCamaraSiLista() {
        if (!modoEscaner) return
        if (texturaCam.isAvailable) {
            abrirCamara()
        } else {
            texturaCam.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                    if (modoEscaner) abrirCamara()
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {
                    ajustarTransformacion(w, h)
                }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    cerrarCamara()
                    return true
                }
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun abrirCamara(intento: Int = 0) {
        if (camThread != null || !modoEscaner) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        // E-003: hay cámaras que anuncian un tamaño y luego lo rechazan al configurar
        // (CAMERA_ERROR -38). Ningún fallo de cámara puede cerrar SOP: se prueba un tamaño
        // más común y, si tampoco va, se vuelve a escribir el código a mano.
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id: String
        val mejor: Size
        try {
            val ids = cm.cameraIdList
            id = ids.firstOrNull { cid ->
                cm.getCameraCharacteristics(cid).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: ids.firstOrNull() ?: run {
                Toast.makeText(this, "No hay cámara disponible", Toast.LENGTH_SHORT).show()
                alternarModo(false)
                return
            }
            if (intento == 0) {
                val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
                tamanosCam = tamanosCandidatos(sizes)
            }
            mejor = tamanosCam.getOrNull(intento) ?: run { camaraRechazada(); return }
        } catch (_: Throwable) {
            camaraRechazada()
            return
        }
        previewSize = mejor
        val gen = ++generacionCam

        val thread = HandlerThread("SopQrCam").also { it.start() }
        camThread = thread
        val handler = Handler(thread.looper)
        camHandler = handler

        val reader = try {
            ImageReader.newInstance(mejor.width, mejor.height, ImageFormat.YUV_420_888, 2)
        } catch (_: Throwable) {
            falloCamara(gen, intento)
            return
        }
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
            try {
                val ahora = SystemClock.elapsedRealtime()
                if (ahora - ultimoAnalisisEn < 120L || !analizando.compareAndSet(false, true)) {
                    img.close()
                    return@setOnImageAvailableListener
                }
                ultimoAnalisisEn = ahora
                val w = img.width
                val h = img.height
                val plane = img.planes[0]
                val buf = plane.buffer
                val rs = plane.rowStride
                val ps = plane.pixelStride
                val luma = ByteArray(w * h)
                if (ps == 1 && rs == w) {
                    buf.get(luma)
                } else {
                    val rowBuf = ByteArray(rs)
                    for (y in 0 until h) {
                        val rem = buf.remaining()
                        val toRead = minOf(rs, rem)
                        if (toRead <= 0) break
                        buf.get(rowBuf, 0, toRead)
                        if (ps == 1) {
                            System.arraycopy(rowBuf, 0, luma, y * w, minOf(w, toRead))
                        } else {
                            for (x in 0 until w) {
                                val idx = x * ps
                                if (idx < toRead) luma[y * w + x] = rowBuf[idx]
                            }
                        }
                    }
                }
                img.close()
                val raw = try { QrLector.decodificarLuma(luma, w, h) } catch (_: Throwable) { null }
                analizando.set(false)
                if (raw != null) main.post { alDetectarQr(raw) }
            } catch (_: Throwable) {
                try { img.close() } catch (_: Throwable) {}
                analizando.set(false)
            }
        }, handler)

        main.post { ajustarTransformacion(texturaCam.width, texturaCam.height) }

        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!modoEscaner || gen != generacionCam) { camera.close(); return }
                    camDevice = camera
                    try {
                        val st = texturaCam.surfaceTexture ?: throw IllegalStateException("sin textura")
                        st.setDefaultBufferSize(previewSize.width, previewSize.height)
                        val sPreview = Surface(st)
                        val sReader = reader.surface
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(sPreview)
                            addTarget(sReader)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(listOf(sPreview, sReader), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                if (gen != generacionCam) { try { session.close() } catch (_: Throwable) {}; return }
                                camSession = session
                                try {
                                    session.setRepeatingRequest(req.build(), null, camHandler)
                                } catch (_: Throwable) {
                                    falloCamara(gen, intento)
                                }
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                falloCamara(gen, intento)
                            }
                        }, camHandler)
                    } catch (_: Throwable) {
                        falloCamara(gen, intento)
                    }
                }
                override fun onDisconnected(camera: CameraDevice) {
                    try { camera.close() } catch (_: Throwable) {}
                    if (gen == generacionCam) camDevice = null
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    try { camera.close() } catch (_: Throwable) {}
                    if (gen == generacionCam) camDevice = null
                    falloCamara(gen, intento)
                }
            }, handler)
        } catch (_: Throwable) {
            falloCamara(gen, intento)
        }
    }

    /** Tamaños a probar, en orden: el elegido de siempre, luego 640×480 y luego el menor útil. */
    private fun tamanosCandidatos(sizes: List<Size>): List<Size> {
        if (sizes.isEmpty()) return listOf(Size(640, 480))
        val lista = ArrayList<Size>(3)
        val mejor = sizes.filter { it.width in 480..1280 && it.height in 360..960 }
            .minByOrNull { abs(it.width - 800) + abs(it.height - 600) } ?: sizes.first()
        lista.add(mejor)
        sizes.firstOrNull { it.width == 640 && it.height == 480 }?.let { if (it !in lista) lista.add(it) }
        sizes.filter { it.width >= 320 && it.height >= 240 }
            .minByOrNull { it.width * it.height }?.let { if (it !in lista) lista.add(it) }
        return lista
    }

    /** Un intento de cámara falló: cerrar lo abierto y probar el siguiente tamaño, o volver al código. */
    private fun falloCamara(gen: Int, intento: Int) {
        main.post {
            if (gen != generacionCam || isFinishing || isDestroyed) return@post
            cerrarCamara()
            if (!modoEscaner) return@post
            if (intento + 1 < tamanosCam.size) abrirCamara(intento + 1) else camaraRechazada()
        }
    }

    private fun camaraRechazada() {
        cerrarCamara()
        if (!modoEscaner) return
        Toast.makeText(this, "La cámara no pudo leer el QR. Escribe el código que aparece en tu pantalla.", Toast.LENGTH_LONG).show()
        alternarModo(false)
    }

    private fun ajustarTransformacion(vw: Int, vh: Int) {
        if (vw <= 0 || vh <= 0 || previewSize.width <= 0 || previewSize.height <= 0) return
        @Suppress("DEPRECATION")
        val rot = (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation
        val vertical = rot == Surface.ROTATION_0 || rot == Surface.ROTATION_180
        val m = Matrix()
        val cx = vw / 2f
        val cy = vh / 2f
        val pw = (if (vertical) previewSize.height else previewSize.width).toFloat()
        val ph = (if (vertical) previewSize.width else previewSize.height).toFloat()
        val sx = vw / pw
        val sy = vh / ph
        val escala = maxOf(sx, sy)
        m.setScale(pw * escala / vw, ph * escala / vh, cx, cy)
        texturaCam.setTransform(m)
    }

    private fun alDetectarQr(raw: String) {
        if (!modoEscaner) return
        val url = extraerUrlActivacion(raw)
        if (url == null) {
            val ahora = SystemClock.elapsedRealtime()
            if (ahora - avisoQrAjenoEn > 2500L) {
                avisoQrAjenoEn = ahora
                Toast.makeText(this, "Ese QR no es el de la tu pantalla", Toast.LENGTH_SHORT).show()
            }
            return
        }
        texturaCam.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        alternarModo(false)
        wv.loadUrl(url)
    }

    private fun cerrarCamara() {
        generacionCam++ // lo que llegue de la cámara cerrada se ignora
        try { camSession?.close() } catch (_: Throwable) {}
        camSession = null
        try { camDevice?.close() } catch (_: Throwable) {}
        camDevice = null
        try { imageReader?.close() } catch (_: Throwable) {}
        imageReader = null
        try { camThread?.quitSafely() } catch (_: Throwable) {}
        camThread = null
        camHandler = null
        analizando.set(false)
    }

    // ---------- Detección de autorización completada ----------

    private val revisarConfirmacion = object : Runnable {
        override fun run() {
            if (yaConfirmado || isFinishing || isDestroyed) return
            val host = try { Uri.parse(wv.url ?: "").host?.lowercase() } catch (_: Throwable) { null }
            // accounts.youtube.com; sin estos dos hosts el script de confirmación ni siquiera se evaluaba.
            if (host == "www.youtube.com" || host == "m.youtube.com" || host == "youtube.com" || host == "tv.youtube.com" || host == "accounts.google.com" || host == "accounts.youtube.com") {
                val js = """
                    (function(){
                      // Pieza Vincular + Correctivo V2: bloquear solo si hay campo de contraseña o de código visible (nunca
                      // bloquear por una caja de búsqueda genérica).
                      var inputs = document.querySelectorAll('input[type="password"], input[name="code"], input[name="user_code"], input[autocomplete="one-time-code"]');
                      for (var k = 0; k < inputs.length; k++) {
                        if (inputs[k].offsetParent !== null) return false;
                      }
                      var t = (document.body && document.body.innerText || '').replace(/\s+/g, ' ');
                      if (/(?:conect[óo]\s+correctamente|vuelve\s+a\s+tu\s+dispositivo|ya se conect[óo]|dispositivo conectado|tv conectada|ya puedes (?:ver|mirar|empezar)|todo listo|se vincul[óo]|device (?:is now )?connected|you(?:'|’)re all set|now connected)/i.test(t)) return true;
                      var hs = document.querySelectorAll('h1, [role="heading"], [role="status"]');
                      for (var i = 0; i < hs.length; i++) {
                        var ht = (hs[i].innerText || '').trim();
                        if (/^(?:¡?listo!?|success!?|all set!?)$/i.test(ht)) return true;
                      }
                      return false;
                    })()
                """.trimIndent()
                wv.evaluateJavascript(js) { res ->
                    if (res == "true" && !yaConfirmado) alConfirmarVinculo()
                }
            }
            if (!yaConfirmado) main.postDelayed(this, 800L)
        }
    }

    private fun programarRevisionConfirmacion() {
        main.removeCallbacks(revisarConfirmacion)
        if (!yaConfirmado) main.postDelayed(revisarConfirmacion, 700L)
    }

    private fun alConfirmarVinculo() {
        if (yaConfirmado || isFinishing || isDestroyed) return
        yaConfirmado = true
        main.removeCallbacks(revisarConfirmacion)
        CookieManager.getInstance().flush()
        avisoConfirmacion.visibility = View.VISIBLE
        main.postDelayed({
            if (!isFinishing && !isDestroyed) {
                setResult(RESULT_OK)
                finish()
            }
        }, 900L)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(revisarConfirmacion)
        CookieManager.getInstance().flush()
        if (modoEscaner) cerrarCamara()
    }

    override fun onResume() {
        super.onResume()
        if (modoEscaner && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            iniciarCamaraSiLista()
        }
        if (!yaConfirmado) programarRevisionConfirmacion()
    }

    override fun onDestroy() {
        main.removeCallbacks(revisarConfirmacion)
        cerrarCamara()
        CookieManager.getInstance().flush()
        try { wv.destroy() } catch (_: Throwable) {}
        super.onDestroy()
    }
}
