package app.seaofproblems

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.text.SpannableString
import android.text.Editable
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.abs

/**
 * Contenedor vertical que reconoce el deslizamiento lateral (como pasar de Comentarios al Chat en YouTube)
 * y, de forma opcional, el arrastre vertical hacia abajo para cerrar una hoja:
 * un gesto claramente horizontal se queda con el toque y avisa con -1 (izquierda) o 1 (derecha).
 */
class LinearDeslizable @JvmOverloads constructor(ctx: Context, attrs: android.util.AttributeSet? = null) : LinearLayout(ctx, attrs) {
    var alDeslizar: ((Int) -> Unit)? = null
    var puedeArrastrarAbajo: (() -> Boolean)? = null
    var alArrastrarAbajo: ((Float) -> Unit)? = null
    var alSoltarAbajo: ((cancelado: Boolean, dy: Float, vy: Float) -> Unit)? = null
    private var x0 = 0f
    private var y0 = 0f
    private var rawY0 = 0f
    private var tomado = false
    private var tomadoAbajo = false
    private var vt: android.view.VelocityTracker? = null
    private val umbral = ViewConfiguration.get(ctx).scaledTouchSlop
    private val minimo = (80 * ctx.resources.displayMetrics.density)

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.x; y0 = e.y; rawY0 = e.rawY
                tomado = false; tomadoAbajo = false
                vt?.recycle()
                vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                if (!tomado && !tomadoAbajo) {
                    val dx = e.x - x0; val dy = e.y - y0
                    if (alDeslizar != null && abs(dx) > umbral * 3 && abs(dx) > abs(dy) * 2) {
                        tomado = true; return true
                    }
                    if (alSoltarAbajo != null && puedeArrastrarAbajo?.invoke() == true && dy > umbral * 2 && dy > abs(dx) * 1.5f) {
                        tomadoAbajo = true; rawY0 = e.rawY; return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!tomado && !tomadoAbajo) { vt?.recycle(); vt = null }
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.x; y0 = e.y; rawY0 = e.rawY
                if (vt == null) vt = android.view.VelocityTracker.obtain()
                vt?.addMovement(e)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                if (!tomado && !tomadoAbajo) {
                    val dx = e.x - x0; val dy = e.y - y0
                    if (alDeslizar != null && abs(dx) > umbral * 3 && abs(dx) > abs(dy) * 2) {
                        tomado = true
                    } else if (alSoltarAbajo != null && puedeArrastrarAbajo?.invoke() != false && dy > umbral && dy > abs(dx) * 1.5f) {
                        tomadoAbajo = true; rawY0 = e.rawY
                    }
                }
                if (tomadoAbajo) {
                    alArrastrarAbajo?.invoke((e.rawY - rawY0).coerceAtLeast(0f))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.addMovement(e)
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle(); vt = null
                if (tomado && e.actionMasked == MotionEvent.ACTION_UP) {
                    val dx = e.x - x0
                    if (abs(dx) >= minimo) alDeslizar?.invoke(if (dx > 0) 1 else -1)
                } else if (tomadoAbajo) {
                    val dy = (e.rawY - rawY0).coerceAtLeast(0f)
                    alSoltarAbajo?.invoke(e.actionMasked == MotionEvent.ACTION_CANCEL, dy, vy)
                }
                tomado = false; tomadoAbajo = false
            }
        }
        return true
    }
}

/**
 * Panel del chat de un directo o de su repetición. Una sola vista que la pantalla coloca debajo del video (vertical, junto a los
 * comentarios como pestañas y con deslizamiento lateral) o como panel lateral sobre el video (pantalla completa).
 * En directo los mensajes entran poco a poco, como en la página; en una repetición salen cuando la reproducción llega a su instante,
 * y un salto de posición reinicia la lectura desde el nuevo punto. Los emojis propios del canal y las insignias de miembro van como imagen.
 */
class PanelChat(
    private val act: Activity,
    private val cargarImagen: (ImageView, String?) -> Unit,
    private val vincularCuenta: () -> Unit,
    private val posicion: () -> Long,
    private val alCerrar: () -> Unit
) {
    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(act, id)

    /** Qué hacer al elegir la pestaña «Comentarios» o deslizar hacia ella. */
    var alIrAComentarios: (() -> Unit)? = null

    val vista = LinearDeslizable(act).apply { orientation = LinearLayout.VERTICAL; isClickable = true; visibility = View.GONE }
    private val titulo = TextView(act)
    private val tabComentarios = TextView(act)
    private val estado = TextView(act)
    private val filtro = TextView(act)
    private val lista = ListView(act)
    private val irAlFinal = TextView(act)
    private val caja = EditText(act)
    private val aviso = TextView(act)
    private val composer = LinearLayout(act)
    private val selector = LinearLayout(act)          // selector de emojis (sobre la barra de escribir)
    private val pestanasEmoji = LinearLayout(act)
    private val rejilla = GridView(act)
    private var categoriaActual = 0
    private val cabecera = LinearLayout(act)

    private val mensajes = ArrayList<ChatEnVivo.Mensaje>()
    private val pendientes = ArrayDeque<ChatEnVivo.Mensaje>()
    private val vistos = HashSet<String>()
    private var chat: ChatEnVivo.Chat? = null
    private var gen = 0
    private var lateral = false
    private var ultimaPos = 0L
    private var reiniciar = false
    private var consultando = false
    val abierto get() = vista.visibility == View.VISIBLE
    val videoId get() = chat?.videoId
    private val h = Handler(Looper.getMainLooper())
    private val hImg = Handler(Looper.getMainLooper())

    private val adaptador = object : BaseAdapter() {
        override fun getCount() = mensajes.size
        override fun getItem(i: Int) = mensajes[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View = filaDe(mensajes[i])
    }

    // ---------------------------------------------------------------- imágenes de emojis e insignias (caché pequeña en memoria)
    private val cacheImg = android.util.LruCache<String, Bitmap>(120)
    private val enCurso = HashSet<String>()
    private val fallidas = HashSet<String>()
    private var refrescoPendiente = false

    private fun bitmapDe(url: String): Bitmap? {
        cacheImg.get(url)?.let { return it }
        if (url in fallidas || !enCurso.add(url)) return null
        Thread {
            var b: Bitmap? = null
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) b = BitmapFactory.decodeStream(r.body?.byteStream())
                }
            } catch (_: Throwable) {}
            act.runOnUiThread {
                enCurso.remove(url)
                if (b != null) cacheImg.put(url, b) else fallidas.add(url)
                if (b != null && !refrescoPendiente) {
                    refrescoPendiente = true
                    hImg.postDelayed({ refrescoPendiente = false; adaptador.notifyDataSetChanged(); adaptadorEmoji.notifyDataSetChanged() }, 200)
                }
            }
        }.start()
        return null
    }

    private fun imagenSpan(url: String, lado: Int): ImageSpan {
        val b = bitmapDe(url)
        val d = if (b != null) BitmapDrawable(act.resources, b) else ColorDrawable(Color.TRANSPARENT)
        d.setBounds(0, 0, lado, lado)
        return ImageSpan(d, ImageSpan.ALIGN_BOTTOM)
    }

    /** Emoji propio dentro del campo de texto: se ve como imagen y al enviar sale por su identificador. */
    private class EmojiSpan(d: android.graphics.drawable.Drawable, val emojiId: String) : ImageSpan(d, ALIGN_BOTTOM)

    private val adaptadorEmoji = object : BaseAdapter() {
        private fun lista() = chat?.categorias?.getOrNull(categoriaActual)?.emojis ?: emptyList()
        override fun getCount() = lista().size
        override fun getItem(i: Int) = lista()[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val e = lista()[i]
            val cat = chat?.categorias?.getOrNull(categoriaActual)
            val bloqueado = cat?.bloqueada == true || e.bloqueado
            if (e.imagen == null) {
                return TextView(act).apply { text = e.id; textSize = 26f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)) }
            }
            val iv = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(8), dp(8), dp(8), dp(8)); alpha = if (bloqueado) 0.35f else 1f }
            val b = bitmapDe(e.imagen)
            if (b != null) iv.setImageBitmap(b)
            iv.layoutParams = AbsListView.LayoutParams(-1, dp(52))
            return iv
        }
    }

    private fun insertarEmoji(e: ChatEnVivo.Emoji, cat: ChatEnVivo.Categoria?) {
        if (cat?.bloqueada == true || e.bloqueado) {
            android.widget.Toast.makeText(act, cat?.aviso ?: "Únete al canal para usar este emoji", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val pos = caja.selectionStart.coerceAtLeast(0)
        if (e.imagen == null) { caja.text.insert(pos, e.id); return }
        val b = bitmapDe(e.imagen) ?: return
        val d = BitmapDrawable(act.resources, b); val lado = dp(22); d.setBounds(0, 0, lado, lado)
        val s = SpannableString("\uFFFC"); s.setSpan(EmojiSpan(d, e.id), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        caja.text.insert(pos, s)
    }

    /** Abre o cierra el selector de emojis (sustituye al teclado mientras está abierto). */
    private fun alternarSelector() {
        val c = chat ?: return
        if (selector.visibility == View.VISIBLE) { selector.visibility = View.GONE; return }
        if (c.categorias.isEmpty()) { android.widget.Toast.makeText(act, "Los emojis no están disponibles ahora", android.widget.Toast.LENGTH_SHORT).show(); return }
        (act.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(caja.windowToken, 0)
        construirPestanasEmoji()
        selector.visibility = View.VISIBLE
        adaptadorEmoji.notifyDataSetChanged()
    }

    private fun construirPestanasEmoji() {
        pestanasEmoji.removeAllViews()
        val cats = chat?.categorias ?: return
        cats.forEachIndexed { i, cat ->
            val t = TextView(act).apply {
                text = cat.icono; textSize = 20f; gravity = Gravity.CENTER; setPadding(dp(14), dp(6), dp(14), dp(6))
                alpha = if (i == categoriaActual) 1f else 0.5f; contentDescription = cat.titulo
                if (i == categoriaActual) background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor((0x22 shl 24) or Edicion.ACENTO_RGB) }
                setOnClickListener { categoriaActual = i; construirPestanasEmoji(); adaptadorEmoji.notifyDataSetChanged(); rejilla.setSelection(0) }
            }
            pestanasEmoji.addView(t, LinearLayout.LayoutParams(-2, -2))
        }
    }

    init {
        cabecera.apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val atras = TextView(act).apply {
            text = "←"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(color(R.color.mar_texto)); contentDescription = "Cerrar el chat"
            setOnClickListener { cerrar(); alCerrar() }
        }
        tabComentarios.apply {
            text = "Comentarios"; textSize = 15f; setTextColor(color(R.color.mar_texto_suave)); maxLines = 1; setPadding(dp(8), 0, dp(14), 0)
            setOnClickListener { alIrAComentarios?.invoke() }
        }
        titulo.apply { textSize = 15f; setTypeface(null, Typeface.BOLD); setTextColor(color(R.color.mar_acento)); maxLines = 1 }
        cabecera.addView(atras, LinearLayout.LayoutParams(dp(48), dp(48)))
        cabecera.addView(tabComentarios, LinearLayout.LayoutParams(-2, -2))
        cabecera.addView(titulo, LinearLayout.LayoutParams(0, -2, 1f))
        vista.addView(cabecera, LinearLayout.LayoutParams(-1, dp(48)))

        filtro.apply {
            textSize = 13f; setTextColor(color(R.color.mar_texto)); gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            background = Estilo.tarjetaCristal(act, 3, 0, 0); setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { elegirFiltro() }
        }
        vista.addView(filtro, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12); bottomMargin = dp(4) })

        estado.apply { textSize = 13f; setTextColor(color(R.color.mar_texto_suave)); gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10)); visibility = View.GONE }
        vista.addView(estado, LinearLayout.LayoutParams(-1, -2))

        lista.apply { adapter = adaptador; divider = null; isVerticalScrollBarEnabled = false; transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL; setSelector(android.R.color.transparent) }
        lista.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView, s: Int) {}
            override fun onScroll(v: AbsListView, primero: Int, visibles: Int, total: Int) { if (alFinal()) irAlFinal.visibility = View.GONE }
        })
        irAlFinal.apply {
            text = "↓  Mensajes nuevos"; textSize = 13f; setTextColor(color(R.color.mar_texto)); gravity = Gravity.CENTER; visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(color(R.color.pastel_lila))
                setStroke(maxOf(1, dp(1)), color(R.color.mar_borde))
            }
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { lista.setSelection(mensajes.size - 1); visibility = View.GONE }
        }
        val marcoLista = FrameLayout(act)
        marcoLista.addView(lista, FrameLayout.LayoutParams(-1, -1))
        marcoLista.addView(irAlFinal, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        vista.addView(marcoLista, LinearLayout.LayoutParams(-1, 0, 1f))

        composer.apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(6), dp(12), dp(8)) }
        aviso.apply {
            text = "Vincula tu cuenta para escribir en el chat"; textSize = 14f; gravity = Gravity.CENTER; setTextColor(color(R.color.mar_texto_suave))
            background = Estilo.tarjetaCristal(act, 3, 0, 0); setPadding(dp(16), dp(12), dp(16), dp(12)); visibility = View.GONE
            setOnClickListener { vincularCuenta() }
        }
        val fila = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = "fila" }
        caja.apply {
            hint = "Chatea…"; textSize = 14f; maxLines = 3; setTextColor(color(R.color.mar_texto)); setHintTextColor(color(R.color.mar_texto_suave))
            background = Estilo.tarjetaCristal(act, 3, 0, 0); setPadding(dp(16), dp(10), dp(16), dp(10))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(android.text.InputFilter.LengthFilter(200))
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEND) { enviar(); true } else false }
        }
        val btn = ImageView(act).apply {
            setImageResource(R.drawable.ic_mus_next); setColorFilter(color(R.color.mar_acento)); setPadding(dp(10), dp(10), dp(10), dp(10)); contentDescription = "Enviar"
            setOnClickListener { enviar() }
        }
        val btnEmoji = TextView(act).apply {
            text = "😊"; textSize = 22f; gravity = Gravity.CENTER; contentDescription = "Emojis"
            setOnClickListener { alternarSelector() }
        }
        caja.setOnClickListener { selector.visibility = View.GONE }
        caja.setOnFocusChangeListener { _, f -> if (f) selector.visibility = View.GONE }
        fila.addView(btnEmoji, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(4) })
        fila.addView(caja, LinearLayout.LayoutParams(0, -2, 1f))
        fila.addView(btn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) })
        selector.apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val barra = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false }
        barra.addView(pestanasEmoji)
        selector.addView(barra, LinearLayout.LayoutParams(-1, -2))
        rejilla.apply {
            numColumns = 7; adapter = adaptadorEmoji; verticalSpacing = dp(2); setSelector(android.R.color.transparent)
            setOnItemClickListener { _, _, i, _ ->
                val cat = chat?.categorias?.getOrNull(categoriaActual)
                cat?.emojis?.getOrNull(i)?.let { insertarEmoji(it, cat) }
            }
        }
        selector.addView(rejilla, LinearLayout.LayoutParams(-1, dp(210)))
        composer.addView(selector, LinearLayout.LayoutParams(-1, -2))
        composer.addView(aviso, LinearLayout.LayoutParams(-1, -2))
        composer.addView(fila, LinearLayout.LayoutParams(-1, -2))
        vista.addView(composer, LinearLayout.LayoutParams(-1, -2))

        // Deslizar hacia la derecha vuelve a los comentarios (solo debajo del video; en pantalla completa no hay comentarios)
        vista.alDeslizar = { dir -> if (dir > 0 && !lateral && chat?.repeticion == true) alIrAComentarios?.invoke() }
        aplicarFondo()
    }

    private fun etiquetaFiltro(c: ChatEnVivo.Chat): String =
        (c.opciones.firstOrNull { it.token == c.inicial } ?: c.opciones.firstOrNull { it.elegida } ?: c.opciones.first()).titulo + "  ▾"

    private fun elegirFiltro() {
        val c = chat ?: return
        val ops = c.opciones
        DialogoCasa(act).setTitle("Ver el chat").setItems(ops.map { it.titulo }.toTypedArray()) { _, i ->
            val o = ops.getOrNull(i) ?: return@setItems
            if (o.token == c.inicial) return@setItems
            c.elegir(o)
            gen++; consultando = false
            mensajes.clear(); pendientes.clear(); vistos.clear(); adaptador.notifyDataSetChanged()
            irAlFinal.visibility = View.GONE
            estado.text = "Cargando el chat…"; estado.visibility = View.VISIBLE
            filtro.text = etiquetaFiltro(c)
            ultimaPos = posicion(); reiniciar = false
            consultar(true)
        }.show()
    }

    private fun alFinal() = mensajes.isEmpty() || lista.lastVisiblePosition >= mensajes.size - 1

    private fun aplicarFondo() {
        vista.setBackgroundColor(if (lateral) Estilo.lechoso(0xEB) else color(R.color.mar_fondo))
    }

    /** Vertical (debajo del video, con pestañas) o lateral (pantalla completa, sin comentarios). */
    fun modoLateral(v: Boolean) { lateral = v; actualizarPestana(); aplicarFondo() }

    /** «Comentarios» solo existe junto al chat de una repetición; en un directo solo hay chat. */
    private fun actualizarPestana() { tabComentarios.visibility = if (!lateral && chat?.repeticion == true) View.VISIBLE else View.GONE }

    fun abrir(c: ChatEnVivo.Chat) {
        gen++
        chat = c
        mensajes.clear(); pendientes.clear(); vistos.clear(); adaptador.notifyDataSetChanged()
        irAlFinal.visibility = View.GONE
        titulo.text = if (c.repeticion) "Chat de la repetición" else "Chat en vivo"
        actualizarPestana()
        if (c.opciones.size > 1) { filtro.text = etiquetaFiltro(c); filtro.visibility = View.VISIBLE } else filtro.visibility = View.GONE
        estado.text = "Cargando el chat…"; estado.visibility = View.VISIBLE
        ultimaPos = posicion(); reiniciar = false; consultando = false
        vista.visibility = View.VISIBLE
        actualizarComposer()
        h.removeCallbacksAndMessages(null)
        consultar(true)
        h.postDelayed(tick, 250)
    }

    fun cerrar() {
        selector.visibility = View.GONE
        gen++
        h.removeCallbacksAndMessages(null)
        consultando = false
        vista.visibility = View.GONE
        chat = null
    }

    /** Se llama cuando cambia la sesión vinculada o llegan los datos para escribir. */
    fun actualizarComposer() {
        val c = chat
        if (c == null || c.repeticion) { composer.visibility = View.GONE; return }
        composer.visibility = View.VISIBLE
        val vinculada = CuentaGoogle.vinculada(act, perfilActual()) && !CuentaGoogle.caducada(act, perfilActual())
        aviso.visibility = if (vinculada) View.GONE else View.VISIBLE
        composer.findViewWithTag<View>("fila").visibility = if (vinculada) View.VISIBLE else View.GONE
    }

    private fun perfilActual(): String =
        try { act.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal" } catch (_: Throwable) { "principal" }

    // ---------------------------------------------------------------- lectura periódica
    private fun consultar(primera: Boolean = false) {
        val c = chat ?: return
        if (consultando) return
        // En una repetición no se lee más allá de un minuto por delante de la reproducción
        if (c.repeticion && !reiniciar && pendientes.isNotEmpty() && pendientes.last().desdeMs > posicion() + 60000) {
            h.postDelayed({ consultar() }, 3000); return
        }
        consultando = true
        val g = gen
        val reinicio = reiniciar
        reiniciar = false
        val pos = posicion()
        Thread {
            val lote = ChatEnVivo.leer(act, c, pos, reinicio)
            act.runOnUiThread {
                if (g != gen) return@runOnUiThread
                consultando = false
                if (lote == null) {
                    if (mensajes.isEmpty() && pendientes.isEmpty()) { estado.text = "No se pudo cargar el chat. Reintentando…"; estado.visibility = View.VISIBLE }
                    h.postDelayed({ consultar() }, 6000)
                    return@runOnUiThread
                }
                if (lote.eliminados.isNotEmpty()) {
                    mensajes.removeAll { it.id in lote.eliminados }; pendientes.removeAll { it.id in lote.eliminados }
                    adaptador.notifyDataSetChanged()
                }
                var entran = lote.mensajes
                if (c.repeticion) {
                    // Como en la página: al llegar a un punto se ven los últimos mensajes anteriores a él; el resto espera su instante
                    val previos = entran.filter { it.desdeMs <= pos }.takeLast(25)
                    entran = previos + entran.filter { it.desdeMs > pos }
                }
                for (m in entran) if (m.id.isBlank() || vistos.add(m.id)) pendientes.addLast(m)
                if (c.repeticion) {
                    // Los previos van primero y salen enseguida; si algo quedó atrás, se libera de una vez
                    val salen = ArrayList<ChatEnVivo.Mensaje>()
                    while (pendientes.isNotEmpty() && pendientes.first().desdeMs <= pos) salen.add(pendientes.removeFirst())
                    if (salen.isNotEmpty()) añadir(salen)
                }
                actualizarComposer()
                if (lote.terminado && !c.repeticion) {
                    estado.text = "El directo terminó"; estado.visibility = View.VISIBLE
                    return@runOnUiThread
                }
                if (mensajes.isEmpty()) {
                    estado.text = if (c.repeticion) "Sin mensajes en este punto" else "Aún no hay mensajes"
                    estado.visibility = View.VISIBLE
                }
                h.postDelayed({ consultar() }, if (c.repeticion) 4000L else lote.esperaMs)
            }
        }.start()
    }

    // ---------------------------------------------------------------- liberar mensajes hacia la lista
    private val tick = object : Runnable {
        override fun run() {
            val c = chat ?: return
            try {
                if (c.repeticion) {
                    val pos = posicion()
                    if (pos < ultimaPos - 2000 || pos > ultimaPos + 20000) {
                        // Salto: se vacía todo y se vuelve a leer desde el nuevo punto
                        mensajes.clear(); pendientes.clear(); vistos.clear(); adaptador.notifyDataSetChanged()
                        estado.visibility = View.GONE
                        reiniciar = true; consultando = false
                        gen++; consultar()
                    }
                    ultimaPos = pos
                    val salen = ArrayList<ChatEnVivo.Mensaje>()
                    while (pendientes.isNotEmpty() && pendientes.first().desdeMs <= pos) salen.add(pendientes.removeFirst())
                    if (salen.isNotEmpty()) añadir(salen)
                } else if (pendientes.isNotEmpty()) {
                    val n = maxOf(1, pendientes.size / 4)
                    val salen = ArrayList<ChatEnVivo.Mensaje>()
                    repeat(n) { if (pendientes.isNotEmpty()) salen.add(pendientes.removeFirst()) }
                    añadir(salen)
                }
            } catch (_: Throwable) {}
            if (chat != null) h.postDelayed(this, 250)
        }
    }

    private fun añadir(nuevos: List<ChatEnVivo.Mensaje>) {
        if (nuevos.isEmpty()) return
        estado.visibility = View.GONE
        val alFinalAntes = alFinal()
        mensajes.addAll(nuevos)
        while (mensajes.size > 300) mensajes.removeAt(0)
        adaptador.notifyDataSetChanged()
        if (alFinalAntes) lista.setSelection(mensajes.size - 1) else irAlFinal.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- escribir
    private fun enviar() {
        val c = chat ?: return
        val ed: Editable = caja.text
        val segmentos = ArrayList<ChatEnVivo.Segmento>()
        var desde = 0
        for (sp in ed.getSpans(0, ed.length, EmojiSpan::class.java).sortedBy { ed.getSpanStart(it) }) {
            val a = ed.getSpanStart(sp); val b = ed.getSpanEnd(sp)
            if (a > desde) segmentos.add(ChatEnVivo.Segmento(ed.subSequence(desde, a).toString(), null))
            segmentos.add(ChatEnVivo.Segmento(null, sp.emojiId))
            desde = b
        }
        if (desde < ed.length) segmentos.add(ChatEnVivo.Segmento(ed.subSequence(desde, ed.length).toString(), null))
        if (segmentos.all { it.emojiId == null && it.texto.isNullOrBlank() }) return
        selector.visibility = View.GONE
        caja.isEnabled = false
        Thread {
            val error = ChatEnVivo.enviar(act, c, segmentos)
            act.runOnUiThread {
                caja.isEnabled = true
                if (error == null) caja.setText("") else android.widget.Toast.makeText(act, error, android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    // ---------------------------------------------------------------- cada fila
    private fun textoDe(m: ChatEnVivo.Mensaje, sobreColor: Boolean): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        val lado = dp(20)
        val colorAutor = if (sobreColor) Color.WHITE else when (m.rol) {
            ChatEnVivo.ROL_DUENO -> color(R.color.mar_acento)
            ChatEnVivo.ROL_MODERADOR -> color(R.color.mar_acento_claro)
            ChatEnVivo.ROL_MIEMBRO -> color(R.color.mar_texto)
            else -> color(R.color.mar_texto_suave)
        }
        val i0 = sb.length
        sb.append(m.autor)
        sb.setSpan(ForegroundColorSpan(colorAutor), i0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), i0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (m.insignia != null) { sb.append(" "); val p = sb.length; sb.append("￼"); sb.setSpan(imagenSpan(m.insignia, dp(16)), p, p + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        if (m.rol == ChatEnVivo.ROL_MODERADOR || m.rol == ChatEnVivo.ROL_DUENO) sb.append(if (m.rol == ChatEnVivo.ROL_DUENO) " ★" else " 🔧")
        if (m.tipo == ChatEnVivo.TIPO_APORTE && !m.monto.isNullOrBlank()) sb.append("  ").append(m.monto)
        sb.append("  ")
        val colorTexto = if (sobreColor) Color.WHITE else color(R.color.mar_texto)
        for (parte in m.partes) {
            val p = sb.length
            if (parte.imagen != null) {
                sb.append("￼"); sb.setSpan(imagenSpan(parte.imagen, lado), p, p + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                sb.append(parte.texto); sb.setSpan(ForegroundColorSpan(colorTexto), p, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    private fun filaDe(m: ChatEnVivo.Mensaje): View {
        val fila = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(5), dp(12), dp(5)) }
        val foto = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; setBackgroundColor(color(R.color.mar_borde))
            outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height) } }
        }
        cargarImagen(foto, m.foto)
        fila.addView(foto, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10); topMargin = dp(2) })

        val conFondo = m.tipo != ChatEnVivo.TIPO_TEXTO
        val t = TextView(act).apply { textSize = 13.5f; text = textoDe(m, conFondo); setLineSpacing(0f, 1.1f) }
        if (conFondo) {
            val fondo = if (m.tipo == ChatEnVivo.TIPO_APORTE && m.colorFondo != 0) m.colorFondo or 0xFF000000.toInt() else (0xFF shl 24) or Edicion.RESALTE_RGB
            t.background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(fondo) }
            t.setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        fila.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        return fila
    }

    companion object {
        private val http: OkHttpClient by lazy { OkHttpClient() }
    }
}
