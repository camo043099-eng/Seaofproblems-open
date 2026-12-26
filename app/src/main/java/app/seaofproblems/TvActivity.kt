package app.seaofproblems

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Calendar

/**
 * TV nueva (diseno/tv-nueva/DISENO.md), pieza T1 «la casa nueva». Solo TV: el teléfono sigue en MainActivity sin cambios.
 *
 * La interfaz es la web de TV dentro del WebView del sistema, con el script propio de SOP (assets/tv/sop-tv.js) inyectado al
 * empezar cada página y un puente que solo acepta mensajes del origen de la interfaz. La página nunca reproduce: la orden de
 * abrir se atrapa y suena en el reproductor de SOP (TvReproductorActivity, pieza T3), con esta página viva detrás. La interfaz
 * va siempre como invitado: SOP inicia sesión por su propia puerta (CuentaGoogle) y esa sesión nunca pasa aquí. Mientras
 * carga se ve la ola de SOP.
 *
 * Mientras la TV nueva se construye, su puerta está en Ajustes de la TV de siempre (el lanzador muestra una sola entrada por
 * app). La puerta cierra la TV de siempre al abrir esta, y al salir de esta se vuelve a abrir la de siempre (ver [finish]).
 */
class TvActivity : AppCompatActivity() {

    companion object {
        /** El id de un video de la fuente (lo único que la vista previa acepta de la página y le devuelve). */
        private val ID_PREVIA = Regex("[A-Za-z0-9_-]{6,20}")
        /** La abrió la puerta de la TV de siempre, que se cerró al abrirla: al salir se vuelve a ella. */
        const val EXTRA_DESDE_LA_DE_SIEMPRE = "desde_la_de_siempre"

        /** El canal que pidió el botón del canal del reproductor de SOP: al volver a la TV, la interfaz abre su página. */
        @Volatile var canalPendiente: String? = null
        /** Abierto desde Ajustes de SOP -> Cuenta: al volver a TvActivity, abre la pantalla de cuenta de la interfaz. */
        @Volatile var abrirCuentaPendiente = false
        /** Solicitud desde el control remoto AVANZADO: volver al inicio de SOP TV al cerrar lo que esté encima. */
        @Volatile private var irInicioPendiente = false
        @Volatile private var instanciaViva: java.lang.ref.WeakReference<TvActivity>? = null
        fun solicitarInicio() {
            irInicioPendiente = true
            Handler(Looper.getMainLooper()).post {
                val a = instanciaViva?.get()
                if (a != null && a.aLaVista && !a.isFinishing && !a.isDestroyed && !reproductorActivo) {
                    irInicioPendiente = false
                    a.irAInicioWeb()
                }
            }
        }
        /** El reproductor de TV sigue vivo o terminando de cerrarse: si la página murió detrás, se espera a que se suelte antes de rehacerla. */
        @Volatile private var reproductorActivo = false
        @Volatile var reproductorMinimizado = false
            private set
        @Volatile var tituloMinimizado = ""
            private set
        @Volatile private var alCerrarReproductorCallback: (() -> Unit)? = null
        fun marcarReproductorActivo() { reproductorActivo = true }
        fun actualizarMiniRepro(activo: Boolean, titulo: String = "") {
            reproductorMinimizado = activo
            tituloMinimizado = if (reproductorMinimizado) titulo else ""
            Handler(Looper.getMainLooper()).post {
                instanciaViva?.get()?.refrescarMiniRepro()
            }
        }
        fun alCerrarReproductor() {
            reproductorActivo = false
            reproductorMinimizado = false
            tituloMinimizado = ""
            Handler(Looper.getMainLooper()).post { instanciaViva?.get()?.refrescarMiniRepro() }
            val cb = alCerrarReproductorCallback
            alCerrarReproductorCallback = null
            if (cb != null) Handler(Looper.getMainLooper()).post(cb)
        }
        // La interfaz habla el idioma del aparato: en uno en inglés salía en inglés (y sus pantallas de cuenta e infantiles
        // también). SOP habla español: el idioma va fijo en es-419, en la dirección y en la preferencia de la página.
        private const val IDIOMA_INTERFAZ = "es-419"
        private const val URL_INTERFAZ = "https://www.youtube.com/tv?hl=$IDIOMA_INTERFAZ"
        private val ORIGENES = setOf("https://www.youtube.com")
        private const val PREF_SESION_WEB = "tv_sesion_web"
        /** Modo ligero de la interfaz: en la TV real (T0) no tuvo congelados y su peor cuadro fue la mitad que el del completo. */
        private const val MODO_LIGERO = true
        private const val ESPERA_MAXIMA_MS = 20_000L
        private const val ATRAS_MANTENIDO_MS = 2_000L

        /** Lista cerrada de dominios (hallazgos de T0 + acceso Google para entrar por código/remoto en la interfaz). */
        private fun permitido(host: String): Boolean =
            host == "www.youtube.com" || host == "youtube.com" ||
                host == "accounts.google.com" || host == "accounts.youtube.com" ||
                host.endsWith(".ytimg.com") || host.endsWith(".ggpht.com") || host.endsWith(".googleusercontent.com") ||
                host.endsWith(".gstatic.com") || host == "www.google.com"

        /**
         * La carátula de un mix («Mix de nuevos lanzamientos» en Música) la sirve otro dominio de la fuente, solo como imagen:
         * cortada, la tarjeta quedaba gris (SOP, 2026-12-07). Pasan sus imágenes y nada más de ese dominio.
         */
        private fun imagenPermitida(host: String, ruta: String): Boolean = host == "music.youtube.com" && ruta.startsWith("/image/")

        /** Rutas de anuncios dentro de los dominios permitidos. */
        private const val REPETIDA_MS = 3_000L
        private val RUTAS_CORTADAS = listOf("/pagead/", "/api/stats/ads", "/ptracking", "/get_midroll_info")

        /** Cookies que solo existen con una cuenta iniciada (las de invitado son otras: VISITOR_INFO1_LIVE, YSC, PREF…). */
        private val COOKIES_DE_CUENTA = listOf("SAPISID=", "APISID=", "LOGIN_INFO=", "SID=", "__Secure-1PSID", "__Secure-3PSID")

        /** Si el WebView tiene una sesión iniciada en la interfaz (cookies propias o confirmada por el script). */
        fun haySesionWeb(ctx: Context): Boolean {
            val c = try { CookieManager.getInstance().getCookie("https://www.youtube.com") } catch (_: Throwable) { null }
            if (c != null && COOKIES_DE_CUENTA.any { c.contains(it) }) return true
            return ctx.getSharedPreferences(PREF_SESION_WEB, MODE_PRIVATE).getBoolean("activa", false)
        }

        fun nombreSesionWeb(ctx: Context): String =
            ctx.getSharedPreferences(PREF_SESION_WEB, MODE_PRIVATE).getString("nombre", "") ?: ""

        /**
         * Pieza T: los 100 consejos de la casa, tal cual vienen del banco. Se mezclan con semilla de la fecha (año-mes-día)
         * para que el orden sea el mismo durante todo el día y cambie al día siguiente. Se pintan bajo la ola mientras la
         * capa de carga está a la vista (arranque y velo de cuenta). No se piden a la red: son texto local.
         */
        private val CONSEJOS: List<String> = listOf(
            // Música (25)
            "Escucha un álbum completo, de principio a fin: así lo pensó el artista.",
            "Si una canción te eriza la piel, guárdala: es de las tuyas.",
            "El bajo se siente en el pecho; la melodía se queda en la memoria.",
            "Descubre hoy un género que nunca hayas escuchado.",
            "Canta aunque desafines: la ducha no juzga.",
            "Cada momento del día tiene su lista: créala antes de necesitarla.",
            "Baja el volumen un punto: el oído cansado escucha menos, no más.",
            "La canción que hoy te aburre puede ser la que mañana te salve el día.",
            "Aprende la letra completa de una canción: cantarla entera es otra forma de escucharla.",
            "El silencio entre canciones también es parte de la música.",
            "Si un instrumento te llama, síguelo: así se descubren bandas enteras.",
            "Comparte una canción sin explicar por qué: a veces la música habla mejor.",
            "Escucha la versión en vivo: ahí las canciones muestran su verdad.",
            "Repite tu canción favorita las veces que quieras: para eso es favorita.",
            "La música de tu adolescencia te devuelve a ella en tres segundos.",
            "Prueba a escuchar sin mirar la pantalla: solo tú y el sonido.",
            "El ritmo se marca con el pie antes de que la cabeza lo entienda.",
            "Guarda las canciones por recuerdos, no por géneros: así nunca se pierden.",
            "Una balada bien escuchada baja más pulsaciones que un regaño.",
            "Si el día pesa, pon la canción que te vio salir de otros días pesados.",
            "Los audífonos también se limpian: el polvo se escucha.",
            "Escucha a los músicos de tu tierra: ahí también hay tesoros.",
            "Una canción triste en el momento justo consuela más que diez alegres.",
            "Deja que una lista te sorprenda: el azar también tiene buen gusto.",
            "Termina el día con una canción suave: la noche también se afina.",
            // Videojuegos (25)
            "Guarda la partida antes del jefe final. Siempre.",
            "El que explora cada rincón encuentra lo que el apurado se pierde.",
            "Una pausa a tiempo vale más que diez intentos con rabia.",
            "El mejor jugador no es el que nunca cae: es el que se levanta rápido.",
            "Los créditos finales también son parte del juego: alguien lo hizo con cariño.",
            "Lee el tutorial completo una vez: ahí se esconden los trucos que nadie cuenta.",
            "Si juegas en línea, el respeto también sube de nivel.",
            "El mapa se abre antes de correr: dos segundos de mirar ahorran diez de perderse.",
            "Un mando limpio y cargado es media victoria antes de empezar.",
            "Juega con luz en el cuarto: tus ojos también están jugando.",
            "Cada derrota guarda un dato: quédate con el dato y suelta la rabia.",
            "Los objetos que «no sirven para nada» suelen servir para todo al final.",
            "Sube la dificultad cuando el juego ya no te pida pensar.",
            "Termina un juego antes de juzgarlo: el final cambia muchas opiniones.",
            "El modo foto también se juega: detente a mirar el mundo que pisas.",
            "Si un acertijo te frena, duerme: la respuesta suele llegar mañana.",
            "Jugar en compañía convierte una partida buena en un recuerdo bueno.",
            "Cuida tu postura: el jugador que se encorva pierde contra su propia espalda.",
            "Los diálogos se escuchan: a veces la pista está en una frase al pasar.",
            "Un juego corto y bueno vale más que uno eterno y vacío.",
            "Antes de comprar otro, termina uno de los que ya tienes esperando.",
            "La primera partida es para aprender; la segunda, para lucirse.",
            "Si el juego te hace reír solo, ya valió lo que costó.",
            "Guarda capturas de tus mejores momentos: la memoria también tiene el inventario lleno.",
            "Descansa la vista cada hora: la partida sigue, tus ojos no son eternos.",
            // Historia (25)
            "Cleopatra vivió más cerca de la llegada a la Luna que de la construcción de las pirámides.",
            "Los vikingos llegaron a América cinco siglos antes que Colón.",
            "El primer mensaje entre computadoras se envió en 1969 y decía «LO»: la red se cayó a media palabra.",
            "El faro de Alejandría guió barcos durante más de mil años.",
            "El Imperio romano cayó, pero su idioma vive en cada frase que dices.",
            "Cuando se fundó Roma, las pirámides ya llevaban casi dos mil años en pie.",
            "Hubo un año de 445 días: el 46 antes de Cristo, cuando Julio César arregló el calendario.",
            "La universidad más antigua del mundo sigue funcionando: está en Fez, Marruecos.",
            "El papel nació en China y tardó más de mil años en llegar a Europa.",
            "La miel hallada en tumbas egipcias de hace 3.000 años seguía en buen estado.",
            "El primer semáforo se instaló en Londres en 1868 y funcionaba con gas.",
            "El desierto más grande del mundo es la Antártida: desierto de hielo, pero desierto.",
            "En la antigua Grecia, los atletas olímpicos competían desnudos.",
            "La Torre Eiffel crece unos 15 centímetros en verano por el calor.",
            "El primer libro europeo impreso con tipos móviles fue una Biblia, hacia 1455.",
            "El cero como número nació en la India.",
            "Venecia se sostiene sobre millones de pilotes de madera hundidos en su laguna.",
            "El primer vuelo con motor duró 12 segundos: alcanzó para cambiar el mundo.",
            "La estatua de la Libertad llegó a Nueva York desarmada, en 214 cajas.",
            "El ajedrez nació en la India hace unos 1.500 años.",
            "La palabra «robot» nació en una obra de teatro de 1920.",
            "El canal de Panamá le ahorra a cada barco unos 13.000 kilómetros de viaje.",
            "Un globo terráqueo de 1510 advierte sobre tierras lejanas: «aquí hay dragones».",
            "Islandia no tiene ejército permanente.",
            "La Gran Muralla se levantó por tramos durante más de dos mil años.",
            // Vida diaria (25)
            "Un vaso de agua al despertar: el cuerpo lleva toda la noche esperándolo.",
            "Ordena hoy un solo cajón; el orden, como el desorden, se contagia.",
            "Lo que no se escribe, se olvida: anota la idea antes de dormir.",
            "Respira hondo cuatro segundos y suelta en seis: la calma también se practica.",
            "Apaga una pantalla media hora antes de dormir, y el sueño llega solo.",
            "Camina diez minutos después de comer: el cuerpo lo agradece en silencio.",
            "Di gracias mirando a los ojos: pesa más de lo que parece.",
            "Tiende la cama al levantarte: primera tarea del día, primera victoria.",
            "Prepara la ropa de mañana esta noche: el yo de la mañana te lo agradece.",
            "Una llamada corta a tiempo vale más que un mensaje largo que llega tarde.",
            "Come sin pantalla una vez al día: el sabor también merece atención.",
            "Si algo tarda dos minutos, hazlo ya: la lista se acorta sola.",
            "El sol de la mañana, aunque sea un rato, pone el reloj del cuerpo en hora.",
            "Guarda un poco antes de gastar: el colchón se construye de a poquitos.",
            "Aprende el nombre de quien te atiende: la amabilidad empieza por ahí.",
            "Revisa los bolsillos antes de lavar: todo bolsillo guarda una sorpresa.",
            "Una planta en la casa es compañía que no pide nada.",
            "Estira la espalda como los gatos: ellos saben cosas que nosotros olvidamos.",
            "Pregunta dos veces antes de discutir una: escuchar también es responder.",
            "Cinco minutos el domingo le ahorran dos horas al lunes.",
            "Bebe agua antes del café: primero el cuerpo, después el gusto.",
            "Deja el celular cargando lejos de la cama: la noche es para dormir.",
            "Sonríe al espejo aunque sea por compromiso: a veces el cuerpo convence a la mente.",
            "Haz la cama, riega la planta, llama a tu mamá: lo grande vive en lo pequeño.",
            "Termina el día nombrando una cosa buena: la memoria también se entrena."
        )

        /** El orden de los 100 consejos para el día de hoy, mezclado con semilla de la fecha (mismo día, mismo orden). */
        private fun consejosDelDia(): List<String> {
            val hoy = Calendar.getInstance()
            val semilla = hoy.get(Calendar.YEAR) * 10_000L + (hoy.get(Calendar.MONTH) + 1) * 100L + hoy.get(Calendar.DAY_OF_MONTH)
            return CONSEJOS.shuffled(java.util.Random(semilla))
        }

        /**
         * Pieza H: el reproductor avisa al terminar de anotar una vista en `historial`. Se guarda la instancia de la
         * actividad para reenviarlo al script de la página (`window.__sopHistorialAñadido`). Si la actividad no está a la
         * vista (la página no existe o está muerta), se descarta: el script leerá el historial de `SharedPreferences` en la
         * próxima apertura.
         */
        @Volatile private var instancia: java.lang.ref.WeakReference<TvActivity>? = null
        fun avisoHistorial(ctx: Context, aviso: JSONObject) {
            val a = instancia?.get() ?: return
            a.main.post { a.recibir(aviso.toString()) }
        }
        /** Pieza H: el historial propio del perfil activo, en JSON, para inyectar como `__HISTORIAL__` al crear el WebView. */
        private fun historialJs(ctx: Context): String = try {
            TvFlujo.historialPropio(ctx).toString()
        } catch (_: Exception) { "[]" }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var raiz: FrameLayout
    private var web: WebView? = null
    private lateinit var previaVista: androidx.media3.ui.PlayerView
    // Pieza M, vista previa: la canción en la que el foco se queda quieto en una lista suena en el reproductor de SOP
    private val previa by lazy {
        TvPrevia(this, previaVista,
            alSonar = { id -> if (ID_PREVIA.matches(id)) web?.evaluateJavascript("window.__sopPreviaSuena && window.__sopPreviaSuena('$id');", null) },
            alVideo = { si ->
                if (::previaVista.isInitialized) previaVista.visibility = if (si) View.VISIBLE else View.GONE
                web?.setBackgroundColor(if (si) Color.TRANSPARENT else fondoTema)
                web?.evaluateJavascript("window.__sopPreviaVideo && window.__sopPreviaVideo(${if (si) "true" else "false"});", null)
            },
            alParar = {
                if (::previaVista.isInitialized) previaVista.visibility = View.GONE
                web?.setBackgroundColor(fondoTema)
                web?.evaluateJavascript("window.__sopPreviaFin && window.__sopPreviaFin();", null)
            })
    }
    private var capa: View? = null
    private var capaOla: ImageView? = null
    private var capaTexto: TextView? = null
    /** Pieza T: el consejo bajo la ola y su turno. Se arranca al poner la capa y se para al destapar. */
    private var capaConsejo: TextView? = null
    private var consejosHoy: List<String> = emptyList()
    private var consejoIdx = 0
    private var consejoRun: Runnable? = null
    private var pulsoOla: android.animation.AnimatorSet? = null
    private var esperandoVeloCuenta = false
    private var veloCuentaDesde = 0L
    private var motivoVelo = ""
    private var aviso: TextView? = null
    private var hash = ""
    /** El Inicio de SOP (T6a): lo armado en esta apertura, a la espera de que la página lo pida, y si ya se está armando. */
    private var inicioNuevo: String? = null
    private var armandoInicio = false
    private var refrescoPedido = false   // E-040: llegó un doble OK en la casita mientras se armaba el Inicio
    private var cubierta = true
    private var sinRed = false
    private var inicioCarga = 0L
    private var arranqueAnotado = false
    private var inyeccion = "?"
    private var puente = "?"
    private var inyectarTarde: String? = null
    private var atrasDesde = 0L
    private var ultimoAbierto = ""
    private var ultimoAbiertoEn = 0L
    private val caidasRecientes = ArrayDeque<Long>()
    /** Pieza Z: escala sana registrada al primer «lista» y guarda anti-bucle (máximo 1 recarga correctora por activación). */
    private data class EscalaSana(val webScale: Float, val iw: Int, val vvs: Double, val dpr: Double)
    private var escalaSana: EscalaSana? = null
    private var escalaWebActual = 0f
    private var intentosEscalaEnCiclo = 0
    private var ultimoIntentoEscalaEn = 0L
    private var ultimaSesionClave = ""
    /** La TV está a la vista (entre onResume y onPause). */
    private var aLaVista = false
    /** El sistema cerró la página mientras otra pantalla estaba encima: se rehace al volver. */
    private var paginaPendiente = false
    private var pantallaPrevia: (() -> String)? = null
    private val pantallaMia: () -> String = { "Interfaz nueva · " + VigiaTvNueva.pantallaDe(hash) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instancia = java.lang.ref.WeakReference(this)
        if (!Tv.esTv(this)) {   // en un teléfono no hay TV nueva
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        VigiaTvNueva.cargar(this)
        application.registerActivityLifecycleCallbacks(vigilaLaDeSiempre)
        window.setBackgroundDrawable(ColorDrawable(fondoTema))
        aplicarPantallaCompleta()
        raiz = FrameLayout(this).apply { setBackgroundColor(fondoTema) }
        previaVista = androidx.media3.ui.PlayerView(this).apply {
            useController = false
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            setShutterBackgroundColor(Color.TRANSPARENT)
            isFocusable = false
            visibility = View.GONE
        }
        raiz.addView(previaVista, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(raiz)
        ponerAviso()
        ponerMiniRepro()
        ponerCapa()
        Apertura.mostrar(this, savedInstanceState == null) { !cubierta }
        CuadrosTv.observar(window)

        // Atrás: en Android 13 o más nuevo puede llegar por aquí en vez de como tecla (la animación nueva de Atrás)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (cubierta) finish() else mandarAtras() }
        })

        armarInicio()
        WidgetMusica.alSincronizarEnInicio(this)
        refrescarMiniRepro()
        manejarIntentMusicaTv(intent)
        // El primer WebView del proceso tarda en nacer (2,0 s en la TV de SOP: Chromium arranca en este hilo, y en
        // WebView 113 no hay arranque en otro hilo). Se crea justo después del primer cuadro, para que en ese rato ya se vea
        // la ola de SOP y no la pantalla anterior congelada.
        Choreographer.getInstance().postFrameCallback { main.post { if (!isFinishing && !isDestroyed && web == null) crearWeb() } }
        main.postDelayed(reloj, 10_000)
        // T8: la búsqueda de actualizaciones vivía en la TV de siempre; ahora la hace esta (la misma regla de cada 12 h)
    }

    // ---------------------------------------------------------------- actualizaciones (T8)


    // ---------------------------------------------------------------- el tema de SOP (T2)

    /** Colores del tema del perfil activo (Claro o Gris oscuro, `Tema.kt`), leídos de los recursos de SOP de día o de noche. */
    private val paleta: Map<String, Int> by lazy {
        val activo = getSharedPreferences("perfiles", MODE_PRIVATE).getString("activo", "principal") ?: "principal"
        val oscuro = Tema.oscuroAhora(Tema.modoDe(this, activo))
        val conf = android.content.res.Configuration(resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (oscuro) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO)
        }
        val c = createConfigurationContext(conf)
        mapOf(
            "oscuro" to (if (oscuro) 1 else 0),
            "fondo" to c.getColor(R.color.mar_fondo), "elevada" to c.getColor(R.color.mar_elevada),
            "texto" to c.getColor(R.color.mar_texto), "suave" to c.getColor(R.color.mar_texto_suave),
            "acento" to c.getColor(R.color.mar_acento), "lila" to c.getColor(R.color.pastel_lila)
        )
    }
    private val fondoTema: Int get() = paleta.getValue("fondo")

    /** Sesión en la interfaz (cookies propias del WebView; la TV entra por código como YouTube TV). */
    private fun cuentaJs(): String =
        JSONObject().put("vinculada", haySesionWeb(this)).put("nombre", nombreSesionWeb(this)).toString()

    /** «Ocultar Shorts» y «Ocultar En directo» del perfil (los del teléfono), para la página (T6b). */
    private fun ocultarJs(): String {
        val a = TvFlujo.prefsPerfil(this, "ajustes")
        return JSONObject().put("shorts", a.getBoolean("ocultar_shorts", false)).put("directo", a.getBoolean("ocultar_directo", false)).toString()
    }

    private fun temaJs(): String {
        val o = JSONObject().put("oscuro", paleta["oscuro"] == 1).put("tinte", 0.12)   // el tinte del anillo de Tv.kt (0x1F)
            .put("avanzado", true)   
        for ((k, v) in paleta) if (k != "oscuro") o.put(k, String.format("#%06X", v and 0xFFFFFF))
        return o.toString()
    }

    // ---------------------------------------------------------------- la página

    private fun crearWeb() {
        main.removeCallbacks(recrearDiferida)
        if (esEmulador()) WebView.setWebContentsDebuggingEnabled(true)   // solo en el emulador de pruebas, nunca en un aparato real
        val wv = WebView(this)
        if (Build.VERSION.SDK_INT >= 26) wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        web = wv
        escalaWebActual = 0f
        wv.setInitialScale(0)
        wv.setBackgroundColor(fondoTema)
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        with(wv.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            userAgentString = userAgent()
            setSupportZoom(false)
            builtInZoomControls = false
            textZoom = 100
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION") setGeolocationEnabled(false)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

        val js = assets.open("tv/sop-tv.js").bufferedReader().use { it.readText() }
            .replace("__LIGERO__", if (MODO_LIGERO) "true" else "false")
            .replace("__RENDIMIENTO__", if (TvRendimiento.activo(this)) "true" else "false")
            .replace("__MOVIMIENTO_REDUCIDO__", if (TvRendimiento.reducirMovimiento(this)) "true" else "false")
            .replace("__HZ__", hz().toString())
            .replace("__TEMA__", temaJs())
            .replace("__SEGUIDOS__", TvSeguidos.idsJs(this))
            .replace("__CUENTA__", cuentaJs())
            .replace("__OCULTAR__", ocultarJs())
            .replace("__INICIO__", (inicioNuevo ?: TvInicio.paraPintar(this)?.toString()) ?: "null")
            .replace("__INICIO_CONFIG__", TvInicio.configJs(this))
            .replace("__HISTORIAL__", historialJs(this))
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(wv, "sopPuente", ORIGENES) { _, mensaje, _, esPrincipal, _ ->
                if (esPrincipal) recibir(mensaje.data ?: "")
            }
            puente = "limitado al origen"
        } else {
            wv.addJavascriptInterface(PuenteJs(), "SopPuenteJs")
            puente = "general"
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, js, ORIGENES)
            inyeccion = "al empezar"
            inyectarTarde = null
        } else {
            inyectarTarde = js
            inyeccion = "tarde"
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
                escalaWebActual = newScale
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                inyectarTarde?.let { view.evaluateJavascript(it, null) }
                val host = url?.let { try { android.net.Uri.parse(it).host } catch (_: Throwable) { null } }
                if (host == "accounts.google.com" || host == "accounts.youtube.com") {
                    esperandoVeloCuenta = false
                    destapar()
                }
                // Pieza R: una recarga de la página de la interfaz después del arranque no levanta la capa de carga. La
                // regla del dueño es que la capa solo salga al arrancar y al cargar los datos tras vincular una cuenta;
                // el velo de cuenta ya lo levanta `cargandoCuenta` desde el script, no `onPageStarted`.
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: return true
                // La página de acceso con correo y contraseña («Acceder con el control remoto») no es de SOP y no se viste con
                // su cara: en la TV se entra solo con el celular (SOP, 2026-12-13). La entrada ya no se ve; esto la cierra.
                if (host == "accounts.google.com" && (request.url.path ?: "").contains("ytlrtec")) return true
                return !(host == "www.youtube.com" || host == "youtube.com" ||
                    host == "accounts.google.com" || host == "accounts.youtube.com")
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                val host = u.host ?: return null
                val ruta = u.path ?: ""
                if (permitido(host) && RUTAS_CORTADAS.none { ruta.startsWith(it) }) return null
                if (imagenPermitida(host, ruta)) return null
                VigiaTvNueva.alCortado(if (permitido(host)) host + RUTAS_CORTADAS.first { ruta.startsWith(it) } else host)
                return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                sinRed = true
                mostrarCapa("No se pudo abrir la pantalla. Revisa la conexión y pulsa OK para reintentar.")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                val motivo = if (detail.didCrash()) "la página falló" else "el sistema cerró la página (memoria)"
                // Detrás del reproductor o de los Ajustes de SOP, que el sistema cierre la página para dar memoria a lo que está
                // a la vista es lo normal en un aparato con poca (la TV de SOP, 2026-12-07). Rehacerla al momento volvía a
                // pedir esa memoria justo entonces, y podía caer otra vez: detrás de otra pantalla, la página se rehace al volver
                // y no cuenta como caída seguida, y el cierre por memoria no sale como error (un fallo de la página, sí).
                // Con la TV a la vista, como siempre.
                if (!aLaVista) {
                    VigiaTvNueva.alCaida("$motivo, detrás de otra pantalla")
                    if (detail.didCrash()) RegistroLocal.registrar("tv", RuntimeException("TV nueva: $motivo"), "TV nueva")
                    quitarWeb()
                    paginaPendiente = true
                    return true
                }
                VigiaTvNueva.alCaida(motivo)
                RegistroLocal.registrar("tv", RuntimeException("TV nueva: $motivo"), "TV nueva")
                quitarWeb()
                val ahora = SystemClock.elapsedRealtime()
                caidasRecientes.addLast(ahora)
                while (caidasRecientes.isNotEmpty() && ahora - caidasRecientes.first() > 120_000) caidasRecientes.removeFirst()
                if (caidasRecientes.size >= 4) {
                    mostrarCapa("La pantalla se cayó varias veces seguidas. Pulsa OK para volver a intentarlo.")
                    sinRed = true
                } else {
                    // Android 16 / Chromium prohíbe recrear el WebView de forma síncrona dentro de onRenderProcessGone:
                    // se reprograma de forma asíncrona tras soltar la vista muerta para recuperar limpiamente sin pantalla de error.
                    main.removeCallbacks(recrearDiferida)
                    main.postDelayed(recrearDiferida, if (caidasRecientes.size <= 1) 250L else 700L)
                }
                return true
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) { request.deny() }   // sin micrófono ni cámara
            // La página tiene su propio reproductor a pantalla completa, que nunca suena (todo suena en SOP). Cuando la
            // interfaz lo muestra (al abrir una lista, una vista previa), el WebView pinta en él su cartel por defecto: un
            // play gris grande detrás de todo (visto por SOP, 2026-12-07). Con un cartel transparente no se ve nada.
            override fun getDefaultVideoPoster(): android.graphics.Bitmap =
                android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        }

        val posWeb = (raiz.indexOfChild(previaVista) + 1).coerceAtLeast(0)
        raiz.addView(wv, posWeb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wv.requestFocus()
        inicioCarga = SystemClock.elapsedRealtime()
        arranqueAnotado = false
        main.removeCallbacks(destaparPorTiempo)
        main.postDelayed(destaparPorTiempo, ESPERA_MAXIMA_MS)
        fijarIdioma()
        wv.loadUrl(URL_INTERFAZ)
    }

    /**
     * La preferencia de la página (la cookie PREF) con el idioma de SOP. La dirección lo lleva solo en la primera carga: la
     * interfaz se recarga sola sin él (al cambiar de cuenta o entrar al perfil para niños) y entonces manda la preferencia.
     * Se conserva lo demás que la página guarde en ella.
     */
    private fun fijarIdioma() {
        try {
            val cm = CookieManager.getInstance()
            val actuales = cm.getCookie("https://www.youtube.com").orEmpty().split(";").map { it.trim() }
                .filter { it.startsWith("PREF=") }.map { it.removePrefix("PREF=") }
            val base = actuales.maxByOrNull { it.length }.orEmpty()
            val valor = base.split("&").filter { it.isNotBlank() && !it.startsWith("hl=") }.plus("hl=$IDIOMA_INTERFAZ").joinToString("&")
            val resto = "; path=/; max-age=63072000; secure"
            cm.setCookie("https://www.youtube.com", "PREF=$valor; domain=.youtube.com$resto")
            cm.setCookie("https://www.youtube.com", "PREF=$valor$resto")
        } catch (_: Throwable) { }
    }

    private fun quitarWeb() {
        web?.let { wv ->
            try { raiz.removeView(wv); wv.stopLoading(); wv.destroy() } catch (_: Throwable) { }
        }
        web = null
        ponerFondosDebajo()
    }

    private fun recargar() {
        sinRed = false
        quitarWeb()
        // Pieza R: recargar por OK desde el aviso de sin red no levanta la capa de carga. El aviso de sin red sigue
        // en pantalla hasta que llegue el primer `lista`.
        if (inicioNuevo?.let { try { JSONObject(it).optBoolean("fallo") } catch (_: Exception) { false } } == true) inicioNuevo = null
        crearWeb()
        armarInicio()
    }

    // ---------------------------------------------------------------- el Inicio de SOP (T6a)

    /**
     * Rehace el Inicio en segundo plano si caducó (o si no hay nada guardado) y se lo manda a la página. Lo guardado reciente
     * ya va en el script al empezar, así que la página lo pinta al instante, y lo nuevo queda para la próxima apertura (como
     * en el teléfono): mientras la TV está abierta, el Inicio no cambia, y volver a él deja el foco donde estaba. Si la página
     * está esperando (no había nada reciente), lo nuevo se pinta ya; si no se pudo armar, lo guardado aunque sea viejo.
     */
    private fun armarInicio(refresco: Boolean = false) {
        if (armandoInicio) { if (refresco) refrescoPedido = true; return }
        if (!refresco && !TvInicio.tocaArmar(this)) return
        armandoInicio = true
        val app = applicationContext
        val perfil = TvInicio.perfilActivo(app)
        val previo = TvInicio.guardado(app)
        val habia = previo != null
        Thread {
            val a = try { TvInicio.armar(app) } catch (e: Throwable) { null }
            val j = a?.let { TvInicio.aJson(it) }
            if (a != null && j != null && a.estantes.isNotEmpty()) TvInicio.guardar(app, perfil, j)
            main.post {
                armandoInicio = false
                val pintarYa = refresco || refrescoPedido
                refrescoPedido = false
                VigiaTvNueva.alInicioArmado(a?.fuente ?: "error", a?.estantes?.size ?: 0, j?.let { TvInicio.mosaicos(it) } ?: 0,
                    a?.ms ?: -1, habia, a?.nota ?: (if (a == null) "falló al armar" else ""))
                if (isFinishing || isDestroyed) return@post
                val listo = if (j != null && a.estantes.isNotEmpty()) j else previo ?: JSONObject().put("fallo", true)
                inicioNuevo = listo.toString()
                // E-040: lo rehecho a pedido se pinta ya; si no se pudo armar, queda lo que se veía
                if (pintarYa && (j == null || a == null || a.estantes.isEmpty())) mostrarAviso("No se pudo actualizar tu Inicio. Revisa la conexión.")
                web?.evaluateJavascript("window.__sopInicioListo && window.__sopInicioListo(${inicioNuevo}, $pintarYa);", null)
            }
        }.start()
    }

    // ---------------------------------------------------------------- mensajes del script

    private fun recibir(s: String) {
        val o = try { JSONObject(s) } catch (_: Exception) { return }
        when (o.optString("t")) {
            "cargandoCuenta" -> cubrirPorCuenta(o.optString("motivo", "cuenta"))
            "listaCuenta" -> {
                if (esperandoVeloCuenta) {
                    VigiaTvNueva.alVeloCuenta(motivoVelo, SystemClock.elapsedRealtime() - veloCuentaDesde, porTiempo = o.optBoolean("timeout", false))
                    esperandoVeloCuenta = false
                }
                destapar()
            }
            "lista" -> {
                hash = o.optString("hash", hash)
                anotarArranque(o.optLong("ms", -1))
                if (esperandoVeloCuenta) {
                    VigiaTvNueva.alVeloCuenta(motivoVelo, SystemClock.elapsedRealtime() - veloCuentaDesde, porTiempo = false)
                    esperandoVeloCuenta = false
                }
                destapar()
                revisarEscala("lista", o)
                if (abrirCuentaPendiente) {
                    abrirCuentaPendiente = false
                    main.post { web?.evaluateJavascript("window.__sopAbrirCuenta && window.__sopAbrirCuenta();", null) }
                }
            }
            "pantalla" -> hash = o.optString("hash")
            "previa" -> {
                if (reproductorMinimizado) return
                val id = o.optString("id")
                if (!ID_PREVIA.matches(id) || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
                val siguientes = ArrayList<String>().apply {
                    o.optJSONArray("siguientes")?.let { arr -> for (i in 0 until arr.length()) arr.optString(i).takeIf { ID_PREVIA.matches(it) }?.let { add(it) } }
                }
                previa.poner(id, o.optString("titulo"), siguientes)
            }
            "previaFin" -> previa.parar()
            "abrir" -> {
                val id = o.optString("id")
                val tipo = o.optString("tipo")
                val titulo = o.optString("titulo")
                // La interfaz puede mandar dos órdenes seguidas para lo mismo (la entrada Shorts del riel): la segunda no
                // cuenta otra vez (ni abrirá otra vez el reproductor en T3); si trae el título que faltaba, lo completa.
                val ahora = android.os.SystemClock.elapsedRealtime()
                val repetida = id.isNotEmpty() && id == ultimoAbierto && ahora - ultimoAbiertoEn < REPETIDA_MS
                ultimoAbierto = id; ultimoAbiertoEn = ahora
                if (repetida) { if (titulo.isNotBlank()) VigiaTvNueva.retitular(id, titulo); return }
                // Con el reproductor encima no se abre otro (una orden tardía de la página)
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
                // E-019 (instrumentación): de qué sección venía la orden (último browseId de la página) y qué lista la acompaña,
                // para saber qué traen los mixes abiertos desde Música antes de marcar nada como música por su prefijo
                val listaOrden = o.optString("lista")
                val bid = o.optString("bid")
                val origen = listOfNotNull(
                    listaOrden.takeIf { it.isNotBlank() }?.let { "lista ${it.take(6)}…" },
                    bid.takeIf { it.isNotBlank() }?.let { "sección $it (hace ${o.optInt("bidSeg", -1)} s)" },
                    if (tipo == "lista" && listaOrden.startsWith("VL")) "como música" else null
                ).joinToString(" · ")
                VigiaTvNueva.alAtrapado(tipo, titulo, id, o.optString("desde"), origen)
                val siguientes = ArrayList<String>().apply {
                    o.optJSONArray("siguientes")?.let { arr ->
                        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
                if (tipo == "short") {
                    val techoInicial = TvFlujo.prefsPerfil(this, "ajustes").getInt("altura", 0).takeIf { it > 0 }
                    TvFlujo.preResolver(applicationContext, TvFlujo.Pista(id, titulo = titulo, esShort = true), techoInicial)
                }
                // Pieza M: OK sobre la canción que suena en la vista previa la abre desde ese punto; la vista previa cede el reproductor
                val seg = o.optInt("seg").takeIf { it > 0 } ?: previa.segundosDe(id).takeIf { it >= 3 } ?: 0
                val esMusica = o.optBoolean("musica", false)
                previa.parar()
                if (reproductorMinimizado) {
                    actualizarMiniRepro(false)
                    TvReproductorActivity.actual()?.finish()
                }
                TvReproductorActivity.abrir(this, id, tipo, seg, o.optString("lista"), titulo, siguientes, esMusica)
            }
            "colaShorts" -> {
                val base = o.optString("base")
                val arr = o.optJSONArray("ids")
                if (base.isNotBlank() && arr != null) {
                    val ids = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                    if (ids.isNotEmpty()) TvReproductorActivity.agregarColaShorts(base, ids)
                }
            }
            // Pieza H: el reproductor avisa cuando termina de anotar una vista en `historial` (TvFlujo.apuntarHistorial).
            // Se reenvía al script para que la próxima vez que la interfaz pida la sección Historial la pinte con ese
            // video. El reproductor anota en segundo plano; el aviso llega aquí una sola vez por video.
            "historialAñadido" -> {
                val id = o.optString("id")
                if (Regex("^[A-Za-z0-9_-]{11}$").matches(id)) {
                    web?.evaluateJavascript("window.__sopHistorialAñadido && window.__sopHistorialAñadido(${o.toString()});", null)
                }
            }
            "red" -> if (o.optBoolean("hay")) {
                if (sinConexion) { sinConexion = false; mostrarAviso("Volvió la conexión."); armarInicio() }
            } else {
                sinConexion = true
                main.removeCallbacks(ocultarAviso)
                aviso?.apply { text = TEXTO_SIN_RED; visibility = View.VISIBLE; bringToFront() }
            }
            "inicio" -> {
                val como = o.optString("como")
                VigiaTvNueva.alInicioPintado(como, o.optInt("estantes"), o.optString("f"), o.optLong("h"))
                // Si la página pintó la espera porque lo nuevo llegó antes que el script, se lo vuelve a mandar
                if (como == "espera") inicioNuevo?.let { web?.evaluateJavascript("window.__sopInicioListo && window.__sopInicioListo($it);", null) }
                // Con la tarjeta de fallo a la vista, cada vez que se pide el Inicio se intenta otra vez; si vuelve a fallar no
                // se repinta (la página solo repinta un fallo sobre la espera), así que no hay bucle.
                if (como == "fallo") armarInicio()
            }
            "cuenta" -> mostrarAviso("Esto va con tu cuenta. Inicia sesión desde «Acceder», en el menú lateral.")
            // E-040: doble OK en la casita del riel. Sin cuenta en la interfaz, SOP rehace su Inicio aunque no haya caducado;
            // con cuenta, la página ya le pidió el suyo a la interfaz.
            "refrescarInicio" -> {
                mostrarAviso("Actualizando tu Inicio…")
                VigiaTvNueva.alRefrescoInicio(o.optBoolean("cuenta"))
                if (!o.optBoolean("cuenta")) armarInicio(refresco = true)
            }
            // «Suscribirse» en la página de un canal: los Seguidos de SOP, como en el reproductor (la página ya cambió el botón)
            "seguir" -> {
                val id = o.optString("id")
                if (!Regex("^UC[\\w-]{22}$").matches(id)) return
                val on = o.optBoolean("on")
                val url = TvSeguidos.urlDe(id)
                val antes = TvSeguidos.sigue(this, url)
                TvSeguidos.poner(this, url, on)
                if (on != antes) mostrarAviso(if (on) "Suscrito. Sus videos salen en Seguidos y en tu Inicio de SOP." else "Ya no sigues este canal.")
            }
            // T6b: «Ajustes de SOP» abre los Ajustes de SOP; «Cuenta» vuelve a la interfaz
            "ajustes" -> startActivity(Intent(this, TvAjustesActivity::class.java).putExtra(TvAjustesActivity.SECCION, o.optString("seccion")))
            "escapado" -> VigiaTvNueva.alSonido(escapado = true)
            "sonido" -> VigiaTvNueva.alSonido(escapado = false)
            // E-022: una orden de suscripción con el foco en una tarjeta o en el riel: no cambió los Seguidos ni salió aviso
            "suscripcionIgnorada" -> VigiaTvNueva.alAtrapado("suscripción ignorada", if (o.optBoolean("on")) "suscribirse" else "dejar de seguir", "", o.optString("donde"))
            "cortoBloqueado" -> VigiaTvNueva.alCortoBloqueado(o.optString("camino"), o.optString("id"), o.optString("desde"), o.optString("donde"))
            "salir" -> finish()
            "cuadros" -> VigiaTvNueva.alCuadros(o)
            "enganches" -> VigiaTvNueva.completarArranque(o)
            "sesionWeb" -> {
                val activa = o.optBoolean("activa", false)
                val nombre = o.optString("nombre", "")
                val antes = haySesionWeb(this)
                getSharedPreferences(PREF_SESION_WEB, MODE_PRIVATE).edit()
                    .putBoolean("activa", activa).putString("nombre", nombre).apply()
                CookieManager.getInstance().flush()
                if (activa) inicioNuevo = null
                else if (antes) armarInicio()
                val claveSesion = "$activa|$nombre"
                if (claveSesion != ultimaSesionClave) {
                    ultimaSesionClave = claveSesion
                    if (SystemClock.elapsedRealtime() - ultimoIntentoEscalaEn > 10_000L) intentosEscalaEnCiclo = 0
                }
                revisarEscala("sesión ($nombre)", o)
            }
        }
    }

    private fun anotarArranque(ms: Long) {
        if (arranqueAnotado) return
        arranqueAnotado = true
        VigiaTvNueva.alArranque(JSONObject().put("ms", ms).put("inyeccion", inyeccion).put("puente", puente)
            .put("webview", WebViewCompat.getCurrentWebViewPackage(this)?.versionName ?: "?"))
    }

    /** Pieza Z: registra la escala real del WebView y corrige (máximo 1 intento por activación) si se torció tras entrar/cambiar cuenta. */
    private fun revisarEscala(evento: String, o: JSONObject) {
        val e = o.optJSONObject("escala") ?: return
        val antes = o.optJSONObject("escalaAntes")
        @Suppress("DEPRECATION")
        val webScale = escalaWebActual.takeIf { it > 0f } ?: web?.scale ?: 0f
        val fisicoWeb = web?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val iw = e.optInt("iw")
        val cw = e.optInt("cw")
        val vvs = e.optDouble("vvs", -1.0)
        val dpr = e.optDouble("dpr", 0.0)
        val fisicoPag = e.optInt("fisico")
        val fs = e.optString("fs")

        val notas = ArrayList<String>(2)
        if (antes != null) {
            notas += "fuente ajustada (${antes.optInt("iw")}→$iw, ${antes.optString("fs")}→$fs)"
        }
        val sana = escalaSana
        val desborda = cw > 0 && iw > cw + 2
        val vvTorcida = vvs > 0.0 && kotlin.math.abs(vvs - 1.0) > 0.03
        val difSana = sana != null && (
            (iw > 0 && kotlin.math.abs(iw - sana.iw) > 4) ||
            (dpr > 0.0 && kotlin.math.abs(dpr - sana.dpr) > 0.05) ||
            (vvs > 0.0 && sana.vvs > 0.0 && kotlin.math.abs(vvs - sana.vvs) > 0.03) ||
            (webScale > 0f && sana.webScale > 0f && kotlin.math.abs(webScale - sana.webScale) > 0.08f)
        )
        val torcida = desborda || vvTorcida || difSana
        if (!torcida) {
            if (sana == null && evento == "lista" && iw > 0) escalaSana = EscalaSana(webScale, iw, vvs, dpr)
            if (evento == "lista") intentosEscalaEnCiclo = 0
            VigiaTvNueva.alEscala(evento, webScale, iw, cw, vvs, dpr, fisicoPag, fisicoWeb, fs, notas.joinToString(" · "))
            return
        }
        if (intentosEscalaEnCiclo < 1) {
            intentosEscalaEnCiclo++
            ultimoIntentoEscalaEn = SystemClock.elapsedRealtime()
            notas += "recarga correctora 1/1 (sana ${sana?.iw ?: cw}/${sana?.vvs ?: 1.0}/${sana?.webScale ?: webScale})"
            VigiaTvNueva.alEscala(evento, webScale, iw, cw, vvs, dpr, fisicoPag, fisicoWeb, fs, notas.joinToString(" · "))
            main.post {
                if (!isFinishing && !isDestroyed) {
                    // Pieza R: la recarga correctora de escala se hace sin capa. Si la página no arranca, el aviso de
                    // sin red ya está para el usuario; si arranca, no le hace falta ver la ola.
                    quitarWeb()
                    crearWeb()
                }
            }
        } else {
            notas += "persistió tras 1 intento (guarda anti-bucle)"
            VigiaTvNueva.alEscala(evento, webScale, iw, cw, vvs, dpr, fisicoPag, fisicoWeb, fs, notas.joinToString(" · "))
        }
    }

    /** Puente de respaldo para un WebView que no deja limitarlo al origen: se comprueba a mano en qué página está. */
    private inner class PuenteJs {
        @JavascriptInterface
        fun post(s: String) {
            main.post { if (web?.url?.let { android.net.Uri.parse(it).host } == "www.youtube.com") recibir(s) }
        }
    }

    // ---------------------------------------------------------------- la ola mientras carga

    private fun ponerCapa() {
        val d = resources.displayMetrics
        val c = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(
                ContextCompat.getColor(this@TvActivity, R.color.amanecer_cielo), ContextCompat.getColor(this@TvActivity, R.color.amanecer_lila),
                ContextCompat.getColor(this@TvActivity, R.color.amanecer_rosa), ContextCompat.getColor(this@TvActivity, R.color.amanecer_durazno)))
            isClickable = true
        }
        val lado = (d.widthPixels * 0.35f).toInt()
        val dy = ((0.38f - 0.5f) * d.heightPixels).toInt()
        val ola = ImageView(this).apply { setImageResource(R.drawable.logo_ola) }
        c.addView(ola, FrameLayout.LayoutParams(lado, lado, Gravity.CENTER).apply { topMargin = 2 * dy })
        val t = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@TvActivity, R.color.mar_texto))
            textSize = 18f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        // Debajo de la ola. (Hasta T2 quedaba a 1,25 veces el logo bajo el centro: fuera de la pantalla, y sin red solo se veía la ola.)
        c.addView(t, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            topMargin = 2 * dy + (lado * 0.45f).toInt()
        })
        // Pieza T: el consejo del día, debajo del texto de estado (el texto de estado solo aparece con error de red; el
        // consejo está siempre que la capa está a la vista, en el arranque y en el velo de cuenta). Va en su propio
        // TextView para no mezclarse con `capaTexto` y para poder animarse solo.
        val consejo = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@TvActivity, R.color.mar_texto_suave))
            textSize = 16f
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding((24 * resources.displayMetrics.density).toInt(), 0, (24 * resources.displayMetrics.density).toInt(), 0)
            visibility = View.GONE
        }
        c.addView(consejo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            topMargin = 2 * dy + (lado * 0.45f).toInt() + (resources.displayMetrics.density * 40).toInt()
        })
        raiz.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        capa = c
        capaOla = ola
        capaTexto = t
        capaConsejo = consejo
        consejosHoy = consejosDelDia()
        animarOla(true)
        arrancarConsejos()
    }

    private fun animarOla(activo: Boolean) {
        pulsoOla?.cancel()
        pulsoOla = null
        val ola = capaOla ?: return
        if (!activo) {
            ola.alpha = 1f
            ola.scaleX = 1f
            ola.scaleY = 1f
            return
        }
        val a = android.animation.ObjectAnimator.ofFloat(ola, View.ALPHA, 1f, 0.55f).apply {
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
        }
        val sx = android.animation.ObjectAnimator.ofFloat(ola, View.SCALE_X, 0.96f, 1.04f).apply {
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
        }
        val sy = android.animation.ObjectAnimator.ofFloat(ola, View.SCALE_Y, 0.96f, 1.04f).apply {
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
        }
        pulsoOla = android.animation.AnimatorSet().apply {
            playTogether(a, sx, sy)
            duration = 850
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            start()
        }
    }

    /** Pieza T: pinta el consejo del turno y programa el siguiente a los ~4 s. Se para solo al destapar. */
    private fun arrancarConsejos() {
        pararConsejos()
        if (consejosHoy.isEmpty()) return
        consejoIdx = 0
        val tv = capaConsejo ?: return
        tv.text = consejosHoy[0]
        tv.visibility = View.VISIBLE
        tv.alpha = 1f
        programarSiguienteConsejo()
    }

    private fun programarSiguienteConsejo() {
        val tv = capaConsejo ?: return
        if (tv.visibility != View.VISIBLE) return
        val r = Runnable {
            if (capa?.visibility != View.VISIBLE) return@Runnable
            val t = capaConsejo ?: return@Runnable
            // Desvanecer el actual (300 ms), cambiar el texto y aparecer (300 ms). El siguiente entra a los 4 s del
            // inicio del ciclo.
            t.animate().alpha(0f).setDuration(300).withEndAction {
                if (capa?.visibility != View.VISIBLE) return@withEndAction
                consejoIdx = (consejoIdx + 1) % consejosHoy.size
                t.text = consejosHoy[consejoIdx]
                t.animate().alpha(1f).setDuration(300).start()
            }.start()
            programarSiguienteConsejo()
        }
        consejoRun = r
        main.postDelayed(r, 4_000L)
    }

    private fun pararConsejos() {
        consejoRun?.let { main.removeCallbacks(it) }
        consejoRun = null
        capaConsejo?.animate()?.cancel()
        capaConsejo?.alpha = 1f
    }

    private fun cubrirPorCuenta(motivo: String) {
        if (isFinishing || isDestroyed) return
        if (!esperandoVeloCuenta) {
            esperandoVeloCuenta = true
            veloCuentaDesde = SystemClock.elapsedRealtime()
            motivoVelo = motivo
        }
        mostrarCapa(null)
        main.removeCallbacks(destaparPorTiempo)
        main.postDelayed(destaparPorTiempo, ESPERA_MAXIMA_MS)
    }

    private fun mostrarCapa(texto: String?) {
        cubierta = true
        capa?.apply { alpha = 1f; visibility = View.VISIBLE; bringToFront() }
        aviso?.bringToFront()
        capaTexto?.apply { text = texto ?: ""; visibility = if (texto == null) View.GONE else View.VISIBLE }
        animarOla(texto == null)
        // Pieza T: los consejos se pintan solo cuando la capa es de «cargando» (texto == null): en el aviso de error de
        // red (`texto != null`) el usuario necesita ver el mensaje, no un consejo.
        if (texto == null) arrancarConsejos() else { pararConsejos(); capaConsejo?.visibility = View.GONE }
    }

    private fun destapar() {
        main.removeCallbacks(destaparPorTiempo)
        if (!cubierta || sinRed) return
        cubierta = false
        pararConsejos()   // Pieza T: al destapar, el consejo se para. Al volver a `mostrarCapa(null)`, arranca de nuevo.
        animarOla(false)
        capa?.animate()?.alpha(0f)?.setDuration(250)?.withEndAction { capa?.visibility = View.GONE; quitarFondosDebajo() }?.start()
        web?.requestFocus()
    }

    // E-020 variante F: con la página opaca encima, el fondo de la ventana y el de `raiz` se pintaban debajo en cada
    // cuadro (dos rellenos de pantalla completa que nadie ve). Se quitan al destapar y vuelven si la página se va.
    private fun quitarFondosDebajo() {
        if (web == null || cubierta) return
        window.setBackgroundDrawable(null)
        raiz.background = null
        VigiaTvNueva.fondosQuitados++
    }

    private fun ponerFondosDebajo() {
        window.setBackgroundDrawable(ColorDrawable(fondoTema))
        raiz.setBackgroundColor(fondoTema)
    }

    private val destaparPorTiempo = Runnable {
        if (esperandoVeloCuenta) {
            VigiaTvNueva.alVeloCuenta(motivoVelo, ESPERA_MAXIMA_MS, porTiempo = true)
            esperandoVeloCuenta = false
        }
        anotarArranque(-1)
        destapar()
    }

    // ---------------------------------------------------------------- aviso

    private var miniReproBarra: LinearLayout? = null
    private var miniReproTexto: TextView? = null
    private var miniVideoView: androidx.media3.ui.PlayerView? = null
    private var miniProgreso: android.widget.ProgressBar? = null
    private var miniCtlFuturo: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null
    private var miniCtl: androidx.media3.session.MediaController? = null
    private val miniProgresoTick = object : Runnable {
        override fun run() {
            if (!reproductorMinimizado || isFinishing || isDestroyed) return
            val c = miniCtl
            val pb = miniProgreso
            if (c != null && pb != null) {
                val dur = c.duration.takeIf { it > 0L && it != androidx.media3.common.C.TIME_UNSET } ?: 0L
                val pos = c.currentPosition.coerceAtLeast(0L)
                pb.max = 1000
                pb.progress = if (dur > 0L) ((pos * 1000L) / dur).toInt().coerceIn(0, 1000) else 0
            }
            main.postDelayed(this, 1000L)
        }
    }

    private fun conectarMiniControlador() {
        if (miniCtl != null) {
            miniVideoView?.player = ReproductorSeguro.paraVista(miniCtl!!)
            return
        }
        if (miniCtlFuturo != null) return
        val token = androidx.media3.session.SessionToken(this, android.content.ComponentName(this, ReproductorService::class.java))
        val f = androidx.media3.session.MediaController.Builder(this, token).buildAsync()
        miniCtlFuturo = f
        f.addListener({
            if (isFinishing || isDestroyed) return@addListener
            val c = try { f.get() } catch (_: Throwable) { null } ?: return@addListener
            miniCtl = c
            if (reproductorMinimizado) {
                miniVideoView?.player = ReproductorSeguro.paraVista(c)
            }
        }, androidx.core.content.ContextCompat.getMainExecutor(this))
    }

    private fun soltarMiniControlador() {
        main.removeCallbacks(miniProgresoTick)
        miniVideoView?.player = null
        miniCtl = null
        miniCtlFuturo?.let { androidx.media3.session.MediaController.releaseFuture(it) }
        miniCtlFuturo = null
    }

    private fun ponerMiniRepro() {
        
        val d = resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val caja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(10), px(10), px(10), px(10))
            background = GradientDrawable().apply {
                setColor(0xF00E1014.toInt())
                cornerRadius = 16 * d
                setStroke(px(1), 0x80C3C9CF.toInt())
            }
            elevation = 110 * d
            visibility = View.GONE
            isFocusable = false
            setOnClickListener { TvReproductorActivity.restaurarDesdeMinimizado(this@TvActivity) }
        }
        val videoCont = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(0xFF000000.toInt()); cornerRadius = 10 * d }
            clipToOutline = true
        }
        val pv = androidx.media3.ui.PlayerView(this).apply {
            useController = false
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(0xFF080A0D.toInt())
            isFocusable = false
        }
        miniVideoView = pv
        videoCont.addView(pv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val cabMini = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(4), px(6), px(4))
        }
        cabMini.addView(ImageView(this).apply { setImageResource(R.drawable.logo_ola); isFocusable = false },
            LinearLayout.LayoutParams(px(16), px(16)).apply { marginEnd = px(4) })
        cabMini.addView(TextView(this).apply {
            text = "SOP"; setTextColor(0xFFE9EDF1.toInt()); textSize = 10f; typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        videoCont.addView(cabMini, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        caja.addView(videoCont, LinearLayout.LayoutParams(px(232), px(130)))

        val tx = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(px(2), px(6), px(2), px(4))
            isFocusable = false
        }
        miniReproTexto = tx
        caja.addView(tx, LinearLayout.LayoutParams(px(232), ViewGroup.LayoutParams.WRAP_CONTENT))

        val pb = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressDrawable?.setColorFilter(0xFF23B5E8.toInt(), android.graphics.PorterDuff.Mode.SRC_IN)
        }
        miniProgreso = pb
        caja.addView(pb, LinearLayout.LayoutParams(px(232), px(4)).apply { bottomMargin = px(8) })

        val filaBot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filaBot.addView(TextView(this).apply {
            text = "Expandir"
            setTextColor(0xFF0E1014.toInt())
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(px(12), px(5), px(12), px(5))
            background = GradientDrawable().apply { setColor(0xFFE9EDF1.toInt()); cornerRadius = 10 * d }
            isFocusable = false
            setOnClickListener { TvReproductorActivity.restaurarDesdeMinimizado(this@TvActivity) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(8) })
        filaBot.addView(TextView(this).apply {
            text = "Cerrar"
            setTextColor(0xFFE9EDF1.toInt())
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(px(12), px(5), px(12), px(5))
            background = GradientDrawable().apply {
                setColor(0x33FFFFFF)
                cornerRadius = 10 * d
                setStroke(px(1), 0x4DFFFFFF)
            }
            isFocusable = false
            setOnClickListener {
                TvReproductorActivity.actual()?.remotoCerrarDesdeMini()
                actualizarMiniRepro(false)
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        caja.addView(filaBot, LinearLayout.LayoutParams(px(232), ViewGroup.LayoutParams.WRAP_CONTENT))

        miniReproBarra = caja
        raiz.addView(caja, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END).apply { bottomMargin = px(20); marginEnd = px(24) })
        refrescarMiniRepro()
    }

    private fun refrescarMiniRepro() {
        val barra = miniReproBarra ?: return
        if (!reproductorMinimizado) {
            barra.visibility = View.GONE
            soltarMiniControlador()
        } else {
            val t = tituloMinimizado.ifBlank { "Reproducción activa" }
            miniReproTexto?.text = t
            barra.visibility = View.VISIBLE
            conectarMiniControlador()
            main.removeCallbacks(miniProgresoTick)
            main.post(miniProgresoTick)
        }
    }

    private fun ponerAviso() {
        val d = resources.displayMetrics.density
        val a = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            background = GradientDrawable().apply { setColor((0xE6 shl 24) or Edicion.VELO_RGB); cornerRadius = 14 * d }
            setPadding((22 * d).toInt(), (12 * d).toInt(), (22 * d).toInt(), (12 * d).toInt())
            visibility = View.GONE
            isFocusable = false
            elevation = 120 * d
        }
        raiz.addView(a, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (36 * d).toInt() })
        aviso = a
    }

    /** Sin red la interfaz no avisa nada (se queda en «Cargando…» o en los marcadores grises): el aviso de SOP queda puesto. */
    private var sinConexion = false
    private val TEXTO_SIN_RED = "Sin conexión. Lo que ya cargó sigue a la vista; lo demás llega cuando vuelva la red."
    private val ocultarAviso = Runnable { if (sinConexion) aviso?.text = TEXTO_SIN_RED else aviso?.visibility = View.GONE }

    private fun mostrarAviso(t: String) {
        aviso?.apply { text = t; visibility = View.VISIBLE; bringToFront() }
        main.removeCallbacks(ocultarAviso)
        main.postDelayed(ocultarAviso, 4000)
    }

    // ---------------------------------------------------------------- el control

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) Tv.ultimaTecla = SystemClock.uptimeMillis()
        val k = e.keyCode
        if (k == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                if (e.repeatCount == 0) {
                    atrasDesde = SystemClock.uptimeMillis()
                    if (cubierta) finish() else mandarAtras()
                } else if (SystemClock.uptimeMillis() - atrasDesde >= ATRAS_MANTENIDO_MS) {
                    finish()   // salida de seguridad si la interfaz no responde al Atrás
                }
            }
            return true
        }
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO) {
            if (e.action == KeyEvent.ACTION_UP) VigiaTvNueva.mostrar(this)
            return true
        }
        if (cubierta) {
            if (sinRed && e.action == KeyEvent.ACTION_UP && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) recargar()
            return true   // con la ola puesta, las teclas no mueven la interfaz que está detrás
        }
        return super.dispatchKeyEvent(e)
    }

    /** El Atrás del control no llega solo a la página: se le pasa como la tecla Escape, que la interfaz entiende como «atrás». */
    private fun mandarAtras() {
        web?.let {
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        }
    }

    // ---------------------------------------------------------------- vigías y ciclo de vida

    private val reloj = object : Runnable {
        override fun run() {
            VigiaMemoria.muestrearAbierta(this@TvActivity, "la interfaz nueva")
            val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            VigiaTvNueva.alMemoria(mi.availMem / (1024 * 1024), mi.lowMemory, 10)
            main.postDelayed(this, 10_000)
        }
    }

    private val recrearDiferida = Runnable {
        alCerrarReproductorCallback = null
        if (aLaVista && web == null && !isFinishing && !isDestroyed) crearWeb()
    }

    private fun recrearCuandoCierre() {
        main.removeCallbacks(recrearDiferida)
        alCerrarReproductorCallback = {
            main.removeCallbacks(recrearDiferida)
            main.postDelayed(recrearDiferida, 120)
        }
        // Respaldo acotado si onDestroy del reproductor ya ocurrió entremedias
        main.postDelayed(recrearDiferida, 700)
    }

    private fun irAInicioWeb() {
        previa.parar()
        web?.evaluateJavascript("window.__sopIrAInicio && window.__sopIrAInicio();", null)
    }

    private fun aplicarPantallaCompleta() {
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) aplicarPantallaCompleta()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!isFinishing && !isDestroyed) manejarIntentMusicaTv(intent)
    }

    private fun manejarIntentMusicaTv(i: Intent?) {
        if (i == null) return
        val esMusicaTv = i.data?.toString() == WidgetMusica.URI_ABRIR_MUSICA_TV ||
            i.action == WidgetMusica.ACTION_ABRIR_MUSICA_TV ||
            i.getBooleanExtra("abrir_musica_tv", false)
        if (!esMusicaTv) return
        i.data = null
        i.action = null
        i.removeExtra("abrir_musica_tv")
        // Enlace profundo de «Ahora suena»: si el reproductor sigue vivo se restaura tal cual (sin reiniciar
        if (TvReproductorActivity.actual() != null) {
            TvReproductorActivity.restaurarDesdeMinimizado(this)
            return
        }
        if (!WidgetMusica.disponibleTv(this)) return
        val estado = WidgetMusica.estadoMusicaTv(this) ?: return
        // Música local guardada (id = URL de red): sin el reproductor vivo no se puede reabrir; quedarse aquí
        // antes que abrir un reproductor con una dirección que no es un video.
        if (estado.id.startsWith("http")) return
        val seg = (estado.posicionMs / 1000L).toInt().coerceAtLeast(0)
        main.post {
            if (!isFinishing && !isDestroyed) {
                TvReproductorActivity.abrir(this, estado.id, "video", seg, estado.listaId, estado.titulo, emptyList(), true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return   
        aLaVista = true
        aplicarPantallaCompleta()
        instanciaViva = java.lang.ref.WeakReference(this)
        Edicion.iniciarSync(applicationContext)
        WidgetMusica.alSincronizarEnInicio(this)
        refrescarMiniRepro()
        val recienCreada = paginaPendiente
        if (paginaPendiente || (web == null && !sinRed && !reproductorActivo)) {
            paginaPendiente = false
            TvAjustesActivity.cambioQueRecarga = false
            // Pieza R: si la página murió detrás del reproductor, al volver se rehace sin capa. Los pasos R.1–R.4 ya
            // quitaron los `mostrarCapa` de esos caminos; por si el estado `cubierta` quedó torcido por una caída
            // anterior, se apaga aquí.
            cubierta = false
            if (capa?.visibility == View.VISIBLE) { capa?.visibility = View.GONE }
            if (reproductorActivo) recrearCuandoCierre() else crearWeb()
        }
        // Volviendo de los Ajustes de SOP con un cambio que la página pinta (la cuenta del riel, lo oculto): se rehace entera
        if (TvAjustesActivity.cambioQueRecarga && web != null) { TvAjustesActivity.cambioQueRecarga = false; recreate(); return }
        pantallaPrevia = CuadrosTv.pantalla
        CuadrosTv.pantalla = pantallaMia
        web?.onResume()
        if (reproductorActivo) main.postDelayed({ if (aLaVista && !isFinishing && !isDestroyed) armarInicio() }, 500) else armarInicio()   // al volver del reproductor, tras soltar el flujo
        // Los Seguidos pueden haber cambiado en el reproductor: la página marca con ellos sus botones «Suscribirse»
        web?.evaluateJavascript("window.__sopSeguidos && window.__sopSeguidos(${TvSeguidos.idsJs(this)});", null)
        canalPendiente?.let { id ->
            canalPendiente = null
            if (Regex("UC[A-Za-z0-9_-]{22}").matches(id))
                main.postDelayed({ web?.evaluateJavascript("window.__sopIrACanal && window.__sopIrACanal('$id');", null) }, 250)
        }
        if (abrirCuentaPendiente && !recienCreada && web != null) {
            abrirCuentaPendiente = false
            main.postDelayed({ web?.evaluateJavascript("window.__sopAbrirCuenta && window.__sopAbrirCuenta();", null) }, 150)
        }
        if (irInicioPendiente && web != null) {
            irInicioPendiente = false
            main.postDelayed({ irAInicioWeb() }, 180)
        }
    }

    override fun onPause() {
        super.onPause()
        aLaVista = false
        // Al salir al menú del televisor, la fila «Ahora suena» queda publicada/actualizada si suena música
        WidgetMusica.alSincronizarEnInicio(this)
        previa.parar()   // Pieza M: la vista previa no sigue sonando fuera de la lista (Inicio, Ajustes, el reproductor)
        main.removeCallbacks(recrearDiferida)
        alCerrarReproductorCallback = null
        if (CuadrosTv.pantalla === pantallaMia) CuadrosTv.pantalla = pantallaPrevia
        web?.onPause()
        CookieManager.getInstance().flush()
        VigiaTvNueva.guardarYa()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) VigiaTvNueva.alPresion()
    }

    private var volviendo = false

    /** Abierta desde la puerta de la TV de siempre: esa se cerró al abrir esta (dos controladores sobre el mismo reproductor
     *  chocaban, y en el box sobra la memoria), así que al salir se vuelve a abrir. */
    override fun finish() {
        if (!volviendo && intent?.getBooleanExtra(EXTRA_DESDE_LA_DE_SIEMPRE, false) == true) {
            volviendo = true
            try { startActivity(Intent(this, MainActivity::class.java)) } catch (_: Throwable) { }
        }
        super.finish()
    }

    /**
     * Si se abre la TV de siempre mientras esta vive (el lanzador de la TV tras pulsar Inicio, o un enlace), esta se cierra sin
     * volver a abrir la otra. Sin esto, el lanzador ponía la TV de siempre encima de esta en la misma tarea (la puerta cerró
     * la actividad raíz y el lanzador ya no la reconoce): el WebView seguía vivo debajo y Atrás en la de siempre volvía aquí.
     */
    private val vigilaLaDeSiempre = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(a: Activity, b: Bundle?) {
            // T8: la TV de siempre ya no existe en la TV; MainActivity solo pasa para abrir esta, que se queda
            if (a is MainActivity && !isFinishing && !Tv.esTv(a)) { volviendo = true; finish() }
        }
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    override fun onDestroy() {
        previa.parar()
        application.unregisterActivityLifecycleCallbacks(vigilaLaDeSiempre)
        if (instancia?.get() === this) instancia = null
        main.removeCallbacksAndMessages(null)
        alCerrarReproductorCallback = null
        quitarWeb()
        CuadrosTv.soltar(window)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- utilidades

    /** User agent de TV con la marca y el modelo reales del aparato (el de T0). */
    private fun userAgent(): String {
        fun limpio(s: String?) = (s ?: "").trim().replace(Regex("[\\s_/;()]+"), "-").ifEmpty { "x" }
        fun suave(s: String?) = (s ?: "").trim().replace(Regex("[;()]+"), "-").ifEmpty { "x" }
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "armeabi-v7a"
        val anio = Calendar.getInstance().apply { timeInMillis = Build.TIME }.get(Calendar.YEAR)
        return "Mozilla/5.0 (Linux $abi; Android ${Build.VERSION.RELEASE}) Cobalt/25.lts.30 (unlike Gecko) v8/8.8-jit gles Starboard/15, " +
            "${limpio(Build.MANUFACTURER)}_ATV_${limpio(Build.BOARD)}_$anio/${limpio(Build.ID)} (${suave(Build.BRAND)}, ${suave(Build.MODEL)})"
    }

    @Suppress("DEPRECATION")
    private fun hz(): Float = (if (Build.VERSION.SDK_INT >= 30) display?.refreshRate else windowManager.defaultDisplay.refreshRate)
        ?.takeIf { it in 20f..240f } ?: 60f

    private fun esEmulador(): Boolean =
        Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu") || Build.PRODUCT.startsWith("sdk_")
}
