package app.seaofproblems

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Pantalla de espera de un directo programado que aún no empieza: portada, título y canal, la hora de inicio en la hora del aparato,
 * lo que falta (se actualiza cada minuto sin recargar), «Recordarme» y, cuando la hora llega, «Ver ahora».
 */
class DirectoEsperaActivity : AppCompatActivity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var url: String
    private var titulo = ""
    private var canal = ""
    private var inicioMs = 0L
    private lateinit var tvCuando: TextView
    private lateinit var tvFaltan: TextView
    private lateinit var btnRecordar: TextView
    private lateinit var btnVer: TextView
    private lateinit var portada: ImageView
    private var cerrado = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(c: Int) = ContextCompat.getColor(this, c)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        url = intent.getStringExtra("url") ?: run { finish(); return }
        titulo = intent.getStringExtra("titulo").orEmpty(); canal = intent.getStringExtra("canal").orEmpty(); inicioMs = intent.getLongExtra("inicio", 0L)
        val raiz = FrameLayout(this).apply { background = Estilo.fondoAmanecer(this@DirectoEsperaActivity) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(32)) }
        col.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_op_chevron_abajo); rotation = 90f; setColorFilter(color(R.color.mar_texto)); setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Volver"; setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = -dp(8) })
        val ancho = resources.displayMetrics.widthPixels - dp(32)
        portada = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; setBackgroundColor(color(R.color.mar_borde))
            outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(14).toFloat()) } }
        }
        col.addView(portada, LinearLayout.LayoutParams(ancho, ancho * 9 / 16).apply { topMargin = dp(8) })
        col.addView(TextView(this).apply { text = titulo; textSize = 22f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(color(R.color.mar_texto)); setPadding(0, dp(16), 0, dp(4)) })
        col.addView(TextView(this).apply { text = canal; textSize = 15f; setTextColor(color(R.color.mar_texto_suave)) })
        // Tarjeta de cristal con la hora y lo que falta
        val tarjeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(16))
            background = Estilo.placa(this@DirectoEsperaActivity, color(R.color.mar_elevada), 16f)
        }
        tvCuando = TextView(this).apply { textSize = 18f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(color(R.color.mar_texto)) }
        tvFaltan = TextView(this).apply { textSize = 16f; setTextColor(color(R.color.mar_acento)); setPadding(0, dp(6), 0, 0) }
        tarjeta.addView(tvCuando); tarjeta.addView(tvFaltan)
        col.addView(tarjeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        fun boton(): TextView = TextView(this).apply {
            textSize = 16f; gravity = Gravity.CENTER; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(color(R.color.mar_texto))
            setPadding(dp(22), 0, dp(24), 0); compoundDrawablePadding = dp(8)
        }
        btnVer = boton().apply {
            text = "Ver ahora"; setBackgroundResource(Estilo.degradado()); visibility = View.GONE
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_op_reproducir, 0, 0, 0)
            compoundDrawablesRelative[0]?.setTint(color(R.color.mar_texto))
            setOnClickListener {
                startActivity(Intent(this@DirectoEsperaActivity, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
        }
        btnRecordar = boton().apply {
            background = resources.getDrawable(Estilo.buscador(), theme)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_op_campana, 0, 0, 0)
            compoundDrawablesRelative[0]?.setTint(color(R.color.mar_texto))
            setOnClickListener { alternarRecordatorio() }
        }
        col.addView(btnVer, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(18) })
        col.addView(btnRecordar, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        raiz.addView(ScrollView(this).apply { addView(col); isFillViewport = true })
        setContentView(raiz)
        ViewCompat.setOnApplyWindowInsetsListener(raiz) { v, i -> val b = i.getInsets(WindowInsetsCompat.Type.systemBars()); v.setPadding(0, b.top, 0, b.bottom); i }
        intent.getStringExtra("miniatura")?.let { cargarPortada(it) }
        if (intent.getBooleanExtra("recordar_auto", false)) RecordatoriosDirectos.poner(this, url, titulo, inicioMs)   // solo pruebas
        pintar()
        if (!intent.getBooleanExtra("sin_refrescar", false)) refrescarDesdeLaFuente()   // la bandera solo la usan las pruebas
    }

    override fun onResume() { super.onResume(); h.removeCallbacks(minuto); h.post(minuto) }
    override fun onPause() { super.onPause(); h.removeCallbacks(minuto) }
    override fun onDestroy() { cerrado = true; h.removeCallbacksAndMessages(null); super.onDestroy() }

    private val minuto = object : Runnable { override fun run() { pintar(); h.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 200L) } }

    private fun pintar() {
        val ahora = System.currentTimeMillis()
        val falta = DirectoProgramado.faltan(inicioMs, ahora)
        if (falta != null) {
            tvCuando.text = DirectoProgramado.cuando(inicioMs, ahora)
            tvFaltan.text = falta; btnVer.visibility = View.GONE
        } else {
            // La hora ya llegó: la pantalla lo detecta sola y ofrece abrir el directo
            tvCuando.text = "Ya es la hora"
            tvFaltan.text = "El directo debería estar por empezar"; btnVer.visibility = View.VISIBLE
        }
        val puesto = RecordatoriosDirectos.hay(this, url)
        btnRecordar.text = if (puesto) "Recordatorio puesto" else "Recordarme"
        btnRecordar.visibility = if (falta == null) View.GONE else View.VISIBLE
    }

    private fun alternarRecordatorio() {
        if (RecordatoriosDirectos.hay(this, url)) RecordatoriosDirectos.quitar(this, url) else {
            RecordatoriosDirectos.poner(this, url, titulo, inicioMs)
            if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 71)
        }
        pintar()
    }

    /** Al abrir la pantalla se vuelve a preguntar a la fuente: si el directo cambió de hora, se actualiza todo (y el recordatorio); si ya está en vivo, se ofrece «Ver ahora». */
    private fun refrescarDesdeLaFuente() {
        val id = ShortsDetector.idVideo(url) ?: return
        Thread {
            val info = DirectoProgramado.consultar(app.seaofproblems.data.Http.cliente, id)
            runOnUiThread {
                if (cerrado) return@runOnUiThread
                if (info == null) { inicioMs = minOf(inicioMs, System.currentTimeMillis()); pintar(); return@runOnUiThread }   // ya no está programado (empezó): «Ver ahora»
                if (info.inicioMs != inicioMs) {
                    inicioMs = info.inicioMs
                    if (RecordatoriosDirectos.hay(this, url)) RecordatoriosDirectos.poner(this, url, titulo, inicioMs)   // el recordatorio sigue a la hora nueva
                }
                pintar()
            }
        }.start()
    }

    private fun cargarPortada(u: String) {
        Thread {
            val bmp = try { app.seaofproblems.data.Http.cliente.newCall(okhttp3.Request.Builder().url(u).build()).execute().use { r -> r.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } } } catch (_: Throwable) { null }
            if (bmp != null) runOnUiThread { if (!cerrado) portada.setImageBitmap(bmp) }
        }.start()
    }
}
