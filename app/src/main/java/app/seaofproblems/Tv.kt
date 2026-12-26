package app.seaofproblems

import android.app.Dialog
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup
import android.view.Window
import android.widget.AbsListView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.WeakHashMap

/**
 * SOP en televisor (Android TV): todo lo de este objeto solo actúa cuando [esTv] es verdadero.
 * En teléfono ninguna función cambia nada (cada entrada sale de inmediato).
 *
 *  · Foco visible: anillo fijo sobre el elemento enfocado.
 *  · Todo lo que se puede tocar también se puede enfocar con el control remoto.
 *  · Presentación a 10 pies: textos de cuerpo desde 18 sp y filas más altas.
 */
object Tv {
    private var cache: Boolean? = null

    fun esTv(ctx: Context): Boolean {
        cache?.let { return it }
        val modo = (ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
        val r = modo == Configuration.UI_MODE_TYPE_TELEVISION ||
            ctx.packageManager.hasSystemFeature("android.software.leanback")
        cache = r
        return r
    }

    /** Márgenes seguros de overscan (dp): 48 a los lados y 27 arriba y abajo. */
    const val MARGEN_LATERAL_DP = 48
    const val MARGEN_VERTICAL_DP = 27
    const val TEXTO_MIN_SP = 18f
    const val FILA_MIN_DP = 56

    private val main = Handler(Looper.getMainLooper())

    /** Última tecla pulsada por el usuario (la anota la actividad): separa foco movido a mano de foco reasignado solo. */
    @Volatile var ultimaTecla = 0L
    private val anillos = WeakHashMap<View, Drawable>()   // vista -> anillo que lleva puesto (en su overlay: poner un primer plano pide un layout y el ListView se pelea con el foco)
    private var focoActual: View? = null
    private val filasAjustadas = WeakHashMap<View, Boolean>()

    private fun dp(v: View, x: Int) = (x * v.resources.displayMetrics.density)

    /** Marca el anillo de foco para poder reconocerlo y barrerlo si algún cambio de pantalla lo dejó pegado. */
    private class AnilloTv : GradientDrawable()

    /** Marco único y grueso (4 dp). Se pinta dentro de los bordes de la propia vista: ningún padre lo recorta. */
    private fun grosor(v: View) = (4 * v.resources.displayMetrics.density).toInt().coerceAtLeast(3)
    private fun ajustar(a: Drawable, v: View) { val m = grosor(v) / 2; a.setBounds(m, m, v.width - m, v.height - m) }

    private fun anillo(v: View): Drawable {
        val d = v.resources.displayMetrics.density
        return AnilloTv().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 4 * d
            setStroke(grosor(v), v.context.getColor(R.color.mar_acento))
            setColor((0x1F shl 24) or Edicion.ACENTO_RGB)
        }
    }

    private fun esCapaSistemaOPlayer(v: View): Boolean {
        if (v.id == R.id.main || v.id == R.id.layoutVer || v.id == com.google.android.material.R.id.touch_outside ||
            v.id == com.google.android.material.R.id.design_bottom_sheet || v.id == com.google.android.material.R.id.coordinator ||
            v.id == com.google.android.material.R.id.container) return true
        val p = v.parent
        if (p is androidx.media3.ui.PlayerView) {
            val nom = try { v.resources.getResourceEntryName(v.id) } catch (_: Throwable) { "" }
            if (nom.startsWith("exo_") && nom != "exo_play_pause" && nom != "exo_prev" && nom != "exo_next") return true
            if (v !is ViewGroup || nom == "exo_overlay" || nom == "exo_content_frame") return true
        }
        return false
    }

    private fun sinAnillo(v: View) =
        v.width <= 0 || v.height <= 0 ||
            v is AbsListView || v is ScrollView || v is HorizontalScrollView || v is androidx.core.widget.NestedScrollView ||
            v is androidx.media3.ui.PlayerView || v is androidx.recyclerview.widget.RecyclerView ||
            esCapaSistemaOPlayer(v) ||
            // un elemento que ocupa casi toda la pantalla (un short) no lleva marco: ya es lo único que se ve
            (v.height > v.resources.displayMetrics.heightPixels * 0.5f && v.width > v.resources.displayMetrics.widthPixels * 0.6f)

    /** Vuelve a pintar el anillo en la vista que tiene el foco (una recomposición de la lista lo pudo quitar). */
    fun reforzar(v: View) { if (v.isFocused) marcar(v, true) }

    /** Limpia marcas de selección/activación/resalte nativo y cualquier anillo colgado al reciclar o inicializar una fila/tarjeta. */
    fun limpiarVistaLista(v: View) {
        if (!esTv(v.context)) return
        v.isSelected = false
        v.isActivated = false
        if (android.os.Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
        if (!v.isFocused && anillos.containsKey(v)) desmarcar(v)
    }

    /** Desactiva selector del sistema y resaltados nativos en cualquier ListView/GridView de TV. */
    fun prepararLista(v: AbsListView) {
        if (!esTv(v.context)) return
        if (android.os.Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
        v.selector = ColorDrawable(Color.TRANSPARENT)
        if (v is android.widget.ListView) {
            v.isDrawSelectorOnTop = false
            if (v.choiceMode != android.widget.ListView.CHOICE_MODE_SINGLE && v.choiceMode != android.widget.ListView.CHOICE_MODE_MULTIPLE) {
                v.choiceMode = android.widget.ListView.CHOICE_MODE_NONE
            }
        }
        v.clipChildren = false; v.clipToPadding = false
        (v.parent as? ViewGroup)?.clipChildren = false
    }

    // El foco solo dibuja el anillo. No interrumpir otras animaciones de la vista.
    private fun desmarcar(v: View) {
        anillos.remove(v)?.let {
            v.overlay.remove(it)
            v.invalidate()
            (v.parent as? View)?.invalidate()
        }
        if (focoActual === v) focoActual = null
    }

    /** Si una vista reciclada conserva el anillo sin tener el foco real, lo retira de inmediato. */
    fun desmarcarSiNoEnfocada(v: View) {
        if (!esTv(v.context)) return
        if (!v.isFocused && anillos.containsKey(v)) desmarcar(v)
    }

    private fun marcar(v: View?, enfocado: Boolean) {
        if (v == null || sinAnillo(v)) {
            if (enfocado) limpiarAnillos()
            return
        }
        if (enfocado) {
            // En todo momento UNA sola vista puede llevar el anillo en la ventana (sin confiar en PFLAG_FOCUSED de vistas separadas por ListView)
            focoActual?.takeIf { it !== v }?.let { desmarcar(it) }
            for (k in anillos.keys.toList()) if (k !== v) desmarcar(k)
            focoActual = v
            v.isSelected = false; v.isActivated = false
            val previo = anillos[v]
            if (android.os.Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false   // sin el resalte por defecto del sistema: el único contorno es el nuestro
            if (previo != null) ajustar(previo, v)
            else { val a = anillo(v); ajustar(a, v); v.overlay.add(a); anillos[v] = a }
        } else {
            desmarcar(v)
        }
    }

    /** Un anillo no puede quedar pegado: si su vista ya no es el foco real, salió de pantalla o pasó a ser contenedor grande, se quita. */
    private fun limpiarAnillos(actual: View? = null) {
        for ((v, a) in anillos.entries.toList()) {
            val valida = !sinAnillo(v) && v.isAttachedToWindow && v.isShown && (if (actual != null) v === actual else v.isFocused)
            if (!valida) desmarcar(v) else ajustar(a, v)
        }
    }

    /** Limpia anillos que no correspondan al foco actual de la ventana (útil al cerrar diálogos o hojas sobre el reproductor). */
    fun limpiarAnillosVentana(window: Window?) {
        if (window == null || !esTv(window.context)) return
        limpiarAnillos(window.currentFocus ?: window.decorView.findFocus())
    }

    /**
     * Pone la ventana (actividad o diálogo) bajo vigilancia de TV.
     * [preferido] devuelve la vista que debe tener el foco cuando no hay ninguno (null = la primera enfocable).
     *
     * P1: la ventana se recorre entera UNA sola vez, en su primera pasada, que deja enganchado cada contenedor ([enganchar]).
     * Desde ahí cada vista nueva se prepara al llegar ([alLlegar]) y el oyente de layout solo coloca el foco inicial
     * ([asegurarFoco]): se suelta en cuanto la pantalla queda asentada o la persona pulsa una tecla. Navegar no recorre el árbol.
     */
    fun vigilar(window: Window, preferido: (() -> View?)? = null) {
        val ctx = window.context
        if (!esTv(ctx)) return
        val decor = window.decorView
        CuadrosTv.observar(window)   // P0: registro de cuadros lentos al navegar (Ajustes → Acerca de)
        var pendiente = false
        val primera = arrayOfNulls<View>(1)   // foco inicial útil: se coloca una vez, la primera vez que hay dónde
        var pasesQuietos = 0
        var preparada = false
        var armadoEn = 0L
        lateinit var alLayout: ViewTreeObserver.OnGlobalLayoutListener
        var armado = false
        fun desarmar() { if (armado) { armado = false; val vto = decor.viewTreeObserver; if (vto.isAlive) vto.removeOnGlobalLayoutListener(alLayout) } }
        val tarea = Runnable {
            pendiente = false
            // La única pasada entera de esta ventana: prepara lo que ya hay y deja los ganchos puestos para lo que llegue después
            if (!preparada) { preparada = true; preparar(decor) }
            limpiarAnillos(decor.findFocus())
            // La persona ya está navegando (y no queda un foco inicial pendiente de colocar): el foco es suyo, se suelta el oyente
            val pedido = autoenfoquePedido && pedidoEn >= ultimaTecla
            if (ultimaTecla > armadoEn && !pedido) { desarmar(); return@Runnable }
            val antes = window.currentFocus
            asegurarFoco(window, preferido, primera)
            // Dos pases seguidos sin mover el foco y sin foco inicial pendiente: la pantalla está asentada
            if (window.currentFocus === antes && !(autoenfoquePedido && pedidoEn >= ultimaTecla)) { if (++pasesQuietos >= 2) desarmar() } else pasesQuietos = 0
        }
        alLayout = ViewTreeObserver.OnGlobalLayoutListener {
            if (!pendiente) { pendiente = true; main.postDelayed(tarea, 150) }
        }
        fun armar() {
            pasesQuietos = 0
            armadoEn = SystemClock.uptimeMillis()
            if (!armado) { armado = true; decor.viewTreeObserver.addOnGlobalLayoutListener(alLayout) }
            if (!pendiente) { pendiente = true; main.postDelayed(tarea, 150) }
        }
        val alFoco = ViewTreeObserver.OnGlobalFocusChangeListener { viejo, nuevo ->
            marcar(viejo, false); marcar(nuevo, true)
            // El selector de las listas (aro alrededor de la fila entera) queda apagado: el único marco es el de la tarjeta
            if (viejo is AbsListView) viejo.selector = ColorDrawable(Color.TRANSPARENT)
            if (nuevo is AbsListView) nuevo.selector = ColorDrawable(Color.TRANSPARENT)
            if (nuevo != null) destrabar(nuevo)
            // El foco se perdió (su vista salió del árbol o se borró): se repone con la misma regla del foco inicial
            if (viejo == null || nuevo == null) armar()
            CuadrosTv.alFoco(window, nuevo)
        }
        decor.viewTreeObserver.addOnGlobalFocusChangeListener(alFoco)
        rearmadores[window] = ::armar
        descartadores[window] = {
            main.removeCallbacks(tarea)
            pendiente = false
            desarmar()
            val vto = decor.viewTreeObserver
            if (vto.isAlive) vto.removeOnGlobalFocusChangeListener(alFoco)
            CuadrosTv.soltar(window)
            for (v in anillos.keys.toList()) {
                if (dentroDe(v, decor)) desmarcar(v)
            }
        }
        armar()
    }

    private val rearmadores = WeakHashMap<Window, () -> Unit>()
    private val descartadores = WeakHashMap<Window, () -> Unit>()

    /** Retira vigilancia y anillos de la ventana de un diálogo que se acaba de cerrar. */
    fun descartarVentana(window: Window?) {
        if (window == null) return
        rearmadores.remove(window)
        descartadores.remove(window)?.invoke()
    }

    /**
     * Una pantalla nueva o una carga pide revisar el foco inicial. Ya no recorre el árbol (las vistas nuevas llegan preparadas
     * por su gancho): solo vuelve a colocar el foco con [asegurarFoco] hasta que la pantalla se asiente o la persona pulse una tecla.
     */
    fun rearmar(window: Window) { rearmadores[window]?.invoke() }

    /**
     * Los datos de una lista cambiaron (una carga o un refresco). Solo hace falta revisar el foco si la persona no ha tocado nada
     * desde que se colocó el foco inicial (el refresco pudo llevarse la tarjeta que lo tenía) o si aún falta colocarlo.
     * Mientras se navega no se arma nada: el foco es de la persona.
     */
    fun rearmar(v: View) {
        if (ultimaTecla >= colocadoEn && !(autoenfoquePedido && pedidoEn >= ultimaTecla)) return
        var c: Context? = v.context
        while (c is android.content.ContextWrapper) { if (c is android.app.Activity) { rearmar(c.window); return }; c = c.baseContext }
    }

    /** Una pantalla nueva (o una búsqueda) pide que el foco caiga solo en su primer elemento útil, una vez. */
    @Volatile private var autoenfoquePedido = false
    @Volatile private var pedidoEn = 0L
    @Volatile private var colocadoEn = 0L
    fun pedirAutoenfoque(window: Window) { autoenfoquePedido = true; pedidoEn = SystemClock.uptimeMillis(); rearmar(window) }

    private fun asegurarFoco(window: Window, preferido: (() -> View?)?, primera: Array<View?>) {
        val decor = window.decorView
        if (!decor.isAttachedToWindow) return
        val actual = window.currentFocus
        val perdido = actual == null || actual === decor || !actual.isAttachedToWindow || !actual.isShown
        // El foco se coloca solo cuando no hay ninguno, la primera vez, o cuando la pantalla lo pidió (carga nueva). Nunca tras una tecla posterior del usuario.
        val pedido = autoenfoquePedido && pedidoEn >= ultimaTecla
        // La tarjeta que se colocó desapareció (el feed se refrescó) y el usuario no tocó nada desde entonces: el sistema habrá puesto el foco en cualquier sitio
        val reemplazada = primera[0]?.isAttachedToWindow == false && ultimaTecla < colocadoEn
        if (preferido != null) {
            val pref = preferido()
            if (pref != null && pref.isShown && pref.isFocusable && pref !== actual && (perdido || primera[0] == null || pedido || reemplazada)) {
                primera[0] = pref; autoenfoquePedido = false; colocadoEn = SystemClock.uptimeMillis(); pref.requestFocus()
            } else if (perdido && pref == null) primeraEnfocable(decor)?.requestFocus()
            return
        }
        if (perdido) primeraEnfocable(decor)?.requestFocus()
    }

    fun primeraEnfocable(v: View): View? {
        if (!v.isShown) return null
        if (v is ViewGroup) {
            if (v.isFocusable && v !is AbsListView && (v.isClickable || v.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS)) return v
            if (v.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS) return null
            for (i in 0 until v.childCount) primeraEnfocable(v.getChildAt(i))?.let { return it }
            return null
        }
        return if (v.isFocusable && v.isEnabled) v else null
    }

    /**
     * Recorre un subárbol: vuelve enfocable lo tocable, agranda textos y alza filas. Ya no lo llama ningún oyente de layout:
     * solo la primera pasada de cada ventana, los puntos de carga que lo piden a propósito y el gancho de cada vista que llega.
     */
    fun preparar(v: View, dentroDeLista: Boolean = false) {
        // Cada vista se prepara UNA vez (otra solo si cambia lo que decide su trato): así no hay escrituras repetidas que pidan más layouts
        val firma = (if (v.isClickable) 1 else 0) or (if (v.visibility == View.GONE) 2 else 0) or
            (if (v is TextView && v.text.isNullOrEmpty()) 4 else 0) or (if (dentroDeLista) 8 else 0) or (if (v.width > 0) 16 else 0)
        if (hechas[v] != firma) { hechas[v] = firma; tratar(v, dentroDeLista) }
        if (v is android.widget.ListView) {
            for (i in 0 until v.childCount) tratarFila(v, v.getChildAt(i), v.firstVisiblePosition + i, profundo = true)
            return
        }
        if (v is AbsListView || v is androidx.recyclerview.widget.RecyclerView) {
            for (i in 0 until v.childCount) {
                val h = v.getChildAt(i)
                limpiarVistaLista(h)
                preparar(h, true)
            }
            return
        }
        if (v is ViewGroup) {
            // Dentro de una tarjeta (una sola parada de foco) nada se vuelve enfocable
            val enLista = dentroDeLista || v is AbsListView || v.tag == "tarjeta"
            for (i in 0 until v.childCount) preparar(v.getChildAt(i), enLista)
        }
    }

    private val hechas = WeakHashMap<View, Int>()

    /** Una fila de ListView: decide si es UNA parada de foco (filas que abren con OnItemClick) y, si [profundo], prepara su interior. */
    private fun tratarFila(lista: android.widget.ListView, fila: View, pos: Int, profundo: Boolean) {
        val cabeceras = lista.headerViewsCount
        val extra = pos < cabeceras || pos >= lista.count - lista.footerViewsCount
        val adapPos = pos - cabeceras
        limpiarVistaLista(fila)
        if (fila.tag == "filaTv" || fila.tag == "estanteTv") { if (profundo) preparar(fila, false) }
        else if (lista.onItemClickListener != null && !extra) {
            if (adapPos >= 0 && lista.adapter?.isEnabled(adapPos) == true) volverFilaEnfocable(lista, fila)
            if (profundo) preparar(fila, true)
        } else if (profundo) preparar(fila, false)
    }

    /**
     * La navegación por tecla de una lista (ListaAgrupable) pide UNA fila: se decide su parada de foco según la posición que ocupa
     * ahora (las filas recicladas cambian de posición) y su interior solo se recorre si nunca se preparó. Coste fijo por tecla.
     */
    fun prepararFila(lista: android.widget.ListView, fila: View) {
        if (!esTv(fila.context)) return
        val pos = try { lista.getPositionForView(fila) } catch (_: Throwable) { -1 }
        if (pos < 0) return
        tratarFila(lista, fila, pos, profundo = !hechas.containsKey(fila))
    }

    /** Las filas montadas de la lista, una a una (sin recorrer el interior de las que ya están preparadas). */
    fun prepararFilas(lista: android.widget.ListView) {
        if (!esTv(lista.context)) return
        for (i in 0 until lista.childCount) prepararFila(lista, lista.getChildAt(i))
    }

    // ---------- P1: cada vista se prepara al llegar, no en pasadas de layout ----------

    private val enganchados = WeakHashMap<ViewGroup, Boolean>()
    private val enganche = object : ViewGroup.OnHierarchyChangeListener {
        override fun onChildViewAdded(parent: View?, child: View?) {
            if (parent is ViewGroup && child != null) alLlegar(parent, child)
        }
        override fun onChildViewRemoved(parent: View?, child: View?) {}
    }

    /** El contenedor avisa de cada hijo que se le añade (ningún código de la app usa este aviso; los contenedores del sistema que lo usan lo reenvían). */
    private fun enganchar(g: ViewGroup) {
        if (enganchados.containsKey(g) || !esTv(g.context)) return
        enganchados[g] = true
        g.setOnHierarchyChangeListener(enganche)
    }

    /**
     * Una vista acaba de entrar en un contenedor ya preparado: se prepara ella (y lo que trae dentro), una vez. Se hace en el
     * siguiente turno del hilo principal, fuera del layout que la añadió, cuando ya tiene posición en su lista y su clic puesto.
     */
    private fun alLlegar(padre: ViewGroup, hijo: View) {
        main.post {
            if (hijo.parent !== padre) return@post   // ya salió (fila reciclada al instante): la prepara su siguiente entrada
            when (padre) {
                is android.widget.ListView -> {
                    val pos = try { padre.getPositionForView(hijo) } catch (_: Throwable) { -1 }
                    if (pos >= 0) tratarFila(padre, hijo, pos, profundo = true)
                    else preparar(hijo, hijo.tag != "filaTv" && hijo.tag != "estanteTv" && padre.onItemClickListener != null)
                }
                is AbsListView, is androidx.recyclerview.widget.RecyclerView -> { limpiarVistaLista(hijo); preparar(hijo, true) }
                else -> preparar(hijo, dentroDeListaPara(padre))
            }
        }
    }

    /** Lo mismo que decidía el recorrido desde la raíz: dentro de una tarjeta o de una fila que abre con OnItemClick nada se vuelve enfocable. */
    private fun dentroDeListaPara(padre: View): Boolean {
        var x: View? = padre
        var hijo: View? = null
        var pasos = 0
        while (x != null && pasos++ < 60) {
            if (x.tag == "tarjeta") return true
            if (x is android.widget.ListView) {
                val fila = hijo ?: return false
                if (fila.tag == "filaTv" || fila.tag == "estanteTv" || x.onItemClickListener == null) return false
                val p = try { x.getPositionForView(fila) } catch (_: Throwable) { -1 }
                return p >= x.headerViewsCount && p < x.count - x.footerViewsCount
            }
            if (x is AbsListView || x is androidx.recyclerview.widget.RecyclerView) return hijo != null
            hijo = x; x = x.parent as? View
        }
        return false
    }

    /** Vistas que se prepararon sin tamaño todavía: las reglas que dependen del tamaño se revisan cuando reciben el foco. */
    private val porMedir = WeakHashMap<View, Boolean>()

    /**
     * Un contenedor grande o una capa que tapa la pantalla no es un destino. Antes se revisaba en la pasada de layout siguiente a
     * tener tamaño; ahora, en el único momento en que importa: cuando recibe el foco. Se lo pasa a lo que tiene dentro.
     */
    private fun destrabar(v: View) {
        if (v.width <= 0 || porMedir.remove(v) == null) return
        val contenedor = v is ViewGroup && v !is AbsListView && v.id != R.id.main && v !is androidx.media3.ui.PlayerView &&
            sinAnillo(v) && hayClicHijo(v)
        val capa = v.id == com.google.android.material.R.id.touch_outside ||
            (v !is ViewGroup && v.javaClass == View::class.java && v.isClickable && sinAnillo(v))
        if (!contenedor && !capa) return
        main.post {
            if (!v.isFocused) return@post
            v.isFocusable = false
            if (contenedor) primeraEnfocable(v)?.requestFocus()
        }
    }

    private fun tratar(v: View, dentroDeLista: Boolean) {
        if (v is ViewGroup) enganchar(v)
        if (v.width <= 0 && (v is ViewGroup || v.javaClass == View::class.java)) porMedir[v] = true else porMedir.remove(v)
        if (android.os.Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
        if (v is AbsListView) {
            prepararLista(v)
        } else if (v is androidx.recyclerview.widget.RecyclerView) {
            v.clipChildren = false; v.clipToPadding = false
            (v.parent as? ViewGroup)?.clipChildren = false
        } else if (v is ViewGroup && v !is AbsListView && v.isFocusable && v.width > 0 && sinAnillo(v) && v.id != R.id.main &&
            v !is androidx.media3.ui.PlayerView && hayClicHijo(v)) {
            // Un contenedor que cubre media pantalla (p. ej. el estado vacío de Música) no es un destino: lo son sus botones
            v.isFocusable = false
        } else if (v.id == com.google.android.material.R.id.touch_outside || (v !is ViewGroup && v.javaClass == View::class.java && v.isClickable && sinAnillo(v))) {
            // La capa que cierra una hoja al tocar fuera (cubre la pantalla): no es un destino; si tuviera el foco, «centro» cerraría la hoja
            v.isFocusable = false
        } else if (!dentroDeLista && v.isClickable && v.isEnabled && !v.isFocusable) {
            // También si aún está oculta (GONE): la búsqueda de foco ya ignora lo oculto, y al mostrarse llega lista sin otra pasada
            v.isFocusable = true
        }
        if (v is HorizontalScrollView || v is ScrollView || v is androidx.core.widget.NestedScrollView) {
            v.isFocusable = false; v.clipChildren = false; v.clipToPadding = false
            if (v is ViewGroup && v.descendantFocusability == ViewGroup.FOCUS_BEFORE_DESCENDANTS) {
                v.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
        }
        if (v is TextView) agrandar(v)
        if (v is android.widget.ListView) {
            // Con control remoto los hijos de las filas también reciben foco. Si la lista abre filas con OnItemClick,
            // el renglón entero es lo que se enfoca (anillo) y «centro» lo abre; «menú» queda para el toque largo.
            v.itemsCanFocus = true
            if (v.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) v.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        if (v is LinearLayout && v.isClickable && v.orientation == LinearLayout.HORIZONTAL && v.parent !is HorizontalScrollView) alzarFila(v)
    }

    private fun hayClicHijo(g: ViewGroup): Boolean {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (c.isClickable) return true
            if (c is ViewGroup && hayClicHijo(c)) return true
        }
        return false
    }

    private val filasEnfocables = WeakHashMap<View, Boolean>()

    private fun volverFilaEnfocable(lista: android.widget.ListView, fila: View) {
        fila.isFocusable = true
        limpiarVistaLista(fila)
        // Una fila clicable de lista es UNA sola parada de foco: sus iconos internos (flecha, ⋮, seguir) no roban foco
        (fila as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        if (filasEnfocables.containsKey(fila)) return
        filasEnfocables[fila] = true
        fila.setOnClickListener {
            val p = lista.getPositionForView(fila)
            if (p >= 0) lista.performItemClick(fila, p, lista.adapter?.getItemId(p) ?: 0L)
        }
        fila.setOnLongClickListener {
            val p = lista.getPositionForView(fila)
            p >= 0 && (lista.onItemLongClickListener?.onItemLongClick(lista, fila, p, lista.adapter?.getItemId(p) ?: 0L) ?: false)
        }
        fila.isLongClickable = lista.onItemLongClickListener != null
    }

    fun dentroDe(v: View?, padre: View): Boolean {
        var x: View? = v
        while (x != null) { if (x === padre) return true; x = x.parent as? View }
        return false
    }

    /** Primer renglón o tarjeta que puede recibir el foco en una lista (o null si aún no hay). */
    fun primeraFila(lista: android.widget.ListView): View? {
        for (i in 0 until lista.childCount) {
            val f = lista.getChildAt(i)
            if (!f.isShown) continue
            if (f.tag == "filaTv" || f.tag == "estanteTv") { primeraEnfocable(f)?.let { return it } }
            else if (f.isFocusable && f.isEnabled) return f
        }
        return null
    }

    private fun agrandar(t: TextView) {
        val lp = t.layoutParams
        if (lp != null && lp.height > 0 && lp.height < dp(t, 26)) return   // insignias y puntos: no caben
        if (t.text.isNullOrEmpty() && t.hint.isNullOrEmpty()) { esperarTexto(t); return }
        val sp = t.textSize / t.resources.displayMetrics.scaledDensity
        if (sp < TEXTO_MIN_SP - 0.01f) t.setTextSize(TypedValue.COMPLEX_UNIT_SP, TEXTO_MIN_SP)
    }

    private val esperandoTexto = WeakHashMap<TextView, Boolean>()

    /** Un texto que llega vacío y se llena después (antes lo recogía la siguiente pasada de layout): se agranda cuando recibe su texto. */
    private fun esperarTexto(t: TextView) {
        if (esperandoTexto.containsKey(t)) return
        esperandoTexto[t] = true
        t.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (s.isNullOrEmpty()) return
                val yo = this
                // Fuera del aviso: quitar el oyente mientras el TextView recorre su lista de oyentes la descuadra
                main.post { t.removeTextChangedListener(yo); esperandoTexto.remove(t); agrandar(t) }
            }
        })
    }

    private fun alzarFila(f: LinearLayout) {
        if (filasAjustadas.containsKey(f)) return
        filasAjustadas[f] = true
        val lp = f.layoutParams
        if (lp != null && lp.height > 0) return
        val min = dp(f, FILA_MIN_DP).toInt()
        if (f.minimumHeight < min) f.minimumHeight = min
    }

    // ---------- Hojas y diálogos ----------
    fun alMostrar(d: Dialog) {
        if (!esTv(d.context)) return
        val w = d.window ?: return
        vigilar(w, null)
        if (d is BottomSheetDialog) {
            d.behavior.skipCollapsed = true
            d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            // TV: la hoja es un PANEL LATERAL derecho (el video sigue visible y sonando a su izquierda), no una hoja inferior
            val dm = d.context.resources.displayMetrics
            val ancho = (dm.widthPixels * 0.34f).toInt().coerceAtLeast((420 * dm.density).toInt())
            w.setLayout(ancho, ViewGroup.LayoutParams.MATCH_PARENT)
            w.setGravity(android.view.Gravity.END)
            w.setDimAmount(0.35f)
            d.findViewById<View>(com.google.android.material.R.id.touch_outside)?.isFocusable = false
            d.findViewById<View>(com.google.android.material.R.id.coordinator)?.isFocusable = false
            d.findViewById<View>(com.google.android.material.R.id.container)?.isFocusable = false
            d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { hoja ->
                hoja.isFocusable = false
                // tarjeta flotante: separada de los bordes, no pegada al lateral
                val mg = (24 * dm.density).toInt()
                hoja.layoutParams = hoja.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
                w.setLayout(ancho + mg, ViewGroup.LayoutParams.MATCH_PARENT)
                w.setBackgroundDrawable(android.graphics.drawable.InsetDrawable(android.graphics.drawable.ColorDrawable(0), 0, mg, mg, mg))
            }
            d.behavior.isFitToContents = true
            // La manija de arrastre es un gesto de teléfono: fuera. Y colocamos el foco dentro del menú desde el primer cuadro.
            w.decorView.post {
                if (!d.isShowing) return@post
                fun quitar(v: View) {
                    if (v.javaClass.simpleName.contains("DragHandle")) v.visibility = View.GONE
                    if (v is ViewGroup) for (i in 0 until v.childCount) quitar(v.getChildAt(i))
                }
                quitar(w.decorView)
                preparar(w.decorView)
                val actual = w.currentFocus
                if (actual == null || sinAnillo(actual) || !actual.isShown || !actual.isFocusable) {
                    primeraEnfocable(w.decorView)?.requestFocus()
                }
                val f = w.currentFocus
                if (f != null && !sinAnillo(f)) marcar(f, true)
            }
        }
    }
}

/** Hoja inferior de la app: en TV nace abierta del todo y con foco de control remoto. */
class HojaTv(ctx: Context) : BottomSheetDialog(ctx) {
    override fun show() { super.show(); Tv.alMostrar(this) }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) CuadrosTv.alTecla(window)
        return super.dispatchKeyEvent(event)
    }
    override fun dismiss() {
        if (Tv.esTv(context)) {
            window?.setDimAmount(0f)
            Tv.descartarVentana(window)
        }
        super.dismiss()
    }
}

/** Diálogo de la app: en TV con foco de control remoto. */
class DialogoTv(ctx: Context, tema: Int = 0) : Dialog(ctx, tema) {
    override fun show() { super.show(); Tv.alMostrar(this) }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) CuadrosTv.alTecla(window)
        return super.dispatchKeyEvent(event)
    }
    override fun dismiss() {
        if (Tv.esTv(context)) {
            window?.setDimAmount(0f)
            Tv.descartarVentana(window)
        }
        super.dismiss()
    }
}
