package app.seaofproblems

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi

/**
 * T6b — Los Ajustes de SOP en la TV nueva. Se abren desde las dos entradas de SOP al pie del riel: «Iniciar sesión» (o el nombre
 * de la cuenta vinculada), que abre Cuenta, y «Ajustes de SOP». Con los colores de las hojas del teléfono y el tema del perfil.
 *
 * - Cuenta: vincular la cuenta de Google por la puerta de SOP (la misma del teléfono: su pantalla de iniciar sesión, y al validar
 *   se traen suscripciones e historial), o desvincularla. La interfaz de la TV sigue como invitado (apartado 7 del diseño).
 * - Reproducción: la calidad preferida del perfil y qué hacer con los patrocinios (saltarlos solos o preguntar con un botón de 5 s).
 * - Contenido: «Ocultar Shorts» y «Ocultar En directo», los mismos interruptores del perfil que el teléfono.
 * - Ecualizador: encenderlo y elegir un preajuste (los mismos ajustes del perfil que el teléfono).
 * - Acerca de: la versión y el vigía de la TV nueva.
 *
 * Lo que cambia lo que pinta la página (la cuenta del riel, lo que se oculta) recarga la TV nueva al volver ([cambioQueRecarga]).
 */
@OptIn(UnstableApi::class)
class TvAjustesActivity : AppCompatActivity() {

    companion object {
        const val SECCION = "seccion"
        /** La TV nueva se recarga al volver: la entrada de la cuenta del riel o lo oculto cambiaron. */
        @Volatile var cambioQueRecarga = false
        private val CALIDADES = listOf(0, 2160, 1440, 1080, 720, 480, 360)
        const val PREF_PREGUNTAR = "tv_patrocinios_preguntar"
    }

    private class Colores(val fondo: Int, val superficie: Int, val texto: Int, val suave: Int, val acento: Int) {
        val foco: Int get() = (acento and 0x00FFFFFF) or 0x1F000000
    }

    private lateinit var c: Colores
    private lateinit var titulo: TextView
    private lateinit var lista: LinearLayout
    private lateinit var scroll: ScrollView
    private var pagina = "raiz"
    private val pila = ArrayList<Pair<String, String?>>()   // las páginas de antes y la fila que tenía el foco
    private var focoAlVolver: String? = null
    private val pid by lazy { TvFlujo.perfilActivo(this) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val oscuro = Tema.oscuroAhora(Tema.modoDe(this, pid))
        val ct = createConfigurationContext(android.content.res.Configuration(resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (oscuro) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO)
        })
        c = Colores(ct.getColor(R.color.mar_fondo), ct.getColor(R.color.mar_superficie), ct.getColor(R.color.mar_texto),
            ct.getColor(R.color.mar_texto_suave), ct.getColor(R.color.mar_acento))
        window.setBackgroundDrawable(ColorDrawable(c.fondo))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val raiz = FrameLayout(this).apply { setBackgroundColor(c.fondo) }
        val columna = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(40), 0, dp(24)) }
        titulo = TextView(this).apply { setTextColor(c.texto); textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(8), 0, dp(8), dp(16)) }
        columna.addView(titulo)
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false }
        lista = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply { setColor(c.superficie); cornerRadius = dp(20).toFloat() }
        }
        scroll.addView(lista)
        columna.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        raiz.addView(columna, FrameLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
        setContentView(raiz)
        when (intent?.getStringExtra(SECCION)) {
            "momentos" -> if (MomentosGuardados.disponible(this)) pagina = "momentos"
            "inicio_tv" -> if (TvInicio.personalizacionDisponible(this)) pagina = "inicio_tv"
        }
        pintar()
    }

    override fun onResume() {
        super.onResume()
        if (::lista.isInitialized) pintar(mantenerFoco = true)
    }

    // ---------------------------------------------------------------- navegación entre páginas

    private fun ir(p: String, raizDebajo: Boolean = false) {
        if (raizDebajo) pila.add("raiz" to null)
        else pila.add(pagina to (currentFocus as? Fila)?.titulo)
        pagina = p
        focoAlVolver = null
        pintar()
    }

    private fun atras() {
        if (pila.isEmpty()) { finish(); return }
        val (p, foco) = pila.removeAt(pila.size - 1)
        pagina = p
        focoAlVolver = foco
        pintar()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP) atras()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    // ---------------------------------------------------------------- las páginas

    private var focoTagPendiente: String? = null

    private fun pintar(mantenerFoco: Boolean = false) {
        val focoViejo = if (mantenerFoco) currentFocus else null
        val antes = (focoViejo as? Fila)?.titulo
        val tagAntes = focoTagPendiente ?: (focoViejo?.tag as? String)
        focoTagPendiente = null
        lista.removeAllViews()
        when (pagina) {
            "raiz" -> paginaRaiz()
            "reproduccion" -> paginaReproduccion()
            "contenido" -> paginaContenido()
            "ecualizador" -> paginaEcualizador()
            "rendimiento" -> paginaRendimiento()
            "inicio_tv" -> paginaInicioTv()
            "momentos" -> paginaMomentos()
            "acerca" -> paginaAcerca()
        }
        val destinoPorTag = tagAntes?.let { t ->
            lista.findViewWithTag<View>(t)?.takeIf { it.isFocusable && it.isShown }
                ?: t.substringAfterLast('_', "").takeIf { it.isNotEmpty() }
                    ?.let { id -> lista.findViewWithTag<View>("inicio_toggle_$id")?.takeIf { it.isFocusable } }
        }
        if (destinoPorTag != null) {
            focoAlVolver = null
            destinoPorTag.requestFocus()
        } else {
            val quiero = antes ?: focoAlVolver
            focoAlVolver = null
            val filas = (0 until lista.childCount).map { lista.getChildAt(it) }.filterIsInstance<Fila>()
            val destino = filas.firstOrNull { it.titulo == quiero } ?: filas.firstOrNull { it.marcada } ?: filas.firstOrNull()
            destino?.requestFocus()
        }
        if (!mantenerFoco) scroll.scrollTo(0, 0)
    }

    private fun ajustes() = TvFlujo.prefsPerfil(this, "ajustes")

    private fun paginaRaiz() {
        titulo.text = "Ajustes de SOP"
        if (Tv.esTv(this)) {
            if (TvInicio.personalizacionDisponible(this)) {
                fila(R.drawable.ic_op_cuadricula, "Inicio a tu manera", valor = valorInicioTv(), flecha = true) { ir("inicio_tv") }
            }
            if (MomentosGuardados.disponible(this)) {
                fila(R.drawable.ic_op_fijar, "Momentos guardados", valor = valorMomentos(), flecha = true) { ir("momentos") }
            }
        }
        fila(R.drawable.ic_op_calidad, "Reproducción", valor = valorCalidad(), flecha = true) { ir("reproduccion") }
        val oc = listOfNotNull(if (ajustes().getBoolean("ocultar_shorts", false)) "Shorts" else null,
            if (ajustes().getBoolean("ocultar_directo", false)) "En directo" else null)
        fila(R.drawable.ic_op_ojo, "Contenido", valor = if (oc.isEmpty()) "Todo a la vista" else "Ocultos: " + oc.joinToString(" y "), flecha = true) { ir("contenido") }
        fila(R.drawable.ic_op_ecualizador, "Ecualizador", valor = valorEcualizador(), flecha = true) { ir("ecualizador") }
        fila(R.drawable.ic_op_velocidad, "Rendimiento", valor = if (TvRendimiento.activo(this)) "Modo rendimiento" else "Normal", flecha = true) { ir("rendimiento") }
        fila(R.drawable.ic_op_herramienta, "Acerca de", valor = "Versión " + version(), flecha = true) { ir("acerca") }
    }

    private fun valorCalidad(): String = ajustes().getInt("altura", 0).takeIf { it > 0 }?.let { "Calidad: ${it}p" } ?: "Calidad: Automática"

    private fun paginaReproduccion() {
        titulo.text = "Reproducción"
        seccion("Calidad preferida")
        val alt = ajustes().getInt("altura", 0)
        for (q in CALIDADES) {
            fila(null, if (q == 0) "Automática" else "${q}p", marcada = q == alt, radio = true) {
                ajustes().edit().apply { if (q == 0) remove("altura") else putInt("altura", q) }.apply()
                pintar(mantenerFoco = true)
            }
        }
        nota("Si el video o este aparato no llegan a esa calidad, suena la más cercana por debajo. En el reproductor, Ajustes → " +
            "Calidad la cambia solo para un video.")
        seccion("Al terminar un video")
        val auto = ajustes().getBoolean("autoplay_videos", false)
        fila(null, "Reproducción automática", sub = "Tras una cuenta atrás suena lo primero de «A continuación»", interruptor = auto) {
            ajustes().edit().putBoolean("autoplay_videos", !auto).apply(); pintar(mantenerFoco = true)
        }
        nota("Sin ella, el video termina en «A continuación» para que elijas. Cualquier tecla para la cuenta atrás. Es el mismo " +
            "ajuste de tu perfil que en el teléfono.")
        // Pieza M: la vista previa en las listas (las dos ediciones)
        val previa = TvPrevia.activa(this)
        fila(null, "Vista previa en las listas", sub = "Quieto sobre una canción de una lista, un álbum o un mix, suena sola", interruptor = previa) {
            ajustes().edit().putBoolean(TvPrevia.PREF, !previa).apply(); pintar(mantenerFoco = true)
        }
        nota("A los 2 segundos suena la canción en la que te quedas y su carátula queda de fondo; al acabar sigue la siguiente. " +
            "OK la abre desde ese punto y Atrás la para.")
        if (false) {
            seccion("Sonido")
            sonidoAvanzado("Volumen estable", "Un anuncio o una explosión no suben de golpe y un diálogo bajo se oye", Ecualizador.VOLUMEN_ESTABLE)
            sonidoAvanzado("Voces claras", "Realza las voces y los diálogos sobre la música y los efectos", Ecualizador.VOCES_CLARAS)
            sonidoAvanzado("Volumen de noche", "De 22:00 a 07:00 suaviza golpes y explosiones manteniendo audible el diálogo suave", "volumen_noche")
            nota("Valen para todo lo que suena en este aparato, videos y música. Vienen apagados.")
            seccion("Imagen")
            val luz = ajustes().getBoolean(Iluminacion.PREF, false)
            fila(null, "Iluminación cinematográfica", sub = "Los colores del borde del video llenan las franjas negras de los lados", interruptor = luz) {
                ajustes().edit().putBoolean(Iluminacion.PREF, !luz).apply()
                pintar(mantenerFoco = true)
            }
            nota("Se nota en los Shorts y en los videos que no ocupan toda la pantalla. Viene apagada: toma una imagen pequeña " +
                "del video más o menos una vez por segundo. Vale desde el próximo video que abras." +
                (if (TvRendimiento.activo(this)) " Ahora no se enciende: el Modo rendimiento la apaga." else ""))
            // Bloque 2, piezas 4 y 5: el celular controla esta TV y le envía videos
            seccion("Control desde el celular")
            val ctl = Edicion.controlTvEncendido(this)
            fila(null, "Control desde el celular", sub = "Un celular con SOP controla esta pantalla y le envía videos", interruptor = ctl) {
                Edicion.fijarControlTv(this, !ctl)
                pintar(mantenerFoco = true)
            }
            if (ctl) {
                Edicion.controlTvTexto(this).takeIf { it.isNotEmpty() }?.let { nota(it) }
                fila(null, "Nuevo código para navegador", sub = "Cierra las sesiones web actuales y genera otro código de 4 cifras") {
                    Edicion.rotarCodigoWeb(this); pintar(mantenerFoco = true)
                }
                fila(null, "Olvidar los celulares vinculados", sub = "Cada uno tendrá que escribir otra vez el código que sale en la pantalla") {
                    Edicion.olvidarCelulares(this); pintar(mantenerFoco = true)
                }
            }
            nota("Viene apagado. Encendido, esta pantalla escucha en la red de tu casa mientras SOP está abierta. En el celular: Perfil → " +
                "«Control remoto de la pantalla». La primera vez, arriba a la derecha de la pantalla sale un código de 4 cifras que se escribe " +
                "en el celular.")
        }
        seccion("Patrocinios y otros tramos")
        val preguntar = ajustes().getBoolean(PREF_PREGUNTAR, false)
        fila(null, "Saltarlos solos", marcada = !preguntar, radio = true) {
            ajustes().edit().putBoolean(PREF_PREGUNTAR, false).apply(); pintar(mantenerFoco = true)
        }
        fila(null, "Preguntar antes", marcada = preguntar, radio = true) {
            ajustes().edit().putBoolean(PREF_PREGUNTAR, true).apply(); pintar(mantenerFoco = true)
        }
        nota("Con «Preguntar antes», al llegar a un patrocinio (o una intro, un final…) sale un botón «Omitir» durante 5 s: OK lo " +
            "salta; si no lo pulsas, el tramo suena.")
    }

    /** «Volumen estable» y «Voces claras» (SOP): se guardan en el perfil y el motor de audio los toma al momento. */
    private fun sonidoAvanzado(t: String, sub: String, clave: String) {
        val on = ajustes().getBoolean(clave, false)
        fila(null, t, sub = sub, interruptor = on) {
            ajustes().edit().putBoolean(clave, !on).apply()
            Ecualizador.cargarSonidoAvanzado(ajustes())
            pintar(mantenerFoco = true)
        }
    }

    private fun paginaContenido() {
        titulo.text = "Contenido"
        interruptor("Ocultar Shorts", "Se quitan del riel, de Inicio y de los estantes", "ocultar_shorts")
        interruptor("Ocultar En directo", "Se quitan del riel, de Inicio y de los estantes", "ocultar_directo")
        nota("Son los mismos interruptores de tu perfil que en el teléfono. La pantalla se recarga al volver para apliSOP.")
    }

    private fun interruptor(t: String, sub: String, clave: String) {
        val on = ajustes().getBoolean(clave, false)
        fila(null, t, sub = sub, interruptor = on) {
            ajustes().edit().putBoolean(clave, !on).apply()
            cambioQueRecarga = true
            pintar(mantenerFoco = true)
        }
    }

    private fun valorInicioTv(): String {
        if (!TvInicio.personalizacionDisponible(this)) return ""
        val cfg = TvInicio.configFilas(this)
        val ocultas = cfg.count { !it.visible }
        return if (ocultas == 0) "Todas visibles" else "$ocultas oculta" + if (ocultas == 1) "" else "s"
    }

    private fun valorMomentos(): String {
        if (!MomentosGuardados.disponible(this)) return ""
        val n = MomentosGuardados.listar(this).size
        return when (n) {
            0 -> "Vacío"
            1 -> "1 guardado"
            else -> "$n guardados"
        }
    }

    private fun fondoEnfocable(): StateListDrawable = StateListDrawable().apply {
        val d = resources.displayMetrics.density
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            setColor(c.foco); cornerRadius = 12 * d; setStroke(dp(3), c.acento)
        })
        addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 12 * d })
    }

    private fun paginaInicioTv() {
        titulo.text = "Inicio a tu manera"
        if (!TvInicio.personalizacionDisponible(this)) return
        nota("Pulsa OK sobre una fila para ocultarla o mostrarla en el Inicio. Con las flechas puedes subir o bajar su orden en este televisor.")
        val cfg = TvInicio.configFilas(this)
        for ((idx, item) in cfg.withIndex()) {
            val filaCont = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val principal = LinearLayout(this).apply {
                tag = "inicio_toggle_${item.id}"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isFocusableInTouchMode = true; isClickable = true
                minimumHeight = dp(56)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = fondoEnfocable()
                alpha = if (item.visible) 1f else 0.58f
                val col = LinearLayout(this@TvAjustesActivity).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(this@TvAjustesActivity).apply {
                    text = "${idx + 1}. ${item.titulo}"
                    setTextColor(c.texto); textSize = 18f; typeface = Typeface.DEFAULT_BOLD
                })
                col.addView(TextView(this@TvAjustesActivity).apply {
                    text = item.descripcion
                    setTextColor(c.suave); textSize = 13f
                })
                addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@TvAjustesActivity).apply {
                    text = if (item.visible) "Visible" else "Oculto"
                    setTextColor(if (item.visible) c.acento else c.suave)
                    textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(10), 0, 0, 0)
                })
                setOnClickListener {
                    TvInicio.alternarFila(this@TvAjustesActivity, item.id)
                    cambioQueRecarga = true
                    focoTagPendiente = "inicio_toggle_${item.id}"
                    pintar(mantenerFoco = true)
                }
            }
            filaCont.addView(principal, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            fun botonOrden(simbolo: String, delta: Int, habilitado: Boolean, tagBtn: String) = TextView(this).apply {
                tag = tagBtn
                text = simbolo
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(if (habilitado) c.texto else c.suave)
                alpha = if (habilitado) 1f else 0.3f
                isFocusable = habilitado; isFocusableInTouchMode = habilitado; isClickable = habilitado
                background = fondoEnfocable()
                if (habilitado) setOnClickListener {
                    TvInicio.moverFila(this@TvAjustesActivity, item.id, delta)
                    cambioQueRecarga = true
                    val destinoIdx = idx + delta
                    focoTagPendiente = if ((delta < 0 && destinoIdx == 0) || (delta > 0 && destinoIdx == cfg.lastIndex)) {
                        "inicio_toggle_${item.id}"
                    } else tagBtn
                    pintar(mantenerFoco = true)
                }
            }
            val btnSubir = botonOrden("↑", -1, idx > 0, "inicio_up_${item.id}")
            val btnBajar = botonOrden("↓", +1, idx < cfg.lastIndex, "inicio_down_${item.id}")
            filaCont.addView(btnSubir, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(6) })
            filaCont.addView(btnBajar, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(4) })
            lista.addView(filaCont, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            })
        }
        fila(R.drawable.ic_op_recargar, "Restablecer orden original", sub = "Vuelve a mostrar todas las filas en el orden inicial") {
            TvInicio.restablecerConfigFilas(this)
            cambioQueRecarga = true
            pintar(mantenerFoco = false)
        }
    }

    private fun paginaMomentos() {
        titulo.text = "Momentos guardados"
        if (!MomentosGuardados.disponible(this)) return
        val items = MomentosGuardados.listar(this)
        if (items.isEmpty()) {
            nota("Todavía no has guardado momentos en este perfil. En el reproductor abre los controles y elige «Guardar momento» para marcar un segundo exacto.")
            return
        }
        nota("Elige un momento para abrir el video en ese segundo exacto, renombrarlo o borrarlo.")
        for (m in items) {
            val tiempo = MomentosGuardados.formatearTiempo(m.segundoMs)
            val sub = listOfNotNull(m.titulo.takeIf { it.isNotBlank() }, m.canal.takeIf { it.isNotBlank() }).joinToString(" · ")
            fila(R.drawable.ic_op_fijar, m.etiqueta, valor = tiempo, sub = sub, flecha = true) {
                MomentosGuardados.mostrarAccionesMomento(this, m) { pintar(mantenerFoco = true) }
            }
        }
        fila(R.drawable.ic_sug_borrar, "Borrar todos los momentos", sub = "Elimina los momentos guardados de este perfil") {
            DialogoCasa(this)
                .setTitle("¿Borrar todos los momentos?")
                .setMessage("Se quitarán ${items.size} momentos guardados de este perfil.")
                .setPositiveButton("Borrar") { _, _ ->
                    MomentosGuardados.limpiarTodo(this)
                    pintar(mantenerFoco = false)
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    private fun paginaRendimiento() {
        titulo.text = "Rendimiento"
        val on = TvRendimiento.activo(this)
        fila(null, "Modo rendimiento", sub = "Para una pantalla que va lenta o se traba", interruptor = on) {
            TvRendimiento.fijar(this, !on)
            cambioQueRecarga = true
            pintar(mantenerFoco = true)
        }
        nota("Encendido, la pantalla se mueve sin animaciones ni sombras y el video no pasa de 1080p. Se ve más sencilla, pero " +
            "responde antes y gasta menos memoria. Es de este aparato: vale para todos los perfiles. La pantalla se recarga al volver.")
    }

    private fun prefsEq() = TvFlujo.prefsPerfil(this, "ecualizador")

    private fun valorEcualizador(): String {
        val p = prefsEq()
        if (!p.getBoolean("encendido", false)) return "Apagado"
        return p.getString("preset_tv", null) ?: "Encendido"
    }

    private fun paginaEcualizador() {
        titulo.text = "Ecualizador"
        val p = prefsEq()
        try { Ecualizador.cargar(p, this) } catch (_: Throwable) { }
        val on = p.getBoolean("encendido", false)
        fila(null, "Ecualizador", sub = "El mismo de tu perfil que en el teléfono", interruptor = on) {
            try { Ecualizador.encender(!on, p) } catch (_: Throwable) { p.edit().putBoolean("encendido", !on).apply() }
            pintar(mantenerFoco = true)
        }
        seccion("Preajuste")
        val actual = p.getString("preset_tv", null)
        for (nombre in Ecualizador.PRESETS.keys) {
            fila(null, nombre, marcada = on && nombre == actual, radio = true) {
                try {
                    Ecualizador.usarPreset(nombre, p)
                    if (!p.getBoolean("encendido", false)) Ecualizador.encender(true, p)
                } catch (_: Throwable) { }
                p.edit().putString("preset_tv", nombre).apply()
                pintar(mantenerFoco = true)
            }
        }
        nota("Las bandas una a una, los graves, los agudos y el balance se ajustan en el teléfono, con el mismo perfil.")
    }

    private fun version(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    private fun paginaAcerca() {
        titulo.text = "Acerca de"
        val pi = try { packageManager.getPackageInfo(packageName, 0) } catch (_: Exception) { null }
        @Suppress("DEPRECATION")
        val codigo = pi?.let { if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong() }
        nota("SOP " + version() + (codigo?.let { " ($it)" } ?: "") + ". La pantalla y el teléfono son la misma app.")
        fila(R.drawable.ic_op_lista, "Vigía de la interfaz nueva", sub = "Cuadros, memoria, el Inicio de SOP y lo que pasó al reproducir") {
            VigiaTvNueva.mostrar(this)
        }
        // E-020: el medidor nativo de cuadros solo se veía desde la pantalla de la TV de siempre; aquí, para el A/B.
        fila(R.drawable.ic_op_lista, "Cuadros lentos al navegar", valor = CuadrosTv.valorAjustes(), sub = "Registro de fluidez del control remoto") {
            CuadrosTv.mostrar(this)
        }
    }

    // ---------------------------------------------------------------- las filas

    private fun seccion(t: String) {
        lista.addView(TextView(this).apply {
            text = t; setTextColor(c.texto); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(12), dp(18), dp(12), dp(6))
        })
    }

    private fun nota(t: String) {
        lista.addView(TextView(this).apply { text = t; setTextColor(c.suave); textSize = 15f; setPadding(dp(12), dp(10), dp(12), dp(10)); setLineSpacing(0f, 1.1f) })
    }

    private fun fila(icono: Int?, t: String, valor: String? = null, sub: String? = null, flecha: Boolean = false, marcada: Boolean = false,
                     radio: Boolean = false, interruptor: Boolean? = null, accion: () -> Unit) {
        lista.addView(Fila(this, c, icono, t, valor, sub, flecha, marcada, radio, interruptor, accion),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
    }

    /** Una fila: icono, título (y su línea de ayuda), valor, y a la derecha la flecha, la marca o el interruptor. */
    private class Fila(ctx: Context, c: Colores, icono: Int?, val titulo: String, valor: String?, sub: String?, flecha: Boolean,
                       val marcada: Boolean, radio: Boolean, interruptor: Boolean?, accion: () -> Unit) : LinearLayout(ctx) {
        init {
            val d = ctx.resources.displayMetrics.density
            fun px(v: Int) = (v * d).toInt()
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true; isFocusableInTouchMode = true; isClickable = true
            minimumHeight = px(56)
            setPadding(px(14), px(10), px(16), px(10))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(c.foco); cornerRadius = 12 * d; setStroke(px(3), c.acento) })
                addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 12 * d })
            }
            if (icono != null || radio) {
                addView(ImageView(ctx).apply {
                    if (icono != null) { setImageResource(icono); setColorFilter(c.texto) }
                    else { setImageResource(R.drawable.ic_op_ok); setColorFilter(c.acento); visibility = if (marcada) View.VISIBLE else View.INVISIBLE }
                }, LayoutParams(px(24), px(24)).apply { marginEnd = px(16) })
            }
            val col = LinearLayout(ctx).apply { orientation = VERTICAL }
            col.addView(TextView(ctx).apply {
                text = titulo; setTextColor(c.texto); textSize = 18f
                if (marcada) typeface = Typeface.DEFAULT_BOLD
            })
            if (sub != null) col.addView(TextView(ctx).apply { text = sub; setTextColor(c.suave); textSize = 14f })
            addView(col, LayoutParams(if (valor != null) LayoutParams.WRAP_CONTENT else 0, LayoutParams.WRAP_CONTENT, if (valor != null) 0f else 1f))
            if (valor != null) {
                addView(TextView(ctx).apply {
                    text = valor; setTextColor(c.suave); textSize = 15f; gravity = Gravity.END
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(16) })
            }
            if (interruptor != null) addView(Interruptor(ctx, interruptor, c), LayoutParams(px(46), px(26)).apply { marginStart = px(16) })
            if (flecha) addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_op_chevron_der); setColorFilter(c.suave) },
                LayoutParams(px(20), px(20)).apply { marginStart = px(8) })
            setOnClickListener { accion() }
        }
    }

    /** El interruptor, como el del teléfono: la pista con el acento si está encendido y la perilla a su lado. */
    private class Interruptor(ctx: Context, private val on: Boolean, private val c: Colores) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat(); val w = width.toFloat()
            p.color = if (on) c.acento else (c.suave and 0x00FFFFFF) or 0x66000000
            r.set(0f, 0f, w, h)
            canvas.drawRoundRect(r, h / 2, h / 2, p)
            p.color = Color.WHITE
            val rad = h / 2 - h * 0.12f
            canvas.drawCircle(if (on) w - h / 2 else h / 2, h / 2, rad, p)
        }
    }
}
