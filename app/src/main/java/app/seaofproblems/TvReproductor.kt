package app.seaofproblems

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.LruCache
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import app.seaofproblems.data.Http
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * TV nueva, pieza T3 «Reproductor de TV, base» (diseno/tv-nueva/DISENO.md): la única pantalla nativa de la TV nueva.
 *
 * Suena en el ReproductorService de siempre (Fish va en su cadena de audio), conectado con un MediaController; el flujo lo
 * elige TvFlujo. Video a pantalla completa; cualquier tecla saca los controles: título y canal arriba, una línea de tiempo
 * fina abajo y la fila de botones. Atrás vuelve a la interfaz, que sigue viva detrás (TvActivity), con
 * la misma tarjeta enfocada. La rueda nunca es el final: pasado un tope sale un mensaje con «Reintentar» y «Bajar calidad».
 * Los Shorts suenan aquí también, en vertical, y arriba y abajo pasan al Short anterior o al siguiente.
 * Se saltan los tramos de patrocinio y los demás que salta el teléfono, con las mismas categorías y de la misma base pública.
 *
 * Pieza T4 «Reproductor de TV, menús»: Me gusta y No me gusta (votos de SOP, del perfil), Calidad (solo hasta el techo del
 * aparato, TvTecho), Subtítulos, Velocidad y Audio; cada menú se abre en un panel a la derecha. Debajo, «A continuación»: una
 * franja ligera sobre el video con lo que sigue en la cola y los relacionados, que solo se abre con Abajo (nunca sola al
 * terminar, hallazgo (h)).
 *
 * Presentación de los controles como el reproductor de YouTube en TV (observación de SOP en la TV real, 2026-12-07): el
 * título arriba a la izquierda; abajo, el tiempo, la línea a todo el ancho y debajo una sola fila de botones redondos en
 * grupos, los de reproducir en el centro y los de la persona y los menús a la derecha. Cada botón lleva su icono, y el
 * enfocado dice su nombre (hallazgo (a)). El foco es el de SOP: tinte suave y anillo del acento, como en la interfaz (T2).
 *
 * El video se encoge con las hojas de opciones (SOP, 2026-12-14, mirando la TV oficial): al abrir Ajustes o uno de sus menús,
 * el video y lo que va con él se encogen al hueco que deja la hoja, enteros y con su forma, sobre el fondo de la edición; al
 * cerrarla vuelven a pantalla completa. 0,12 s con salida suave; con el Modo rendimiento, al momento. Ni los Comentarios ni
 * «A continuación» encogen el video.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class TvReproductorActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_TIPO = "tipo"
        private const val EXTRA_SEG = "seg"
        private const val EXTRA_LISTA = "lista"
        private const val EXTRA_TITULO = "titulo"
        private const val EXTRA_SIGUIENTES = "siguientes"
        private const val EXTRA_MUSICA = "musica"
        private const val EXTRA_LOCAL_JSON = "local_json"
        @Volatile private var instanciaActual: java.lang.ref.WeakReference<TvReproductorActivity>? = null
        /** Pasado este tiempo sin sonar (o parado cargando), sale el mensaje con Reintentar y Bajar calidad (hallazgo (k)). */
        private const val ESPERA_MAXIMA_MS = 20_000L
        /** E-038 v2: tras este rato cargando, SOP intenta solo (direcciones frescas; luego una calidad menos), sin mensaje. */
        private const val ESPERA_RECUPERAR_MS = 10_000L
        private const val CONTROLES_MS = 5_000L
        /** La cuenta atrás de la reproducción automática al terminar un video. */
        private const val CUENTA_MS = 10_000L
        /** Temporizador para dormir (SOP): el volumen baja poco a poco en este último tramo, como en el teléfono. */
        private const val BAJADA_DORMIR_MS = 30_000L
        private const val TEMPORIZADOR = "Temporizador para dormir"
        /** En la fila de Ajustes va corto, para que quepa la hora («Hasta las 23:40») sin ensanchar el panel sobre el video. */
        private const val TEMPORIZADOR_FILA = "Temporizador"
        private const val FRANJA_MS = 15_000L
        private const val SALTO_MS = 10_000L
        private val ESCALONES = intArrayOf(2160, 1440, 1080, 720, 480, 360, 240, 144)
        /** Las velocidades del menú (las del teléfono, hasta 2×: en la TV más allá no se sigue). */
        private val VELOCIDADES = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        /** «A continuación»: tandas por partes que crecen al avanzar hacia la derecha (sin tope corto). */
        private const val MAX_DE_COLA = 16
        private const val MAX_RELACIONADOS = 32
        private const val POR_FILA = 8
        private const val TANDA_FILA = 12
        private const val VENTANA_IMAGENES = 10
        private const val RANGO_PRIMERA = 0
        private const val RANGO_DEL_CANAL = 1
        private const val RANGO_MIX = 2
        private const val RANGO_SUGERIDOS = 3
        private const val RANGO_OTRO_CANAL = 4
        /** Alto de las filas con más de una: la primera entera y asomando la siguiente, para que se vea que hay más abajo. */
        private const val ALTO_FILAS_DP = 260
        private const val SUBS_ABAJO = 0.07f
        /** El video que se encoge con una hoja de opciones: 0,12 s con salida suave y sin rebote, como la interfaz (E-020, variante E). */
        private const val ENCOGER_MS = 120L
        /** El margen del video encogido en el hueco que deja la hoja (arriba, abajo y a cada lado). */
        private const val MARGEN_ENCOGIDO_DP = 10

        /** [tipo]: «video», «short» o «lista» (entonces [id] es la lista). [lista]: la lista o el mix al que pertenece el video. */
        fun abrir(ctx: Context, id: String, tipo: String, seg: Int, lista: String, titulo: String, siguientes: List<String> = emptyList(), esMusica: Boolean = false) {
            val i = Intent(ctx, TvReproductorActivity::class.java)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_TIPO, tipo).putExtra(EXTRA_SEG, seg)
                .putExtra(EXTRA_LISTA, lista).putExtra(EXTRA_TITULO, titulo).putExtra(EXTRA_MUSICA, esMusica)
            if (siguientes.isNotEmpty()) i.putStringArrayListExtra(EXTRA_SIGUIENTES, ArrayList(siguientes))
            ctx.startActivity(i)
        }

        /** B8 (AVANZADO): abre una lista de música local transmitida por la red local del celular. */
        fun abrirLocal(ctx: Context, pistas: List<TvFlujo.Pista>, seg: Int = 0) {
            val primera = pistas.firstOrNull() ?: return
            val arr = JSONArray()
            for (p in pistas) {
                val u = p.urlLocal ?: p.id
                arr.put(JSONObject().put("url", u).put("titulo", p.titulo).put("canal", p.canal).put("artista", p.canal)
                    .put("album", p.album).put("artistaAlbum", p.artistaAlbum).put("anio", p.anio)
                    .put("portada", p.miniatura ?: "").put("dur", p.duracionSeg))
            }
            val i = Intent(ctx, TvReproductorActivity::class.java)
                .putExtra(EXTRA_ID, primera.urlLocal ?: primera.id)
                .putExtra(EXTRA_TIPO, "video")
                .putExtra(EXTRA_SEG, seg)
                .putExtra(EXTRA_TITULO, primera.titulo)
                .putExtra(EXTRA_MUSICA, true)
                .putExtra(EXTRA_LOCAL_JSON, arr.toString())
            ctx.startActivity(i)
        }

        /** B7 (AVANZADO): restaura el reproductor de TV minimizado en segundo plano sin reiniciar la reproducción. */
        internal fun restaurarDesdeMinimizado(ctx: Context) {
            val act = actual() ?: return
            TvActivity.actualizarMiniRepro(false)
            val i = Intent(ctx, TvReproductorActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(i)
            act.main.post { act.onStart() }
        }

        /** B10: devuelve el índice siguiente de la cola si debe continuar automáticamente al terminar, o -1 si no hay siguiente. */
        internal fun siguienteIndiceAlTerminar(dormirAlTerminar: Boolean, idx: Int, colaSize: Int): Int =
            if (!dormirAlTerminar && idx + 1 < colaSize) idx + 1 else -1

        /** B10: en música de TV o con reproducción automática activa, la cola sigue con relacionados al acabarse los fijos. */
        internal fun debeAutoAvanzarAlTerminar(dormirAlTerminar: Boolean, esMusica: Boolean, autoplayVideos: Boolean): Boolean =
            !dormirAlTerminar && (esMusica || autoplayVideos)

        /** Pieza N: completa la tanda fresca de Shorts llegada de la secuencia del servidor sin repetir visitas previas. */
        fun agregarColaShorts(baseId: String, ids: List<String>) {
            val act = instanciaActual?.get() ?: return
            act.main.post {
                if (act.isFinishing || act.isDestroyed || !act.esShorts || act.listaId.isNotBlank()) return@post
                if (act.cola.firstOrNull()?.id != baseId) return@post
                val ya = act.cola.map { it.id }.toHashSet()
                val extras = ids.filter { it.isNotBlank() && ya.add(it) }.map { TvFlujo.Pista(it, esShort = true) }
                if (extras.isEmpty()) return@post
                act.cola = act.cola + extras
                act.actualizarBotones()
                act.resolverMetadatosCola()
                if (act.sonando && !act.soltado) act.cola.getOrNull(act.idx + 1)?.let { TvFlujo.preResolver(act.applicationContext, it, act.techo) }
            }
        }

        /** Control remoto AVANZADO: devuelve la instancia viva del reproductor (solo desde el hilo principal). */
        internal fun actual(): TvReproductorActivity? = instanciaActual?.get()?.takeIf { !it.isFinishing && !it.isDestroyed && !it.soltado }

        /**
         * «Añadir a la cola» desde el celular cuando no hay reproductor a la vista (inicio, minimizado o
         * detectado tarde): queda aquí y entra en la cola la próxima vez que se abra algo en la TV.
         * Encolar nunca abre ni pone a sonar nada por sí solo.
         */
        private val colaPendienteRemota = ArrayList<TvFlujo.Pista>()

        internal fun encolarPendiente(p: TvFlujo.Pista) {
            synchronized(colaPendienteRemota) {
                if (colaPendienteRemota.lastOrNull()?.id == p.id) return
                colaPendienteRemota.add(p)
                while (colaPendienteRemota.size > 50) colaPendienteRemota.removeAt(0)
            }
        }

        internal fun encolarPendienteSiguiente(p: TvFlujo.Pista) {
            synchronized(colaPendienteRemota) {
                colaPendienteRemota.removeAll { it.id == p.id && !p.esLocal }
                colaPendienteRemota.add(0, p)
                while (colaPendienteRemota.size > 50) colaPendienteRemota.removeAt(colaPendienteRemota.lastIndex)
            }
        }

        /** Lo pendiente de encolar, vaciándolo (solo lo recoge un reproductor que ya tiene cola propia). */
        private fun tomarPendientes(): List<TvFlujo.Pista> = synchronized(colaPendienteRemota) {
            val l = colaPendienteRemota.toList(); colaPendienteRemota.clear(); l
        }

        /** Regla pura de segundo plano en TV: solo AVANZADO, solo TV, solo música activa (no Shorts ni video normal). */
        internal fun debeSeguirMusicaEnFondo(
            esAvanzado: Boolean,
            esTv: Boolean,
            esMusica: Boolean,
            esShort: Boolean,
            playWhenReady: Boolean
        ): Boolean = esAvanzado && esTv && esMusica && !esShort && playWhenReady
    }

    /** Lo que el reproductor compartido tenía antes de entrar: al salir se le devuelve (el teléfono y la TV de siempre lo usan). */
    private class Previos(val pistas: TrackSelectionParameters, val velocidad: PlaybackParameters, val repetir: Int, val aleatorio: Boolean, val volumen: Float) {
        fun devolver(c: Player) {
            c.trackSelectionParameters = pistas; c.playbackParameters = velocidad
            c.repeatMode = repetir; c.shuffleModeEnabled = aleatorio; c.volume = volumen
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var raiz: FrameLayout
    /** Lo que se encoge con una hoja de opciones: el video, los subtítulos, la rueda, los controles, la capa de los Shorts y «Omitir …». */
    private lateinit var escena: FrameLayout
    /** El fondo que queda libre con el video encogido: el de la edición, con el tema de las hojas (AVANZADO, negro AMOLED). */
    private lateinit var fondoEscena: View
    private var fondoEncogido = Color.BLACK
    /** El ancho (px) que la hoja de opciones abierta le quita al video; 0 = a pantalla completa. */
    private var reservado = 0
    private val curvaEncoger = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
    private lateinit var vista: PlayerView
    private lateinit var subs: SubtitleView
    private lateinit var cargando: CargandoView
    private lateinit var controles: FrameLayout
    private lateinit var abajo: LinearLayout
    private lateinit var tvTitulo: TextView
    private lateinit var tvCanal: TextView
    private lateinit var tvPosicion: TextView
    private lateinit var tvTotal: TextView
    private lateinit var linea: LineaTiempo
    private lateinit var zonaBotones: FrameLayout
    private lateinit var filaControles: LinearLayout
    private lateinit var rotulo: TextView
    private lateinit var btnAnterior: BotonRedondo
    private lateinit var btnPlay: BotonRedondo
    private lateinit var btnSiguiente: BotonRedondo
    private lateinit var btnMeGusta: BotonRedondo
    private lateinit var btnNoMeGusta: BotonRedondo
    private lateinit var btnAjustes: BotonRedondo   // Calidad, Subtítulos, Velocidad y Audio, en un solo panel (como el teléfono)
    private lateinit var btnCanal: BotonRedondo
    private lateinit var btnSuscribir: BotonRedondo
    private lateinit var btnComentarios: BotonRedondo
    private lateinit var btnMusica: BotonRedondo
    private lateinit var franja: LinearLayout
    private lateinit var flechaFranja: ImageView
    private lateinit var scrollFranja: ScrollView   // las filas, hacia abajo
    private lateinit var filas: LinearLayout
    private lateinit var hoja: LinearLayout
    private lateinit var hojaTitulo: TextView
    private lateinit var hojaLista: LinearLayout
    private lateinit var hojaScroll: ScrollView
    private lateinit var panel: LinearLayout
    private lateinit var tvPanel: TextView
    private lateinit var btnBajar: BotonTv
    private lateinit var btnReintentar: BotonTv

    private var futuro: ListenableFuture<MediaController>? = null
    private var ctl: MediaController? = null
    /** Iluminación cinematográfica (SOP): el fondo de la pantalla toma los colores del borde del video. */
    private var luz: MuestreoVideo? = null
    /** Modo ambiente «mar tormentoso» (SOLO SOP): pantalla nocturna en pausa larga para evitar quemado. */
    private var marTormentoso: MarTormentosoView? = null
    private val ambienteMarRun = Runnable { mostrarAmbienteMarSiToca() }
    private var previos: Previos? = null
    private var acento = 0
    private var tramo = 0
    private lateinit var cp: ColoresPanel   // los paneles (menús, el nombre del botón, el mensaje): colores de las hojas del teléfono

    private var cola: List<TvFlujo.Pista> = emptyList()
    private var idx = 0
    /** Metadatos de la cola: una sola resolución en lote a la vez; lo ya intentado no se repite en esta apertura. */
    private var resolviendoMetadatos = false
    private val metadatosIntentados = HashSet<String>()
    /** Ruta local: un reintento automático por canción antes del mensaje (un corte breve de la red de la casa). */
    private var reintentoLocalHecho = false
    private var resuelto: TvFlujo.Resuelto? = null
    private var ruta = 0
    private var techo: Int? = null
    private var gen = 0
    private var esShorts = false
    /** Pieza M1: la sesión abierta es de Música. Lo decide la procedencia (ver `esSesionDeMusica`). */
    private var esSesionMusica = false
    private var listaId = ""
    private var videoInicial: String? = null
    private var segInicio = 0
    private var tragada = -1

    // Lo que se elige en los menús (T4). La calidad fijada, la velocidad, el idioma de los subtítulos y el audio preferido son
    // ajustes del perfil, con las mismas claves que el teléfono; la pista de audio elegida a mano vale solo para este video.
    private var fijada: Int? = null          // lado corto fijado en el menú («1080» = 1080p); null = Automática
    private var hlsFijada: HlsIos.Variante? = null   // una fila HLS elegida en el menú: vale solo para este video, como en el teléfono
    private var formatoFijado: Int? = null              // el itag de una fila DASH elegida en el menú (solo este video)
    private var velocidad = 1f
    private var subActual: TvFlujo.Subtitulo? = null
    private var audioManual: String? = null  // id del formato de la pista elegida a mano
    private var audioAplicado = false
    private var aplicadoCalidad = ""
    private var lineas = 0

    // «A continuación»
    private var franjaAbierta = false
    private lateinit var rotuloFranja: TextView
    // La cuenta atrás de la reproducción automática al terminar un video (0: sin cuenta)
    private var cuentaHasta = 0L
    private var franjaClave = ""
    private var antesDeFranja: View? = null
    /** Lo último de cada canal (la fila «Más de …»), por canal, en esta apertura; vacío si no se pudo. */
    private val delCanal = HashMap<String, TvFlujo.TandaCanal>()
    private val pidiendoCanales = HashSet<String>()
    /** La radio («Mix · …») de cada video, por id, en esta apertura; vacío si no hay o no se pudo. */
    private val mixes = HashMap<String, TvFlujo.TandaLista>()
    private val pidiendoMixes = HashSet<String>()
    private var hojaDesde: View? = null
    private var hojaVolver: (() -> Unit)? = null   // Atrás en un submenú de Ajustes vuelve a Ajustes
    private val imagenes = object : LruCache<String, Bitmap>(6 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val hilosImagenes: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "tv-siguientes")
    }

    // Lo que el vigía apunta de cada reproducción
    private var clave = 0L
    private var cargadoMs = 0L
    private var sonando = false
    private var cambios = 0; private var esperas = 0; private var cortes = 0; private var alto = 0
    // E-038 (pausas de carga en la TV, hipótesis de SOP del 2026-12-14: «la calidad del video anterior se queda»): solo medición.
    // El lado corto que suena ahora, el del video anterior, con cuál empezó este, el búfer por delante en la última muestra y dónde
    // se cortó cada vez. Sin títulos ni ids.
    private var ladoActual = 0; private var ladoAnterior = 0; private var ladoInicio = 0; private var bufUltimoMs = -1L
    // El último salto (de un tramo o de la persona) y si un tramo saltó más allá de lo que había en el búfer: ese salto tiene que cargar
    private var ultimoSaltoMs = 0L; private var tipoSalto = ""; private var tramosFueraBufer = 0
    // E-038: direcciones cambiadas sin parar (en el hilo de carga) y la petición de todo de nuevo tras un error HTTP
    private var renovadas = 0; private var renovFallidas = 0; private var intentosFresca = 0; private var frescaEnMs = 0L
    private var frescaTexto = ""
    private val alRenovar: (String, Boolean, Boolean) -> Unit = { v, ok, prueba ->
        main.post {
            if (v != cola.getOrNull(idx)?.id) return@post
            if (ok) renovadas++ else renovFallidas++
            VigiaTvNueva.alReproductor(clave, mapOf("renovada" to "$renovadas" + (if (prueba) " (una, la prueba del vigía)" else "") +
                if (renovFallidas > 0) ", sin dirección fresca $renovFallidas" else ""))
        }
    }
    private val cortesEn = ArrayList<String>()

    // El canal del video (su foto, para el botón) y los comentarios del video abiertos en el panel
    private var fotoCanalDe = ""
    private var comVideo = ""
    private var comPagina: TvFlujo.PaginaComentarios? = null
    private var comCargando = false
    private var comGen = 0
    private var comMostrados = 0

    // Los tramos por saltar del video que suena (inicio y fin en ms) y cuántos se saltaron
    private var patrocinios: List<LongArray> = emptyList()
    private var saltos = 0
    /** E-038 v2: de qué video se pidieron ya los tramos (se piden al empezar a cargar, junto con la fuente). */
    private var tramosDe = ""
    /**
     * E-038 v2: lo que SOP ya intentó solo con este video antes de mostrar «Reintentar / Bajar calidad» (no se repite al volver a
     * cargar el mismo video): pedir todo de nuevo tras una espera y bajar una calidad sin preguntar. La bajada es solo para este
     * video: al pasar a otro, la Automática vuelve a su techo de antes.
     */
    private var recuperandoDe = ""; private var esperaFresca = false; private var bajadaSola = false; private var esperaSinFuente = false
    private var techoAntesDeBajar: Int? = null; private var techoBajadoSolo = false
    // «Preguntar antes» (Ajustes de SOP → Reproducción, solo TV): la categoría de cada tramo, los ya ofrecidos y el que se ofrece
    private var categorias: List<String> = emptyList()
    private var preguntarTramos = false
    private val preguntados = HashSet<Int>()
    private var tramoOfrecido = -1
    private var ofrecidoHasta = 0L
    private lateinit var pildora: TextView

    // Los Shorts, como en YouTube en TV (SOP, 2026-12-07: «no tiene iconos de comentarios y las demás iconos los shorts»):
    // una capa siempre a la vista, con el título y el canal a la izquierda del video, los botones en columna a su derecha y la
    // barra de avance en su borde de abajo. Con el foco en el video, arriba y abajo pasan de Short; Derecha entra en la columna.
    private lateinit var capaShorts: FrameLayout
    private lateinit var columnaShorts: LinearLayout
    private lateinit var infoShorts: LinearLayout
    private lateinit var veloShorts: View
    private lateinit var rotuloShorts: TextView
    private lateinit var pausaShorts: ImageView
    private lateinit var focoVideo: View
    private lateinit var filaCanalShorts: LinearLayout
    private var cuentaGusta: TextView? = null
    private var cuentaComentarios: TextView? = null
    private var aspectoShorts = 9f / 16f
    private var prefsSeguidos: android.content.SharedPreferences? = null
    private val escuchaSeguidos = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, clave ->
        if (clave == null || clave == "lista" || clave == "handles_ts") main.post { if (!isFinishing && !isDestroyed && resuelto != null) pintarAcciones() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        TvActivity.marcarReproductorActivo()
        super.onCreate(savedInstanceState)
        VigiaTvNueva.cargar(this)
        Renovador.alRenovar = alRenovar
        Ecualizador.cargar(TvFlujo.prefsPerfil(this, "ecualizador"), this)
        Ecualizador.cargarSonidoAvanzado(TvFlujo.prefsPerfil(this, "ajustes"))
        val id = intent.getStringExtra(EXTRA_ID).orEmpty()
        if (id.isBlank()) { finish(); return }
        val tipo = intent.getStringExtra(EXTRA_TIPO) ?: "video"
        esShorts = tipo == "short"
        segInicio = intent.getIntExtra(EXTRA_SEG, 0)
        listaId = intent.getStringExtra(EXTRA_LISTA).orEmpty()
        esSesionMusica = esSesionDeMusica(tipo, listaId, intent.getBooleanExtra(EXTRA_MUSICA, false))
        videoInicial = if (tipo == "lista") null else id
        val titulo = TvFlujo.limpio(intent.getStringExtra(EXTRA_TITULO).orEmpty())
        val localJson = intent.getStringExtra(EXTRA_LOCAL_JSON)
        cola = if (!localJson.isNullOrBlank()) {
            try {
                val arr = JSONArray(localJson)
                (0 until arr.length()).mapNotNull { k ->
                    val o = arr.optJSONObject(k) ?: return@mapNotNull null
                    val u = o.optString("url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    TvFlujo.Pista(
                        id = u,
                        titulo = TvFlujo.limpio(o.optString("titulo")),
                        canal = TvFlujo.limpio(o.optString("artista").ifBlank { o.optString("canal") }),
                        miniatura = o.optString("portada").takeIf { it.isNotBlank() },
                        duracionSeg = o.optLong("dur", 0L).coerceAtLeast(0L),
                        esMusica = o.optBoolean("esMusica", true),
                        urlLocal = u,
                        album = TvFlujo.limpio(o.optString("album")),
                        artistaAlbum = TvFlujo.limpio(o.optString("artistaAlbum")),
                        anio = o.optInt("anio", 0).coerceAtLeast(0)
                    )
                }
            } catch (_: Throwable) { emptyList() }
        } else emptyList()
        if (cola.isEmpty()) {
            val sigIds = intent.getStringArrayListExtra(EXTRA_SIGUIENTES).orEmpty().filter { it.isNotBlank() && it != id }.distinct()
            cola = if (tipo == "lista") emptyList() else listOf(TvFlujo.Pista(id, titulo = titulo, esShort = esShorts, esMusica = esSesionMusica)) +
                sigIds.map { TvFlujo.Pista(it, esShort = esShorts && listaId.isBlank(), esMusica = esSesionMusica) }
            // Lo que ya se sabe (caché de la sesión e historial) entra antes de la primera pintada: sin «Cargando…» de más
            cola = TvFlujo.completarLote(this, cola)
        }
        val previaAct = instanciaActual?.get()?.takeIf { it !== this && !it.isFinishing && !it.isDestroyed }
        if (previaAct != null) {
            if (esSesionMusica && previaAct.esMusicaActual() && previaAct.cola.getOrNull(previaAct.idx)?.id == id) {
                val posPreviaSeg = ((previaAct.ctl?.currentPosition ?: 0L) / 1000L).toInt().coerceAtLeast(0)
                if (posPreviaSeg > segInicio) segInicio = posPreviaSeg
                if (cola.size <= 1 && previaAct.cola.size > 1) {
                    cola = previaAct.cola
                    idx = previaAct.idx
                }
            }
            instanciaActual = java.lang.ref.WeakReference(this)
            previaAct.finish()
        } else {
            instanciaActual = java.lang.ref.WeakReference(this)
        }

        // Lo encolado desde el celular sin reproductor a la vista entra ahora en la cola, detrás de lo que
        // se acaba de abrir a propósito; no suena solo ni cambia lo que va a sonar primero.
        if (cola.isNotEmpty()) {
            val pendientes = tomarPendientes().filter { pend -> cola.none { it.id == pend.id } }
            if (pendientes.isNotEmpty()) cola = cola + pendientes
        }

        val ajustes = TvFlujo.prefsPerfil(this, "ajustes")
        fijada = ajustes.getInt("altura", 0).takeIf { it > 0 }
        velocidad = ajustes.getFloat("velocidad", 1f).takeIf { it in 0.25f..3f } ?: 1f

        // El reproductor es oscuro con cualquier tema: el acento es el del tema de noche de SOP
        acento = createConfigurationContext(android.content.res.Configuration(resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_YES
        }).getColor(R.color.mar_acento)
        tramo = createConfigurationContext(android.content.res.Configuration(resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or android.content.res.Configuration.UI_MODE_NIGHT_YES
        }).getColor(R.color.mar_acento_claro)   // las marcas de los tramos, más claras que el avance
        // Los paneles, como las hojas del teléfono (SOP, 2026-12-07): la superficie, el texto y el acento del tema del perfil
        val oscuroPerfil = Tema.oscuroAhora(Tema.modoDe(this, TvFlujo.perfilActivo(this)))
        val ct = createConfigurationContext(android.content.res.Configuration(resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (oscuroPerfil) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO)
        })
        cp = ColoresPanel(ct.getColor(R.color.mar_superficie), ct.getColor(R.color.mar_texto), ct.getColor(R.color.mar_texto_suave), ct.getColor(R.color.mar_acento))
        fondoEncogido = ct.getColor(R.color.mar_fondo)
        window.setBackgroundDrawableResource(android.R.color.black)
        aplicarPantallaCompleta()
        construir()
        prefsSeguidos = TvFlujo.prefsPerfil(this, "canales_seguidos").also { it.registerOnSharedPreferenceChangeListener(escuchaSeguidos) }
        if (esShorts) focoVideo.requestFocus()
        tvTitulo.text = titulo
        cargando.pedir()
        conectar()
    }

    // ---------------------------------------------------------------- la pantalla

    private fun aplicarPantallaCompleta() {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun construir() {
        // La raíz no se enfoca: las teclas llegan igual a la actividad y, con los controles a la vista, el foco no se pierde en ella
        raiz = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS }
        setContentView(raiz)
        // Con una hoja de opciones abierta, la escena (el video y todo lo que va con él) se encoge al hueco que deja la hoja, como
        // en la TV oficial (SOP, 2026-12-14). Debajo, el fondo de la edición, que solo se ve entonces. Solo se transforma la
        // escena (escala y posición): nada se vuelve a medir ni a colocar por cuadro.
        fondoEscena = object : View(this) { override fun hasOverlappingRendering() = false }.apply {
            setBackgroundColor(fondoEncogido); alpha = 0f; visibility = View.GONE
        }
        raiz.addView(fondoEscena, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        escena = FrameLayout(this).apply { pivotX = 0f; pivotY = 0f }
        raiz.addView(escena, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        raiz.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob -> if (reservado > 0 && (r - l != or_ - ol || b - t != ob - ot)) raiz.post { encuadrar(animar = false) } }
        vista = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(if (esShorts) Color.TRANSPARENT else Color.BLACK)
            setKeepContentOnPlayerReset(false)
            isFocusable = false
        }
        if (esShorts && fondoEscena.background == null) {
            fondoEscena.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF0A1622.toInt(), 0xFF050A0F.toInt(), 0xFF0C2230.toInt())
            )
        }
        escena.addView(vista, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // de los lados que el video no cubre (un Short, un video 4:3), porque la escena es transparente fuera del video. Con los controles a la
        // vista no se toma nada (la interfaz va primero); con una hoja de opciones abierta, el fondo de la escena encogida la tapa.
        // Con el Modo rendimiento no se enciende: es dibujo y muestreo por cuadro que una caja lenta no necesita.
        if (Iluminacion.activa(TvFlujo.prefsPerfil(this, "ajustes")) && !rendimiento) encenderIluminacion()
        // Subtítulos propios (como en el teléfono): abajo y centrados aunque el archivo traiga otra posición, a tamaño de TV, y
        // por encima de los controles cuando están a la vista
        vista.subtitleView?.visibility = View.GONE
        subs = SubtitleView(this).apply {
            setStyle(CaptionStyleCompat(Color.WHITE, 0xA6000000.toInt(), Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_NONE, Color.BLACK, null))
            setApplyEmbeddedStyles(false)
            setApplyEmbeddedFontSizes(false)
            setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.1f)
            setBottomPaddingFraction(SUBS_ABAJO)
        }
        escena.addView(subs, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        cargando = CargandoView(this, 64, acento)
        escena.addView(cargando, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Controles, como el reproductor de YouTube en TV: título y canal arriba a la izquierda; abajo el tiempo, la línea de
        // tiempo fina a todo el ancho, una sola fila de botones redondos en grupos y «A continuación»
        controles = FrameLayout(this).apply { visibility = View.GONE }
        val arriba = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(36), dp(48), dp(56))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        tvTitulo = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 26f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        tvCanal = TextView(this).apply { setTextColor(0xCCFFFFFF.toInt()); textSize = 17f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        if (esShorts) {
            construirShorts()
            // Como en YouTube: el título en letra normal, dos líneas; el canal, en blanco y en negrita
            tvTitulo.textSize = 16f; tvTitulo.maxLines = 2; tvTitulo.typeface = Typeface.DEFAULT
            tvCanal.textSize = 15f; tvCanal.typeface = Typeface.DEFAULT_BOLD; tvCanal.setTextColor(Color.WHITE)
            tvCanal.maxWidth = dp(110)
            filaCanalShorts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
            infoShorts.addView(filaCanalShorts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            infoShorts.addView(tvTitulo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        } else {
            arriba.addView(tvTitulo)
            arriba.addView(tvCanal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        controles.addView(arriba, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        abajo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(48), dp(48), dp(18))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xD9000000.toInt(), 0xA6000000.toInt(), 0x00000000))
        }
        // El tiempo, encima de la línea y a la izquierda («12:05 / 1:24:01»); la línea, a todo el ancho
        val filaTiempo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tvPosicion = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        tvTotal = TextView(this).apply { setTextColor(0xCCFFFFFF.toInt()); textSize = 15f }
        filaTiempo.addView(tvPosicion)
        filaTiempo.addView(tvTotal)
        abajo.addView(filaTiempo)
        linea = LineaTiempo(this, acento, tramo).apply { isFocusable = !esShorts; isFocusableInTouchMode = !esShorts }
        // En los Shorts, la barra va sobre el borde de abajo del video, solo para ver (sin foco: arriba y abajo pasan de Short)
        if (esShorts) capaShorts.addView(linea, FrameLayout.LayoutParams(0, dp(12), Gravity.BOTTOM or Gravity.START))
        else abajo.addView(linea, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)))

        // Una sola fila de botones redondos en tres grupos, como en YouTube en TV. A la izquierda, el canal (su foto; OK abre su
        // página) y Suscribirse (los Seguidos del perfil, los mismos del teléfono). En el centro, los de reproducir. A la derecha,
        // en su orden de YouTube: Me gusta, No me gusta, Comentarios, Subtítulos y, donde YouTube pone Ajustes, Calidad,
        // Velocidad y Audio. El nombre del botón enfocado sale encima de él.
        zonaBotones = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        rotulo = TextView(this).apply {
            setTextColor(cp.texto); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(4), dp(12), dp(5))
            background = GradientDrawable().apply { setColor(cp.fondo); cornerRadius = dp(14).toFloat() }
            visibility = View.INVISIBLE
        }
        zonaBotones.addView(rotulo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        filaControles = FilaControles(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val grupoIzquierda = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START or Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val grupoCentro = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val grupoDerecha = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val alEnfocar: (BotonRedondo, Boolean) -> Unit = { b, si -> enfocado(b, si) }
        btnAnterior = BotonRedondo(this, R.drawable.ic_mus_prev, "Anterior", acento, alEnfocar) { anterior() }
        btnPlay = BotonRedondo(this, R.drawable.ic_mus_pause, "Pausa", acento, alEnfocar, grande = true) { alternar() }
        btnSiguiente = BotonRedondo(this, R.drawable.ic_mus_next, "Siguiente", acento, alEnfocar) { siguiente() }
        btnMeGusta = BotonRedondo(this, R.drawable.ic_social_like, "Me gusta", acento, alEnfocar) { votar(true) }
        btnNoMeGusta = BotonRedondo(this, R.drawable.ic_social_dislike, "No me gusta", acento, alEnfocar) { votar(false) }
        btnAjustes = BotonRedondo(this, R.drawable.ic_op_ajustes, "Ajustes", acento, alEnfocar) { menuAjustes() }
        btnCanal = BotonRedondo(this, R.drawable.ic_nav_perfil, "Canal", acento, alEnfocar) { irAlCanal() }
        // Suscribirse lleva su texto, como en YouTube (SOP, 2026-12-07: «¿por qué hay doble icono de canal?»: el icono de
        // personas, junto a la foto del canal, parecía otro canal)
        btnSuscribir = BotonRedondo(this, R.drawable.ic_nav_seguidos, "Suscribirse", acento, alEnfocar, esTexto = true) { alternarSeguir() }
        btnComentarios = BotonRedondo(this, R.drawable.ic_social_comentario, "Comentarios", acento, alEnfocar) { abrirComentarios() }
        btnMusica = BotonRedondo(this, R.drawable.ic_nav_musica, "Música y letra", acento, alEnfocar) { abrirMusica() }
        fun poner(grupo: LinearLayout, b: BotonRedondo) =
            grupo.addView(b, LinearLayout.LayoutParams(if (b.esTexto) ViewGroup.LayoutParams.WRAP_CONTENT else b.lado, b.lado).apply { marginStart = dp(3); marginEnd = dp(3) })
        // Sin −10 s ni +10 s (SOP, 2026-12-07: «tantos iconos saturan la pantalla»): Izquierda y Derecha en la barra ya saltan
        for (b in listOf(btnAnterior, btnPlay, btnSiguiente)) poner(grupoCentro, b)
        if (esShorts) {
            // Los Shorts, en columna a la derecha del video, como en YouTube: Me gusta y Comentarios con su cantidad debajo
            for (b in listOf(btnMeGusta, btnNoMeGusta, btnComentarios, btnAjustes)) {
                val celda = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
                celda.addView(b, LinearLayout.LayoutParams(b.lado, b.lado))
                if (b === btnMeGusta || b === btnComentarios) {
                    val t = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
                    celda.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
                    if (b === btnMeGusta) cuentaGusta = t else cuentaComentarios = t
                }
                columnaShorts.addView(celda, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7); bottomMargin = dp(7) })
            }
            // El canal (su foto), su nombre y Suscribirse, en una fila sobre el título, como en YouTube
            filaCanalShorts.addView(btnCanal, LinearLayout.LayoutParams(btnCanal.lado, btnCanal.lado))
            filaCanalShorts.addView(tvCanal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
            filaCanalShorts.addView(btnSuscribir, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnSuscribir.lado).apply { marginStart = dp(12) })
        } else {
            for (b in listOf(btnCanal, btnSuscribir)) poner(grupoIzquierda, b)
            for (b in listOf(btnMusica, btnMeGusta, btnNoMeGusta, btnComentarios, btnAjustes)) poner(grupoDerecha, b)
        }
        // Los tres grupos los coloca FilaControles: ninguno pisa a otro aunque el de la derecha crezca
        for (g in listOf(grupoIzquierda, grupoCentro, grupoDerecha))
            filaControles.addView(g, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Si un botón aparece o se va (Calidad, Audio…), el nombre sigue encima del enfocado
        filaControles.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> colocarRotulo() }
        // Margen abajo: el botón enfocado crece un poco y su anillo no debe cortarse en el borde
        zonaBotones.addView(filaControles, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(36); bottomMargin = dp(4) })
        abajo.addView(zonaBotones, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // «A continuación»: el rótulo asoma bajo los botones; con Abajo se abre la franja de tarjetas (y los botones se pliegan)
        franja = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val cabecera = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        rotuloFranja = TextView(this).apply { text = "A continuación"; setTextColor(0xE6FFFFFF.toInt()); textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        cabecera.addView(rotuloFranja)
        flechaFranja = ImageView(this).apply { setImageResource(R.drawable.ic_op_chevron_abajo); setColorFilter(0xE6FFFFFF.toInt()) }
        cabecera.addView(flechaFranja, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(6) })
        franja.addView(cabecera)
        // Filas hacia abajo, como en YouTube (pedido de SOP del 2026-12-07): arriba y abajo pasan de una fila a otra
        scrollFranja = ScrollView(this).apply { isVerticalScrollBarEnabled = false; visibility = View.GONE; clipToPadding = false; isFocusable = false }
        filas = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        scrollFranja.addView(filas)
        franja.addView(scrollFranja, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        abajo.addView(franja, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        // Los subtítulos suben sobre lo de abajo: se recolocan cuando cambia su alto (las filas de «A continuación» crecen después)
        abajo.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) subsSobreControles() }
        controles.addView(abajo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        escena.addView(controles, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (esShorts) escena.addView(capaShorts, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // El panel de cada menú, a la derecha
        hoja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(22), dp(16), dp(16))
            background = GradientDrawable().apply { setColor(cp.fondo) }
            visibility = View.GONE
        }
        hojaTitulo = TextView(this).apply { setTextColor(cp.texto); textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(10), 0, dp(10), dp(10)) }
        hoja.addView(hojaTitulo)
        hojaScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false }
        hojaLista = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hojaScroll.addView(hojaLista)
        hoja.addView(hojaScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        raiz.addView(hoja, FrameLayout.LayoutParams(dp(280), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))

        // El mensaje cuando algo falla o tarda demasiado
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(40), dp(32), dp(40), dp(28))
            background = GradientDrawable().apply { setColor(cp.fondo); cornerRadius = dp(20).toFloat() }
            visibility = View.GONE
        }
        tvPanel = TextView(this).apply { setTextColor(cp.texto); textSize = 20f; gravity = Gravity.CENTER }
        // Ancho fijo: un mensaje largo pasa a dos líneas (con el ancho del mensaje anterior, la segunda quedaba oculta)
        panel.addView(tvPanel, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT))
        val filaPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        btnReintentar = BotonTv(this, "Reintentar", cp) { reintentar() }
        btnBajar = BotonTv(this, "Bajar calidad", cp) { bajarCalidad() }
        val btnVolver = BotonTv(this, "Volver", cp) { finish() }
        for (b in listOf(btnReintentar, btnBajar, btnVolver))
            filaPanel.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8); marginEnd = dp(8) })
        panel.addView(filaPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        raiz.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        // El botón «Omitir patrocinio» de «Preguntar antes»: abajo a la derecha, sobre el video (en la escena: con una hoja abierta,
        // sigue sobre el video encogido y no sobre la hoja); OK lo pulsa
        pildora = TextView(this).apply {
            setTextColor(cp.texto); textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(22), dp(12), dp(22), dp(12))
            background = GradientDrawable().apply { setColor(cp.fondo); cornerRadius = dp(26).toFloat(); setStroke(dp(3), cp.acento) }
            visibility = View.GONE
        }
        escena.addView(pildora, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = dp(150); marginEnd = dp(48)
        })
        construirMusica()
        if (Tv.esTv(this)) {
            marTormentoso = MarTormentosoView(this, bajoConsumo = rendimiento).apply {
                visibility = View.GONE
                setOnClickListener { salirAmbienteMar() }
            }
            raiz.addView(marTormentoso, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        pintarAcciones()
    }

    // ---------------------------------------------------------------- los Shorts

    private fun construirShorts() {
        capaShorts = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        // Como en los Shorts de YouTube: el canal y el título van sobre la parte de abajo del video, con un velo para leerlos
        veloShorts = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0x59000000, 0x00000000))
        }
        capaShorts.addView(veloShorts, FrameLayout.LayoutParams(0, dp(200), Gravity.BOTTOM or Gravity.START))
        infoShorts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        capaShorts.addView(infoShorts, FrameLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { bottomMargin = dp(20) })
        columnaShorts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        capaShorts.addView(columnaShorts, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { bottomMargin = dp(36) })
        // El nombre del botón enfocado, a su derecha
        rotuloShorts = TextView(this).apply {
            setTextColor(cp.texto); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(4), dp(12), dp(5))
            background = GradientDrawable().apply { setColor(cp.fondo); cornerRadius = dp(14).toFloat() }
            visibility = View.INVISIBLE
        }
        capaShorts.addView(rotuloShorts, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        // En pausa, el play en medio del video (OK lo quita)
        pausaShorts = ImageView(this).apply {
            setImageResource(R.drawable.ic_mus_play); setColorFilter(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
            setPadding(dp(22), dp(22), dp(22), dp(22))
            visibility = View.GONE
        }
        capaShorts.addView(pausaShorts, FrameLayout.LayoutParams(dp(84), dp(84), Gravity.CENTER))
        // El foco «en el video»: fuera de la columna, las teclas son las del video
        focoVideo = View(this).apply { isFocusable = true; isFocusableInTouchMode = true }
        capaShorts.addView(focoVideo, FrameLayout.LayoutParams(1, 1))
        capaShorts.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob -> if (r - l != or_ - ol || b - t != ob - ot) capaShorts.post { colocarShorts() } }
        columnaShorts.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> colocarRotuloShorts() }
    }

    /** La capa se ajusta al video: vertical redondeado al centro, fondo ambiente detrás, y a la derecha título, canal, suscribirse y acciones. */
    private fun colocarShorts() {
        if (!esShorts) return
        val w = capaShorts.width
        val h = capaShorts.height
        if (w == 0 || h == 0) return
        val anchoVideo = minOf(w, (h * aspectoShorts).toInt())
        val izq = (w - anchoVideo) / 2
        val der = izq + anchoVideo
        val radio = dp(18).toFloat()
        vista.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, outline: android.graphics.Outline) {
                outline.setRoundRect(izq, 0, der, h, radio)
            }
        }
        vista.clipToOutline = true
        val hueco = dp(24)
        val espacioDer = w - der - hueco - dp(24)
        columnaShorts.layoutParams = (columnaShorts.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = minOf(der + hueco, w - dp(48) - dp(56))
        }
        if (espacioDer >= dp(230)) {
            veloShorts.visibility = View.GONE
            val anchoInfo = (espacioDer - dp(72)).coerceAtLeast(dp(160))
            infoShorts.layoutParams = (infoShorts.layoutParams as FrameLayout.LayoutParams).apply {
                width = anchoInfo
                leftMargin = der + hueco + dp(72)
                bottomMargin = dp(36)
            }
            tvCanal.maxWidth = maxOf(dp(60), anchoInfo - btnCanal.lado - dp(22) - dp(125))
        } else {
            veloShorts.visibility = View.VISIBLE
            veloShorts.layoutParams = (veloShorts.layoutParams as FrameLayout.LayoutParams).apply { width = anchoVideo; leftMargin = izq }
            infoShorts.layoutParams = (infoShorts.layoutParams as FrameLayout.LayoutParams).apply {
                width = anchoVideo - dp(32)
                leftMargin = izq + dp(16)
                bottomMargin = dp(20)
            }
            tvCanal.maxWidth = maxOf(dp(60), anchoVideo - dp(32) - btnCanal.lado - dp(22) - dp(125))
        }
        linea.layoutParams = (linea.layoutParams as FrameLayout.LayoutParams).apply { width = anchoVideo; leftMargin = izq }
        colocarRotuloShorts()
        // Con una hoja abierta, el Short encogido sigue en su hueco aunque cambie su forma (sin animar: es un reajuste)
        if (reservado > 0) encuadrar(animar = false)
    }

    private fun colocarRotuloShorts() {
        val b = rotuloDe ?: return
        if (!esShorts) return
        capaShorts.post {
            if (rotuloDe !== b || b.width == 0) return@post
            val r = android.graphics.Rect()
            b.getDrawingRect(r)
            capaShorts.offsetDescendantRectToMyCoords(b, r)
            rotuloShorts.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            rotuloShorts.translationX = minOf(r.right + dp(14), capaShorts.width - rotuloShorts.measuredWidth - dp(8)).toFloat()
            rotuloShorts.translationY = r.exactCenterY() - rotuloShorts.measuredHeight / 2f
            rotuloShorts.visibility = View.VISIBLE
        }
    }

    private fun enColumnaShorts() = esShorts && currentFocus?.let { esDe(it, columnaShorts) || esDe(it, filaCanalShorts) } == true

    /**
     * Las teclas en un Short. Con el foco en el video: arriba y abajo pasan de Short, OK pausa o sigue, Derecha entra en la
     * columna, Izquierda va a la fila del canal (Suscribirse) y Atrás sale. En la columna: arriba y abajo van de botón en botón,
     * OK lo pulsa, e Izquierda o Atrás vuelven al video. En la fila del canal: izquierda y derecha se mueven por ella y, al final,
     * Derecha vuelve al video.
     */
    private fun teclaShorts(e: KeyEvent): Boolean {
        val k = e.keyCode
        val ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
        val f = currentFocus
        val enColumna = f != null && esDe(f, columnaShorts)
        val enCanal = f != null && esDe(f, filaCanalShorts)
        if ((enColumna || enCanal) && ok) return super.dispatchKeyEvent(e)
        if (e.action != KeyEvent.ACTION_DOWN) return true
        fun mover(zona: ViewGroup, dir: Int) = FocusFinder.getInstance().findNextFocus(zona, f, dir)
        when (k) {
            KeyEvent.KEYCODE_BACK -> if (e.repeatCount == 0) { if (enColumna || enCanal) focoVideo.requestFocus() else finish() }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val sube = k == KeyEvent.KEYCODE_DPAD_UP
                if (enColumna) mover(columnaShorts, if (sube) View.FOCUS_UP else View.FOCUS_DOWN)?.requestFocus()
                else if (!enCanal && e.repeatCount == 0) {
                    if (sube && idx > 0) cargar(idx - 1) else if (!sube && idx + 1 < cola.size) cargar(idx + 1)
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> when {
                enCanal -> (mover(filaCanalShorts, View.FOCUS_RIGHT) ?: focoVideo).requestFocus()
                !enColumna -> columnaShorts.getFocusables(View.FOCUS_DOWN).firstOrNull()?.requestFocus()
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> when {
                enColumna -> focoVideo.requestFocus()
                enCanal -> mover(filaCanalShorts, View.FOCUS_LEFT)?.requestFocus()
                else -> filaCanalShorts.getFocusables(View.FOCUS_DOWN).lastOrNull()?.requestFocus()
            }
            else -> if (ok && e.repeatCount == 0) alternar()
        }
        return true
    }

    // ---------------------------------------------------------------- el reproductor de SOP

    private fun conectar() {
        val token = SessionToken(this, ComponentName(this, ReproductorService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        futuro = f
        f.addListener({
            if (isFinishing || isDestroyed) return@addListener
            val c = try { f.get() } catch (_: Exception) { null }
            if (c == null) { fallo("No se pudo abrir el reproductor de SOP.", "sin reproductor", bajar = false); return@addListener }
            ctl = c
            previos = Previos(c.trackSelectionParameters, c.playbackParameters, c.repeatMode, c.shuffleModeEnabled, c.volume)
            c.stop(); c.clearMediaItems()   // lo que hubiera quedado en el servicio no sigue debajo
            c.repeatMode = Player.REPEAT_MODE_OFF; c.shuffleModeEnabled = false; c.volume = 1f
            c.playbackParameters = PlaybackParameters(velocidad)
            // Subtítulos apagados mientras el video no diga que trae el idioma del perfil
            c.trackSelectionParameters = TrackSelectionParameters.getDefaults(this).buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            c.addListener(escucha)
            vista.player = ReproductorSeguro.paraVista(c)
            empezar()
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * Pieza M1: la sesión es de Música si viene de una lista de Música. En `2ef9867` la orden que arma la interfaz
     * (`sop-tv.js:734` y `sop-tv.js:736`, en `idDe`) solo transporta `id`, `tipo` y `lista`; por eso la señal no
     * puede venir de la orden misma, sino del identificador de lista que la acompaña.
     *
     * Criterio: `tipo == "lista"` y `listaId` con prefijo `VL…` (listas de Música). El prefijo `RD…` de los mixes
     * NO discrimina: lo usan tanto los mixes de Música como los de video, así que aceptarlo marcaría las pistas de
     * un mix de video como música. Queda fuera hasta que la captura del emulador muestre qué prefijo traen los
     * mixes abiertos desde Música y si colisiona con los de video.
     *
     * A COMPROBAR en el emulador, como pide la asignación: qué `listaId` acompaña de verdad a las órdenes desde
     * Música. Si en la captura real las listas de Música llegan con otro prefijo (o los mixes con uno que no
     * colisione), se ajusta SOLO esta función.
     */
    private fun esSesionDeMusica(tipo: String, listaId: String, extraMusica: Boolean): Boolean {
        if (tipo == "short") return false
        return extraMusica || (tipo == "lista" && (listaId.startsWith("VL") || listaId.startsWith("OLAK")))
    }

    /** Cambia limpiamente entre el modo normal y el de Shorts cuando una cola mixta (como «Videos que me gustan») pasa al siguiente. */
    private fun reabrirEnModo(pista: TvFlujo.Pista, restoCola: List<TvFlujo.Pista>, seg: Int = 0) {
        // La orden solo lleva ids: los metadatos conocidos quedan en la caché de la sesión para la nueva pantalla
        TvFlujo.recordarMetadatos(restoCola + pista)
        soltarReproductor()
        TvReproductorActivity.abrir(
            this,
            pista.id,
            if (pista.esShort) "short" else "video",
            seg,
            listaId,
            pista.titulo,
            restoCola.map { it.id },
            pista.esMusica || esSesionMusica
        )
        overridePendingTransition(0, 0)
        finish()
    }

    private fun empezar() {
        if (listaId.isBlank()) { cargar(0, segInicio); return }
        // Con una lista o un mix: si ya se sabe el video, suena ya y la cola llega detrás; si la orden era la lista sola, se espera.
        // E-045: una lista de la cuenta (los videos que me gustan, ver más tarde) se espera siempre: hay que saber si lo pulsado es
        // un Short (se abre en los Shorts, como en YouTube en TV) y la cola es la lista, no lo que sugiere el reproductor.
        val deLaCuenta = TvFlujo.esListaDeLaCuenta(listaId)
        if (cola.isNotEmpty() && !deLaCuenta) cargar(0, segInicio) else vigilarEspera()
        val g = gen
        val app = applicationContext
        val pulsadoId = cola.firstOrNull()?.id
        Thread {
            // Las listas públicas, con el extractor; las privadas de la cuenta (o si el extractor no puede), con la sesión de SOP.
            // E-046: un mix (el Supermix y los demás «RD…») se lee primero con la cuenta: sin ella el extractor arma otro mix y
            // la cola seguía con canciones que no eran las de la lista abierta.
            val mixConCuenta = TvFlujo.esMix(listaId) && TvFlujo.hayCuentaParaMix(app)
            val deCuenta = { try { TvFlujo.listaDeLaCuenta(app, listaId, pulsadoId ?: videoInicial) } catch (_: Throwable) { null } }
            val delExtractor = { if (deLaCuenta) null else try { TvFlujo.lista(listaId, videoInicial) } catch (_: Throwable) { null } }
            var origen = ""
            val l = if (mixConCuenta) (deCuenta()?.also { origen = "de la cuenta" } ?: delExtractor()?.also { origen = "del extractor (la cuenta no respondió)" })
                else (delExtractor()?.also { origen = "del extractor" } ?: deCuenta()?.also { origen = "del extractor" })
            val shortDetectado = if (deLaCuenta && l.isNullOrEmpty() && !pulsadoId.isNullOrBlank() && !esShorts) {
                try { ShortsDetector.verificarSync(app, pulsadoId) == true } catch (_: Throwable) { false }
            } else false
            main.post {
                if (isFinishing) return@post
                if (TvFlujo.esMix(listaId)) VigiaTvNueva.alReproductor(clave, mapOf("mix" to
                    if (l.isNullOrEmpty()) "$listaId sin leer: sigue «A continuación»" else "$listaId: ${l.size} canciones, $origen" +
                        (if (pulsadoId != null && l.none { it.id == pulsadoId }) " (lo pulsado no está en ella)" else "")))
                if (deLaCuenta && cola.isNotEmpty() && gen == g) {
                    val pulsado = cola[0]
                    if (l.isNullOrEmpty()) {
                        if (shortDetectado && !esShorts) {
                            reabrirEnModo(pulsado.copy(esShort = true), cola.drop(1), segInicio)
                            return@post
                        }
                        VigiaTvNueva.alReproductor(clave, mapOf("abrir" to "lista $listaId sin leer (¿cuenta sin vincular?): sigue la cola visible"))
                        cargar(0, segInicio); return@post
                    }
                    val conMarca = if (esSesionMusica) l.map { it.copy(esMusica = true) } else l
                    val i = conMarca.indexOfFirst { it.id == pulsado.id }
                    if (i >= 0 && conMarca[i].esShort != esShorts) {
                        VigiaTvNueva.alReproductor(clave, mapOf("abrir" to "elemento de $listaId (${if (conMarca[i].esShort) "Short" else "video"}): cambia de modo"))
                        reabrirEnModo(conMarca[i], conMarca.drop(i + 1), segInicio)
                        return@post
                    }
                    if (i >= 0) { cola = conMarca; cargar(i, segInicio) }
                    else { cola = listOf(pulsado) + conMarca.filter { it.id != pulsado.id }; cargar(0, segInicio) }
                    actualizarBotones()
                    return@post
                }
                if (cola.isEmpty()) {
                    if (l.isNullOrEmpty()) { fallo("No se pudo abrir la lista.", "lista vacía"); return@post }
                    cola = if (esSesionMusica) l.map { it.copy(esMusica = true) } else l; cargar(0, 0); return@post
                }
                if (l.isNullOrEmpty() || (g != gen && idx != 0)) return@post
                val conMarca = if (esSesionMusica) l.map { it.copy(esMusica = true) } else l
                // Si la cola ya venía de la lista o Mix visible en pantalla (ej. Mi Mix 1), respetar su orden canción por canción
                // y solo completar metadatos o anexar elementos restantes sin cambiar jamás el prefijo abierto.
                if (cola.size > 1) {
                    val porId = conMarca.associateBy { it.id }
                    val actualResuelto = resuelto?.pista
                    val fija = cola.mapIndexed { k, c ->
                        val cur = if (k == idx && actualResuelto != null && actualResuelto.id == c.id) actualResuelto else c
                        val m = porId[cur.id]
                        when {
                            m != null && (cur.titulo.isBlank() || Letras.esTituloGenerico(cur.titulo)) ->
                                m.copy(esShort = cur.esShort, esMusica = cur.esMusica || m.esMusica, urlLocal = cur.urlLocal,
                                    album = cur.album.ifBlank { m.album })
                            m != null && (cur.duracionSeg <= 0L || cur.canal.isBlank()) ->
                                cur.copy(duracionSeg = if (cur.duracionSeg > 0L) cur.duracionSeg else m.duracionSeg,
                                    miniatura = cur.miniatura ?: m.miniatura, canal = cur.canal.ifBlank { m.canal })
                            else -> cur
                        }
                    }
                    val yaFija = fija.map { it.id }.toHashSet()
                    cola = fija + conMarca.filter { yaFija.add(it.id) }
                } else {
                    val actual = cola[idx]
                    val i = conMarca.indexOfFirst { it.id == actual.id }
                    if (i >= 0) {
                        cola = conMarca.toMutableList().also { it[i] = resuelto?.pista ?: actual }; idx = i
                    } else {
                        cola = listOf(actual) + conMarca.filter { it.id != actual.id }; idx = 0
                    }
                }
                actualizarBotones()
                resolverMetadatosCola()
                if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE && modoColaMusica) pintarColaMusica()
            }
        }.start()
    }

    /** Abre el elemento [i] de la cola desde el segundo [seg]: resuelve su flujo en un hilo y lo pone en el reproductor. */
    private fun cargar(i: Int, seg: Int = 0) {
        val p = cola.getOrNull(i) ?: return
        if (p.esShort != esShorts) { reabrirEnModo(p, cola.drop(i + 1), seg); return }
        if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) {
            EnsayoOficial.cerrar(if (::vista.isInitialized) vista else null, ctl)
        }
        idx = i
        reintentoLocalHecho = false
        val g = ++gen
        if (p.id != recuperandoDe) {
            if (techoBajadoSolo) { techo = techoAntesDeBajar; techoBajadoSolo = false; techoAntesDeBajar = null }
            recuperandoDe = p.id; esperaFresca = false; bajadaSola = false
        }
        resuelto = null; ruta = 0; sonando = false; cambios = 0; esperas = 0; cortes = 0; alto = 0
        if (ladoActual > 0) ladoAnterior = ladoActual
        ladoActual = 0; ladoInicio = 0; bufUltimoMs = -1L; cortesEn.clear(); ultimoSaltoMs = 0L; tipoSalto = ""; tramosFueraBufer = 0
        renovadas = 0; renovFallidas = 0; intentosFresca = 0; frescaEnMs = 0L; frescaTexto = ""
        patrocinios = emptyList(); saltos = 0; categorias = emptyList(); preguntados.clear(); ocultarPildora(); pararCuenta()
        preguntarTramos = TvFlujo.prefsPerfil(this, "ajustes").getBoolean(TvAjustesActivity.PREF_PREGUNTAR, false)
        main.removeCallbacks(saltoPatrocinio)
        comGen++; comVideo = ""; comPagina = null; comCargando = false; todosLosComentarios.clear()
        linea.tramos = emptyList()
        audioManual = null; audioAplicado = false; aplicadoCalidad = ""; lineas = 0; hlsFijada = null; formatoFijado = null
        subs.setCues(emptyList())
        ocultarPanel()
        salirAmbienteMar()
        main.removeCallbacks(ambienteMarRun)
        cerrarHoja(volver = false)
        cerrarFranja(enfocar = false)
        franjaClave = ""
        if (::filas.isInitialized) filas.removeAllViews()
        val pVista = TvFlujo.completarEnCache(p)
        tvTitulo.text = pVista.titulo.ifBlank { if (p.esLocal) (if (p.esMusica) "Música local" else "Video local") else "" }
        tvCanal.text = pVista.artistaYAlbum
        linea.poner(0, 0, 0); tvPosicion.text = ""; tvTotal.text = ""
        actualizarBotones()
        resolverMetadatosCola()
        pintarAcciones()
        if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) {
            mostrarDatosPortada(p)
            limpiarLetraVisual()
            if (modoColaMusica) pintarColaMusica()
        }
        if (!esMusicaActual()) limpiarWidgetMusicaTvSiToca()
        ReproductorService.detenerBase()
        ctl?.let { it.stop(); it.clearMediaItems() }
        cargando.pedir()
        cargadoMs = SystemClock.elapsedRealtime()
        apuntarEstable()
        apuntarIluminacion()
        (raiz.background as? ResplandorDrawable)?.apagar()   // el resplandor del video anterior no se queda en el siguiente
        clave = System.currentTimeMillis()
        VigiaTvNueva.alReproduccion(clave, if (p.esShort) "short" else "video", p.titulo, p.id)
        if (ladoAnterior > 0) VigiaTvNueva.alReproductor(clave, mapOf("antes" to "${ladoAnterior}p"))
        if (luz == null && rendimiento && Iluminacion.activa(TvFlujo.prefsPerfil(this, "ajustes")))
            VigiaTvNueva.alReproductor(clave, mapOf("iluminacion" to "apagada por el Modo rendimiento"))
        vigilarEspera()
        // E-038 v2: los tramos se piden ya, junto con la fuente: si uno empieza en el segundo 0 (una intro), el video arranca en su
        // final en lugar de empezar, saltar y volver a cargar (en la TV de SOP, los cortes «0:00 / 0:02, tras saltar un tramo»)
        tramosDe = ""
        if (!p.esShort && !p.esLocal && p.id.isNotBlank()) { tramosDe = p.id; pedirPatrocinios(p.id, g) }
        val urlOficial = if (p.id.isNotBlank() && !p.esLocal) "https://www.youtube.com/watch?v=${p.id}" else p.id
        val usarOficial = BuildConfig.ENSAYO_OFICIAL && !p.esMusica && !p.esShort && !p.esLocal &&
            EnsayoOficial.debeUsar(urlOficial, p.esMusica, false, p.esShort, false)
        if (usarOficial) {
            val techoTv = if (rendimiento) 1080 else TvTecho.techoAvc(this)
            val alturaObj = (fijada ?: techoTv).coerceAtMost(techoTv)
            val calIni = EnsayoOficial.nivelDesdeAltura(alturaObj)
            EnsayoOficial.abrir(
                activity = this,
                playerView = vista,
                videoId = p.id,
                url = urlOficial,
                titulo = pVista.titulo.ifBlank { p.titulo },
                artista = pVista.canal,
                miniaturaUrl = pVista.miniatura,
                duracionSeg = pVista.duracionSeg,
                inicioMs = inicioSinTramo(maxOf(0L, seg * 1000L)),
                velocidad = velocidad,
                zoomCover = false,
                calidadInicial = calIni,
                carpetaDiag = externalCacheDir,
                onSiguiente = { main.post { if (g == gen && !isFinishing) siguiente() } },
                onAnterior = { main.post { if (g == gen && !isFinishing) anterior() } },
                onListo = {
                    main.post {
                        if (g != gen || isFinishing) return@post
                        sonando = true
                        cargando.soltar()
                        VigiaTvNueva.alReproductor(clave, mapOf("ruta" to "oficial"))
                        registrarVistaHistorial(resuelto?.pista ?: pVista)
                        if (esLocalActual().not() && patrocinios.isNotEmpty()) {
                            main.removeCallbacks(saltoPatrocinio); main.post(saltoPatrocinio)
                        }
                        refrescar()
                    }
                },
                onEstadoCambio = { carg, repro ->
                    main.post {
                        if (g != gen || isFinishing) return@post
                        if (carg && !repro) cargando.pedir() else cargando.soltar()
                        if (repro) {
                            sonando = true
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            salirAmbienteMar(); main.removeCallbacks(ambienteMarRun)
                        } else if (!carg) {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            programarAmbienteMar()
                        }
                        refrescar()
                    }
                },
                onError = { msg ->
                    main.post {
                        if (g != gen || isFinishing) return@post
                        EnsayoOficial.cerrar(if (::vista.isInitialized) vista else null, ctl)
                        fallo(msg, "oficial")
                    }
                },
                onFin = {
                    main.post {
                        if (g != gen || isFinishing) return@post
                        salirAmbienteMar(); main.removeCallbacks(ambienteMarRun)
                        alTerminar()
                    }
                }
            )
        }
        val tope = techo
        val app = applicationContext
        Thread {
            val destinoResolver = if (usarOficial) (EnsayoOficial.semilla(urlOficial) ?: urlOficial) else null
            val r: Any = try {
                if (usarOficial && destinoResolver != urlOficial) {
                    TvFlujo.resolverReusando(app, p.copy(id = destinoResolver!!), tope)
                } else {
                    TvFlujo.resolverReusando(app, p, tope)
                }
            } catch (e: Throwable) { e }
            try { VigiaTvNueva.alTecho(TvTecho.resumen(app)) } catch (_: Throwable) { }
            main.post {
                if (g != gen || isFinishing) return@post
                if (r is TvFlujo.Resuelto) {
                    if (usarOficial && r.vivo) {
                        EnsayoOficial.cerrar(if (::vista.isInitialized) vista else null, ctl)
                    }
                    resuelto = r
                    cola = cola.toMutableList().also {
                        if (i < it.size) it[i] = r.pista.copy(esShort = p.esShort || r.pista.esShort, esMusica = p.esMusica || r.pista.esMusica)
                    }
                    tvTitulo.text = r.pista.titulo; tvCanal.text = r.pista.artistaYAlbum
                    if (usarOficial && !r.vivo && EnsayoOficial.activo()) {
                        EnsayoOficial.actualizarMetadatos(r.pista.titulo, r.pista.canal, r.pista.miniatura)
                        if (sonando) registrarVistaHistorial(r.pista)
                    }
                    VigiaTvNueva.alReproductor(clave, mapOf("titulo" to r.pista.titulo))
                    if (r.fuera.isNotBlank()) VigiaTvNueva.alReproductor(clave, mapOf("fuera" to r.fuera))
                    r.calidades.maxOfOrNull { it.lado }?.let { VigiaTvNueva.alReproductor(clave, mapOf("ofrece" to "${it}p")) }
                    if (esShorts && listaId.isBlank()) sumarShorts(r)
                    prepararSubtitulos(r)
                    pintarAcciones()
                    if (!r.vivo && !p.esShort) precargarLetraMusica(r.pista, durOverride = r.pista.duracionSeg.toDouble())
                    if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) actualizarMusicaActual()
                    if (franjaAbierta) abrirFranja()
                    if (r.vivo || r.pista.esLocal) { patrocinios = emptyList(); categorias = emptyList(); linea.tramos = emptyList() }
                    else if (r.pista.id != tramosDe) { tramosDe = r.pista.id; pedirPatrocinios(r.pista.id, g) }
                    if (!r.vivo && !p.esLocal) main.postDelayed({ if (g == gen && resuelto === r && !isFinishing) pedirComentarios(r.pista.id) }, 2500)
                    if (!usarOficial || r.vivo) {
                        if (r.rutas.isEmpty() && !r.pista.esLocal) {
                            RegistroLocal.registrar("fuente", FalloFuente.envolver(IllegalStateException(), "apertura TV", "sin formatos"), "TV nueva")
                        }
                        if (r.rutas.isEmpty()) fallo(
                            if (r.pista.esLocal) "No se pudo abrir este archivo desde el celular. Revisa que siga en la misma red de la casa."
                            else "Este video no tiene una fuente que se pueda reproducir.", "sin fuente", bajar = false)
                        else {
                            val inicioMs = if (seg > 0) seg * 1000L
                            else if (r.pista.esLocal && !r.pista.esMusica) {
                                getSharedPreferences("repro_local_tv", MODE_PRIVATE).getLong("${r.pista.titulo}|${r.pista.duracionSeg}", 0L)
                            } else 0L
                            poner(0, inicioMs)
                        }
                    }
                } else {
                    if (usarOficial && EnsayoOficial.activo()) return@post
                    val e = r as Throwable
                    val noEsta = e is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
                    if (!p.esLocal) RegistroLocal.registrar("fuente", FalloFuente.envolver(e,
                        if (p.esMusica) "apertura TV audio" else "apertura TV video",
                        if (noEsta) "contenido no disponible" else "fallo de apertura"), "TV nueva")
                    fallo(when {
                        p.esLocal -> "No se pudo abrir este archivo desde el celular. Revisa que siga en la misma red de la casa."
                        noEsta -> "Este video no está disponible."
                        e is java.io.IOException -> "No se pudo abrir el video. Revisa la conexión."
                        else -> "No se pudo abrir el video."
                    }, when {   // legible en el vigía: el nombre de la clase sale ofuscado en el release
                        p.esLocal -> "local sin abrir"
                        noEsta -> "no disponible"
                        e is java.io.IOException -> "sin red al abrir"
                        else -> "al abrir: " + FalloFuente.clase(e)
                    }, bajar = !noEsta && !p.esLocal)
                }
            }
        }.start()
    }

    /** La ruta siguiente, en el mismo segundo; sin más rutas, el aviso de fallo. */
    private fun siguienteRuta(error: PlaybackException) {
        // Ruta local: una sola ruta y sin «Bajar calidad» (no hay calidad que bajar en un archivo del celular)
        if (esLocalActual()) {
            fallo("No se pudo reproducir esta canción desde el celular. Revisa que siga en la misma red de la casa.",
                error.errorCodeName, bajar = false)
            return
        }
        val rr = resuelto
        if (rr != null && ruta + 1 < rr.rutas.size) {
            cambios++
            VigiaTvNueva.alReproductor(clave, mapOf("cambios" to cambios, "error" to error.errorCodeName))
            poner(ruta + 1, ctl?.currentPosition ?: 0L)
            return
        }
        // E-038 v2: antes del mensaje, una calidad menos sin preguntar (una vez por video), por si era la calidad la que no podía
        if (!bajadaSola && puedeBajar() && resuelto?.vivo != true) {
            bajadaSola = true
            VigiaTvNueva.alReproductor(clave, mapOf("error" to error.errorCodeName))
            bajarCalidad(sola = true)
            return
        }
        RegistroLocal.registrar("reproductor", FalloFuente.envolver(error, "TV", "sin salida tras ${cambios} cambios de ruta"), "TV nueva")
        fallo("No se pudo reproducir este video.", error.errorCodeName)
    }

    /** E-038: el video otra vez desde la fuente (sin la lista HLS guardada), en la misma ruta y el mismo segundo. */
    private fun pedirFresco(error: PlaybackException?, motivo: String? = null) {
        val p = cola.getOrNull(idx) ?: return
        if (p.esLocal) return   // sin direcciones frescas que pedir: el archivo vive en el celular
        val g = gen
        val pos = ctl?.currentPosition ?: 0L
        val nombreRuta = resuelto?.rutas?.getOrNull(ruta)?.nombre
        val fija = hlsFijada
        frescaTexto = (motivo ?: "HTTP ${error?.let { FalloFuente.httpDe(it) } ?: "?"}") + " en ${nombreRuta ?: "?"} a los ${pos / 1000} s"
        VigiaTvNueva.alReproductor(clave, if (error != null) mapOf("fresca" to frescaTexto, "error" to error.errorCodeName) else mapOf("fresca" to frescaTexto))
        HlsIos.olvidar(p.id)
        val tope = techo
        val app = applicationContext
        Thread {
            val r: Any = try { TvFlujo.resolver(app, p, tope) } catch (e: Throwable) { e }
            main.post {
                if (g != gen || isFinishing) return@post
                if (r is TvFlujo.Resuelto && r.rutas.isNotEmpty()) {
                    resuelto = r
                    val i = r.rutas.indexOfFirst { it.nombre == nombreRuta }
                    frescaTexto += if (i >= 0) ", misma ruta con direcciones frescas" else ", la ruta ya no está: sigue por ${r.rutas[0].nombre}"
                    VigiaTvNueva.alReproductor(clave, mapOf("fresca" to frescaTexto))
                    frescaEnMs = SystemClock.elapsedRealtime()
                    // La fila HLS elegida a mano sigue elegida, con su variante de la lista fresca
                    val lista = if (fija != null) HlsIos.soloCache(p.id) else null
                    val igual = lista?.variantes?.firstOrNull { TvFlujo.varianteHls(it) == TvFlujo.varianteHls(fija!!) }
                    if (lista != null && igual != null) { ctl?.seekTo(pos); elegirHls(lista, igual) }
                    else poner(if (i >= 0) i else 0, pos)
                } else if (error != null) siguienteRuta(error)
                else { VigiaTvNueva.alReproductor(clave, mapOf("fresca" to "$frescaTexto · la fuente no respondió")); vigilarEspera() }
            }
        }.start()
    }

    private fun poner(r: Int, posMs: Long) {
        val c = ctl ?: return
        val rt = resuelto?.rutas?.getOrNull(r) ?: return
        val anteriorVision = resuelto?.rutas?.getOrNull(ruta)?.vision == true
        if (rt.vision) {
            val cliente = LabRutasClientes.RutaCliente.VISIONOS_1_02
            LabRutasClientes.rutaActivaActual = cliente
            LabRutasClientes.uaMediosActual = cliente.userAgent
        } else {
            LabRutasClientes.limpiarEstadoActivo()
            if (anteriorVision && ruta != r) nota("Seguimos con la reproducción compatible")
        }
        ruta = r
        aplicadoCalidad = ""
        VigiaTvNueva.alReproductor(clave, mapOf("ruta" to rt.nombre))
        // Un directo va siempre a velocidad normal (no se puede ir por delante de lo que se emite)
        val vivo = resuelto?.vivo == true
        c.playbackParameters = PlaybackParameters(if (vivo) 1f else velocidad)
        // Antes de abrir, el tope de la Automática: así no empieza por encima del techo
        val (anchoMax, altoMax) = tamanoMaximo(techo ?: if (vivo) TvTecho.techoAvc(this) else Int.MAX_VALUE)
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .setMaxVideoSize(anchoMax, altoMax).build()
        // Un directo vuelve a donde va en vivo: su posición vieja ya no está en la ventana
        EqProcesador.alCambiarPista()
        Ecualizador.fijarRg(rt.item)
        if (vivo) c.setMediaItem(rt.item, true) else c.setMediaItem(rt.item, inicioSinTramo(maxOf(0L, posMs)))
        c.prepare()
        c.play()
    }

    /**
     * E-038 v2: si el punto de partida cae dentro de un tramo que se salta solo, se empieza en su final: cargar desde ahí cuesta
     * lo mismo que cargar desde el principio, y no hay un segundo arranque a mitad (el corte que veía SOP tras saltar).
     */
    private fun inicioSinTramo(posMs: Long): Long {
        if (preguntarTramos || sonando) return posMs
        val k = patrocinios.indexOfFirst { posMs >= it[0] - 1000 && posMs < it[1] - 500 }
        if (k < 0) return posMs
        saltos++
        VigiaTvNueva.alReproductor(clave, mapOf("saltos" to saltos, "tramo al empezar" to "empezó en ${tiempo(patrocinios[k][1])}, sin cargar dos veces"))
        return patrocinios[k][1]
    }

    private var buscandoShorts = false
    private val canalesUsados = HashSet<String>()

    /**
     * En los Shorts, arriba y abajo pasan de uno a otro: la cola sigue con los Shorts relacionados y, si no hay (lo normal),
     * con los del mismo canal. Se completa cuando quedan pocos por delante.
     */
    private fun sumarShorts(r: TvFlujo.Resuelto) {
        if (idx < cola.size - 2 || cola.size >= 80) return
        val ya = cola.map { it.id }.toHashSet()
        val nuevos = TvFlujo.shortsDe(r).filter { ya.add(it.id) }
        if (nuevos.isNotEmpty()) { cola = cola + nuevos; actualizarBotones(); return }
        val canal = r.pista.canalUrl
        if (buscandoShorts || canal.isBlank() || !canalesUsados.add(canal)) return
        buscandoShorts = true
        Thread {
            val delCanal = try { TvFlujo.shortsDelCanal(canal) } catch (_: Throwable) { emptyList() }
            main.post {
                buscandoShorts = false
                if (isFinishing) return@post
                val vistos = cola.map { it.id }.toHashSet()
                val mas = delCanal.filter { vistos.add(it.id) }
                if (mas.isNotEmpty()) {
                    cola = cola + mas
                    actualizarBotones()
                    if (sonando && !soltado) cola.getOrNull(idx + 1)?.let { TvFlujo.preResolver(applicationContext, it, techo) }
                }
                VigiaTvNueva.alReproductor(clave, mapOf("siguen" to cola.size - idx - 1))
            }
        }.start()
    }

    private val escucha = object : Player.Listener {
        override fun onPlaybackStateChanged(s: Int) {
            when (s) {
                Player.STATE_BUFFERING -> {
                    salirAmbienteMar(); main.removeCallbacks(ambienteMarRun)
                    cargando.pedir(); if (sonando) { cortes++; VigiaTvNueva.alReproductor(clave, mapOf("cortes" to cortes)); apuntarCorte(); vigilarEspera() }
                }
                Player.STATE_READY -> {
                    cargando.soltar()
                    main.removeCallbacks(esperaLarga)
                    if (panel.visibility == View.VISIBLE && tvPanel.tag == "espera") ocultarPanel()
                    if (!sonando) { sonando = true; alSonar() }
                    programarAmbienteMar()
                    if (frescaEnMs > 0L) {   // E-038: volvió a sonar tras pedir todo de nuevo
                        val ms = SystemClock.elapsedRealtime() - frescaEnMs
                        frescaEnMs = 0L
                        VigiaTvNueva.alReproductor(clave, mapOf("fresca" to "$frescaTexto · se recuperó solo en ${String.format(java.util.Locale.US, "%.1f", ms / 1000.0)} s"))
                    }
                }
                Player.STATE_ENDED -> {
                    salirAmbienteMar(); main.removeCallbacks(ambienteMarRun)
                    alTerminar()
                }
            }
            refrescar()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            refrescar()
            if (isPlaying) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                salirAmbienteMar()
                main.removeCallbacks(ambienteMarRun)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                programarAmbienteMar()
            }
            val p = resuelto?.pista ?: cola.getOrNull(idx)
            val pos = (ctl?.currentPosition ?: 0L).coerceAtLeast(0L)
            if (p != null && p.esLocal && !p.esMusica && pos >= 15_000L) {
                val dur = (ctl?.duration ?: 0L).coerceAtLeast(p.duracionSeg * 1000L)
                val claveLoc = "${p.titulo}|${p.duracionSeg}"
                val guardar = dur <= 0L || pos <= dur - 15_000L
                getSharedPreferences("repro_local_tv", MODE_PRIVATE).edit().apply {
                    if (guardar) putLong(claveLoc, pos) else remove(claveLoc)
                }.apply()
            } else if (p != null && p.urlLocal.isNullOrBlank() && Regex("^[A-Za-z0-9_-]{11}$").matches(p.id)) {
                val seg = (pos / 1000L).coerceAtLeast(0L)
                val perfil = TvFlujo.perfilActivo(applicationContext)
                CuentaGoogle.encolar(applicationContext, perfil, "vista", p.id, true, "posSeg=$seg")
                Edicion.registrarCambioSync(
                    applicationContext, perfil, "posicion", p.id,
                    JSONObject().put("posMs", pos).put("id", p.id).toString()
                )
            }
            if (sonando && esMusicaActual()) actualizarWidgetMusicaTv(reproduciendoOverride = isPlaying)
            if (controles.visibility == View.VISIBLE) programarOcultar()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) {
                actualizarLineaLetra(newPosition.positionMs.coerceAtLeast(0L), forzar = true)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // El servicio ya vuelve a preparar sin la pista que el decodificador rechazó (E-014/E-015), o con la salida de audio en
            // 16 bits: no se cambia de ruta
            if (DecodificadorAprendido.seRecupera(ctl?.currentMediaItem?.mediaId)) {
                VigiaTvNueva.alReproductor(clave, mapOf("decodificador" to DecodificadorAprendido.motivoRecuperacion, "error" to error.errorCodeName))
                return
            }
            // Ruta local dedicada: nada de direcciones frescas ni de bajar calidad. Un reintento en el mismo
            // segundo por si fue un corte breve de la red de la casa; si vuelve a fallar, el mensaje lo dice.
            if (esLocalActual()) {
                if (!reintentoLocalHecho && resuelto?.rutas?.isNotEmpty() == true) {
                    reintentoLocalHecho = true
                    VigiaTvNueva.alReproductor(clave, mapOf("local" to "reintento tras ${error.errorCodeName}"))
                    val posLocal = ctl?.currentPosition ?: 0L
                    val gLocal = gen
                    main.postDelayed({ if (gLocal == gen && !isFinishing && !soltado) poner(ruta, posLocal) }, 1200L)
                } else {
                    fallo("No se pudo reproducir esta canción desde el celular. Revisa que siga en la misma red de la casa.",
                        error.errorCodeName, bajar = false)
                }
                return
            }
            // Sin red fallan todas las rutas igual: no se gastan, y el mensaje dice que es la conexión
            if (!SinConexion.hayRed(this@TvReproductorActivity) ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) {
                fallo("Se cortó la conexión. Cuando vuelva la red, pulsa Reintentar.", error.errorCodeName)
                return
            }
            // E-038: la fuente rechazó un pedido (HTTP 403/410, o otro código) y la dirección no se pudo cambiar sin parar: se pide
            // todo de nuevo una vez, con las direcciones frescas, en la misma ruta y el mismo segundo (como E-011 en el teléfono).
            // Si ya sonaba, la calidad elegida a mano se conserva; si la fresca también falla, no se repite: sigue lo de siempre.
            val rr0 = resuelto
            val esHttp = FalloFuente.httpDe(error) != null || error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            if (esHttp && rr0?.rutas?.getOrNull(ruta)?.vision == true) {
                if (FalloFuente.httpDe(error) == 403) {
                    LabRutasClientes.alRecibirError403(applicationContext, LabRutasClientes.RutaCliente.VISIONOS_1_02,
                        ctl?.currentPosition ?: 0L, "TV")
                }
            } else if (esHttp) PoTokenPropio.alRecibir403(cola.getOrNull(idx)?.id)
            if (frescaEnMs > 0L) {
                frescaEnMs = 0L
                VigiaTvNueva.alReproductor(clave, mapOf("fresca" to "$frescaTexto · quedó pegado: ${error.errorCodeName}"))
            } else if (intentosFresca < RecuperacionFuente.MAX_REINTENTOS_URL_CADUCADA && esHttp && rr0 != null && !rr0.vivo && (sonando || (hlsFijada == null && formatoFijado == null))) {
                intentosFresca++
                pedirFresco(error)
                return
            }
            // Una fila HLS elegida que no suena: se deja y vuelve la calidad de antes en el mismo segundo, sin reintentos (como el teléfono)
            if (hlsFijada != null || formatoFijado != null) {
                hlsFijada = null; formatoFijado = null
                VigiaTvNueva.alReproductor(clave, mapOf("calidad" to "la calidad elegida no sonó: vuelve la Automática", "error" to error.errorCodeName))
                poner(ruta, ctl?.currentPosition ?: 0L)
                pintarAcciones()
                return
            }
            siguienteRuta(error)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.height > alto) { alto = videoSize.height; VigiaTvNueva.alReproductor(clave, mapOf("alto" to alto)) }
            if (videoSize.height > 0) {
                ladoActual = if (videoSize.width > 0) minOf(videoSize.width, videoSize.height) else videoSize.height
                if (ladoInicio == 0) { ladoInicio = ladoActual; VigiaTvNueva.alReproductor(clave, mapOf("empezo" to "${ladoInicio}p")) }
            }
            if (esShorts && videoSize.width > 0 && videoSize.height > 0) {
                val a = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                if (kotlin.math.abs(a - aspectoShorts) > 0.01f) { aspectoShorts = a; capaShorts.post { colocarShorts() } }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            // Para el vigía: cuántas pistas de texto trae y cuál suena (si los subtítulos no salen, dice si es la pista o la pantalla)
            val textos = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            if (textos.isNotEmpty()) VigiaTvNueva.alReproductor(clave, mapOf("texto" to "${textos.size}" +
                (textos.firstOrNull { it.isSelected }?.let { ", suena ${it.getTrackFormat(0).language}" } ?: ", ninguna elegida")))
            aplicarCalidad()
            fijarAudio(tracks)
            pintarAcciones()
        }

        override fun onCues(cueGroup: CueGroup) {
            subs.setCues(sanear(cueGroup.cues))
            if (cueGroup.cues.isNotEmpty()) { lineas++; if (lineas % 10 == 1) VigiaTvNueva.alReproductor(clave, mapOf("lineas" to lineas)) }
        }
    }

    /** Los subtítulos, abajo y centrados (como en el teléfono): los automáticos traen posiciones que los dejan a media pantalla. */
    private fun sanear(cues: List<Cue>): List<Cue> = cues.map { c ->
        if (c.bitmap != null) c else c.buildUpon()
            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET).setLineAnchor(Cue.TYPE_UNSET)
            .setPosition(Cue.DIMEN_UNSET).setPositionAnchor(Cue.TYPE_UNSET).setSize(Cue.DIMEN_UNSET)
            .setTextAlignment(android.text.Layout.Alignment.ALIGN_CENTER).build()
    }

    private fun registrarVistaHistorial(p: TvFlujo.Pista) {
        if (p.id.isBlank() || p.esLocal) return
        val aviso = TvFlujo.pistaAvisoHistorial(p)
        Thread {
            try { TvFlujo.apuntarHistorial(applicationContext, p) } catch (_: Throwable) { }
            if (aviso != null) main.post { TvActivity.avisoHistorial(applicationContext, aviso) }
        }.start()
    }

    private fun alSonar() {
        val dt = SystemClock.elapsedRealtime() - cargadoMs
        VigiaTvNueva.alReproductor(clave, mapOf("listoMs" to dt))
        if (esShorts) {
            val g = gen
            main.postDelayed({
                if (!soltado && !isFinishing && g == gen) {
                    cola.getOrNull(idx + 1)?.let { TvFlujo.preResolver(applicationContext, it, techo) }
                }
            }, 200)
        }
        // Pieza H: al anotar la vista en `historial` (TvFlujo.apuntarHistorial), se avisa a TvActivity para que la
        // interfaz lo vea en la próxima pintada de la sección Historial. El aviso va al final del mismo hilo, ya con
        // la escritura hecha.
        resuelto?.pista?.let { p ->
            registrarVistaHistorial(p)
            if (!esShorts) {
                val durNow = p.duracionSeg.takeIf { it > 0L }?.toDouble()
                    ?: (ctl?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }?.div(1000.0) ?: 0.0)
                precargarLetraMusica(p, durOverride = durNow)
                val gNow = gen
                main.postDelayed({
                    if (!soltado && !isFinishing && gNow == gen) {
                        cola.getOrNull(idx + 1)?.let { sigP ->
                            if (!sigP.esShort) precargarLetraMusica(sigP, durOverride = sigP.duracionSeg.toDouble())
                        }
                        precargarSiguienteAudio(gNow)
                    }
                }, 600)
            }
        }
        // Al empezar se ve un momento qué suena; en los Shorts no, para que arriba y abajo pasen de uno a otro desde el primer momento
        if (esSesionMusica && !musicaCerradaPorUsuario && panel.visibility != View.VISIBLE && hoja.visibility != View.VISIBLE) {
            abrirMusica(porCola = false)
        } else if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) {
            actualizarMusicaActual()
            actualizarLineaLetra((ctl?.currentPosition ?: 0L).coerceAtLeast(0L), forzar = true)
        } else if (!enSegundoPlanoMusica && !esShorts && panel.visibility != View.VISIBLE && hoja.visibility != View.VISIBLE && (!::capaMusica.isInitialized || capaMusica.visibility != View.VISIBLE)) {
            mostrarControles(null)
        }
        if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) actualizarMusicaActual()
        if (esMusicaActual()) {
            registrarSiguienteServicioTv()
            actualizarWidgetMusicaTv()
        }
        if (esShorts) { main.removeCallbacks(tick); main.post(tick) }
        main.removeCallbacks(tickMemoria); main.postDelayed(tickMemoria, 10_000)
    }

    /**
     * Al terminar sigue la cola. Sin cola (SOP, 2026-12-07: «al terminar un video se sale al inicio, no hay pausa para elegir
     * otro video a continuación… o reproducción automática»), como en YouTube en TV: se abre «A continuación» con el foco en la
     * primera tarjeta. Con «Reproducción automática» (el mismo ajuste del perfil que el teléfono) sale una cuenta atrás y suena
     * esa tarjeta; cualquier tecla la para y se elige con calma. Sin nada que ofrecer, se vuelve a la interfaz. Reemplaza al
     * hallazgo (h) («no se abre sola al terminar»). Los Shorts siguen como antes: el siguiente, o la interfaz.
     */
    private fun alTerminar() {
        val aDormir = dormirAlTerminar
        if (aDormir) { cancelarDormir(); VigiaTvNueva.alReproductor(clave, mapOf("temporizador" to "terminó con el video")) }
        val prox = siguienteIndiceAlTerminar(aDormir, idx, cola.size)
        if (prox in cola.indices) { cargar(prox); return }
        val autoplayPref = TvFlujo.prefsPerfil(this, "ajustes").getBoolean("autoplay_videos", false)
        val autoFondo = debeAutoAvanzarAlTerminar(aDormir, esMusicaActual() && !esShorts, autoplayPref)
        if (enSegundoPlanoMusica || minimizadoEnFondo || (esMusicaActual() && !esShorts)) {
            val sigFondo = siguientes().firstOrNull()
            if (autoFondo && sigFondo != null) {
                elegirSiguiente(sigFondo.first, sigFondo.second, if (enSegundoPlanoMusica || minimizadoEnFondo) "segundo plano" else "cola música")
                return
            }
            if (enSegundoPlanoMusica || minimizadoEnFondo) {
                finish()
                return
            }
        }
        if (esShorts || siguientes().isEmpty()) { finish(); return }
        ocultarPildora()
        cerrarHoja(volver = false)
        mostrarControles(null)
        if (!franjaAbierta) abrirFranja()
        val auto = !aDormir && autoplayPref
        VigiaTvNueva.alReproductor(clave, mapOf("final" to if (auto) "a continuación, con cuenta atrás" else "a continuación"))
        if (auto) { cuentaHasta = SystemClock.uptimeMillis() + CUENTA_MS; main.removeCallbacks(cuenta); main.post(cuenta) }
    }

    private val cuenta = object : Runnable {
        override fun run() {
            if (cuentaHasta == 0L) return
            val quedan = ((cuentaHasta - SystemClock.uptimeMillis() + 999) / 1000).toInt()
            if (quedan <= 0) {
                cuentaHasta = 0L
                rotuloFranja.text = "A continuación"
                val (i, p) = siguientes().firstOrNull() ?: run { finish(); return }
                elegirSiguiente(i, p, "automática")
                return
            }
            rotuloFranja.text = "A continuación · en $quedan s"
            main.postDelayed(this, 250)
        }
    }


    /*
     * Solo SOP (el teléfono ya lo tiene, en las dos ediciones). Como el del teléfono: 15, 30, 45 o 60 min, o al terminar el
     * video; el volumen baja poco a poco los últimos 30 s y después se pausa. Vive con el reproductor: al salir de él se acaba, y
     * el volumen queda como estaba ([Previos]). Ya en pausa, la pantalla deja de estar encendida a la fuerza y la TV se apaga o pone
     * su salvapantallas sola. Por minutos cuenta el tiempo de verdad: si el video acaba antes, la cola sigue como siempre.
     */
    private var dormirFinMs = 0L          // por minutos: cuándo se pausa (uptime); 0 = sin cuenta
    private var dormirMin = 0
    private var dormirAlTerminar = false

    private fun dormirActivo() = dormirFinMs > 0L || dormirAlTerminar

    /** Baja el volumen en el último tramo; si se pausa a mitad, el volumen vuelve y la bajada sigue al reanudar. */
    private val dormirBajada = object : Runnable {
        override fun run() {
            val c = ctl ?: return
            if (!dormirActivo()) return
            val f = if (dormirFinMs > 0L) ((dormirFinMs - SystemClock.uptimeMillis()).toFloat() / BAJADA_DORMIR_MS).coerceIn(0f, 1f)
            else {
                val dur = c.duration
                if (dur == C.TIME_UNSET || dur <= 0) 1f
                else { val tramo = minOf(BAJADA_DORMIR_MS, dur / 3); val rest = dur - c.currentPosition; if (rest >= tramo) 1f else (rest.toFloat() / tramo).coerceIn(0f, 1f) }
            }
            c.volume = if (c.isPlaying) f * f else 1f   // curva suave: el oído nota más la parte final
            main.postDelayed(this, 400)
        }
    }

    private val dormirFin = Runnable {
        val c = ctl
        cancelarDormir()
        c?.pause()
        VigiaTvNueva.alReproductor(clave, mapOf("temporizador" to "pausó"))
        if (::controles.isInitialized) mostrarControles(null)   // quien despierte ve que está en pausa
    }

    private fun cancelarDormir() {
        main.removeCallbacks(dormirBajada); main.removeCallbacks(dormirFin)
        if (dormirActivo()) ctl?.volume = 1f
        dormirFinMs = 0L; dormirMin = 0; dormirAlTerminar = false
    }

    /** [min]: 0 apaga, -1 al terminar el video, otro número son minutos. */
    private fun ponerDormir(min: Int) {
        cancelarDormir()
        when {
            min > 0 -> {
                dormirMin = min
                dormirFinMs = SystemClock.uptimeMillis() + min * 60_000L
                main.postDelayed(dormirFin, min * 60_000L)
                main.postDelayed(dormirBajada, maxOf(min * 60_000L - BAJADA_DORMIR_MS, 0L))
            }
            min < 0 -> { dormirAlTerminar = true; main.post(dormirBajada) }
        }
        VigiaTvNueva.alReproductor(clave, mapOf("temporizador" to textoDormir()))
    }

    /** Lo que sale en la fila de Ajustes: la hora a la que se pausa (los minutos elegidos salen marcados en su menú). */
    private fun textoDormir(): String = when {
        dormirAlTerminar -> "Al terminar el video"
        dormirFinMs > 0L -> {
            val rest = maxOf(dormirFinMs - SystemClock.uptimeMillis(), 0L)
            val hora = java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(System.currentTimeMillis() + rest))
            "Hasta las $hora"
        }
        else -> "Desactivado"
    }

    private fun menuDormir() {
        val opciones = ArrayList<Opcion>()
        opciones += Opcion("Desactivado", !dormirActivo()) { ponerDormir(0); menuAjustes(TEMPORIZADOR_FILA) }
        for (m in intArrayOf(15, 30, 45, 60)) opciones += Opcion("$m minutos", dormirMin == m) { ponerDormir(m); menuAjustes(TEMPORIZADOR_FILA) }
        if (resuelto?.vivo != true) opciones += Opcion("Al terminar el video", dormirAlTerminar) { ponerDormir(-1); menuAjustes(TEMPORIZADOR_FILA) }
        abrirHoja(TEMPORIZADOR, btnAjustes, opciones, volver = { menuAjustes(TEMPORIZADOR_FILA) })
    }

    /** Para la cuenta atrás (una tecla, o lo que suena cambió). */
    /** Vigía (SOP): cuántas tomas hizo la iluminación con el video que termina, cuánto tardó cada una y si falló. */
    private fun apuntarIluminacion() {
        val l = luz ?: return
        if (clave != 0L && (l.tomas > 0 || l.fallos > 0)) {
            val es = Locale("es")
            VigiaTvNueva.alReproductor(clave, mapOf("iluminacion" to buildString {
                append("${l.tomas} tomas, ${l.pintadas} pintadas, ${String.format(es, "%.1f", l.msMedia)} ms cada una")
                if (l.fallos > 0) append(" · sin imagen ${l.fallos} (código ${l.ultimoCodigo})")
            }))
        }
        l.reiniciarCuentas()
        l.olvidar()
    }

    /** Vigía (SOP): cuánto subió o bajó «Volumen estable» durante el video que termina. */
    private fun apuntarEstable() {
        if (clave == 0L) return
        val (min, max) = EqProcesador.leerEstable() ?: return
        fun db(v: Double) = String.format(Locale("es"), "%+.1f", v).replace('-', '−')
        VigiaTvNueva.alReproductor(clave, mapOf("volumen estable" to "de ${db(min)} a ${db(max)} dB"))
    }

    private fun pararCuenta() {
        if (cuentaHasta == 0L) return
        cuentaHasta = 0L
        main.removeCallbacks(cuenta)
        if (::rotuloFranja.isInitialized) rotuloFranja.text = "A continuación"
    }

    // ---------------------------------------------------------------- la rueda nunca es el final

    private val esperaLarga: Runnable = object : Runnable { override fun run() {
        val c = ctl
        if (sonando && c != null && c.playbackState != Player.STATE_BUFFERING) return
        // Aún sin fuente (la lista o el video se están pidiendo): no hay nada que intentar todavía; el mensaje, a los 20 s como antes
        if (resuelto == null && !esperaSinFuente) {
            esperaSinFuente = true
            main.postDelayed(this, ESPERA_MAXIMA_MS - ESPERA_RECUPERAR_MS)
            return
        }
        // E-038 v2: si en este rato entró algo (el búfer avanzó), no está pegado: va lento. Se le da otro rato, sin tocar nada,
        // hasta el tope de siempre; los intentos de SOP son para cuando no entra nada.
        val cargadoAhora = c?.bufferedPosition ?: 0L
        if (c != null && cargadoAhora > bufAlVigilar + 500 && SystemClock.elapsedRealtime() - vigilaDesde < ESPERA_MAXIMA_MS) {
            bufAlVigilar = cargadoAhora
            main.postDelayed(this, ESPERA_RECUPERAR_MS)
            return
        }
        esperas++
        VigiaTvNueva.alReproductor(clave, mapOf("esperas" to esperas))
        // Ruta local: ni direcciones frescas ni una calidad menos; solo el mensaje, sin «Bajar calidad»
        if (esLocalActual()) {
            mostrarPanel("Esta canción está tardando en llegar desde el celular. Revisa que siga en la misma red de la casa.", "espera", bajar = false)
            return
        }
        // E-038 v2 (SOP, «Take On Me»: salió «Reintentar / Bajar calidad»): antes de pedirle nada a la persona, SOP lo intenta
        // solo, una vez cada cosa: primero todo de nuevo con direcciones frescas en el mismo segundo; si sigue cargando, una
        // calidad menos sin preguntar. El mensaje queda para cuando ninguna de las dos salvó la reproducción.
        val rr = resuelto
        if (rr != null && !rr.vivo && rr.rutas.isNotEmpty() && !esperaFresca) {
            esperaFresca = true; intentosFresca = RecuperacionFuente.MAX_REINTENTOS_URL_CADUCADA
            pedirFresco(null, "se quedó cargando ${ESPERA_RECUPERAR_MS / 1000} s")
            vigilarEspera()
            return
        }
        if (rr != null && !bajadaSola && puedeBajar()) {
            bajadaSola = true
            bajarCalidad(sola = true)
            return
        }
        mostrarPanel("Esto está tardando más de la cuenta.", "espera")
    } }

    /** Lo primero que SOP intenta solo llega antes (10 s); el mensaje, como siempre, cuando ya no queda nada que intentar. */
    private var bufAlVigilar = 0L; private var vigilaDesde = 0L

    private fun vigilarEspera() {
        main.removeCallbacks(esperaLarga)
        esperaSinFuente = false
        bufAlVigilar = ctl?.bufferedPosition ?: 0L
        vigilaDesde = SystemClock.elapsedRealtime()
        val solo = !esLocalActual() && resuelto?.vivo != true && (!esperaFresca || (!bajadaSola && puedeBajar()))
        main.postDelayed(esperaLarga, if (solo) ESPERA_RECUPERAR_MS else ESPERA_MAXIMA_MS)
    }

    private fun puedeBajar(): Boolean = !esLocalActual() &&
        (techo ?: Int.MAX_VALUE) > ESCALONES.last() && (if (alto > 0) alto else techo ?: 1080) > ESCALONES.last()

    /** [bajar] = false cuando bajar la calidad no puede servir (el video no existe o no hay reproductor). */
    private fun fallo(mensaje: String, codigo: String, bajar: Boolean = true) {
        main.removeCallbacks(esperaLarga)
        cargando.soltar()
        VigiaTvNueva.alReproductor(clave, mapOf("error" to codigo))
        mostrarPanel(mensaje, "fallo", bajar)
    }

    private fun mostrarPanel(mensaje: String, por: String, bajar: Boolean = true) {
        tvPanel.text = mensaje
        tvPanel.tag = por
        panel.requestLayout()
        // También en los directos: su lista trae varias calidades y el techo elige entre ellas
        btnBajar.visibility = if (!bajar || esLocalActual() || (techo ?: Int.MAX_VALUE) <= ESCALONES.last()) View.GONE else View.VISIBLE
        salirAmbienteMar()
        main.removeCallbacks(ambienteMarRun)
        cerrarHoja(volver = false)
        ocultarControles()
        panel.visibility = View.VISIBLE
        panel.bringToFront()
        btnReintentar.requestFocus()
    }

    private fun ocultarPanel() {
        if (panel.visibility != View.VISIBLE) return
        panel.visibility = View.GONE
    }

    private fun posicionSeg(): Int = ctl?.takeIf { sonando }?.currentPosition?.let { (it / 1000).toInt() } ?: segInicio

    private fun reintentar() { val s = posicionSeg(); ocultarPanel(); cargar(idx, s) }

    /** E-038: dónde se cortó, con qué altura y cuánto búfer había por delante en la última muestra (cada 10 s). Hasta 5 por video. */
    private fun apuntarCorte() {
        val c = ctl ?: return
        if (cortesEn.size >= 5) return
        val trasSalto = ultimoSaltoMs > 0 && SystemClock.elapsedRealtime() - ultimoSaltoMs < 3000
        cortesEn += tiempo(c.currentPosition) + (if (ladoActual > 0) " en ${ladoActual}p" else "") +
            (if (trasSalto) (if (tipoSalto == "tramo") ", tras saltar un tramo" else ", tras un salto tuyo") else "") +
            (if (!trasSalto && bufUltimoMs >= 0) ", búfer " + String.format(Locale.US, "%.0f", bufUltimoMs / 1000.0) + " s antes" else "")
        VigiaTvNueva.alReproductor(clave, mapOf("cortesEn" to cortesEn.joinToString("; ")))
    }

    /** E-038: un tramo que se salta solo (o con OK). Si su final queda más allá de lo cargado, ese salto tiene que cargar. */
    private fun apuntarSaltoTramo(c: MediaController, destino: Long) {
        ultimoSaltoMs = SystemClock.elapsedRealtime(); tipoSalto = "tramo"
        if (destino > c.bufferedPosition) {
            tramosFueraBufer++
            VigiaTvNueva.alReproductor(clave, mapOf("tramosFuera" to tramosFueraBufer))
        }
    }

    /** [sola]: la bajó SOP sin preguntar (E-038 v2): vale solo para este video; al pasar a otro vuelve el techo de antes. */
    private fun bajarCalidad(sola: Boolean = false) {
        if (esLocalActual()) return   // un archivo del celular no tiene calidad que bajar
        val base = if (alto > 0) alto else techo ?: 1080
        val nuevo = ESCALONES.firstOrNull { it < base } ?: ESCALONES.last()
        if (sola) {
            if (!techoBajadoSolo) techoAntesDeBajar = techo
            techoBajadoSolo = true
            VigiaTvNueva.alReproductor(clave, mapOf("bajo sola" to "${nuevo}p, sin preguntar (solo este video)"))
        } else techoBajadoSolo = false
        techo = nuevo
        ctl?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setMaxVideoSize(Int.MAX_VALUE, nuevo).build() }
        val s = posicionSeg()
        ocultarPanel()
        cargar(idx, s)
        VigiaTvNueva.alReproductor(clave, mapOf("bajo" to "${nuevo}p"))
    }

    // ---------------------------------------------------------------- calidad (T4)

    /**
     * Pone la calidad en el reproductor. Automática: el reproductor elige, sin pasar del techo (las rutas ya traen solo lo que el
     * aparato reproduce; un directo, con el tope del aparato en AVC) ni del de «Bajar calidad». Fijada: la pista de ese lado
     * corto, o la más cercana por debajo. Se repite en cada cambio de pistas (cada ruta y cada video traen pistas nuevas).
     */
    private fun aplicarCalidad() {
        val c = ctl ?: return
        val vivo = resuelto?.vivo == true
        val tope = techo ?: if (vivo) TvTecho.techoAvc(this) else Int.MAX_VALUE
        val (anchoMax, altoMax) = tamanoMaximo(tope)
        val b = c.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).setMaxVideoSize(anchoMax, altoMax)
        var firma = "auto|$anchoMax|$altoMax"
        if (hlsFijada != null || formatoFijado != null) {   // una sola variante o un solo formato: sin topes ni elección
            b.setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            firma = "fijo|${hlsFijada?.uri}|$formatoFijado"
            if (firma != aplicadoCalidad) { aplicadoCalidad = firma; c.trackSelectionParameters = b.build() }
            return
        }
        val f = fijada
        val grupo = c.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }
        if (f != null && grupo != null) {
            fun lado(i: Int) = grupo.getTrackFormat(i).let { if (it.width > 0) minOf(it.width, it.height) else it.height }
            val validos = (0 until grupo.length).filter { i ->
                val fm = grupo.getTrackFormat(i)
                grupo.isTrackSupported(i) && fm.height <= tope && cabeRendimiento(fm.width, fm.height) &&
                    TvTecho.admite(this, fm.codecs, fm.width, fm.height, fm.frameRate.toInt())
            }
            val ladoElegido = validos.map { lado(it) }.let { l -> l.firstOrNull { it == f } ?: l.filter { it < f }.maxOrNull() ?: l.minOrNull() }
            val elegidos = validos.filter { lado(it) == ladoElegido }
            if (elegidos.isNotEmpty()) {
                b.setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                b.setOverrideForType(TrackSelectionOverride(grupo.mediaTrackGroup, elegidos))
                firma = "fija|${grupo.mediaTrackGroup.id}|${grupo.length}|$elegidos"
            }
        }
        if (firma == aplicadoCalidad) return
        aplicadoCalidad = firma
        c.trackSelectionParameters = b.build()
    }

    // Modo rendimiento (Ajustes de SOP → Rendimiento): el video no pasa de 1080p por su lado corto, así un Short vertical
    // también llega a 1080. Va con el techo del aparato y el de «Bajar calidad», que miran el alto.
    private val rendimiento by lazy { TvRendimiento.activo(this) }
    private fun cabeRendimiento(ancho: Int, alto: Int): Boolean =
        !rendimiento || (if (ancho > 0) minOf(ancho, alto) else alto) <= TvRendimiento.LADO_MAXIMO
    /** El tamaño máximo para la Automática: el alto del techo y, con el modo rendimiento, 1920 por lado (1080p en los dos sentidos). */
    private fun tamanoMaximo(tope: Int): Pair<Int, Int> =
        if (!rendimiento) Int.MAX_VALUE to tope
        else (TvRendimiento.LADO_MAXIMO * 16 / 9) to minOf(tope, TvRendimiento.LADO_MAXIMO * 16 / 9)

    /** Lo que ofrece el menú: lo que dijo el flujo; en un directo, sus pistas que el aparato reproduce. */
    private fun calidades(): List<TvFlujo.Calidad> {
        val r = resuelto ?: return emptyList()
        if (!r.vivo) return r.calidades.filter { !rendimiento || it.lado <= TvRendimiento.LADO_MAXIMO }
        val grupo = ctl?.currentTracks?.groups?.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 } ?: return emptyList()
        val porLado = LinkedHashMap<Int, TvFlujo.Calidad>()
        for (i in 0 until grupo.length) {
            val fm = grupo.getTrackFormat(i)
            if (fm.height <= 0 || !grupo.isTrackSupported(i) || !cabeRendimiento(fm.width, fm.height) ||
                !TvTecho.admite(this, fm.codecs, fm.width, fm.height, fm.frameRate.toInt())) continue
            val lado = if (fm.width > 0) minOf(fm.width, fm.height) else fm.height
            val fps = fm.frameRate.toInt()
            val bps = maxOf(fm.bitrate, fm.peakBitrate, fm.averageBitrate).coerceAtLeast(0)
            val ya = porLado[lado]
            if (ya == null || ya.fps < fps || (ya.fps == fps && ya.bps < bps)) porLado[lado] = TvFlujo.Calidad(fm.height, lado, fps, hls = true, bps = bps)
        }
        return porLado.values.sortedWith(compareByDescending<TvFlujo.Calidad> { it.bps }.thenByDescending { it.lado })
    }

    /**
     * El menú de Calidad, como en el teléfono (SOP, 2026-12-07: «acomoda las calidades como se hacen en el celular»): la
     * Automática y, debajo, todas las filas con su dato real, DASH («1080p60 · VP9 · 3,2 Mbps») y HLS («1080p · HLS · 5,2 Mbps»)
     * juntas, de mayor a menor Mbps. Con el corte de la TV: solo lo que este aparato reproduce. En un directo, sus calidades HLS.
     * Si el video no trae ninguna con dato (solo el progresivo o lo de la fuente), una fila por altura, como el teléfono.
     */
    private class OpcionCalidad(val clave: String, val texto: String, val marcada: Boolean, val accion: () -> Unit)

    private fun opcionesCalidad(): List<OpcionCalidad> {
        if (esLocalActual()) return emptyList()   // música local: sin menú de calidad, también desde el celular
        if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) {
            val out = ArrayList<OpcionCalidad>()
            val techoTv = if (rendimiento) 1080 else TvTecho.techoAvc(this)
            val fij = EnsayoOficial.calidadFijada()
            val act = EnsayoOficial.calidadActual()
            val etiqAuto = if (fij == null && act.isNotBlank()) "Automática (${EnsayoOficial.etiquetaCalidad(act)})" else "Automática"
            out += OpcionCalidad("auto", etiqAuto, fij == null) {
                cerrarHoja()
                fijada = null
                TvFlujo.prefsPerfil(this, "ajustes").edit().putInt("altura", 0).apply()
                EnsayoOficial.fijarCalidad(null)
                pintarAcciones()
            }
            for (niv in EnsayoOficial.calidades()) {
                val alt = EnsayoOficial.alturaDeNivel(niv)
                if (alt != null && alt > techoTv) continue
                out += OpcionCalidad("of:$niv", EnsayoOficial.etiquetaCalidad(niv), fij == niv) {
                    cerrarHoja()
                    fijada = alt
                    TvFlujo.prefsPerfil(this, "ajustes").edit().putInt("altura", alt ?: 0).apply()
                    EnsayoOficial.fijarCalidad(niv)
                    pintarAcciones()
                }
            }
            return out
        }
        val r = resuelto
        val c = ctl
        val ahora = c?.videoSize?.takeIf { it.height > 0 }?.let { if (it.width > 0) minOf(it.width, it.height) else it.height }
        val fijo = hlsFijada != null || formatoFijado != null
        val porHls = !fijo && (r?.vivo == true || r?.rutas?.getOrNull(ruta)?.nombre?.startsWith("HLS") == true)
        val out = ArrayList<OpcionCalidad>()
        // Entre paréntesis, lo que elige la Automática ahora mismo (solo cuando es la elegida: con una fijada confundiría)
        out += OpcionCalidad("auto", "Automática" + (ahora?.takeIf { fijada == null && !fijo }?.let { " (${it}p" + (if (porHls) " · HLS" else "") + ")" } ?: ""),
            fijada == null && !fijo) { elegirCalidad(null) }
        class Fila(val bps: Int, val clave: String, val texto: String, val marcada: Boolean, val accion: () -> Unit)
        val filas = ArrayList<Fila>()
        if (r != null && !r.vivo) {
            // La fila de la calidad del perfil: el escalón de la Automática a esa altura (o el más cercano por debajo)
            val ladoPerfil = fijada?.let { f -> r.escalera.map { TvFlujo.ladoDe(it) }.let { l -> l.firstOrNull { it == f } ?: l.filter { it < f }.maxOrNull() ?: l.minOrNull() } }
            val itagPerfil = if (fijo) null else ladoPerfil?.let { lp -> r.escalera.firstOrNull { TvFlujo.ladoDe(it) == lp }?.itag }
            // Con el modo rendimiento, ni las filas DASH ni las HLS pasan de 1080p (por su lado corto), como la Automática
            for (v in r.formatos) if (cabeRendimiento(v.width, v.height))
                filas += Fila(v.bitrate, "fmt:${v.itag}", TvFlujo.nombreFormato(v), v.itag == (formatoFijado ?: itagPerfil)) { elegirFormato(v) }
            val lista = HlsIos.soloCache(r.pista.id)
            val hls = r.hlsFilas.ifEmpty { lista?.let { TvFlujo.filasHls(this, it) }.orEmpty() }
            if (lista != null) for (v in hls) if (cabeRendimiento(v.ancho, v.alto))
                filas += Fila(v.bandwidth, "hls:${v.uri}", TvFlujo.nombreHls(v), hlsFijada?.uri == v.uri) { elegirHls(lista, v) }
        }
        if (filas.isNotEmpty()) {
            for (f in filas.sortedByDescending { it.bps }) out += OpcionCalidad(f.clave, f.texto, f.marcada, f.accion)
        } else {
            val cs = calidades()
            val marcada = fijada?.let { f -> cs.map { it.lado }.let { l -> l.firstOrNull { it == f } ?: l.filter { it < f }.maxOrNull() ?: l.minOrNull() } }
            for (q in cs) out += OpcionCalidad("lado:${q.lado}", q.nombre, fijada != null && q.lado == marcada) { elegirCalidad(q.lado) }
        }
        return out
    }

    private fun menuCalidad() {
        val r = resuelto
        val opciones = ArrayList<Opcion>()
        for (q in opcionesCalidad()) opciones += Opcion(q.texto, q.marcada) { q.accion() }
        // Sin un «hasta 2160p» del aparato: con un video de 60 cuadros la lista puede acabar mucho antes y no cuadraría
        opciones += Opcion((if (rendimiento) "Con el modo rendimiento, hasta 1080p. " else "") +
            "Solo salen las calidades que este aparato puede reproducir." +
            if (r?.fuera?.isNotBlank() == true) " Este video trae otras que aquí no irían bien." else "")
        if (techo != null) opciones += Opcion("Bajaste la calidad por la conexión. Elegir aquí lo quita.")
        abrirHoja("Calidad", btnAjustes, opciones, ancho = 264, volver = { menuAjustes("Calidad") })
    }

    /**
     * Una fila DASH: suena el DASH propio con ese solo formato, en el mismo segundo (como «fijar formato» del teléfono). Su altura
     * queda como la calidad del perfil, como al elegir una calidad en la TV: el video siguiente abre a esa altura.
     */
    private fun elegirFormato(v: org.schabi.newpipe.extractor.stream.VideoStream) {
        cerrarHoja()
        val c = ctl ?: return
        val item = resuelto?.conFormato?.invoke(v) ?: return
        formatoFijado = v.itag; hlsFijada = null; techo = null
        fijada = TvFlujo.ladoDe(v)
        TvFlujo.prefsPerfil(this, "ajustes").edit().putInt("altura", TvFlujo.ladoDe(v)).apply()
        aplicadoCalidad = ""
        VigiaTvNueva.alReproductor(clave, mapOf("calidad" to TvFlujo.nombreFormato(v), "ruta" to "DASH fijado"))
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE).build()
        c.setMediaItem(item, maxOf(0L, c.currentPosition))
        c.prepare(); c.play()
        pintarAcciones()
    }

    /** Una fila HLS: suena la lista con esa sola variante, en el mismo segundo; vale para este video (como en el teléfono). */
    private fun elegirHls(l: HlsIos.Lista, v: HlsIos.Variante) {
        cerrarHoja()
        val c = ctl ?: return
        val item = resuelto?.conVariante?.invoke(l, v) ?: return
        hlsFijada = v; formatoFijado = null; techo = null
        aplicadoCalidad = ""
        VigiaTvNueva.alReproductor(clave, mapOf("calidad" to TvFlujo.nombreHls(v), "ruta" to "HLS fijada"))
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE).build()
        c.setMediaItem(item, maxOf(0L, c.currentPosition))
        c.prepare(); c.play()
        pintarAcciones()
    }

    private fun elegirCalidad(lado: Int?) {
        cerrarHoja()
        if (hlsFijada != null || formatoFijado != null) {
            // Se deja la fila fijada: vuelve la ruta de siempre en el mismo segundo, con la calidad elegida
            hlsFijada = null; formatoFijado = null
            fijada = lado
            TvFlujo.prefsPerfil(this, "ajustes").edit().putInt("altura", lado ?: 0).apply()
            VigiaTvNueva.alReproductor(clave, mapOf("calidad" to (lado?.let { "${it}p" } ?: "automática")))
            poner(ruta, ctl?.currentPosition ?: 0L)
            pintarAcciones()
            return
        }
        fijada = lado
        TvFlujo.prefsPerfil(this, "ajustes").edit().putInt("altura", lado ?: 0).apply()
        VigiaTvNueva.alReproductor(clave, mapOf("calidad" to (lado?.let { "${it}p" } ?: "automática")))
        pintarAcciones()
        if (techo != null) {
            // «Bajar calidad» había dejado las rutas sin lo de arriba: se vuelve a abrir el video entero, en el mismo segundo
            techo = null
            ctl?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE).build() }
            cargar(idx, posicionSeg())
            return
        }
        aplicadoCalidad = ""
        aplicarCalidad()
    }

    // ---------------------------------------------------------------- subtítulos (T4)

    /** Al abrir un video: si el perfil eligió un idioma y el video lo trae, se encienden solos; si no, van apagados (como el teléfono). */
    private fun prepararSubtitulos(r: TvFlujo.Resuelto) {
        val guardado = TvFlujo.prefsPerfil(this, "subtitulos").getString("idioma", null)
        val par = if (guardado.isNullOrEmpty()) null else r.subtitulos.firstOrNull { it.tag == guardado }
            ?: r.subtitulos.firstOrNull { it.tag.substringBefore('-') == guardado.substringBefore('-') }
        ponerSubtitulo(par, guardar = false)
    }

    private fun ponerSubtitulo(st: TvFlujo.Subtitulo?, guardar: Boolean) {
        subActual = st
        if (guardar) TvFlujo.prefsPerfil(this, "subtitulos").edit().putString("idioma", st?.tag ?: "").apply()
        val c = ctl ?: return
        val b = c.trackSelectionParameters.buildUpon()
        if (st == null) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        else b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(st.tag)
        c.trackSelectionParameters = b.build()
        if (st == null) subs.setCues(emptyList())
    }

    private var subGrupoOverride: androidx.media3.common.TrackGroup? = null
    private var subIdxOverride: Int = -1

    private fun subtitulosIncrustados(): List<Triple<String, androidx.media3.common.TrackGroup, Int>> {
        val c = ctl ?: return emptyList()
        val out = ArrayList<Triple<String, androidx.media3.common.TrackGroup, Int>>()
        var contador = 1
        for (g in c.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }
                val nombre = lang?.let {
                    try { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale("es")).replaceFirstChar(Char::uppercase) }
                    catch (_: Exception) { it }
                }
                val etiq = listOfNotNull(nombre, f.label?.takeIf(String::isNotBlank)).distinct().joinToString(" · ")
                    .ifBlank { "Pista $contador" }
                out += Triple(etiq, g.mediaTrackGroup, i)
                contador++
            }
        }
        return out
    }

    private fun menuSubtitulos() {
        val l = resuelto?.subtitulos.orEmpty()
        val opciones = ArrayList<Opcion>()
        if (l.isNotEmpty()) {
            opciones += Opcion("Desactivados", subActual == null && subGrupoOverride == null) {
                subGrupoOverride = null; subIdxOverride = -1
                elegirSubtitulo(null)
            }
            for (st in l) opciones += Opcion(st.etiqueta, subActual?.tag == st.tag) {
                subGrupoOverride = null; subIdxOverride = -1
                elegirSubtitulo(st)
            }
        } else {
            val inc = subtitulosIncrustados()
            opciones += Opcion("Desactivados", subGrupoOverride == null) {
                cerrarHoja()
                subGrupoOverride = null; subIdxOverride = -1
                ctl?.let { c ->
                    c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                }
                subs.setCues(emptyList())
                pintarAcciones()
            }
            for ((etiq, grp, ti) in inc) {
                opciones += Opcion(etiq, subGrupoOverride == grp && subIdxOverride == ti) {
                    cerrarHoja()
                    subGrupoOverride = grp; subIdxOverride = ti
                    ctl?.let { c ->
                        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(grp, ti))
                            .build()
                    }
                    pintarAcciones()
                }
            }
            if (inc.isEmpty()) opciones += Opcion("Este archivo no tiene subtítulos incrustados.")
        }
        opciones += Opcion("El idioma que elijas se enciende solo en los videos que lo traigan.")
        abrirHoja("Subtítulos", btnAjustes, opciones, volver = { menuAjustes("Subtítulos") })
    }

    private fun elegirSubtitulo(st: TvFlujo.Subtitulo?) {
        cerrarHoja()
        ponerSubtitulo(st, guardar = true)
        VigiaTvNueva.alReproductor(clave, mapOf("subs" to (st?.tag ?: "apagados")))
        pintarAcciones()
    }

    // ---------------------------------------------------------------- velocidad (T4)

    private fun nombreVelocidad(v: Float): String =
        if (v == 1f) "Normal" else (if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString().replace('.', ',')) + "×"

    private fun menuVelocidad() {
        abrirHoja("Velocidad", btnAjustes, VELOCIDADES.map { v -> Opcion(nombreVelocidad(v), v == velocidad) { elegirVelocidad(v) } }, volver = { menuAjustes("Velocidad") })
    }

    private fun elegirVelocidad(v: Float) {
        cerrarHoja()
        velocidad = v
        TvFlujo.prefsPerfil(this, "ajustes").edit().putFloat("velocidad", v).apply()
        if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) EnsayoOficial.setVelocidad(v)
        else if (resuelto?.vivo != true) ctl?.playbackParameters = PlaybackParameters(v)
        VigiaTvNueva.alReproductor(clave, mapOf("vel" to nombreVelocidad(v)))
        pintarAcciones()
    }

    // ---------------------------------------------------------------- audio (T4)

    private fun gruposAudio(): List<Tracks.Group> =
        ctl?.currentTracks?.groups?.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 } ?: emptyList()

    /**
     * En cuanto hay pistas de audio se fija la que toca (una vez por video; luego manda lo que se elija en el menú), con la
     * regla del teléfono: la elegida a mano; el doblaje en español si el perfil lo prefiere y existe; si no, la original.
     * Sin esto el reproductor podía elegir un doblaje por el idioma del aparato.
     */
    private fun fijarAudio(tracks: Tracks) {
        val c = ctl ?: return
        if (audioAplicado) return
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
        if (audio.size < 2) return
        audioAplicado = true
        fun roles(g: Tracks.Group) = g.getTrackFormat(0).roleFlags
        fun idioma(g: Tracks.Group) = g.getTrackFormat(0).language ?: ""
        val dub = C.ROLE_FLAG_DUB
        val destino = audio.firstOrNull { audioManual != null && it.getTrackFormat(0).id == audioManual }
            ?: (if (TvFlujo.prefiereDoblaje(this)) audio.firstOrNull { roles(it) and dub != 0 && idioma(it).startsWith("es") } else null)
            ?: audio.firstOrNull { roles(it) and dub == 0 && roles(it) and C.ROLE_FLAG_MAIN != 0 }
            ?: audio.firstOrNull { roles(it) and dub == 0 }
            ?: return
        if (destino.isSelected) return
        val g = destino.mediaTrackGroup
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g, (0 until g.length).toList())).build()
    }

    /** El nombre de cada pista: idioma en español y si es la original o un doblaje (como en el teléfono). */
    private fun nombresAudio(grupos: List<Tracks.Group>): List<String> {
        val idiomas = grupos.map { it.getTrackFormat(0).language }
        return grupos.mapIndexed { i, g ->
            val f = g.getTrackFormat(0)
            val dub = f.roleFlags and C.ROLE_FLAG_DUB != 0
            val repetido = idiomas.count { it == f.language } > 1
            val idioma = f.language?.takeIf { it.isNotBlank() && it != "und" }?.let { tag ->
                Locale.forLanguageTag(tag).getDisplayLanguage(Locale("es")).takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
            }
            val base = (if (repetido) f.label else null) ?: idioma ?: f.label ?: "Pista ${i + 1}"
            base + if (dub) " · doblaje" else " · original"
        }
    }

    private fun menuAudio() {
        val gr = gruposAudio()
        val nombres = nombresAudio(gr)
        val opciones = ArrayList<Opcion>()
        if (gr.size < 2) opciones += Opcion("Este video solo tiene su audio original.")
        else gr.forEachIndexed { i, g ->
            val sel = if (audioManual != null) g.getTrackFormat(0).id == audioManual else g.isSelected
            opciones += Opcion(nombres[i], sel) { elegirAudio(g, nombres[i]) }
        }
        opciones += Opcion("Audio preferido de este perfil", seccion = true)
        val doblaje = TvFlujo.prefiereDoblaje(this)
        opciones += Opcion("Original siempre", !doblaje) { preferirAudio("original") }
        opciones += Opcion("Doblaje en español si existe", doblaje) { preferirAudio("doblaje_es") }
        abrirHoja("Audio", btnAjustes, opciones, volver = { menuAjustes("Audio") })
    }

    private fun elegirAudio(g: Tracks.Group, nombre: String) {
        cerrarHoja()
        val c = ctl ?: return
        audioManual = g.getTrackFormat(0).id
        audioAplicado = true
        val tg = g.mediaTrackGroup
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(tg, (0 until tg.length).toList())).build()
        VigiaTvNueva.alReproductor(clave, mapOf("audio" to nombre))
    }

    private fun preferirAudio(v: String) {
        cerrarHoja()
        TvFlujo.prefsPerfil(this, "audio").edit().putString("preferido", v).apply()
        // Sin una pista elegida a mano para este video, la preferencia vale ya
        if (audioManual == null) { audioAplicado = false; ctl?.currentTracks?.let { fijarAudio(it) } }
    }

    // ---------------------------------------------------------------- Me gusta y No me gusta (T4): votos de SOP

    /** Lo que suena, como lo guardan las listas del perfil (las mismas que el teléfono: Me gusta y No me gusta). */
    private fun itemActual(): ItemLista? {
        val p = resuelto?.pista ?: cola.getOrNull(idx) ?: return null
        if (p.esLocal) return null   // una canción del celular no entra en Me gusta/No me gusta de la fuente
        return ItemLista(titulo = p.titulo, canal = p.canal.ifBlank { null }, duracionSeg = p.duracionSeg, miniaturaUrl = p.miniatura,
            url = TvFlujo.urlVideo(p.id), esShortMarca = p.esShort, canalUrl = p.canalUrl.ifBlank { null })
    }

    /**
     * Me gusta y No me gusta son votos de SOP, del perfil activo: van a sus listas «Me gusta» y «No me gusta», como en el
     * teléfono, y uno quita el otro. El reflejo en la cuenta vinculada llega con la cuenta a la TV (como el «visto»).
     */
    private fun votar(meGusta: Boolean) {
        val item = itemActual() ?: return
        val pid = TvFlujo.perfilActivo(this)
        val (esta, otra) = if (meGusta) Almacen.ME_GUSTA to "nomegusta" else "nomegusta" to Almacen.ME_GUSTA
        val queda = Almacen.alternar(this, pid, esta, item)
        if (queda && Almacen.contiene(this, pid, otra, item.url)) Almacen.quitar(this, pid, otra, item.url)
        VigiaTvNueva.alReproductor(clave, mapOf("voto" to when {
            !queda -> "voto quitado"
            meGusta -> "me gusta"
            else -> "no me gusta"
        }))
        if (queda && !rendimiento) Animaciones.salto(if (meGusta) btnMeGusta else btnNoMeGusta)
        pintarAcciones()
    }

    /** Qué botones de la persona y de los menús salen y cuáles van encendidos (con el acento). */
    private fun pintarAcciones() {
        val r = resuelto
        val item = itemActual()
        val pid = TvFlujo.perfilActivo(this)
        val gusta = item != null && Almacen.contiene(this, pid, Almacen.ME_GUSTA, item.url)
        val noGusta = item != null && Almacen.contiene(this, pid, "nomegusta", item.url)
        btnMeGusta.activo(gusta); btnNoMeGusta.activo(noGusta)
        val canalUrl = r?.pista?.canalUrl.orEmpty()
        btnCanal.visibility = if (CuentaGoogle.idCanal(canalUrl) != null) View.VISIBLE else View.GONE
        btnCanal.cambiar(R.drawable.ic_nav_perfil, r?.pista?.canal?.ifBlank { null } ?: "Canal")
        fotoDelCanal(r)
        btnSuscribir.visibility = if (canalUrl.isNotBlank()) View.VISIBLE else View.GONE
        val sigue = canalUrl.isNotBlank() && sigueA(canalUrl)
        btnSuscribir.cambiar(R.drawable.ic_nav_seguidos, if (sigue) "Suscrito" else "Suscribirse")
        btnSuscribir.activo(sigue)
        val esLocal = r?.pista?.esLocal == true
        btnMeGusta.visibility = if (esLocal) View.GONE else View.VISIBLE
        btnNoMeGusta.visibility = if (esLocal) View.GONE else View.VISIBLE
        btnComentarios.visibility = if (r != null && !r.vivo && !esLocal) View.VISIBLE else View.GONE
        btnAjustes.visibility = if (r != null) View.VISIBLE else View.GONE
        if (::btnMusica.isInitialized) btnMusica.visibility = if (!esShorts && r != null && !r.vivo) View.VISIBLE else View.GONE
        actualizarBotones()
        pintarCuentas()
    }

    /**
     * Cuántos Me gusta y comentarios tiene, como en YouTube (SOP, 2026-12-07: «no muestra la cantidad de comentarios y likes
     * como yt»): en los Shorts, bajo su botón; en los videos, en el nombre del botón enfocado («Me gusta · 2,6 M»).
     */
    private fun pintarCuentas() {
        val r = resuelto
        val gustas = r?.meGusta ?: -1L
        val g = if (gustas > 0) TvInicio.compacto(gustas) else ""
        val p = comPagina?.takeIf { r != null && comVideo == r.pista.id }
        val c = if (p != null && !p.desactivados && p.total > 0) TvInicio.compacto(p.total.toLong()) else ""
        cuentaGusta?.text = g
        cuentaComentarios?.text = c
        btnMeGusta.cambiar(R.drawable.ic_social_like, if (g.isEmpty()) "Me gusta" else "Me gusta · $g")
        btnComentarios.cambiar(R.drawable.ic_social_comentario, if (c.isEmpty()) "Comentarios" else "Comentarios · $c")
    }

    // ---------------------------------------------------------------- el canal y Suscribirse

    /** El botón del canal: el reproductor se cierra y la interfaz abre la página del canal (Atrás vuelve a donde se estaba). */
    private fun irAlCanal() {
        val id = CuentaGoogle.idCanal(resuelto?.pista?.canalUrl.orEmpty()) ?: return
        VigiaTvNueva.alReproductor(clave, mapOf("canal" to "abierto"))
        TvActivity.canalPendiente = id
        finish()
    }

    /** Decodifica muestreando: una carátula local grande no debe morir por memoria en la TV (128 MB) y quedar negra. */
    private fun decodificarMuestreado(bytes: ByteArray, maxLado: Int): Bitmap? {
        val limites = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, limites)
        var muestra = 1
        while (maxOf(limites.outWidth, limites.outHeight) / (muestra * 2) >= maxLado) muestra *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = muestra
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }

    private fun foto(url: String, listo: (Bitmap) -> Unit, alFallar: (() -> Unit)? = null) {
        if (url.isBlank()) { alFallar?.invoke(); return }
        imagenes.get(url)?.let { listo(it); return }
        try {
            hilosImagenes.execute {
                val b = try {
                    Http.cliente.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { resp ->
                        if (!resp.isSuccessful) null else resp.body?.bytes()?.let { decodificarMuestreado(it, 720) }
                    }
                } catch (_: Throwable) { null }
                main.post {
                    if (!isDestroyed) {
                        if (b != null) { imagenes.put(url, b); listo(b) } else alFallar?.invoke()
                    }
                }
            }
        } catch (_: Throwable) { alFallar?.invoke() }
    }

    private fun fotoDelCanal(r: TvFlujo.Resuelto?) {
        val url = r?.avatar.orEmpty()
        if (url == fotoCanalDe) return
        fotoCanalDe = url
        btnCanal.foto(null)
        if (url.isNotBlank()) foto(url, { b -> if (fotoCanalDe == url) btnCanal.foto(b) })
    }

    private fun sigueA(url: String) = TvSeguidos.sigue(this, url)

    /**
     * Suscribirse: los Seguidos del perfil activo, la misma lista que el teléfono (TvSeguidos), así que el canal sale en sus
     * Seguidos y en el Inicio de SOP. Con la cuenta vinculada se copia a la cuenta, como allí.
     */
    private fun alternarSeguir() {
        val p = resuelto?.pista ?: return
        val url = p.canalUrl.ifBlank { return }
        val on = !sigueA(url)
        TvSeguidos.poner(this, url, on, p.canal, resuelto?.avatar ?: "")
        VigiaTvNueva.alReproductor(clave, mapOf("seguir" to if (on) "suscrito" else "dejó de seguir"))
        if (on && !rendimiento) Animaciones.salto(btnSuscribir)
        pintarAcciones()
    }

    // ---------------------------------------------------------------- comentarios (solo para leer)

    /** El panel de la derecha con los comentarios del video, como la hoja del teléfono; se leen con arriba y abajo. */
    private fun abrirComentarios() {
        val id = resuelto?.pista?.id ?: return
        // Los comentarios no son una hoja de opciones: van sobre el video a pantalla completa, como hasta ahora
        abrirHoja("Comentarios", btnComentarios, emptyList(), ancho = 560, encoge = false)
        if (comVideo == id && comPagina != null) { pintarComentarios(comPagina!!, desde = 0); return }
        nota("Cargando comentarios…")
        pedirComentarios(id)
    }

    /** La primera página de comentarios: se pide al empezar el video (para su cantidad) o al abrir el panel, una sola vez. */
    private fun pedirComentarios(id: String) {
        if (comVideo == id && (comPagina != null || comCargando)) return
        comVideo = id; comPagina = null; comMostrados = 0; todosLosComentarios.clear()
        val g = ++comGen
        comCargando = true
        Thread {
            val r: Any = try { TvFlujo.comentarios(id) } catch (e: Throwable) { e }
            main.post {
                if (g != comGen || isFinishing) return@post
                comCargando = false
                val abierto = hoja.visibility == View.VISIBLE && hojaDesde === btnComentarios
                if (abierto) hojaLista.removeAllViews()
                if (r is TvFlujo.PaginaComentarios) {
                    comPagina = r
                    todosLosComentarios.clear(); todosLosComentarios.addAll(r.items)
                    VigiaTvNueva.alReproductor(clave, mapOf("comentarios" to if (r.desactivados) "desactivados" else "${r.items.size}"))
                    pintarCuentas()
                    pintarComentarios(r, desde = 0)
                } else {
                    comVideo = ""
                    VigiaTvNueva.alReproductor(clave, mapOf("comentarios" to "no se pudieron cargar"))
                    if (abierto) nota(if (r is java.io.IOException) "No se pudieron cargar los comentarios. Revisa la conexión." else "No se pudieron cargar los comentarios.")
                }
            }
        }.start()
    }

    private fun nota(texto: String) {
        hojaLista.addView(TextView(this).apply { text = texto; setTextColor(cp.suave); textSize = 15f; setPadding(dp(12), dp(14), dp(12), dp(4)) })
    }

    /** Pinta los comentarios de [p]: todos si [desde] es 0 (se abre el panel), o solo los nuevos al llegar más. */
    private fun pintarComentarios(p: TvFlujo.PaginaComentarios, desde: Int) {
        if (hoja.visibility != View.VISIBLE || hojaDesde !== btnComentarios) return
        if (desde == 0) {
            hojaLista.removeAllViews()
            comMostrados = 0
            hojaTitulo.text = "Comentarios" + if (p.total > 0) " · " + TvInicio.compacto(p.total.toLong()) else ""
            when {
                p.desactivados -> { nota("Los comentarios están desactivados."); return }
                todosLosComentarios.isEmpty() -> { nota("Aún no hay comentarios."); return }
            }
        }
        val todos = todosLosComentarios
        for (i in desde until todos.size) {
            val fila = FilaComentario(this, todos[i], i, cp) { pos -> if (pos >= comMostrados - 4) masComentarios() }
            hojaLista.addView(fila, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
            todos[i].avatar?.let { u -> foto(u, { b -> fila.foto(b) }) }
        }
        comMostrados = todos.size
        if (desde == 0) { hojaScroll.scrollTo(0, 0); hojaLista.getChildAt(0)?.requestFocus() }
    }

    /** Los comentarios ya traídos del video, en orden (la primera página y las que se suman al bajar). */
    private val todosLosComentarios = ArrayList<TvFlujo.Comentario>()

    private fun masComentarios() {
        val p = comPagina ?: return
        if (comCargando || !p.hayMas) return
        comCargando = true
        val g = comGen
        Thread {
            val r = try { TvFlujo.masComentarios(p) } catch (_: Throwable) { null }
            main.post {
                if (g != comGen || isFinishing) return@post
                comCargando = false
                if (r == null) { comPagina = TvFlujo.PaginaComentarios(emptyList(), p.total, false, null, null); return@post }
                comPagina = r
                val antes = todosLosComentarios.size
                todosLosComentarios.addAll(r.items)
                if (comMostrados == antes) pintarComentarios(r, desde = antes)
            }
        }.start()
    }

    // ---------------------------------------------------------------- saltar patrocinios (como en el teléfono)

    /**
     * Los tramos que se saltan (patrocinio, autopromoción, intro, final…): las mismas ocho categorías que el teléfono, de la
     * misma base pública. En el teléfono la lógica vive en su pantalla (MainActivity), no en el servicio, así que aquí va aparte.
     */
    private fun pedirPatrocinios(id: String, g: Int) {
        Thread {
            val l = try {
                val cat = "%5B%22sponsor%22%2C%22selfpromo%22%2C%22interaction%22%2C%22intro%22%2C%22outro%22%2C%22preview%22%2C%22music_offtopic%22%2C%22filler%22%5D"
                Http.cliente.newCall(okhttp3.Request.Builder().url("https://sponsor.ajay.app/api/skipSegments?videoID=$id&categories=$cat").build()).execute().use { resp ->
                    if (!resp.isSuccessful) emptyList() else {
                        val a = JSONArray(resp.body?.string() ?: "[]")
                        (0 until a.length()).mapNotNull { i ->
                            val o = a.optJSONObject(i) ?: return@mapNotNull null
                            val s = o.optJSONArray("segment") ?: return@mapNotNull null
                            val ini = (s.optDouble(0) * 1000).toLong(); val fin = (s.optDouble(1) * 1000).toLong()
                            if (fin > ini) longArrayOf(ini, fin) to o.optString("category") else null
                        }
                    }
                }
            } catch (_: Throwable) { emptyList() }
            main.post {
                if (g != gen || isFinishing || l.isEmpty()) return@post
                patrocinios = l.map { it.first }
                categorias = l.map { it.second }
                linea.tramos = patrocinios
                VigiaTvNueva.alReproductor(clave, mapOf("tramos" to l.size))
                main.removeCallbacks(saltoPatrocinio); main.post(saltoPatrocinio)
            }
        }.start()
    }

    private val saltoPatrocinio = object : Runnable {
        override fun run() {
            val c = ctl ?: return
            // E-038 v2: los tramos llegaron con el video aún cargando y el punto de partida cae en uno: se salta ya, durante la
            // misma carga (no es un corte: aún no sonaba)
            if (!sonando && !preguntarTramos && c.playWhenReady && c.mediaItemCount > 0 && resuelto?.vivo != true) {
                val p = c.currentPosition
                val k = patrocinios.indexOfFirst { p >= it[0] - 1000 && p < it[1] - 500 }
                if (k >= 0) {
                    saltos++
                    VigiaTvNueva.alReproductor(clave, mapOf("saltos" to saltos, "tramo al empezar" to "saltado mientras cargaba, hasta ${tiempo(patrocinios[k][1])}"))
                    c.seekTo(patrocinios[k][1])
                }
            }
            if (sonando && c.playWhenReady) {
                val p = c.currentPosition
                val k = patrocinios.indexOfFirst { p >= it[0] && p < it[1] - 500 }
                if (k >= 0 && !preguntarTramos) {
                    apuntarSaltoTramo(c, patrocinios[k][1])
                    c.seekTo(patrocinios[k][1])
                    saltos++
                    VigiaTvNueva.alReproductor(clave, mapOf("saltos" to saltos))
                } else if (k >= 0 && preguntados.add(k)) ofrecer(k)
                // El botón se va a los 5 s, o antes si el tramo ya pasó (o se salió de él)
                if (tramoOfrecido >= 0 && (k != tramoOfrecido || SystemClock.uptimeMillis() > ofrecidoHasta)) ocultarPildora()
            }
            main.postDelayed(this, 500)
        }
    }

    /** «Preguntar antes»: sale «Omitir patrocinio» (o intro, final…) durante 5 s; OK lo salta, y si no, el tramo suena. */
    private fun ofrecer(k: Int) {
        tramoOfrecido = k
        ofrecidoHasta = SystemClock.uptimeMillis() + 5000
        pildora.text = "Omitir " + nombreTramo(categorias.getOrNull(k)) + "  ·  OK"
        pildora.visibility = View.VISIBLE
        pildora.bringToFront()
        VigiaTvNueva.alReproductor(clave, mapOf("tramo ofrecido" to nombreTramo(categorias.getOrNull(k))))
    }

    private fun omitirOfrecido() {
        val t = patrocinios.getOrNull(tramoOfrecido)
        ocultarPildora()
        val c = ctl ?: return
        if (t == null) return
        apuntarSaltoTramo(c, t[1])
        c.seekTo(t[1])
        saltos++
        VigiaTvNueva.alReproductor(clave, mapOf("saltos" to saltos))
    }

    private fun ocultarPildora() {
        tramoOfrecido = -1
        if (::pildora.isInitialized) pildora.visibility = View.GONE
    }

    private fun nombreTramo(cat: String?): String = when (cat) {
        "sponsor" -> "patrocinio"; "selfpromo" -> "autopromoción"; "interaction" -> "recordatorio"; "intro" -> "intro"
        "outro" -> "final"; "preview" -> "avance"; "music_offtopic" -> "parte sin música"; "filler" -> "relleno"; else -> "tramo"
    }

    // ---------------------------------------------------------------- «A continuación» (T4)

    /** Lo que sigue: primero la cola (índice en la cola) y después los relacionados (índice -1), sin Shorts ni repetidos. */
    private fun siguientes(): List<Pair<Int, TvFlujo.Pista>> {
        if (esShorts) return emptyList()
        val enCola = cola.drop(idx + 1).take(MAX_DE_COLA).mapIndexed { i, p -> (idx + 1 + i) to p }
        val ya = cola.map { it.id }.toHashSet()
        val rel = resuelto?.relacionados.orEmpty().filter { !it.esShort && ya.add(it.id) }.take(MAX_RELACIONADOS).map { -1 to it }
        return enCola + rel
    }

    /** Una fila de «A continuación». [origen] va al vigía con lo que se elija de ella («relacionado», «del canal», «mix», «otro canal»). */
    private class Fila(
        val titulo: String,
        val items: List<Pair<Int, TvFlujo.Pista>>,
        val origen: String,
        val rango: Int,
        val paginaCanal: TvFlujo.PaginaCanal? = null,
        val paginaLista: TvFlujo.PaginaLista? = null,
        val colaLocal: MutableList<Pair<Int, TvFlujo.Pista>> = ArrayList()
    )

    private class VistaFila(
        val tarjetas: LinearLayout,
        val hs: HorizontalScrollView,
        val rango: Int,
        val origen: String,
        val ids: HashSet<String>,
        val items: MutableList<TvFlujo.Pista>,
        var pidiendo: Boolean = false,
        var agotada: Boolean = false,
        var paginaCanal: TvFlujo.PaginaCanal? = null,
        var paginaLista: TvFlujo.PaginaLista? = null,
        val colaLocal: MutableList<Pair<Int, TvFlujo.Pista>> = ArrayList(),
        var intentosRel: Int = 0
    )

    private class TarjetaTag(val iv: ImageView, val id: String, var cargada: Boolean, val imagen: String = "")

    /**
     * Las filas, de arriba abajo: «A continuación» (la cola y los primeros relacionados), «Más de <canal>», «Mix · <título>»,
     * «Más sugeridos» (o «Más en la cola») y, al final, «Más de <otro canal>». Cada fila crece al acercarse el foco a su final.
     */
    private fun filasFranja(): List<Fila> {
        val l = siguientes()
        if (l.isEmpty()) return emptyList()
        val r = resuelto
        val ya = HashSet<String>()
        if (r != null) ya += r.pista.id
        for ((_, p) in l) ya += p.id

        val out = arrayListOf(Fila("", l.take(POR_FILA), "relacionado", RANGO_PRIMERA))
        if (r != null) {
            filaDelCanal(r, ya)?.let { f -> out += f; f.items.forEach { ya += it.second.id } }
            filaMix(r, ya)?.let { f -> out += f; f.items.forEach { ya += it.second.id } }
        }
        val resto = l.drop(POR_FILA)
        if (resto.isNotEmpty()) {
            val inicial = resto.take(TANDA_FILA)
            val sobra = resto.drop(TANDA_FILA).toMutableList()
            val tit = if (inicial.all { it.first >= 0 }) "Más en la cola" else "Más sugeridos"
            out += Fila(tit, inicial, "relacionado", RANGO_SUGERIDOS, colaLocal = sobra)
        }
        if (r != null) filaOtroCanal(r, l, ya)?.let { out += it }
        return out
    }

    private fun filaDeTanda(titulo: String, lista: List<TvFlujo.Pista>?, ya: MutableSet<String>, origen: String, rango: Int,
                            paginaCanal: TvFlujo.PaginaCanal? = null, paginaLista: TvFlujo.PaginaLista? = null): Fila? {
        val filtrados = lista.orEmpty().filter { !it.esShort && ya.add(it.id) }.map { -1 to it }
        if (filtrados.isEmpty()) return null
        val inicial = filtrados.take(TANDA_FILA)
        val sobra = filtrados.drop(TANDA_FILA).toMutableList()
        return Fila(titulo, inicial, origen, rango, paginaCanal, paginaLista, sobra)
    }

    private fun filaDelCanal(r: TvFlujo.Resuelto, ya: MutableSet<String>): Fila? {
        val titulo = if (r.pista.canal.isNotBlank()) "Más de ${r.pista.canal}" else "Más del canal"
        val t = delCanal[r.pista.canalUrl] ?: return null
        return filaDeTanda(titulo, t.items, ya, "del canal", RANGO_DEL_CANAL, paginaCanal = t.siguiente)
    }

    private fun filaMix(r: TvFlujo.Resuelto, ya: MutableSet<String>): Fila? {
        val titulo = if (r.pista.titulo.isNotBlank()) "Mix · ${r.pista.titulo}" else "Mix"
        val t = mixes[r.pista.id] ?: return null
        return filaDeTanda(titulo, t.items, ya, "mix", RANGO_MIX, paginaLista = t.siguiente)
    }

    private fun filaOtroCanal(r: TvFlujo.Resuelto, l: List<Pair<Int, TvFlujo.Pista>>, ya: MutableSet<String>): Fila? {
        val otro = otroCanal(r, l) ?: return null
        val titulo = if (otro.canal.isNotBlank()) "Más de ${otro.canal}" else "Más de otro canal"
        val t = delCanal[otro.canalUrl] ?: return null
        return filaDeTanda(titulo, t.items, ya, "otro canal", RANGO_OTRO_CANAL, paginaCanal = t.siguiente)
    }

    /** La primera tarjeta de «A continuación» cuyo canal no sea el del video (y tenga URL para pedirlo). */
    private fun otroCanal(r: TvFlujo.Resuelto, l: List<Pair<Int, TvFlujo.Pista>>): TvFlujo.Pista? =
        l.firstOrNull { esOtroCanal(r.pista, it.second) }?.second

    private fun esOtroCanal(actual: TvFlujo.Pista, candidato: TvFlujo.Pista): Boolean {
        if (candidato.canalUrl.isBlank()) return false
        val idA = CuentaGoogle.idCanal(actual.canalUrl)
        val idB = CuentaGoogle.idCanal(candidato.canalUrl)
        if (idA != null && idB != null) return idA != idB
        if (actual.canalUrl.isNotBlank() && actual.canalUrl.trimEnd('/') == candidato.canalUrl.trimEnd('/')) return false
        if (actual.canal.isNotBlank() && actual.canal.equals(candidato.canal, ignoreCase = true)) return false
        return true
    }

    private fun idsEnFranja(r: TvFlujo.Resuelto, l: List<Pair<Int, TvFlujo.Pista>>): HashSet<String> {
        val ya = HashSet<String>()
        ya += r.pista.id
        for ((_, p) in l) ya += p.id
        for (n in 0 until filas.childCount) vistaDe(n)?.ids?.let { ya += it }
        return ya
    }

    private fun claveFranja(): String {
        val r = resuelto
        val l = siguientes()
        val otroUrl = if (r != null) otroCanal(r, l)?.canalUrl.orEmpty() else ""
        return "${r?.pista?.id}|$idx|${cola.size}|${r?.relacionados?.size}|${delCanal[r?.pista?.canalUrl.orEmpty()]?.items?.size ?: 0}|${mixes[r?.pista?.id.orEmpty()]?.items?.size ?: 0}|${delCanal[otroUrl]?.items?.size ?: 0}"
    }

    private fun abrirFranja() {
        val l = siguientes()
        val fs = filasFranja()
        if (fs.isEmpty()) return
        resuelto?.let { pedirFilas(it, l) }
        val nueva = claveFranja()
        if (nueva != franjaClave) {
            franjaClave = nueva
            filas.removeAllViews()
            fs.forEachIndexed { n, f -> filas.addView(vistaFila(f, primera = n == 0)) }
        }
        ajustarAltoFranja()
        if (!franjaAbierta) antesDeFranja = currentFocus
        franjaAbierta = true
        // La franja ocupa el sitio de los botones: así queda ligera, sobre el video, con la línea de tiempo encima
        zonaBotones.visibility = View.GONE
        scrollFranja.visibility = View.VISIBLE
        flechaFranja.rotation = 180f
        scrollFranja.scrollTo(0, 0)
        tarjetasDe(0)?.getChildAt(0)?.requestFocus()
        subsSobreControles()
    }

    /** La primera fila va bajo el rótulo «A continuación»; las demás llevan su nombre encima. */
    private fun vistaFila(f: Fila, primera: Boolean): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        if (!primera) col.addView(TextView(this).apply {
            text = f.titulo; setTextColor(0xE6FFFFFF.toInt()); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(0, dp(8), 0, dp(4)) }
        val fila = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        val ids = f.items.mapTo(HashSet()) { it.second.id }
        resuelto?.pista?.id?.takeIf { it.isNotBlank() }?.let { ids += it }
        val items = f.items.mapTo(ArrayList()) { it.second }
        val vf = VistaFila(fila, hs, f.rango, f.origen, ids, items, paginaCanal = f.paginaCanal, paginaLista = f.paginaLista, colaLocal = f.colaLocal)
        f.items.forEachIndexed { idxCard, (i, p) ->
            fila.addView(tarjeta(i, p, if (i >= 0) "de la cola" else f.origen, vf, cargarImg = idxCard <= VENTANA_IMAGENES),
                LinearLayout.LayoutParams(dp(196), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(14) })
        }
        hs.addView(fila)
        col.addView(hs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.tag = vf
        return col
    }

    private fun vistaDe(n: Int): VistaFila? = filas.getChildAt(n)?.tag as? VistaFila
    private fun tarjetasDe(n: Int): LinearLayout? = vistaDe(n)?.tarjetas

    /** Con una sola fila, lo que mida; con más, un alto fijo en el que asoma la siguiente. */
    private fun ajustarAltoFranja() {
        val lp = scrollFranja.layoutParams ?: return
        val alto = if (filas.childCount > 1) dp(ALTO_FILAS_DP) else ViewGroup.LayoutParams.WRAP_CONTENT
        if (lp.height != alto) { lp.height = alto; scrollFranja.layoutParams = lp }
    }

    /** La fila donde está el foco, o -1. */
    private fun filaEnfocada(): Int {
        val f = currentFocus ?: return -1
        for (n in 0 until filas.childCount) if (esDe(f, filas.getChildAt(n) as ViewGroup)) return n
        return -1
    }

    /** Pasa a la fila [n], a la tarjeta que quede más cerca en la pantalla, y deja esa fila arriba. */
    private fun enfocarFila(n: Int) {
        val fila = tarjetasDe(n) ?: return
        if (fila.childCount == 0) return
        val p = IntArray(2)
        val x = currentFocus?.let { it.getLocationOnScreen(p); p[0] + it.width / 2 } ?: 0
        var mejor = fila.getChildAt(0)
        var dist = Int.MAX_VALUE
        for (c in 0 until fila.childCount) {
            val v = fila.getChildAt(c)
            v.getLocationOnScreen(p)
            val d = kotlin.math.abs(p[0] + v.width / 2 - x)
            if (d < dist) { dist = d; mejor = v }
        }
        mejor.requestFocus()
        // La última fila también sube hasta arriba: debajo queda el hueco que haga falta, sin la fila de encima a medias
        val ultima = filas.getChildAt(filas.childCount - 1)
        val hueco = maxOf(0, scrollFranja.height - ultima.height)
        if (filas.paddingBottom != hueco) filas.setPadding(0, 0, 0, hueco)
        val arriba = filas.getChildAt(n).top
        scrollFranja.post { scrollFranja.smoothScrollTo(0, arriba) }
    }

    /** Las filas extras («Más de <canal>», «Mix · …», «Más de <otro canal>»), una vez al abrir el panel. */
    private fun pedirFilas(r: TvFlujo.Resuelto, l: List<Pair<Int, TvFlujo.Pista>>) {
        if (esShorts || r.pista.esLocal) return   // una canción local no tiene canal ni mix que pedir a la fuente
        if (r.pista.canalUrl.isNotBlank()) pedirCanal(r.pista.canalUrl)
        pedirMix(r.pista.id)
        otroCanal(r, l)?.canalUrl?.takeIf { it.isNotBlank() }?.let { pedirCanal(it) }
    }

    /** Lo último de un canal, una vez por canal: llega mientras se mira y entra en su sitio. */
    private fun pedirCanal(canal: String) {
        if (esShorts || canal.isBlank() || delCanal.containsKey(canal) || !pidiendoCanales.add(canal)) return
        Thread {
            val t = try {
                val r = TvFlujo.videosDelCanalPaginado(canal)
                TvFlujo.TandaCanal(r.items.filter { !it.esShort }.distinctBy { it.id }, r.siguiente)
            } catch (_: Throwable) { TvFlujo.TandaCanal(emptyList(), null) }
            main.post {
                pidiendoCanales.remove(canal)
                if (isFinishing || isDestroyed) return@post
                if (delCanal.size > 10) delCanal.clear()
                delCanal[canal] = t
                alLlegarCanal(canal)
            }
        }.start()
    }

    /** La radio («Mix · <título>») del video, una vez por video: llega en segundo plano y entra debajo de «Más de <canal>». */
    private fun pedirMix(id: String) {
        if (esShorts || id.isBlank() || mixes.containsKey(id) || !pidiendoMixes.add(id)) return
        Thread {
            val t = try {
                val r = TvFlujo.listaPaginada("RD$id", id)
                if (r == null) TvFlujo.TandaLista(emptyList(), null)
                else TvFlujo.TandaLista(r.items.filter { !it.esShort && it.id != id }.distinctBy { it.id }, r.siguiente)
            } catch (_: Throwable) { TvFlujo.TandaLista(emptyList(), null) }
            main.post {
                pidiendoMixes.remove(id)
                if (isFinishing || isDestroyed) return@post
                if (mixes.size > 10) mixes.clear()
                mixes[id] = t
                if (!franjaAbierta) return@post
                val r = resuelto ?: return@post
                if (r.pista.id == id) sumarFila(filaMix(r, idsEnFranja(r, siguientes())))
            }
        }.start()
    }

    /** Pieza F: libera miniaturas lejos del foco para cuidar los 128 MB y recarga las cercanas sin mover foco. */
    private fun actualizarImagenesFila(vf: VistaFila, pos: Int) {
        for (i in 0 until vf.tarjetas.childCount) {
            val tag = vf.tarjetas.getChildAt(i)?.tag as? TarjetaTag ?: continue
            val cerca = kotlin.math.abs(i - pos) <= VENTANA_IMAGENES
            if (cerca && !tag.cargada) {
                tag.cargada = true
                ponerImagen(tag.iv, tag.id, tag.imagen)
            } else if (!cerca && tag.cargada) {
                tag.cargada = false
                tag.iv.tag = null
                tag.iv.setImageDrawable(null)
            }
        }
    }

    private fun alEnfocarTarjeta(vf: VistaFila, pos: Int) {
        if (pos < 0) return
        actualizarImagenesFila(vf, pos)
        crecerFilaSiHaceFalta(vf, pos)
    }

    /** Pieza F: al acercarse al final de una fila, trae la siguiente tanda sin repetir ids ya presentes en esa fila. */
    private fun crecerFilaSiHaceFalta(vf: VistaFila, pos: Int) {
        if (!franjaAbierta || vf.pidiendo || vf.agotada) return
        if (pos < vf.tarjetas.childCount - 5) return
        if (vf.colaLocal.isNotEmpty()) {
            val nuevos = ArrayList<Pair<Int, TvFlujo.Pista>>(TANDA_FILA)
            while (vf.colaLocal.isNotEmpty() && nuevos.size < TANDA_FILA) {
                val par = vf.colaLocal.removeAt(0)
                if (!par.second.esShort && vf.ids.add(par.second.id)) nuevos += par
            }
            if (nuevos.isNotEmpty()) { agregarTarjetasAFila(vf, nuevos, pos); return }
        }
        val pagCanal = vf.paginaCanal
        val pagLista = vf.paginaLista
        val esRel = vf.rango == RANGO_PRIMERA || vf.rango == RANGO_SUGERIDOS
        if (pagCanal == null && pagLista == null && !esRel) { vf.agotada = true; return }
        val actualId = resuelto?.pista?.id.orEmpty()
        val seedId = if (esRel) vf.items.getOrNull(vf.items.size - 1 - vf.intentosRel)?.id.orEmpty() else ""
        if (esRel && seedId.isBlank()) { vf.agotada = true; return }
        if (esRel) vf.intentosRel++
        vf.pidiendo = true
        val g = gen
        Thread {
            var nuevos: List<TvFlujo.Pista> = emptyList()
            var sigCanal: TvFlujo.PaginaCanal? = pagCanal
            var sigLista: TvFlujo.PaginaLista? = pagLista
            var sinMas = false
            try {
                when {
                    pagCanal != null -> {
                        var cur: TvFlujo.PaginaCanal? = pagCanal
                        var intentos = 0
                        while (cur != null && nuevos.isEmpty() && intentos++ < 2) {
                            val t = TvFlujo.masVideosDelCanal(cur)
                            cur = t.siguiente
                            nuevos = t.items.filter { !it.esShort }
                        }
                        sigCanal = cur
                        if (cur == null && nuevos.isEmpty()) sinMas = true
                    }
                    pagLista != null -> {
                        var cur: TvFlujo.PaginaLista? = pagLista
                        var intentos = 0
                        while (cur != null && nuevos.isEmpty() && intentos++ < 2) {
                            val t = TvFlujo.masDeLista(cur)
                            cur = t.siguiente
                            nuevos = t.items.filter { !it.esShort && it.id != actualId }
                        }
                        sigLista = cur
                        if (cur == null && nuevos.isEmpty()) sinMas = true
                    }
                    else -> {
                        nuevos = TvFlujo.relacionadosDe(seedId)
                    }
                }
            } catch (_: Throwable) { }
            main.post {
                vf.pidiendo = false
                if (isFinishing || isDestroyed || g != gen || vf.tarjetas.parent == null) return@post
                vf.paginaCanal = sigCanal
                vf.paginaLista = sigLista
                val filtrados = nuevos.filter { !it.esShort && it.id != actualId && vf.ids.add(it.id) }
                if (filtrados.isNotEmpty()) {
                    vf.intentosRel = 0
                    val primeraTanda = filtrados.take(TANDA_FILA).map { -1 to it }
                    for (p in filtrados.drop(TANDA_FILA)) vf.colaLocal += (-1 to p)
                    val posFoco = currentFocus?.let { vf.tarjetas.indexOfChild(it) } ?: pos
                    agregarTarjetasAFila(vf, primeraTanda, posFoco)
                } else {
                    if (sinMas || (esRel && vf.intentosRel >= 4)) vf.agotada = true
                }
            }
        }.start()
    }

    private fun agregarTarjetasAFila(vf: VistaFila, nuevos: List<Pair<Int, TvFlujo.Pista>>, posFoco: Int) {
        val inicio = vf.tarjetas.childCount
        nuevos.forEachIndexed { off, (i, p) ->
            vf.items += p
            val cerca = kotlin.math.abs((inicio + off) - posFoco) <= VENTANA_IMAGENES
            vf.tarjetas.addView(
                tarjeta(i, p, if (i >= 0) "de la cola" else vf.origen, vf, cargarImg = cerca),
                LinearLayout.LayoutParams(dp(196), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(14) }
            )
        }
    }

    private fun alLlegarCanal(canal: String) {
        if (!franjaAbierta) return
        val r = resuelto ?: return
        val l = siguientes()
        if (r.pista.canalUrl == canal) sumarFila(filaDelCanal(r, idsEnFranja(r, l)))
        if (otroCanal(r, l)?.canalUrl == canal) sumarFila(filaOtroCanal(r, l, idsEnFranja(r, l)))
    }

    /**
     * Una fila nueva llegó con «A continuación» abierta. Si el foco está por encima de su sitio, entra ahí (lo de abajo baja
     * sin mover lo que se mira); si ya se bajó hasta allí o más allá, al final, para no correr las filas bajo el foco.
     */
    private fun sumarFila(f: Fila?) {
        if (f == null || filas.childCount == 0) return
        if ((0 until filas.childCount).any { vistaDe(it)?.rango == f.rango }) return
        var sitio = filas.childCount
        for (n in 0 until filas.childCount) {
            val rg = vistaDe(n)?.rango ?: continue
            if (rg > f.rango) { sitio = n; break }
        }
        val donde = if (filaEnfocada() < sitio) sitio else filas.childCount
        filas.addView(vistaFila(f, primera = false), donde)
        franjaClave = claveFranja()
        ajustarAltoFranja()
        scrollFranja.post { subsSobreControles() }
    }

    private fun cerrarFranja(enfocar: Boolean) {
        if (!franjaAbierta) return
        franjaAbierta = false
        scrollFranja.visibility = View.GONE
        zonaBotones.visibility = View.VISIBLE
        flechaFranja.rotation = 0f
        if (enfocar) (antesDeFranja?.takeIf { it.visibility == View.VISIBLE && it is BotonRedondo } ?: btnPlay).requestFocus()
        subsSobreControles()
    }

    private fun elegirSiguiente(i: Int, p: TvFlujo.Pista, origen: String) {
        val destino = if (i >= 0 && cola.getOrNull(i)?.id == p.id) i else {
            // Un relacionado entra justo después de lo que suena: Anterior vuelve aquí y la cola sigue igual detrás
            cola = cola.toMutableList().apply { add(idx + 1, p) }
            idx + 1
        }
        ocultarControles()
        cargar(destino)
        VigiaTvNueva.alReproductor(clave, mapOf("siguiente" to "$origen, " + p.titulo))
    }

    private fun tarjeta(i: Int, p0: TvFlujo.Pista, origen: String, vf: VistaFila, cargarImg: Boolean = true): View {
        val p = TvFlujo.completarEnCache(p0)
        if (p.titulo.isBlank() && !p.esLocal) resolverMetadatosCola()
        val d = resources.displayMetrics.density
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true; isFocusableInTouchMode = true; isClickable = true
            setPadding(dp(6), dp(6), dp(6), dp(8))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(0x33FFFFFF); cornerRadius = 14 * d; setStroke((3 * d).toInt(), acento) })
                addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 14 * d })
            }
            setOnFocusChangeListener { v, f ->
                if (f) {
                    programarOcultar()
                    val pos = vf.tarjetas.indexOfChild(v)
                    if (pos >= 0) alEnfocarTarjeta(vf, pos)
                }
            }
            setOnClickListener { elegirSiguiente(i, p, origen) }
        }
        val marco = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor((0xFF shl 24) or Edicion.VELO_RGB); cornerRadius = 10 * d }
            clipToOutline = true
        }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        marco.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (p.duracionSeg > 0) marco.addView(TextView(this).apply {
            text = tiempo(p.duracionSeg * 1000); setTextColor(Color.WHITE); textSize = 12f
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = 4 * d }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(5), dp(5)) })
        t.addView(marco, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(103)))
        t.addView(TextView(this).apply {
            text = tituloCola(p); setTextColor(Color.WHITE); textSize = 13f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        t.addView(TextView(this).apply {
            val quien = p.artistaYAlbum
            text = if (i >= 0) listOf("En la cola", quien).filter { it.isNotBlank() }.joinToString(" · ") else quien
            setTextColor(0xB3FFFFFF.toInt()); textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        t.tag = TarjetaTag(img, p.id, cargada = cargarImg, imagen = p.miniatura ?: "")
        if (cargarImg) ponerImagen(img, p.id, p.miniatura ?: "")
        return t
    }

    /** Miniatura chica (320 × 180) de cada tarjeta, con su propia caché pequeña: la franja no toca la caché del teléfono. */
    private fun ponerImagen(iv: ImageView, id: String, imagen: String = "") {
        val url = imagen.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: if (Regex("^[A-Za-z0-9_-]{11}$").matches(id)) "https://i.ytimg.com/vi/$id/mqdefault.jpg" else ""
        if (url.isBlank()) { iv.setImageDrawable(null); iv.tag = null; return }
        iv.tag = url
        imagenes.get(url)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        try {
            hilosImagenes.execute {
                val b = try {
                    Http.cliente.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                        if (!r.isSuccessful) null else r.body?.bytes()?.let { decodificarMuestreado(it, 480) }
                    }
                } catch (_: Throwable) { null }
                main.post {
                    if (!isDestroyed && iv.tag == url) {
                        if (b != null) { imagenes.put(url, b); iv.setImageBitmap(b) }
                        else if (iv.drawable == null) {
                            // Un reintento corto: la primera pedida puede chocar con el arranque del audio local.
                            iv.tag = "$url#reintento"
                            main.postDelayed({ if (!isDestroyed && iv.tag == "$url#reintento") ponerImagen(iv, id, imagen) }, 800L)
                        }
                    }
                }
            }
        } catch (_: Throwable) { }
    }

    // ---------------------------------------------------------------- el panel de los menús

    /** Una fila del panel: con [accion] se elige; sin ella es una nota (o, con [seccion], un rótulo). */
    private class Opcion(val texto: String, val marcada: Boolean = false, val seccion: Boolean = false, val icono: Int? = null,
                         val valor: String? = null, val accion: (() -> Unit)? = null)

    /**
     * Ajustes (SOP, 2026-12-07: «tantos iconos saturan la pantalla»): Calidad, Subtítulos, Velocidad y Audio en un solo
     * botón, como el panel de opciones del teléfono: cada fila con su icono y lo que está puesto ahora; OK abre su menú, y Atrás
     * en ese menú vuelve aquí. Solo salen las que el video tiene (sin subtítulos, sin Subtítulos; en un directo, sin Velocidad).
     */
    private fun menuAjustes(enfocar: String? = null) {
        val r = resuelto
        val opciones = ArrayList<Opcion>()
        if (r != null && !r.pista.esLocal && (calidades().isNotEmpty() || r.formatos.isNotEmpty()))
            opciones += Opcion("Calidad", icono = R.drawable.ic_op_calidad, valor = valorCalidad()) { menuCalidad() }
        if (r?.subtitulos?.isNotEmpty() == true)
            opciones += Opcion("Subtítulos", icono = R.drawable.ic_op_cc, valor = subActual?.etiqueta ?: "Desactivados") { menuSubtitulos() }
        if (r?.vivo != true)
            opciones += Opcion("Velocidad", icono = R.drawable.ic_op_velocidad, valor = nombreVelocidad(velocidad)) { menuVelocidad() }
        val gr = gruposAudio()
        if (gr.size >= 2) {
            val nombres = nombresAudio(gr)
            val i = gr.indexOfFirst { g -> if (audioManual != null) g.getTrackFormat(0).id == audioManual else g.isSelected }
            opciones += Opcion("Audio", icono = R.drawable.ic_op_audio, valor = nombres.getOrNull(i)) { menuAudio() }
        }
        // B9 (ambas ediciones): ecualizador en vivo sin salirse de la reproducción
        opciones += Opcion(
            "Ecualizador",
            icono = R.drawable.ic_op_ecualizador,
            valor = if (Ecualizador.encendido) (Ecualizador.preset ?: "Personalizado") else "Apagado"
        ) { menuEcualizador() }
        opciones += Opcion(TEMPORIZADOR_FILA, icono = R.drawable.ic_op_luna, valor = textoDormir()) { menuDormir() }
        if (r != null && !r.vivo && !r.pista.esLocal && MomentosGuardados.disponible(this)) {
            val posMs = (ctl?.currentPosition ?: 0L).coerceAtLeast(0L)
            opciones += Opcion("Guardar momento", icono = R.drawable.ic_op_fijar, valor = tiempo(posMs)) { guardarMomentoActual(posMs) }
        }
        if (opciones.isEmpty()) opciones += Opcion("Este video no tiene ajustes.")
        abrirHoja("Ajustes", btnAjustes, opciones, ancho = 320, focoEn = enfocar)
    }

    /** B9 (ambas ediciones): ajusta el ecualizador de la TV en vivo sin salir del video ni detener la reproducción. */
    private fun menuEcualizador() {
        val pe = TvFlujo.prefsPerfil(this, "ecualizador")
        val opciones = ArrayList<Opcion>()
        opciones += Opcion(if (Ecualizador.encendido) "Apagar ecualizador" else "Encender ecualizador", Ecualizador.encendido, icono = R.drawable.ic_op_ecualizador) {
            Ecualizador.encender(!Ecualizador.encendido, pe)
            menuEcualizador()
        }
        for (nombre in Ecualizador.PRESETS.keys) {
            val activo = Ecualizador.encendido && Ecualizador.preset == nombre
            opciones += Opcion(nombre, activo) {
                if (!Ecualizador.encendido) Ecualizador.encender(true, pe)
                Ecualizador.usarPreset(nombre, pe)
                menuEcualizador()
            }
        }
        abrirHoja("Ecualizador", btnAjustes, opciones, ancho = 300, volver = { menuAjustes("Ecualizador") })
    }

    private fun guardarMomentoActual(capturadoMs: Long = -1L) {
        if (!MomentosGuardados.disponible(this)) return
        val p = resuelto?.pista ?: cola.getOrNull(idx) ?: return
        if (p.id.isBlank() || p.esLocal || resuelto?.vivo == true) return
        val posMs = if (capturadoMs >= 0L) capturadoMs else (ctl?.currentPosition ?: 0L).coerceAtLeast(0L)
        if (ctl?.playWhenReady == true) ctl?.pause()
        cerrarHoja(volver = false)
        val mini = p.miniatura?.takeIf { it.isNotBlank() } ?: if (p.urlLocal.isNullOrBlank() && !p.id.startsWith("http")) "https://i.ytimg.com/vi/${p.id}/mqdefault.jpg" else ""
        MomentosGuardados.mostrarDialogoGuardar(
            act = this,
            id = p.id,
            titulo = p.titulo.ifBlank { tvTitulo.text?.toString().orEmpty() },
            canal = p.canal.ifBlank { tvCanal.text?.toString().orEmpty() },
            miniatura = mini,
            segundoMs = posMs,
            esShort = esShorts || p.esShort,
            esMusica = esMusicaActual()
        ) { momento ->
            VigiaTvNueva.alReproductor(clave, mapOf("momento" to "${momento.etiqueta} (${tiempo(momento.segundoMs)})"))
            val aviso = "Momento guardado: ${momento.etiqueta} · ${tiempo(momento.segundoMs)}"
            if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) {
                android.widget.Toast.makeText(this, aviso, android.widget.Toast.LENGTH_SHORT).show()
            } else if (::pildora.isInitialized) {
                pildora.text = aviso
                pildora.visibility = View.VISIBLE
                pildora.bringToFront()
                main.postDelayed({
                    if (!soltado && !isFinishing && tramoOfrecido < 0 && ::pildora.isInitialized && pildora.text == aviso) {
                        pildora.visibility = View.GONE
                    }
                }, 2800L)
            }
        }
    }

    /** Lo que suena ahora en Calidad: la fila fijada, la calidad del perfil o la Automática con su altura. */
    private fun valorCalidad(): String {
        if (esLocalActual()) return "Red local"
        hlsFijada?.let { return TvFlujo.nombreHls(it) }
        formatoFijado?.let { itag -> resuelto?.formatos?.firstOrNull { it.itag == itag }?.let { return TvFlujo.nombreFormato(it) } }
        fijada?.let { return "${it}p" }
        val ahora = ctl?.videoSize?.takeIf { it.height > 0 }?.let { if (it.width > 0) minOf(it.width, it.height) else it.height }
        return "Automática" + (ahora?.let { " (${it}p)" } ?: "")
    }

    /**
     * [encoge]: una hoja de opciones (Ajustes y sus menús, y las que vengan, como «Modo de vista») encoge el video al hueco que
     * deja; la de Comentarios no, y va sobre el video a pantalla completa.
     */
    private fun abrirHoja(titulo: String, desde: View, opciones: List<Opcion>, ancho: Int = 280, volver: (() -> Unit)? = null, focoEn: String? = null,
                          encoge: Boolean = true) {
        hojaVolver = volver
        if (hoja.layoutParams.width != dp(ancho)) hoja.layoutParams = hoja.layoutParams.apply { width = dp(ancho) }
        hojaTitulo.text = titulo
        hojaLista.removeAllViews()
        var foco: View? = null
        var primera: View? = null
        for (o in opciones) {
            val a = o.accion
            if (a == null) {
                hojaLista.addView(TextView(this).apply {
                    text = o.texto
                    if (o.seccion) { setTextColor(cp.texto); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(12), dp(18), dp(12), dp(6)) }
                    else { setTextColor(cp.suave); textSize = 14f; setPadding(dp(12), dp(14), dp(12), dp(4)) }
                })
                continue
            }
            val fila = FilaOpcion(this, o.texto, o.marcada, cp, o.icono, o.valor) { a() }
            hojaLista.addView(fila, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
            if (primera == null) primera = fila
            if ((o.marcada || (focoEn != null && o.texto == focoEn)) && foco == null) foco = fila
        }
        hojaDesde = desde
        main.removeCallbacks(ocultar)
        if (hoja.visibility != View.VISIBLE) {
            hoja.visibility = View.VISIBLE
            hoja.animate().cancel()
            hoja.translationX = 0f
            hoja.alpha = if (TvRendimiento.reducirMovimiento(this)) 1f else 0.78f
            if (hoja.alpha < 1f) hoja.animate().alpha(1f).setDuration(140).start()
        }
        if (encoge) encoger(dp(ancho)) else agrandar()
        hoja.bringToFront()
        hojaScroll.scrollTo(0, 0)
        (foco ?: primera)?.requestFocus()
    }

    private fun cerrarHoja(volver: Boolean = true) {
        if (!::hoja.isInitialized || hoja.visibility != View.VISIBLE) return
        hoja.visibility = View.GONE
        agrandar()
        hojaVolver = null
        if (volver && esShorts) (hojaDesde?.takeIf { it.visibility == View.VISIBLE } ?: focoVideo).requestFocus()
        else if (volver && controles.visibility == View.VISIBLE) (hojaDesde?.takeIf { it.visibility == View.VISIBLE } ?: btnPlay).requestFocus()
        if (controles.visibility == View.VISIBLE) programarOcultar()
    }

    // ---------------------------------------------------------------- el video encogido con una hoja de opciones

    /**
     * Encoge la escena para una hoja de [anchoHoja] px. Al pasar de una hoja a otra (Ajustes → Calidad → Ajustes) se queda como
     * está, sin animar otra vez: solo se reajusta si la hoja nueva es más ancha que el hueco que ya tiene.
     */
    private fun encoger(anchoHoja: Int) {
        if (reservado >= anchoHoja) return
        reservado = anchoHoja
        encuadrar(animar = !rendimiento)
    }

    /** Vuelve la escena a pantalla completa (al cerrar la hoja, o al abrir una que no encoge). */
    private fun agrandar() {
        if (reservado == 0) return
        reservado = 0
        encuadrar(animar = !rendimiento)
    }

    /**
     * Lleva la escena al hueco libre a la izquierda de la hoja (con su margen), entera y sin recorte, con la relación de aspecto
     * de siempre y centrada; con [reservado] = 0, a pantalla completa. Lo que se encuadra es toda la escena, porque los controles
     * van a todo el ancho; en un Short, el video con su columna de botones (la capa no tiene nada fuera de ahí). Solo escala y
     * posición: los subtítulos, la rueda y los controles van dentro y se mueven con el video, sin volver a colocarse. Con el
     * Modo rendimiento, sin animación: el mismo resultado al momento.
     */
    private fun encuadrar(animar: Boolean) {
        val w = raiz.width.toFloat()
        val h = raiz.height.toFloat()
        var s = 1f; var tx = 0f; var ty = 0f
        if (reservado > 0 && w > 0f && h > 0f) {
            val m = dp(MARGEN_ENCOGIDO_DP).toFloat()
            val huecoAncho = w - reservado - 2 * m
            val huecoAlto = h - 2 * m
            val (x0, x1) = bloqueShorts() ?: (0f to w)
            val bloque = x1 - x0
            if (huecoAncho > 0f && huecoAlto > 0f && bloque > 0f) {
                s = minOf(huecoAncho / bloque, huecoAlto / h, 1f)
                tx = m + (huecoAncho - bloque * s) / 2f - x0 * s
                ty = (h - h * s) / 2f
            }
        }
        val encogida = s < 1f || tx != 0f
        escena.animate().cancel()
        fondoEscena.animate().cancel()
        if (encogida && fondoEscena.visibility != View.VISIBLE) { fondoEscena.alpha = 0f; fondoEscena.visibility = View.VISIBLE }
        if (!animar || TvRendimiento.reducirMovimiento(this)) {
            escena.scaleX = s; escena.scaleY = s; escena.translationX = tx; escena.translationY = ty
            fondoEscena.alpha = if (encogida) 1f else 0f
            if (!encogida) fondoEscena.visibility = View.GONE
            return
        }
        escena.animate().scaleX(s).scaleY(s).translationX(tx).translationY(ty)
            .setDuration(ENCOGER_MS).setInterpolator(curvaEncoger).start()
        fondoEscena.animate().alpha(if (encogida) 1f else 0f).setDuration(ENCOGER_MS).setInterpolator(curvaEncoger)
            .withEndAction { if (reservado == 0) fondoEscena.visibility = View.GONE }.start()
    }

    /** En un Short, de dónde a dónde va lo que se ve (el video y la columna de su derecha), en px de la escena; fuera de un Short, null. */
    private fun bloqueShorts(): Pair<Float, Float>? {
        if (!esShorts || !::capaShorts.isInitialized) return null
        val w = capaShorts.width.toFloat()
        val h = capaShorts.height.toFloat()
        if (w <= 0f || h <= 0f) return null
        val anchoVideo = minOf(w, h * aspectoShorts)
        val izq = (w - anchoVideo) / 2f
        val columna = if (columnaShorts.width > 0) (columnaShorts.left + columnaShorts.width).toFloat() else 0f
        return izq to maxOf(izq + anchoVideo, columna)
    }

    // ---------------------------------------------------------------- los controles

    private fun mostrarControles(foco: View?) {
        if (esShorts) return   // los Shorts tienen su capa, siempre a la vista
        // Una pulsación puede interrumpir la salida antes de que la vista pase a GONE.
        controles.animate().cancel()
        if (controles.visibility != View.VISIBLE) controles.alpha = 0.75f
        controles.visibility = View.VISIBLE
        if (controles.alpha < 1f && !TvRendimiento.reducirMovimiento(this)) {
            controles.alpha = maxOf(0.75f, controles.alpha)
            controles.animate().alpha(1f).setDuration(120).start()
        } else controles.alpha = 1f
        refrescar()
        pintarAcciones()
        (foco ?: btnPlay).requestFocus()
        main.removeCallbacks(tick); main.post(tick)
        programarOcultar()
        subsSobreControles()
    }

    private fun ocultarControles() {
        main.removeCallbacks(ocultar)
        main.removeCallbacks(tick)
        if (controles.visibility != View.VISIBLE) return
        cerrarFranja(enfocar = false)
        controles.animate().cancel()
        if (TvRendimiento.reducirMovimiento(this)) {
            controles.visibility = View.GONE
            subsSobreControles()
            return
        }
        controles.animate().alpha(0f).setDuration(120).withEndAction { controles.visibility = View.GONE; subsSobreControles() }.start()
    }

    /** Con los controles a la vista los subtítulos suben por encima de ellos; sin controles, vuelven abajo. */
    private fun subsSobreControles() {
        raiz.post {
            val visibles = controles.visibility == View.VISIBLE && controles.alpha > 0f
            val f = if (visibles && raiz.height > 0) (abajo.height + dp(8)).toFloat() / raiz.height else SUBS_ABAJO
            subs.setBottomPaddingFraction(f.coerceIn(SUBS_ABAJO, 0.85f))
        }
    }

    // El nombre del botón enfocado, encima de él (como el rótulo de YouTube en TV); con el foco en otro sitio, no sale
    private var rotuloDe: BotonRedondo? = null

    private fun enfocado(b: BotonRedondo, si: Boolean) {
        if (si && (b.esTexto || (esShorts && esDe(b, filaCanalShorts)))) {
            rotuloDe = null; rotulo.visibility = View.INVISIBLE
            if (esShorts) rotuloShorts.visibility = View.INVISIBLE
        } else if (si) {
            rotuloDe = b
            if (esShorts) { rotuloShorts.text = b.nombre; colocarRotuloShorts() } else { rotulo.text = b.nombre; colocarRotulo() }
        } else if (rotuloDe === b) {
            rotuloDe = null; rotulo.visibility = View.INVISIBLE
            if (esShorts) rotuloShorts.visibility = View.INVISIBLE
        }
    }

    private fun colocarRotulo() {
        val b = rotuloDe ?: return
        zonaBotones.post {
            if (rotuloDe !== b || b.width == 0) return@post
            val r = android.graphics.Rect()
            b.getDrawingRect(r)
            zonaBotones.offsetDescendantRectToMyCoords(b, r)
            rotulo.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val w = rotulo.measuredWidth
            rotulo.translationX = (r.exactCenterX() - w / 2f).coerceIn(0f, maxOf(0f, (zonaBotones.width - w).toFloat()))
            rotulo.visibility = View.VISIBLE
        }
    }

    private val ocultar = Runnable { if (ctl?.isPlaying == true && panel.visibility != View.VISIBLE && hoja.visibility != View.VISIBLE) ocultarControles() }

    /** Con «A continuación» abierta se espera más: hay que dejar leer las tarjetas sin pulsar nada. */
    private fun programarOcultar() { main.removeCallbacks(ocultar); main.postDelayed(ocultar, if (franjaAbierta) FRANJA_MS else CONTROLES_MS) }

    private val tick = object : Runnable {
        override fun run() {
            refrescar()
            if (controles.visibility == View.VISIBLE || esShorts) main.postDelayed(this, 500)
        }
    }

    private fun refrescar() {
        if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) {
            val dur = EnsayoOficial.durMs()
            val pos = EnsayoOficial.posMs()
            val buf = EnsayoOficial.bufMs()
            val pwr = EnsayoOficial.playWhenReady()
            linea.poner(pos, buf, dur)
            tvPosicion.text = if (sonando) tiempo(pos) else ""
            tvTotal.text = if (dur > 0) (if (sonando) " / " else "") + tiempo(dur) else ""
            btnPlay.cambiar(if (pwr) R.drawable.ic_mus_pause else R.drawable.ic_mus_play, if (pwr) "Pausa" else "Reproducir")
            return
        }
        val c = ctl ?: return
        val vivo = c.isCurrentMediaItemLive || resuelto?.vivo == true
        val dur = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        linea.poner(c.currentPosition, c.bufferedPosition, dur)
        tvPosicion.text = if (sonando) tiempo(c.currentPosition) else ""
        // Junto a la posición, como en YouTube en TV: «12:05 / 1:24:01» o «12:05 · En directo»
        tvTotal.text = if (vivo) (if (sonando) "  ·  " else "") + "En directo" else if (dur > 0) (if (sonando) " / " else "") + tiempo(dur) else ""
        btnPlay.cambiar(if (c.playWhenReady) R.drawable.ic_mus_pause else R.drawable.ic_mus_play, if (c.playWhenReady) "Pausa" else "Reproducir")
        if (esShorts) pausaShorts.visibility = if (!c.playWhenReady && c.playbackState == Player.STATE_READY) View.VISIBLE else View.GONE
    }

    private fun actualizarBotones() {
        btnAnterior.visibility = if (idx > 0) View.VISIBLE else View.GONE
        // Siguiente, como en YouTube: lo siguiente de la cola o, sin cola, lo primero de «A continuación» (SOP, 2026-12-07: «el
        // icono de siguiente video no se activa»: solo salía con una cola)
        btnSiguiente.visibility = if (idx + 1 < cola.size || siguientes().isNotEmpty()) View.VISIBLE else View.GONE
        if (::franja.isInitialized) franja.visibility = if (!esShorts && siguientes().isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun tiempo(ms: Long): String {
        val s = maxOf(0L, ms / 1000)
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    private fun alternar() {
        if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) {
            EnsayoOficial.alternarPlayPause()
            refrescar()
            return
        }
        val c = ctl ?: return
        if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
        c.playWhenReady = !c.playWhenReady
        refrescar()
    }

    private fun saltar(ms: Long) {
        if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) {
            val dur = EnsayoOficial.durMs().takeIf { it > 0 }
            val destino = (EnsayoOficial.posMs() + ms).let { if (dur != null) it.coerceIn(0L, maxOf(0L, dur - 500)) else maxOf(0L, it) }
            ultimoSaltoMs = SystemClock.elapsedRealtime(); tipoSalto = "tuyo"
            EnsayoOficial.seekTo(destino)
            linea.poner(destino, EnsayoOficial.bufMs(), dur ?: 0L)
            tvPosicion.text = tiempo(destino)
            return
        }
        val c = ctl ?: return
        val dur = c.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val destino = (c.currentPosition + ms).let { if (dur != null) it.coerceIn(0L, maxOf(0L, dur - 500)) else maxOf(0L, it) }
        ultimoSaltoMs = SystemClock.elapsedRealtime(); tipoSalto = "tuyo"
        c.seekTo(destino)
        linea.poner(destino, c.bufferedPosition, dur ?: 0L)
        tvPosicion.text = tiempo(destino)
    }

    private fun anterior() {
        if (idx > 0) cargar(idx - 1)
        else if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) EnsayoOficial.seekTo(0L)
        else ctl?.seekTo(0)
    }

    private fun siguiente() {
        if (idx + 1 < cola.size) { cargar(idx + 1); return }
        val (i, p) = siguientes().firstOrNull() ?: return
        elegirSiguiente(i, p, "botón siguiente")
    }

    // ---------------------------------------------------------------- el control remoto

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val abajoTecla = e.action == KeyEvent.ACTION_DOWN
        if (abajoTecla) Tv.ultimaTecla = SystemClock.uptimeMillis()
        val k = e.keyCode
        if (!abajoTecla && k == tragada) { tragada = -1; return true }
        if (marTormentoso?.visibility == View.VISIBLE) {
            if (abajoTecla) {
                salirAmbienteMar()
                if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) {
                    return super.dispatchKeyEvent(e)
                }
                tragada = k
            }
            return true
        }
        if (abajoTecla) programarAmbienteMar()
        // Cualquier tecla para la cuenta atrás del final; la tecla sigue haciendo lo suyo (moverse, elegir, Atrás)
        if (abajoTecla && cuentaHasta != 0L) pararCuenta()
        val conPanel = panel.visibility == View.VISIBLE || hoja.visibility == View.VISIBLE
        // Con el botón «Omitir …» a la vista y los controles escondidos, OK lo pulsa
        if ((k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) && tramoOfrecido >= 0 && controles.visibility != View.VISIBLE &&
            !conPanel && !franjaAbierta && !enColumnaShorts()) {
            if (abajoTecla && e.repeatCount == 0) { omitirOfrecido(); tragada = k }
            return true
        }
        when (k) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> { if (!abajoTecla) VigiaTvNueva.mostrar(this); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (abajoTecla && e.repeatCount == 0) {
                    if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) {
                        when (k) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> EnsayoOficial.play()
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> EnsayoOficial.pause()
                            else -> EnsayoOficial.alternarPlayPause()
                        }
                        refrescar()
                    } else {
                        val c = ctl
                        when (k) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> c?.play()
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> c?.pause()
                            else -> alternar()
                        }
                    }
                    if (!conPanel && !franjaAbierta) mostrarControles(btnPlay)
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (abajoTecla) { saltar(if (k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) SALTO_MS else -SALTO_MS); if (!conPanel && !franjaAbierta) mostrarControles(linea) }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (abajoTecla && e.repeatCount == 0) siguiente(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (abajoTecla && e.repeatCount == 0) anterior(); return true }
        }
        // El panel de un menú: arriba y abajo se mueven dentro de él, Atrás lo cierra y vuelve al botón que lo abrió
        if (hoja.visibility == View.VISIBLE) {
            when (k) {
                KeyEvent.KEYCODE_BACK -> { if (abajoTecla && e.repeatCount == 0) { val v = hojaVolver; if (v != null) v() else cerrarHoja() }; return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (abajoTecla) {
                        val actual = currentFocus
                        val dentro = actual != null && esDe(actual, hojaLista)
                        val siguiente = if (dentro) FocusFinder.getInstance().findNextFocus(hojaLista, actual, if (k == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN)
                            else hojaLista.getFocusables(View.FOCUS_DOWN).firstOrNull()
                        siguiente?.requestFocus()
                    }
                    return true
                }
            }
            return super.dispatchKeyEvent(e)
        }
        if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) {
            if (k == KeyEvent.KEYCODE_BACK) {
                if (abajoTecla && e.repeatCount == 0) cerrarMusica()
                return true
            }
            return super.dispatchKeyEvent(e)
        }
        if (esShorts && panel.visibility != View.VISIBLE) return teclaShorts(e)
        if (k == KeyEvent.KEYCODE_BACK) {
            if (abajoTecla && e.repeatCount == 0) {
                when {
                    franjaAbierta -> cerrarFranja(enfocar = true)
                    controles.visibility == View.VISIBLE && panel.visibility != View.VISIBLE -> ocultarControles()
                    else -> finish()
                }
            }
            return true
        }
        if (panel.visibility == View.VISIBLE) return super.dispatchKeyEvent(e)
        if (controles.visibility != View.VISIBLE) {
            // Con los controles escondidos, cualquier tecla los saca; izquierda y derecha además adelantan o atrasan
            if (!abajoTecla) return true
            tragada = k
            when (k) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { saltar(-SALTO_MS); mostrarControles(linea) }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { saltar(SALTO_MS); mostrarControles(linea) }
                KeyEvent.KEYCODE_DPAD_UP -> if (esShorts && idx > 0) cargar(idx - 1) else mostrarControles(null)
                KeyEvent.KEYCODE_DPAD_DOWN -> if (esShorts && idx + 1 < cola.size) cargar(idx + 1) else mostrarControles(null)
                else -> mostrarControles(null)
            }
            return true
        }
        programarOcultar()
        // «A continuación»: Abajo desde la fila de los botones la abre; Arriba desde su primera fila (o Atrás) la cierra y vuelve al
        // botón de antes
        if (abajoTecla && k == KeyEvent.KEYCODE_DPAD_DOWN && !franjaAbierta && currentFocus is BotonRedondo && franja.visibility == View.VISIBLE) {
            abrirFranja(); return true
        }
        // Dentro, arriba y abajo pasan de una fila a otra; arriba desde la primera la cierra;
        // izquierda y derecha quedan estrictamente dentro de la fila actual (sin saltos ni ciclos al borde).
        if (franjaAbierta && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN)) {
            if (abajoTecla) {
                val n = filaEnfocada()
                when {
                    k == KeyEvent.KEYCODE_DPAD_UP && n <= 0 -> cerrarFranja(enfocar = true)
                    k == KeyEvent.KEYCODE_DPAD_UP -> enfocarFila(n - 1)
                    n >= 0 && n + 1 < filas.childCount -> enfocarFila(n + 1)
                }
            }
            return true
        }
        if (franjaAbierta && (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (abajoTecla) {
                val n = filaEnfocada()
                val vf = if (n >= 0) vistaDe(n) else null
                val f = currentFocus
                if (vf != null && f != null) {
                    val pos = vf.tarjetas.indexOfChild(f)
                    if (pos >= 0) {
                        if (k == KeyEvent.KEYCODE_DPAD_LEFT && pos > 0) vf.tarjetas.getChildAt(pos - 1)?.requestFocus()
                        else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (pos + 1 < vf.tarjetas.childCount) vf.tarjetas.getChildAt(pos + 1)?.requestFocus()
                            else crecerFilaSiHaceFalta(vf, pos)
                        }
                    }
                }
            }
            return true
        }
        if (abajoTecla && linea.isFocused && (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            val paso = when { e.repeatCount > 8 -> 60_000L; e.repeatCount > 2 -> 30_000L; else -> SALTO_MS }
            saltar(if (k == KeyEvent.KEYCODE_DPAD_RIGHT) paso else -paso)
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun encenderIluminacion() {
        if (luz != null || rendimiento) return
        val r = ResplandorDrawable(Color.BLACK, resources.displayMetrics.widthPixels * 0.34f, 200, soloLados = true)
        raiz.background = r
        luz = MuestreoVideo(raiz, { vista.videoSurfaceView as? android.view.SurfaceView },
            debe = { ctl?.isPlaying == true && !(this::controles.isInitialized && controles.visibility == View.VISIBLE) },
            alListo = { px, rect -> r.poner(px, rect) },
            alRendirse = { r.apagar() }).also { it.iniciar() }
    }

    private fun programarAmbienteMar() {
        
        main.removeCallbacks(ambienteMarRun)
        val c = ctl ?: return
        if (AmbienteMarTormentoso.debeActivar(
                esAvanzado = true,
                sonando = sonando,
                listo = c.playbackState == Player.STATE_READY,
                playWhenReady = c.playWhenReady,
                panelVisible = ::panel.isInitialized && panel.visibility == View.VISIBLE
            )
        ) {
            main.postDelayed(ambienteMarRun, AmbienteMarTormentoso.PAUSA_LARGA_MS)
        }
    }

    private fun mostrarAmbienteMarSiToca() {
        if (soltado || isFinishing || isDestroyed || enSegundoPlanoMusica) return
        val v = marTormentoso ?: return
        val c = ctl ?: return
        if (!AmbienteMarTormentoso.debeActivar(
                esAvanzado = true,
                sonando = sonando,
                listo = c.playbackState == Player.STATE_READY,
                playWhenReady = c.playWhenReady,
                panelVisible = ::panel.isInitialized && panel.visibility == View.VISIBLE
            )
        ) return
        if (v.visibility == View.VISIBLE) return
        v.animate().cancel()
        v.alpha = if (rendimiento) 1f else 0f
        v.visibility = View.VISIBLE
        v.bringToFront()
        if (!rendimiento) v.animate().alpha(1f).setDuration(500L).start()
    }

    private fun salirAmbienteMar() {
        val v = marTormentoso ?: return
        if (v.visibility != View.VISIBLE) return
        v.animate().cancel()
        v.visibility = View.GONE
        v.alpha = 1f
        programarAmbienteMar()
    }


    internal fun remotoEstado(e: JSONObject) {
        val p = resuelto?.pista ?: cola.getOrNull(idx)
        // Una local no es un video de la fuente: su id es la dirección LAN y no debe viajar como videoId
        e.put("videoId", if (p?.esLocal == true) "" else p?.id.orEmpty())
        e.put("local", p?.esLocal == true)
        e.put("tituloLocal", if (p?.esLocal == true) p.titulo else "")
        e.put("artista", p?.canal.orEmpty())
        e.put("album", p?.album.orEmpty())
        e.put("portada", p?.miniatura ?: "")
        e.put("esShort", esShorts)
        e.put("vivo", resuelto?.vivo == true)
        e.put("velocidad", velocidad.toDouble())
        e.put("calidad", valorCalidad())
        e.put("subtitulo", subActual?.etiqueta ?: "Desactivados")
        e.put("dormir", textoDormir())
        e.put("dormirMin", if (dormirAlTerminar) -1 else dormirMin)
        val pos = ctl?.currentPosition ?: 0L
        val kTramo = if (tramoOfrecido >= 0) tramoOfrecido
            else patrocinios.indexOfFirst { pos >= it[0] && pos < it[1] - 500 }
        e.put("tramo", if (kTramo >= 0) nombreTramo(categorias.getOrNull(kTramo)) else "")
        e.put("tieneAnterior", idx > 0)
        e.put("tieneSiguiente", idx + 1 < cola.size || siguientes().isNotEmpty())
        e.put("colaCount", cola.size)
        e.put("colaIdx", idx)
        e.put("minimizado", minimizadoEnFondo)
        e.put("terminada", ctl?.playbackState == Player.STATE_ENDED && idx + 1 >= cola.size && !dormirAlTerminar)
    }

    internal fun remotoMinimizar(): Boolean {
        if (soltado || isFinishing || isDestroyed) return false
        minimizadoEnFondo = true
        if (::vista.isInitialized) vista.player = null
        luz?.parar()
        luz = null
        main.removeCallbacks(ambienteMarRun)
        salirAmbienteMar()
        main.removeCallbacks(tick)
        main.removeCallbacks(tickMusica)
        val tituloMini = (resuelto?.pista?.titulo ?: tvTitulo.text?.toString().orEmpty()).ifBlank { "Reproduciendo en segundo plano" }
        TvActivity.actualizarMiniRepro(true, tituloMini)
        startActivity(Intent(this, TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        return true
    }

    internal fun remotoAnterior() { anterior() }
    internal fun remotoSiguiente() { siguiente() }

    internal fun remotoCalidades(): JSONArray = JSONArray().apply {
        for (q in opcionesCalidad()) put(JSONObject().put("clave", q.clave).put("texto", q.texto).put("marcada", q.marcada))
    }

    internal fun remotoElegirCalidad(clave: String): Boolean {
        val q = opcionesCalidad().firstOrNull { it.clave == clave } ?: return false
        q.accion()
        return true
    }

    internal fun remotoSubtitulos(): JSONArray = JSONArray().apply {
        put(JSONObject().put("tag", "").put("texto", "Desactivados").put("marcada", subActual == null))
        for (st in resuelto?.subtitulos.orEmpty()) put(JSONObject().put("tag", st.tag).put("texto", st.etiqueta).put("marcada", subActual?.tag == st.tag))
    }

    internal fun remotoElegirSubtitulo(tag: String): Boolean {
        if (tag.isEmpty()) { elegirSubtitulo(null); return true }
        val st = resuelto?.subtitulos?.firstOrNull { it.tag == tag } ?: return false
        elegirSubtitulo(st)
        return true
    }

    internal fun remotoElegirVelocidad(v: Float): Boolean {
        if (resuelto?.vivo == true || v !in 0.25f..2.5f) return false
        elegirVelocidad(v)
        return true
    }

    internal fun remotoOmitirPatrocinio(): Boolean {
        if (tramoOfrecido >= 0) { omitirOfrecido(); return true }
        val c = ctl ?: return false
        val p = c.currentPosition
        val k = patrocinios.indexOfFirst { p >= it[0] && p < it[1] - 500 }
        if (k < 0) return false
        apuntarSaltoTramo(c, patrocinios[k][1])
        c.seekTo(patrocinios[k][1])
        saltos++
        VigiaTvNueva.alReproductor(clave, mapOf("saltos" to saltos))
        return true
    }

    internal fun remotoPatrociniosAuto(auto: Boolean) {
        preguntarTramos = !auto
        if (auto) ocultarPildora()
    }

    internal fun remotoDormir(min: Int) {
        ponerDormir(min)
        pintarAcciones()
    }

    internal fun remotoIluminacion(on: Boolean) {
        if (on && !rendimiento) encenderIluminacion()
        else {
            luz?.parar()
            luz = null
            (raiz.background as? ResplandorDrawable)?.apagar()
            raiz.setBackgroundColor(Color.BLACK)
        }
    }

    private val elemUids = java.util.WeakHashMap<TvFlujo.Pista, String>()
    private fun elemUid(p: TvFlujo.Pista): String =
        elemUids.getOrPut(p) { java.util.UUID.randomUUID().toString().take(12) }

    @Volatile private var precargadoSigKey: String? = null
    @Volatile private var precargadoSigTsMs: Long = 0L

    private fun invalidarPrecargaAudio() {
        precargadoSigKey = null
        precargadoSigTsMs = 0L
    }

    private fun precargarSiguienteAudio(gNow: Int) {
        if (!esMusicaActual() || esShorts) return
        val sig = cola.getOrNull(idx + 1) ?: return
        if (!sig.urlLocal.isNullOrBlank() || sig.id.isBlank()) return
        val ahora = System.currentTimeMillis()
        val key = "${elemUid(sig)}:${sig.id}"
        // Si ya se precargó hace menos de 90 min, no repetir; si caducó (> 90 min), pedir dirección fresca.
        if (precargadoSigKey == key && (ahora - precargadoSigTsMs) < 90L * 60_000L) return
        // En cajas de 128 MB se acota el buffer: solo pre-resoluciones ligeras sin retener audio decodificado extra.
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val esPocaMem = am?.isLowRamDevice == true || Runtime.getRuntime().maxMemory() <= 192L * 1024L * 1024L
        if (esPocaMem && idx + 1 >= cola.size) return
        precargadoSigKey = key
        precargadoSigTsMs = ahora
        val app = applicationContext
        val tope = techo
        Thread {
            try {
                if (gNow != gen || soltado) return@Thread
                TvFlujo.preResolver(app, sig, tope)
            } catch (_: Throwable) { }
        }.start()
    }

    internal fun remotoCerrarDesdeMini() {
        soltado = true
        minimizadoEnFondo = false
        TvActivity.actualizarMiniRepro(false)
        try { ctl?.stop(); ctl?.clearMediaItems() } catch (_: Throwable) { }
        finish()
    }

    /** Lo que suena (o va a sonar) viene del celular por la red de la casa. */
    private fun esLocalActual(): Boolean =
        (resuelto?.pista ?: cola.getOrNull(idx))?.esLocal == true

    /** Título para la cola: el de verdad si existe; «Cargando…» solo mientras se está resolviendo, nunca para siempre. */
    private fun tituloCola(p: TvFlujo.Pista): String {
        val q = TvFlujo.completarEnCache(p)
        if (q.titulo.isNotBlank()) return TvFlujo.limpio(q.titulo)
        return if (resolviendoMetadatos || (p.id !in metadatosIntentados && !TvFlujo.sinMetadatos(p.id))) "Cargando…" else "Sin título"
    }

    /**
     * Completa en lote los metadatos que faltan en la cola (y en «A continuación»): caché de la sesión e historial
     * primero, y lo que siga sin título se resuelve ligero en segundo plano. Al llegar, se repinta lo que se ve
     * (cola de Música, franja y títulos) sin mover el foco ni lo que suena.
     */
    private fun resolverMetadatosCola() {
        if (resolviendoMetadatos || isFinishing || isDestroyed) return
        val candidatas = (cola + siguientes().filter { it.first < 0 }.map { it.second })
            .map { TvFlujo.completarEnCache(it) }
        val faltan = candidatas.filter {
            !it.esLocal && Regex("^[A-Za-z0-9_-]{11}$").matches(it.id) && it.titulo.isBlank() &&
                it.id !in metadatosIntentados && !TvFlujo.sinMetadatos(it.id)
        }.distinctBy { it.id }
        if (faltan.isEmpty()) {
            // Aunque no haya red que pedir, la caché pudo completar algo desde la última pintada
            val completada = TvFlujo.completarLote(applicationContext, cola)
            if (completada != cola) cola = completada
            return
        }
        resolviendoMetadatos = true
        metadatosIntentados += faltan.take(24).map { it.id }   // el tope del lote; el resto sigue en la siguiente ronda
        val foto = candidatas
        val app = applicationContext
        Thread {
            val resueltas = try { TvFlujo.resolverMetadatosFaltantes(app, foto) } catch (_: Throwable) { foto }
            main.post {
                resolviendoMetadatos = false
                if (isFinishing || isDestroyed || soltado) return@post
                val porId = resueltas.filter { it.titulo.isNotBlank() }.associateBy { it.id }
                if (porId.isNotEmpty()) {
                    cola = cola.map { p ->
                        val m = porId[p.id]
                        if (m == null || p.esLocal) p else p.copy(
                            titulo = p.titulo.ifBlank { m.titulo },
                            canal = p.canal.ifBlank { m.canal },
                            miniatura = p.miniatura?.takeIf { it.isNotBlank() } ?: m.miniatura,
                            duracionSeg = if (p.duracionSeg > 0L) p.duracionSeg else m.duracionSeg,
                            canalUrl = p.canalUrl.ifBlank { m.canalUrl }
                        )
                    }
                    cola.getOrNull(idx)?.let { act ->
                        if (tvTitulo.text.isNullOrBlank() && act.titulo.isNotBlank()) tvTitulo.text = act.titulo
                        if (tvCanal.text.isNullOrBlank() && act.canal.isNotBlank()) tvCanal.text = act.canal
                    }
                    if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE && modoColaMusica) pintarColaMusica()
                    if (franjaAbierta) { franjaClave = ""; abrirFranja() }
                    actualizarBotones()
                }
                // Si entretanto entró otra tanda sin título, se sigue con ella (una a la vez)
                resolverMetadatosCola()
            }
        }.start()
    }

    internal fun remotoCola(): JSONArray {
        resolverMetadatosCola()
        val enCola = TvFlujo.completarLote(applicationContext, cola)
        if (enCola != cola) cola = enCola
        return JSONArray().apply {
            cola.forEachIndexed { i, p ->
                val q = TvFlujo.completarEnCache(p)
                put(JSONObject().put("i", i).put("uid", elemUid(p)).put("id", q.id).put("titulo", tituloCola(q))
                    .put("canal", TvFlujo.limpio(q.canal)).put("artista", TvFlujo.limpio(q.canal))
                    .put("album", TvFlujo.limpio(q.album)).put("artistaAlbum", TvFlujo.limpio(q.artistaAlbum))
                    .put("anio", q.anio).put("miniatura", q.miniatura ?: "").put("portada", q.miniatura ?: "")
                    .put("local", q.esLocal).put("url", q.urlLocal ?: "")
                    .put("dur", q.duracionSeg).put("esShort", q.esShort).put("esMusica", q.esMusica)
                    .put("actual", i == idx).put("origen", "cola"))
            }
            for ((_, p) in siguientes().filter { it.first < 0 }.take(12)) {
                val q = TvFlujo.completarEnCache(p)
                put(JSONObject().put("i", -1).put("uid", elemUid(p)).put("id", q.id).put("titulo", tituloCola(q))
                    .put("canal", TvFlujo.limpio(q.canal)).put("artista", TvFlujo.limpio(q.canal))
                    .put("album", TvFlujo.limpio(q.album)).put("miniatura", q.miniatura ?: "").put("portada", q.miniatura ?: "")
                    .put("local", q.esLocal).put("url", q.urlLocal ?: "")
                    .put("dur", q.duracionSeg).put("esShort", q.esShort).put("esMusica", q.esMusica)
                    .put("actual", false).put("origen", "siguiente"))
            }
        }
    }

    internal fun remotoEncolar(p: TvFlujo.Pista) {
        // Añadir a la cola no activa nada: ni siquiera si lo que sonaba ya terminó (antes arrancaba lo
        // encolado enseguida y parecía que «enviar a la cola» era «reproducir ahora en la TV»).
        cola = cola + TvFlujo.completarEnCache(p)
        actualizarBotones()
        resolverMetadatosCola()
        if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE && modoColaMusica) pintarColaMusica()
        if (franjaAbierta) abrirFranja()
        if (sonando && !soltado && esShorts && idx + 1 == cola.size - 1) TvFlujo.preResolver(applicationContext, p, techo)
        else if (sonando && !soltado && idx + 1 == cola.size - 1) precargarSiguienteAudio(gen)
    }

    /** «Reproducir a continuación» desde el celular: justo detrás de lo que suena, sin tocarlo. */
    internal fun remotoEncolarSiguiente(p: TvFlujo.Pista) {
        remotoInsertarEnCola((idx + 1).coerceIn(0, cola.size), p)
    }

    internal fun remotoIrACola(i: Int, id: String): Boolean {
        if (i in cola.indices) { ocultarControles(); cargar(i); return true }
        val (pos, p) = siguientes().firstOrNull { it.second.id == id } ?: return false
        elegirSiguiente(pos, p, "control remoto")
        return true
    }

    internal fun remotoQuitarDeCola(i: Int): Boolean {
        if (i !in cola.indices || i == idx) return false
        cola = cola.toMutableList().apply { removeAt(i) }
        if (i < idx) idx--
        invalidarPrecargaAudio()
        actualizarBotones()
        if (franjaAbierta) abrirFranja()
        return true
    }

    internal fun remotoReordenarCola(desde: Int, hacia: Int): Boolean {
        if (desde !in cola.indices || hacia !in cola.indices || desde == hacia || desde == idx || hacia == idx) return false
        val nueva = cola.toMutableList()
        val elem = nueva.removeAt(desde)
        nueva.add(hacia, elem)
        idx = when {
            desde < idx && hacia >= idx -> idx - 1
            desde > idx && hacia <= idx -> idx + 1
            else -> idx
        }
        cola = nueva
        invalidarPrecargaAudio()
        actualizarBotones()
        if (franjaAbierta) abrirFranja()
        return true
    }

    internal fun remotoInsertarEnCola(pos: Int, p: TvFlujo.Pista): Boolean {
        val destino = pos.coerceIn(0, cola.size)
        val nueva = cola.toMutableList()
        nueva.add(destino, TvFlujo.completarEnCache(p))
        if (destino <= idx) idx++
        cola = nueva
        invalidarPrecargaAudio()
        actualizarBotones()
        resolverMetadatosCola()
        if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE && modoColaMusica) pintarColaMusica()
        if (franjaAbierta) abrirFranja()
        return true
    }

    // ---------------------------------------------------------------- Pieza M: Música TV (lista nativa, portada y letra sincronizada)

    private lateinit var capaMusica: LinearLayout
    private lateinit var tabPortadaLetra: BotonTv
    private lateinit var tabListaCola: BotonTv
    private lateinit var imgPortadaMusica: ImageView
    private lateinit var tvMusTitulo: TextView
    private lateinit var tvMusCanal: TextView
    private lateinit var tvMusTiempo: TextView
    private lateinit var btnMusPrev: BotonRedondo
    private lateinit var btnMusPlay: BotonRedondo
    private lateinit var btnMusNext: BotonRedondo
    private lateinit var panelLetra: LinearLayout
    private lateinit var tvLetraEstado: TextView
    private lateinit var scrollLetra: ScrollView
    private lateinit var listaLetra: LinearLayout
    private lateinit var panelColaMus: LinearLayout
    private lateinit var tvColaEstado: TextView
    private lateinit var scrollColaMus: ScrollView
    private lateinit var listaColaMus: LinearLayout

    private var modoColaMusica = false
    private var musicaCerradaPorUsuario = false
    private var enSegundoPlanoMusica = false
    @Volatile internal var minimizadoEnFondo = false
        private set
    private var letraGen = 0
    private var letraDeId = ""
    private var lineasLetra: List<Letras.LineaDoble> = emptyList()
    private val vistasLetra = ArrayList<TextView>()
    private val vistasTradLetra = ArrayList<TextView>()
    private var textosLetraActual: List<String> = emptyList()
    private var tradsLetraActual: List<String> = emptyList()
    private var resultadoLetraActual: Letras.ResultadoDoble? = null
    private var tradActivaMusica = true
    private var tradGen = 0
    private var idxLineaLetra = -1
    private val letrasDobleCache = HashMap<String, Letras.ResultadoDoble?>()
    private val letrasEnCurso = HashSet<String>()
    private lateinit var btnTradLetra: BotonTv
    private var btnMusMomento: BotonTv? = null
    private var portadaMusicaUrl = ""
    private val indicadoresCola = ArrayList<IndicadorSonandoView>()
    private val previaDwellRun = Runnable { aplicarPreviaEnCola() }
    private var previaDwellPista: TvFlujo.Pista? = null
    private val tickFondoMusica = object : Runnable {
        override fun run() {
            if (!enSegundoPlanoMusica || soltado || isFinishing || isDestroyed) return
            if (ctl?.isPlaying == true) actualizarWidgetMusicaTv(reproduciendoOverride = true)
            main.postDelayed(this, 10_000L)
        }
    }

    private fun pistaCoincideConReproductor(c: Player): Boolean {
        val pAct = resuelto?.pista ?: cola.getOrNull(idx) ?: return false
        if (resuelto == null || !sonando) return false
        val idMedia = c.currentMediaItem?.mediaId ?: return false
        return idMedia == TvFlujo.urlVideo(pAct.id) || idMedia.contains(pAct.id)
    }

    private val tickMusica = object : Runnable {
        override fun run() {
            if (!::capaMusica.isInitialized || capaMusica.visibility != View.VISIBLE) return
            val c = ctl
            if (c != null) {
                val mismoMedio = pistaCoincideConReproductor(c)
                val pos = if (mismoMedio) c.currentPosition.coerceAtLeast(0L) else 0L
                val dur = if (mismoMedio) (c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L) else 0L
                tvMusTiempo.text = if (dur > 0) "${tiempo(pos)} / ${tiempo(dur)}" else tiempo(pos)
                btnMusPlay.cambiar(if (c.playWhenReady) R.drawable.ic_mus_pause else R.drawable.ic_mus_play, if (c.playWhenReady) "Pausa" else "Reproducir")
                if (mismoMedio) actualizarLineaLetra(pos)
                val tocando = mismoMedio && c.isPlaying
                for (ind in indicadoresCola) ind.animar(tocando && !rendimiento)
            }
            main.postDelayed(this, if (lineasLetra.isNotEmpty()) 100L else 250L)
        }
    }

    private fun construirMusica() {
        val d = resources.displayMetrics.density
        capaMusica = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), dp(28), dp(40), dp(28))
            setBackgroundColor(0xDE000000.toInt())
            visibility = View.GONE
            isClickable = true
        }
        // Barra superior: modos (Portada y letra / Lista de cola) + Ver video. Nunca encoge el video.
        val barraTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tabPortadaLetra = BotonTv(this, "Portada y letra", cp) { cambiarModoMusica(cola = false) }
        tabListaCola = BotonTv(this, "Lista de cola", cp) { cambiarModoMusica(cola = true) }
        val btnVerVideo = BotonTv(this, "Ver video", cp) { cerrarMusica() }
        barraTop.addView(tabPortadaLetra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        barraTop.addView(tabListaCola, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        barraTop.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (false) {
            btnMusMomento = BotonTv(this, "Guardar momento", cp) { guardarMomentoActual() }.apply {
                visibility = View.GONE
            }
            barraTop.addView(btnMusMomento, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        }
        barraTop.addView(btnVerVideo)
        capaMusica.addView(barraTop, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(20) })

        // Cuerpo en dos columnas: izquierda portada + datos + transporte; derecha letra sincronizada o cola
        val cuerpo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val colIzq = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, dp(28), 0)
        }
        imgPortadaMusica = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { setColor((0xFF shl 24) or Edicion.VELO_RGB); cornerRadius = 18 * d }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 18 * d) }
            }
        }
        colIzq.addView(imgPortadaMusica, LinearLayout.LayoutParams(dp(260), dp(260)).apply { bottomMargin = dp(16) })
        tvMusTitulo = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        tvMusCanal = TextView(this).apply {
            setTextColor(0xB3FFFFFF.toInt()); textSize = 15f; gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        tvMusTiempo = TextView(this).apply {
            setTextColor(0x99FFFFFF.toInt()); textSize = 14f; gravity = Gravity.CENTER
        }
        colIzq.addView(tvMusTitulo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        colIzq.addView(tvMusCanal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        colIzq.addView(tvMusTiempo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(14) })

        val filaTrans = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val nuloFoco: (BotonRedondo, Boolean) -> Unit = { _, _ -> }
        btnMusPrev = BotonRedondo(this, R.drawable.ic_mus_prev, "Anterior", acento, nuloFoco) { anterior() }
        btnMusPlay = BotonRedondo(this, R.drawable.ic_mus_play, "Reproducir o pausar", acento, nuloFoco, grande = true) { alternar() }
        btnMusNext = BotonRedondo(this, R.drawable.ic_mus_next, "Siguiente", acento, nuloFoco) { siguiente() }
        filaTrans.addView(btnMusPrev, LinearLayout.LayoutParams(btnMusPrev.lado, btnMusPrev.lado).apply { marginEnd = dp(12) })
        filaTrans.addView(btnMusPlay, LinearLayout.LayoutParams(btnMusPlay.lado, btnMusPlay.lado).apply { marginEnd = dp(12) })
        filaTrans.addView(btnMusNext, LinearLayout.LayoutParams(btnMusNext.lado, btnMusNext.lado))
        colIzq.addView(filaTrans)
        cuerpo.addView(colIzq, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f))

        // Columna derecha: panelLetra y panelColaMus
        val colDer = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(0x66000000); cornerRadius = 18 * d; setStroke(dp(1), 0x26FFFFFF) }
            setPadding(dp(22), dp(18), dp(22), dp(18))
        }
        panelLetra = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cabLetra = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        cabLetra.addView(TextView(this).apply { text = "Letra"; setTextColor(Color.WHITE); textSize = 18f; typeface = Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnTradLetra = BotonTv(this, "Traducir", cp) { alternarTraduccionLetra() }.apply { visibility = View.GONE }
        cabLetra.addView(btnTradLetra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
        tvLetraEstado = TextView(this).apply { setTextColor(0x99FFFFFF.toInt()); textSize = 13f }
        cabLetra.addView(tvLetraEstado)
        panelLetra.addView(cabLetra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        scrollLetra = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false }
        listaLetra = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(24), 0, dp(48)) }
        scrollLetra.addView(listaLetra)
        panelLetra.addView(scrollLetra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        colDer.addView(panelLetra, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        panelColaMus = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val cabCola = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        cabCola.addView(TextView(this).apply { text = "Cola de reproducción"; setTextColor(Color.WHITE); textSize = 18f; typeface = Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tvColaEstado = TextView(this).apply { text = "OK abre · Mantén OK ~2 s para poner siguiente"; setTextColor(0x99FFFFFF.toInt()); textSize = 12f }
        cabCola.addView(tvColaEstado)
        panelColaMus.addView(cabCola, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        scrollColaMus = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false }
        listaColaMus = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollColaMus.addView(listaColaMus)
        panelColaMus.addView(scrollColaMus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        colDer.addView(panelColaMus, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        cuerpo.addView(colDer, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f))
        capaMusica.addView(cuerpo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        raiz.addView(capaMusica, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun abrirMusica(porCola: Boolean = false) {
        if (!::capaMusica.isInitialized || esShorts) return
        cerrarHoja(volver = false)
        ocultarControles()
        capaMusica.visibility = View.VISIBLE
        capaMusica.bringToFront()
        btnMusMomento?.visibility = if (resuelto?.vivo != true && !esLocalActual() && MomentosGuardados.disponible(this)) View.VISIBLE else View.GONE
        cambiarModoMusica(cola = porCola)
        actualizarMusicaActual()
        if (sonando) {
            registrarSiguienteServicioTv()
            actualizarWidgetMusicaTv()
        }
        main.removeCallbacks(tickMusica)
        if (!enSegundoPlanoMusica) main.post(tickMusica)
        (if (porCola) tabListaCola else tabPortadaLetra).requestFocus()
    }

    private fun cerrarMusica() {
        if (!::capaMusica.isInitialized || capaMusica.visibility != View.VISIBLE) return
        musicaCerradaPorUsuario = true
        main.removeCallbacks(tickMusica)
        main.removeCallbacks(previaDwellRun)
        capaMusica.visibility = View.GONE
        mostrarControles(btnMusica)
    }

    private fun cambiarModoMusica(cola: Boolean) {
        modoColaMusica = cola
        panelLetra.visibility = if (cola) View.GONE else View.VISIBLE
        panelColaMus.visibility = if (cola) View.VISIBLE else View.GONE
        tabPortadaLetra.setTextColor(if (!cola) acento else cp.texto)
        tabListaCola.setTextColor(if (cola) acento else cp.texto)
        if (cola) pintarColaMusica()
    }

    private fun actualizarMusicaActual() {
        if (!::capaMusica.isInitialized || capaMusica.visibility != View.VISIBLE) return
        val p = resuelto?.pista ?: cola.getOrNull(idx) ?: return
        mostrarDatosPortada(p)
        cargarLetraMusica(p)
        if (modoColaMusica) pintarColaMusica()
    }

    private fun mostrarDatosPortada(p0: TvFlujo.Pista) {
        val p = TvFlujo.completarEnCache(p0)
        tvMusTitulo.text = p.titulo.ifBlank { tituloCola(p) }
        tvMusCanal.text = p.artistaYAlbum
        val urlBase = p.miniatura?.takeIf { it.isNotBlank() } ?: if (p.urlLocal.isNullOrBlank() && !p.id.startsWith("http")) "https://i.ytimg.com/vi/${p.id}/hqdefault.jpg" else ""
        // La portada local ya viene a su tamaño desde el celular: no se le aplica la ampliación de la fuente
        val urlGrande = if (urlBase.isBlank() || p.esLocal) urlBase else (Caratulas.youtubeGrande(urlBase) ?: urlBase)
        if (urlGrande != portadaMusicaUrl || imgPortadaMusica.drawable == null) {
            val cambia = urlGrande != portadaMusicaUrl
            portadaMusicaUrl = urlGrande
            if (cambia) imgPortadaMusica.setImageDrawable(null)
            if (urlGrande.isBlank()) {
                imgPortadaMusica.setImageDrawable(null)
            } else {
                // Primero los bytes incrustados si el reproductor ya los trae (la misma carátula que se ve de fondo).
                val incrustada = ctl?.currentMediaItem?.mediaMetadata?.artworkData
                if (incrustada != null && incrustada.isNotEmpty()) {
                    try { decodificarMuestreado(incrustada, 720)?.let { imgPortadaMusica.setImageBitmap(it) } } catch (_: Throwable) { }
                }
                foto(urlGrande, { b -> if (portadaMusicaUrl == urlGrande) imgPortadaMusica.setImageBitmap(b) }) {
                    // Si falló (memoria/red local al arrancar), no se marca como cargada: se reintenta una vez.
                    if (portadaMusicaUrl == urlGrande && imgPortadaMusica.drawable == null) {
                        portadaMusicaUrl = ""
                        main.postDelayed({
                            if (!isDestroyed && ::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) {
                                (resuelto?.pista ?: cola.getOrNull(idx))?.let { mostrarDatosPortada(it) }
                            }
                        }, 800L)
                    }
                }
                if (urlGrande != urlBase) foto(urlBase, { b -> if (portadaMusicaUrl == urlGrande && imgPortadaMusica.drawable == null) imgPortadaMusica.setImageBitmap(b) })
            }
        }
    }

    private fun aplicarPreviaEnCola() {
        val p = previaDwellPista ?: return
        if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE && modoColaMusica) {
            mostrarDatosPortada(p)
        }
    }

    private fun pintarColaMusica() {
        listaColaMus.removeAllViews()
        indicadoresCola.clear()
        val d = resources.displayMetrics.density
        val items = if (cola.isNotEmpty()) cola else listOfNotNull(resuelto?.pista)
        if (items.isEmpty()) {
            listaColaMus.addView(TextView(this).apply { text = "La cola está vacía."; setTextColor(0x99FFFFFF.toInt()); textSize = 15f; setPadding(dp(8), dp(12), dp(8), dp(12)) })
            return
        }
        var focoActual: View? = null
        if (items.any { it.titulo.isBlank() && !it.esLocal }) resolverMetadatosCola()
        items.forEachIndexed { i, p0 ->
            val p = TvFlujo.completarEnCache(p0)
            val esActual = i == idx
            val fila = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isFocusableInTouchMode = true; isClickable = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(0x33FFFFFF); cornerRadius = 12 * d; setStroke(dp(2), acento) })
                    addState(intArrayOf(), GradientDrawable().apply { setColor(if (esActual) 0x22FFFFFF else Color.TRANSPARENT); cornerRadius = 12 * d })
                }
            }
            // Carátula de cada fila de la cola (local LAN incluida): sin ella la cola local salía negra.
            val miniCola = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply { setColor(0xFF1A2028.toInt()); cornerRadius = dp(8).toFloat() }
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat()) }
                }
            }
            fila.addView(miniCola, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })
            ponerImagen(miniCola, p.id, p.miniatura ?: "")
            if (esActual) {
                val ind = IndicadorSonandoView(this, acento).apply { animar(ctl?.isPlaying == true && !rendimiento) }
                indicadoresCola += ind
                fila.addView(ind, LinearLayout.LayoutParams(dp(22), dp(18)).apply { marginEnd = dp(12) })
            } else {
                fila.addView(TextView(this).apply {
                    text = "${i + 1}"; setTextColor(0x88FFFFFF.toInt()); textSize = 14f; gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = tituloCola(p); setTextColor(if (esActual) acento else Color.WHITE)
                textSize = 16f; typeface = if (esActual) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            if (p.artistaYAlbum.isNotBlank() || p.duracionSeg > 0) {
                val dur = if (p.duracionSeg > 0) tiempo(p.duracionSeg * 1000L) else ""
                col.addView(TextView(this).apply {
                    text = listOfNotNull(p.artistaYAlbum.takeIf { it.isNotBlank() }, dur.takeIf { it.isNotBlank() }).joinToString(" · ")
                    setTextColor(0x99FFFFFF.toInt()); textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                })
            }
            fila.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // Selección sostenida (~2 s) al dejar el foco quieto en otra canción, y pulsación sostenida (~2 s) de OK para poner a continuación
            fila.setOnFocusChangeListener { _, tieneFoco ->
                main.removeCallbacks(previaDwellRun)
                if (tieneFoco) {
                    previaDwellPista = p
                    main.postDelayed(previaDwellRun, 2000L)
                } else {
                    resuelto?.pista?.let { mostrarDatosPortada(it) }
                }
            }
            var okAbajoEn = 0L
            var largoConsumido = false
            fila.setOnKeyListener { _, keyCode, ev ->
                if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
                if (ev.action == KeyEvent.ACTION_DOWN) {
                    if (ev.repeatCount == 0) { okAbajoEn = SystemClock.uptimeMillis(); largoConsumido = false }
                    else if (!largoConsumido && okAbajoEn > 0L && SystemClock.uptimeMillis() - okAbajoEn >= 1800L) {
                        largoConsumido = true
                        if (i != idx && i in cola.indices) {
                            val m = cola.toMutableList()
                            val elegida = m.removeAt(i)
                            val dest = if (i < idx) idx else (idx + 1).coerceAtMost(m.size)
                            m.add(dest, elegida)
                            if (i < idx) idx--
                            cola = m
                            actualizarBotones()
                            pintarColaMusica()
                            tvColaEstado.text = "Puesta a continuación: ${elegida.titulo.take(28)}"
                        } else {
                            cambiarModoMusica(cola = false)
                        }
                    }
                    true
                } else if (ev.action == KeyEvent.ACTION_UP) {
                    if (!largoConsumido) {
                        if (esActual) cambiarModoMusica(cola = false)
                        else { cargar(i); cambiarModoMusica(cola = false) }
                    }
                    okAbajoEn = 0L
                    true
                } else false
            }
            fila.setOnClickListener {
                if (esActual) cambiarModoMusica(cola = false)
                else { cargar(i); cambiarModoMusica(cola = false) }
            }
            if (esActual) focoActual = fila
            listaColaMus.addView(fila, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
        }
        focoActual?.let { scrollColaMus.post { scrollColaMus.smoothScrollTo(0, maxOf(0, it.top - dp(60))) } }
    }

    private fun limpiarLetraVisual() {
        letraGen++
        tradGen++
        letraDeId = ""
        lineasLetra = emptyList()
        textosLetraActual = emptyList()
        tradsLetraActual = emptyList()
        resultadoLetraActual = null
        idxLineaLetra = -1
        vistasLetra.clear()
        vistasTradLetra.clear()
        if (::listaLetra.isInitialized) listaLetra.removeAllViews()
        if (::btnTradLetra.isInitialized) { btnTradLetra.visibility = View.GONE; btnTradLetra.text = "Doble línea" }
        if (::tvLetraEstado.isInitialized) tvLetraEstado.text = "Cargando canción…"
        if (::scrollLetra.isInitialized) scrollLetra.scrollTo(0, 0)
    }

    private fun extraerTituloYArtista(p: TvFlujo.Pista): Pair<String, String> {
        // Música local: la etiqueta ya dice título y artista exactos; no se le quita «Topic»/«VEVO» ni se parte
        // el título, salvo que el artista falte (o sea «Desconocido») y el título traiga «Artista - Título».
        if (p.esLocal) {
            val tituloLocal = TvFlujo.limpio(p.titulo)
            val artistaLocal = TvFlujo.limpio(p.canal)
            if (artistaLocal.isNotBlank() && !artistaLocal.equals("Desconocido", ignoreCase = true)) return tituloLocal to artistaLocal
            val partes = tituloLocal.split(Regex("\\s+(?:—|–|-)\\s+"), limit = 2)
            return if (partes.size == 2 && partes[0].isNotBlank() && partes[1].isNotBlank())
                partes[1].trim() to partes[0].trim()
            else tituloLocal to artistaLocal
        }
        var titulo = p.titulo
        var artista = p.canal.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").replace(Regex("VEVO$", RegexOption.IGNORE_CASE), "").trim()
        if (artista.isBlank()) {
            val pt = titulo.split(Regex("\\s+(?:—|–|-)\\s+"), limit = 2)
            if (pt.size == 2) { artista = pt[0].trim(); titulo = pt[1].trim() }
        }
        return titulo to artista
    }

    /**
     * Clave de letra y de caché: en la fuente, su id; en música local, sus metadatos (artista|título|duración),
     * estables aunque cambien la IP o el token de la red de la casa entre sesiones.
     */
    private fun claveLetra(p: TvFlujo.Pista): String {
        if (!p.esLocal) return p.id
        val (titulo, artista) = extraerTituloYArtista(p)
        return "local:" + artista.lowercase() + "|" + titulo.lowercase() + "|" + p.duracionSeg
    }

    private fun aPistaLetra(p: TvFlujo.Pista, durOverride: Double = 0.0): Letras.PistaLetra? {
        if (p.id.isBlank() || p.esShort) return null
        val (titulo, artista) = extraerTituloYArtista(p)
        if (titulo.isBlank() || Letras.esTituloGenerico(titulo)) return null
        val dur = when {
            durOverride > 0.0 -> durOverride
            p.duracionSeg > 0L -> p.duracionSeg.toDouble()
            else -> 0.0
        }
        // La letra se busca por metadatos (título/artista/duración); una local no tiene videoId de la fuente
        return Letras.PistaLetra(clave = claveLetra(p), titulo = titulo, artista = artista, durSeg = dur,
            videoId = if (p.esLocal) "" else p.id)
    }

    /** Precarga en segundo plano (canción actual y siguiente de la cola) con doble línea sincronizada para entrar al instante. */
    private fun precargarLetraMusica(p: TvFlujo.Pista, durOverride: Double = 0.0) {
        val actualL = aPistaLetra(p, durOverride) ?: return
        val clave = claveLetra(p)
        val cache = letrasDobleCache[clave]
        if (cache != null && cache.tieneTraduccion) return
        if (!letrasEnCurso.add(clave)) return
        val sigL = cola.getOrNull(idx + 1)?.takeIf { claveLetra(it) != clave }?.let { aPistaLetra(it) }
        val prefsLetras = TvFlujo.prefsPerfil(this, "letras")
        Letras.precargarCola(
            actual = actualL,
            siguiente = sigL,
            destino = "es",
            incluirTraduccion = true,
            prefs = prefsLetras
        ) { res ->
            main.post {
                letrasEnCurso.remove(clave)
                if (isFinishing || isDestroyed || soltado) return@post
                if (res != null || durOverride > 0.0) letrasDobleCache[clave] = res
                if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE && letraDeId == clave) {
                    pintarResultadoDoble(res)
                }
            }
        }
    }

    private fun cargarLetraMusica(p: TvFlujo.Pista) {
        if (resuelto == null || p.titulo.isBlank() || Letras.esTituloGenerico(p.titulo)) {
            limpiarLetraVisual()
            if (::tvLetraEstado.isInitialized) tvLetraEstado.text = "Sin letra"
            return
        }
        val clave = claveLetra(p)
        val dur = p.duracionSeg.takeIf { it > 0L }?.toDouble()
            ?: (ctl?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }?.div(1000.0) ?: 0.0)
        val cachedNow = letrasDobleCache[clave]
        if (clave == letraDeId && (lineasLetra.isNotEmpty() || textosLetraActual.isNotEmpty()) && cachedNow?.tieneTraduccion == true) return
        letraDeId = clave
        val g = ++letraGen
        tradGen++
        val prefsLetras = TvFlujo.prefsPerfil(this, "letras")
        val enCache = cachedNow ?: Letras.enCacheDoble(clave, "es", prefsLetras, exigirTraduccion = false)
        if (enCache != null) {
            letrasDobleCache[clave] = enCache
            pintarResultadoDoble(enCache)
            if (enCache.tieneTraduccion) return
        } else {
            lineasLetra = emptyList()
            textosLetraActual = emptyList()
            tradsLetraActual = emptyList()
            resultadoLetraActual = null
            idxLineaLetra = -1
            vistasLetra.clear()
            vistasTradLetra.clear()
            listaLetra.removeAllViews()
            btnTradLetra.visibility = View.GONE
            tvLetraEstado.text = "Buscando letra…"
        }
        val actualL = aPistaLetra(p, dur) ?: run {
            if (::tvLetraEstado.isInitialized) tvLetraEstado.text = "Sin letra"
            return
        }
        val sigL = cola.getOrNull(idx + 1)?.takeIf { claveLetra(it) != clave }?.let { aPistaLetra(it) }
        letrasEnCurso.add(clave)
        Letras.precargarCola(
            actual = actualL,
            siguiente = sigL,
            destino = "es",
            incluirTraduccion = true,
            prefs = prefsLetras
        ) { res ->
            main.post {
                letrasEnCurso.remove(clave)
                if (isFinishing || isDestroyed || soltado) return@post
                if (res != null || dur > 0.0) letrasDobleCache[clave] = res
                if (g != letraGen || letraDeId != clave) return@post
                pintarResultadoDoble(res)
            }
        }
    }

    private fun pintarResultadoDoble(res: Letras.ResultadoDoble?) {
        if (res == null) {
            resultadoLetraActual = null
            lineasLetra = emptyList()
            textosLetraActual = emptyList()
            tradsLetraActual = emptyList()
            vistasLetra.clear()
            vistasTradLetra.clear()
            listaLetra.removeAllViews()
            idxLineaLetra = -1
            scrollLetra.scrollTo(0, 0)
            btnTradLetra.visibility = View.GONE
            tvLetraEstado.text = "Sin letra"
            listaLetra.addView(TextView(this).apply {
                text = "No se encontró letra para esta canción."; setTextColor(0x99FFFFFF.toInt()); textSize = 16f
                setPadding(dp(4), dp(12), dp(4), dp(12))
            })
            return
        }
        resultadoLetraActual = res
        val mismasSinc = res.lineas.isNotEmpty() &&
            lineasLetra.size == res.lineas.size &&
            lineasLetra.indices.all { lineasLetra[it].original == res.lineas[it].original }
        if (mismasSinc) {
            lineasLetra = res.lineas
            tradsLetraActual = res.lineas.map { it.traduccion }
            tvLetraEstado.text = if (res.tieneTraduccion) "Sincronizada · Doble línea" else "Sincronizada"
            aplicarTraduccionEnVistas(tradsLetraActual)
            ctl?.takeIf { pistaCoincideConReproductor(it) }?.currentPosition?.let { actualizarLineaLetra(it, forzar = true) }
            return
        }

        listaLetra.removeAllViews()
        vistasLetra.clear()
        vistasTradLetra.clear()
        idxLineaLetra = -1
        scrollLetra.scrollTo(0, 0)

        fun agregarFila(orig: String, trad: String, sincLinea: Boolean) {
            val tv = TextView(this).apply {
                text = orig
                setTextColor(if (sincLinea) 0x77FFFFFF else 0xE6FFFFFF.toInt())
                textSize = if (sincLinea) 18f else 17f
                setPadding(dp(6), dp(8), dp(6), dp(2))
                setLineSpacing(0f, 1.15f)
            }
            val mostrarTrad = tradActivaMusica && trad.isNotBlank() && !trad.trim().equals(orig.trim(), ignoreCase = true)
            val tvTrad = TextView(this).apply {
                text = trad
                setTextColor(0x99BFD0E0.toInt())
                textSize = 14f
                setPadding(dp(6), dp(0), dp(6), dp(8))
                setLineSpacing(0f, 1.1f)
                visibility = if (mostrarTrad) View.VISIBLE else View.GONE
            }
            vistasLetra += tv
            vistasTradLetra += tvTrad
            listaLetra.addView(tv)
            listaLetra.addView(tvTrad)
        }

        if (res.lineas.isNotEmpty()) {
            lineasLetra = res.lineas
            textosLetraActual = res.lineas.map { it.original }
            tradsLetraActual = res.lineas.map { it.traduccion }
            // Regla 3: nunca mostrar nombres de servicios o fuentes de terceros en la pantalla
            tvLetraEstado.text = if (res.tieneTraduccion) "Sincronizada · Doble línea" else "Sincronizada"
            for (ln in res.lineas) agregarFila(ln.original, ln.traduccion, sincLinea = true)
            btnTradLetra.visibility = View.VISIBLE
            actualizarBotonTrad()
            ctl?.takeIf { pistaCoincideConReproductor(it) }?.currentPosition?.let { actualizarLineaLetra(it, forzar = true) }
        } else {
            lineasLetra = emptyList()
            val planas = res.letra.plana.lines().filter { it.isNotBlank() }
            textosLetraActual = planas
            tradsLetraActual = planas.indices.map { i -> res.traduccionPlana.getOrNull(i).orEmpty() }
            tvLetraEstado.text = if (res.tieneTraduccion && planas.isNotEmpty()) "Doble línea" else "Letra"
            planas.forEachIndexed { i, ln -> agregarFila(ln, tradsLetraActual.getOrNull(i).orEmpty(), sincLinea = false) }
            btnTradLetra.visibility = if (planas.isNotEmpty()) View.VISIBLE else View.GONE
            actualizarBotonTrad()
        }
    }

    private fun actualizarBotonTrad() {
        val hayTrad = tradsLetraActual.any { it.isNotBlank() }
        val activa = tradActivaMusica && hayTrad
        btnTradLetra.text = when {
            hayTrad && activa -> "Doble línea"
            hayTrad -> "Solo original"
            else -> "Traducir"
        }
        btnTradLetra.setTextColor(if (activa) acento else cp.texto)
    }

    private fun aplicarTraduccionEnVistas(trad: List<String>?) {
        tradsLetraActual = trad.orEmpty()
        val activa = tradActivaMusica && tradsLetraActual.any { it.isNotBlank() }
        actualizarBotonTrad()
        vistasTradLetra.forEachIndexed { idx, tv ->
            val linea = tradsLetraActual.getOrNull(idx).orEmpty()
            val orig = textosLetraActual.getOrNull(idx).orEmpty()
            tv.text = linea
            tv.visibility = if (activa && linea.isNotBlank() && !linea.trim().equals(orig.trim(), ignoreCase = true)) View.VISIBLE else View.GONE
        }
    }

    private fun alternarTraduccionLetra() {
        if (textosLetraActual.isEmpty()) return
        if (tradActivaMusica && tradsLetraActual.any { it.isNotBlank() }) {
            tradActivaMusica = false
            aplicarTraduccionEnVistas(tradsLetraActual)
            return
        }
        tradActivaMusica = true
        if (tradsLetraActual.any { it.isNotBlank() }) {
            aplicarTraduccionEnVistas(tradsLetraActual)
            return
        }
        val res = resultadoLetraActual ?: return
        iniciarTraduccionMusica(res.letra)
    }

    private fun iniciarTraduccionMusica(letra: Letras.Letra) {
        val idCancion = letraDeId
        if (idCancion.isBlank()) return
        val gTrad = ++tradGen
        btnTradLetra.text = "Traduciendo…"
        Thread {
            val res = try { Letras.prepararTraduccion(letra, "es", forzarTraducir = true) } catch (_: Throwable) { null }
            main.post {
                if (isFinishing || isDestroyed || soltado || gTrad != tradGen || letraDeId != idCancion) return@post
                if (res == null || !res.tieneTraduccion) {
                    actualizarBotonTrad()
                    tvLetraEstado.text = if (lineasLetra.isNotEmpty()) "Sincronizada" else "Letra"
                    return@post
                }
                letrasDobleCache[idCancion] = res
                pintarResultadoDoble(res)
            }
        }.start()
    }

    private fun actualizarLineaLetra(posMs: Long, forzar: Boolean = false) {
        if (lineasLetra.isEmpty() || vistasLetra.isEmpty()) return
        val tSeg = posMs / 1000.0 + Letras.ADELANTO
        val nuevo = Letras.lineaDobleActual(lineasLetra, tSeg)
        if (nuevo == idxLineaLetra && !forzar) return
        val viejo = idxLineaLetra
        idxLineaLetra = nuevo
        if (viejo in vistasLetra.indices) {
            vistasLetra[viejo].setTextColor(0x77FFFFFF)
            vistasLetra[viejo].typeface = Typeface.DEFAULT
            vistasLetra[viejo].textSize = 18f
            vistasTradLetra.getOrNull(viejo)?.apply {
                setTextColor(0x88BFD0E0.toInt())
                typeface = Typeface.DEFAULT
                textSize = 14f
            }
        }
        if (nuevo in vistasLetra.indices) {
            val v = vistasLetra[nuevo]
            v.setTextColor(Color.WHITE)
            v.typeface = Typeface.DEFAULT_BOLD
            v.textSize = 21f
            val vT = vistasTradLetra.getOrNull(nuevo)?.apply {
                setTextColor(0xFFE6EEF6.toInt())
                typeface = Typeface.DEFAULT_BOLD
                textSize = 16f
            }
            scrollLetra.post {
                val alto = scrollLetra.height
                val fin = if (vT != null && vT.visibility == View.VISIBLE) vT.bottom else v.bottom
                val centro = (v.top + fin) / 2
                if (alto > 0) scrollLetra.smoothScrollTo(0, maxOf(0, centro - alto / 2))
            }
        }
    }

    /** Barritas animadas propias de SOP para indicar la canción que suena ahora en la cola. */
    private class IndicadorSonandoView(ctx: Context, private val acento: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = acento }
        private val r = RectF()
        private var fase = 0f
        private var animando = false
        private val anim = android.animation.ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = 900L; repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { fase = it.animatedValue as Float; invalidate() }
        }
        fun animar(si: Boolean) {
            if (si == animando) return
            animando = si
            if (si) anim.start() else { anim.cancel(); invalidate() }
        }
        override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val bw = w / 7f; val gap = bw
            val altas = floatArrayOf(0.55f, 0.95f, 0.4f, 0.8f)
            val offsets = floatArrayOf(0f, 1.4f, 2.7f, 0.7f)
            for (i in 0 until 4) {
                val frac = if (animando) 0.28f + 0.72f * ((kotlin.math.sin((fase + offsets[i]).toDouble()).toFloat() + 1f) / 2f) else altas[i]
                val bh = h * frac
                val x = i * (bw + gap)
                r.set(x, h - bh, x + bw, h)
                canvas.drawRoundRect(r, bw / 2f, bw / 2f, p)
            }
        }
    }

    private fun esDe(v: View, padre: ViewGroup): Boolean {
        var p: android.view.ViewParent? = v.parent
        while (p != null) { if (p === padre) return true; p = p.parent }
        return false
    }

    // ---------------------------------------------------------------- vigías y ciclo de vida

    private val tickMemoria = object : Runnable {
        override fun run() {
            val c = ctl ?: return
            if (c.isPlaying) {
                bufUltimoMs = maxOf(0L, c.bufferedPosition - c.currentPosition)
                val calidad = if (alto > 0) "${alto}p" else null
                try {
                    if (VigiaMemoria.muestrear(this@TvReproductorActivity, calidad)) {
                        val mb = imagenes.size() / (1024 * 1024)
                        imagenes.evictAll()
                        VigiaMemoria.registrarAlivio(this@TvReproductorActivity, calidad, "las miniaturas de «A continuación» ($mb MB)")
                    }
                } catch (_: Throwable) { }
            }
            main.postDelayed(this, 10_000)
        }
    }

    private fun esMusicaActual(): Boolean {
        if (esShorts) return false
        val p = resuelto?.pista ?: cola.getOrNull(idx)
        if (p != null && p.esLocal) return p.esMusica
        return esSesionMusica || (p?.esMusica == true) || (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE)
    }

    private fun debeSeguirMusicaEnFondo(): Boolean =
        debeSeguirMusicaEnFondo(
            esAvanzado = true,
            esTv = Tv.esTv(this),
            esMusica = esMusicaActual(),
            esShort = esShorts,
            playWhenReady = ctl?.playWhenReady == true
        )

    private fun registrarSiguienteServicioTv() {
        if (!Tv.esTv(this) || !esMusicaActual()) return
        ReproductorService.alSiguiente = {
            main.post { if (!soltado && !isFinishing && !isDestroyed) siguiente() }
        }
    }

    private fun actualizarWidgetMusicaTv(reproduciendoOverride: Boolean? = null) {
        if (!Tv.esTv(this) || !WidgetMusica.disponibleTv(this)) return
        if (esShorts || !esMusicaActual()) return
        val p = resuelto?.pista ?: cola.getOrNull(idx) ?: return
        // Local también va a «Ahora suena»: su id guardado es la URL LAN (al tocarla, si el reproductor sigue vivo se restaura).
        if (p.id.isBlank() && p.urlLocal.isNullOrBlank()) return
        val c = ctl
        val repr = reproduciendoOverride ?: (c?.isPlaying == true || c?.playWhenReady == true)
        val pos = (c?.currentPosition ?: 0L).coerceAtLeast(0L)
        val dur = (c?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: (p.duracionSeg * 1000L)).coerceAtLeast(0L)
        val mini = p.miniatura?.takeIf { it.isNotBlank() } ?: if (p.urlLocal.isNullOrBlank() && !p.id.startsWith("http")) "https://i.ytimg.com/vi/${p.id}/hqdefault.jpg" else ""
        WidgetMusica.actualizarMusicaTv(
            ctx = this,
            id = p.urlLocal?.takeIf { it.isNotBlank() } ?: p.id,
            titulo = p.titulo.ifBlank { tvTitulo.text?.toString().orEmpty() },
            canal = p.artistaYAlbum.ifBlank { tvCanal.text?.toString().orEmpty() },
            miniatura = mini,
            reproduciendo = repr,
            posicionMs = pos,
            duracionMs = dur,
            listaId = listaId
        )
    }

    private fun limpiarWidgetMusicaTvSiToca() {
        if (!Tv.esTv(this)) return
        val actual = instanciaActual?.get()
        if (actual != null && actual !== this) return
        if (WidgetMusica.disponibleTv(this)) WidgetMusica.limpiarMusicaTv(this)
    }

    override fun onStart() {
        super.onStart()
        if ((enSegundoPlanoMusica || minimizadoEnFondo) && !soltado) {
            enSegundoPlanoMusica = false
            minimizadoEnFondo = false
            TvActivity.actualizarMiniRepro(false)
            main.removeCallbacks(tickFondoMusica)
            ctl?.let { if (::vista.isInitialized) vista.player = ReproductorSeguro.paraVista(it) }
            if (Iluminacion.activa(TvFlujo.prefsPerfil(this, "ajustes")) && !rendimiento && luz == null) encenderIluminacion()
            if (::capaMusica.isInitialized && capaMusica.visibility == View.VISIBLE) {
                main.removeCallbacks(tickMusica)
                main.post(tickMusica)
            }
            programarAmbienteMar()
        }
    }

    override fun onResume() {
        super.onResume()
        if (resuelto != null) pintarAcciones()
    }

    private var soltado = false

    /** Suelta superficie, reproductor y cachés antes de volver a TvActivity (Frente R: evita solapamiento con el WebView en 128 MB). */
    private fun soltarReproductor() {
        if (soltado) return
        soltado = true
        if (BuildConfig.ENSAYO_OFICIAL && EnsayoOficial.activo()) {
            EnsayoOficial.cerrar(if (::vista.isInitialized) vista else null, ctl)
        }
        enSegundoPlanoMusica = false
        minimizadoEnFondo = false
        TvActivity.actualizarMiniRepro(false)
        apuntarEstable()
        apuntarIluminacion()
        luz?.parar()
        luz = null
        gen++
        prefsSeguidos?.unregisterOnSharedPreferenceChangeListener(escuchaSeguidos)
        prefsSeguidos = null
        main.removeCallbacksAndMessages(null)
        marTormentoso?.let { it.animate().cancel(); it.visibility = View.GONE }
        for (ind in indicadoresCola) ind.animar(false)
        indicadoresCola.clear()
        letrasDobleCache.clear()
        val actual = instanciaActual?.get()
        if (Tv.esTv(this) && (actual == null || actual === this)) {
            ReproductorService.alSiguiente = null
        }
        limpiarWidgetMusicaTvSiToca()
        ctl?.let { c ->
            try { c.removeListener(escucha); c.stop(); c.clearMediaItems(); previos?.devolver(c) } catch (_: Throwable) { }
        }
        ctl = null
        if (::vista.isInitialized) vista.player = null
        futuro?.let { MediaController.releaseFuture(it) }
        futuro = null
        if (::subs.isInitialized) subs.setCues(emptyList())
        resuelto = null
        cola = emptyList()
        todosLosComentarios.clear()
        hilosImagenes.shutdownNow()
        imagenes.evictAll()
        delCanal.clear(); mixes.clear(); pidiendoCanales.clear(); pidiendoMixes.clear()
        TvFlujo.limpiarPreResueltos()
        VigiaTvNueva.guardarYa()
    }

    override fun finish() {
        soltarReproductor()
        super.finish()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isFinishing) {
            if (debeSeguirMusicaEnFondo() || (minimizadoEnFondo)) {
                if (debeSeguirMusicaEnFondo()) enSegundoPlanoMusica = true
                if (::vista.isInitialized) vista.player = null
                luz?.parar()
                luz = null
                main.removeCallbacks(ambienteMarRun)
                salirAmbienteMar()
                main.removeCallbacks(tickMusica)
                main.removeCallbacks(tick)
                if (enSegundoPlanoMusica) {
                    registrarSiguienteServicioTv()
                    actualizarWidgetMusicaTv()
                    main.removeCallbacks(tickFondoMusica)
                    main.postDelayed(tickFondoMusica, 10_000L)
                }
                return
            }
            finish()
        }
    }

    override fun onDestroy() {
        if (Renovador.alRenovar === alRenovar) Renovador.alRenovar = null
        // Si otro reproductor ya tomó el relevo (un Short de una lista pasa a los Shorts, E-045), este no avisa que se cerró
        val eraElActual = instanciaActual?.get() === this
        if (eraElActual) instanciaActual = null
        soltarReproductor()
        if (eraElActual) TvActivity.alCerrarReproductor()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- piezas

    /** Botón de texto del mensaje de fallo o espera (Reintentar, Bajar calidad, Volver); enfocado, con el anillo del acento de SOP. */
    private class BotonTv(ctx: Context, nombre: String, cp: ColoresPanel, alPulsar: () -> Unit) : TextView(ctx) {
        init {
            val d = ctx.resources.displayMetrics.density
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            minimumWidth = (96 * d).toInt()
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setColor(cp.foco); cornerRadius = 14 * d; setStroke((3 * d).toInt(), cp.acento)
                })
                addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 14 * d })
            }
            text = nombre
            setTextColor(cp.texto)
            textSize = 17f
            setOnClickListener { alPulsar() }
        }
    }

    /**
     * Botón redondo de los controles, como los del reproductor de YouTube en TV: solo el icono, y el nombre sale encima mientras
     * está enfocado (hallazgo (a): siempre se ve qué es cada uno). Enfocado, el foco de SOP (tinte suave y anillo del acento,
     * como en la interfaz) y un poco más grande. Encendido (Me gusta dado, una calidad fijada…), icono y fondo con el acento.
     * [grande]: Reproducir/Pausa, algo mayor que los demás.
     */
    private class BotonRedondo(ctx: Context, private var icono: Int, nombre: String, private val acento: Int,
                               private val alEnfocar: (BotonRedondo, Boolean) -> Unit, grande: Boolean = false,
                               /** Con su texto en vez de icono, en una píldora (Suscribirse). */
                               val esTexto: Boolean = false,
                               alPulsar: () -> Unit) : FrameLayout(ctx) {
        var nombre: String = nombre
            private set
        val lado: Int
        private val img = ImageView(ctx)
        private var encendido = false
        private val fondo = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(FONDO) }
        private val fondoFoco = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(FONDO_FOCO) }
        private val etiqueta = TextView(ctx)

        init {
            val d = ctx.resources.displayMetrics.density
            lado = ((if (grande) 52 else 44) * d).toInt()
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = nombre
            fondoFoco.setStroke((3 * d).toInt(), acento)
            if (esTexto) for (g in listOf(fondo, fondoFoco)) { g.shape = GradientDrawable.RECTANGLE; g.cornerRadius = lado / 2f }
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), fondoFoco)
                addState(intArrayOf(), fondo)
            }
            if (esTexto) {
                etiqueta.text = nombre; etiqueta.textSize = 15f; etiqueta.typeface = Typeface.DEFAULT_BOLD
                etiqueta.gravity = Gravity.CENTER; etiqueta.maxLines = 1
                etiqueta.setPadding((18 * d).toInt(), 0, (18 * d).toInt(), 0)
                addView(etiqueta, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
                pintarPildora()
            } else {
                img.setImageResource(icono)
                img.setColorFilter(Color.WHITE)
                val i = ((if (grande) 28 else 22) * d).toInt()
                addView(img, LayoutParams(i, i, Gravity.CENTER))
            }
            setOnClickListener { alPulsar() }
            setOnFocusChangeListener { _, si ->
                alEnfocar(this, si)
            }
        }

        fun cambiar(icono: Int, nombre: String) {
            if (nombre == this.nombre) return
            this.nombre = nombre
            contentDescription = nombre
            if (esTexto) etiqueta.text = nombre
            else if (icono != this.icono) { this.icono = icono; img.setImageResource(icono) }
            if (isFocused) alEnfocar(this, true)
        }

        /** El botón del canal: la foto del canal, redonda, en lugar del icono (sin foto, vuelve el icono). */
        fun foto(b: Bitmap?) {
            val d = resources.displayMetrics.density
            if (b == null) {
                img.setImageResource(icono); img.setColorFilter(if (encendido) acento else Color.WHITE)
                img.layoutParams = (img.layoutParams as LayoutParams).apply { width = (22 * d).toInt(); height = (22 * d).toInt() }
                return
            }
            img.clearColorFilter()
            img.setImageDrawable(androidx.core.graphics.drawable.RoundedBitmapDrawableFactory.create(resources, b).apply { isCircular = true })
            img.layoutParams = (img.layoutParams as LayoutParams).apply { width = lado - (6 * d).toInt(); height = lado - (6 * d).toInt() }
        }

        /** Sin suscribir, clara y destacada (en SOP, plateada); suscrito, discreta. */
        private fun pintarPildora() {
            fondo.setColor(if (encendido) FONDO else if (false) (0xF2 shl 24) or Edicion.ACENTO_RGB else 0xF2FFFFFF.toInt())
            fondoFoco.setColor(if (encendido) FONDO_FOCO else Color.WHITE)
            etiqueta.setTextColor(if (encendido) Color.WHITE else Color.BLACK)
        }

        fun activo(si: Boolean) {
            if (si == encendido) return
            encendido = si
            if (esTexto) { pintarPildora(); return }
            img.setColorFilter(if (si) acento else Color.WHITE)
            val tinte = (acento and 0x00FFFFFF) or 0x47000000
            fondo.setColor(if (si) tinte else FONDO)
            fondoFoco.setColor(if (si) tinte else FONDO_FOCO)
        }

        private companion object {
            const val FONDO = 0x24FFFFFF
            const val FONDO_FOCO = 0x40FFFFFF
        }
    }

    /** Un comentario en su panel: la foto, «autor · fecha», el texto y «Me gusta · respuestas»; enfocado, con el anillo del acento. */
    private class FilaComentario(ctx: Context, c: TvFlujo.Comentario, indice: Int, cp: ColoresPanel, alEnfocar: (Int) -> Unit) : LinearLayout(ctx) {
        private val av = ImageView(ctx)
        init {
            val d = ctx.resources.displayMetrics.density
            fun px(v: Int) = (v * d).toInt()
            orientation = HORIZONTAL
            isFocusable = true; isFocusableInTouchMode = true
            setPadding(px(12), px(12), px(14), px(12))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(cp.foco); cornerRadius = 12 * d; setStroke(px(3), cp.acento) })
                addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 12 * d })
            }
            av.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(cp.foco) }
            addView(av, LayoutParams(px(36), px(36)))
            val col = LinearLayout(ctx).apply { orientation = VERTICAL }
            col.addView(TextView(ctx).apply {
                text = listOfNotNull(if (c.fijado) "Fijado" else null, c.autor.ifBlank { null }, c.fecha?.ifBlank { null }).joinToString(" · ")
                setTextColor(cp.suave); textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            col.addView(TextView(ctx).apply {
                text = c.texto; setTextColor(cp.texto); textSize = 16f; maxLines = 12; ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.1f)
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(3) })
            val pie = listOfNotNull(
                if (c.meGusta > 0) TvInicio.compacto(c.meGusta.toLong()) + " Me gusta" else null,
                if (c.respuestas > 0) "${c.respuestas} " + if (c.respuestas == 1) "respuesta" else "respuestas" else null,
                if (c.corazon) "Le encantó al canal" else null
            ).joinToString(" · ")
            if (pie.isNotBlank()) col.addView(TextView(ctx).apply { text = pie; setTextColor(cp.suave); textSize = 13f },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
            addView(col, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(12) })
            setOnFocusChangeListener { _, si -> if (si) alEnfocar(indice) }
        }

        fun foto(b: Bitmap) {
            av.setImageDrawable(androidx.core.graphics.drawable.RoundedBitmapDrawableFactory.create(resources, b).apply { isCircular = true })
        }
    }

    /**
     * Los colores de los paneles: los de las hojas del teléfono con el tema del perfil (Claro: superficie clara y texto azul
     * marino; Gris oscuro: superficie casi negra y texto claro). Enfocado, el tinte suave del acento y su anillo, como en la TV.
     */
    private class ColoresPanel(val fondo: Int, val texto: Int, val suave: Int, val acento: Int) {
        val foco: Int get() = (acento and 0x00FFFFFF) or 0x1F000000
    }

    /**
     * La fila de los controles, en tres grupos como en YouTube en TV: la izquierda pegada a su borde, la derecha al otro y la del
     * centro centrada en la pantalla. Si el grupo de la derecha (o el de la izquierda) crece tanto que llegaría a pisarla, la del
     * centro se corre lo justo para dejar un hueco entre los dos (SOP, 2026-12-07: «los botones se pisan»; con Siguiente y
     * los siete de la derecha, Me gusta caía encima de Siguiente).
     */
    private class FilaControles(ctx: Context) : LinearLayout(ctx) {
        private val hueco = (20 * ctx.resources.displayMetrics.density).toInt()

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val ancho = MeasureSpec.getSize(wSpec)
            val libre = MeasureSpec.makeMeasureSpec(maxOf(0, ancho - paddingLeft - paddingRight), MeasureSpec.AT_MOST)
            var alto = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) continue
                c.measure(libre, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                alto = maxOf(alto, c.measuredHeight)
            }
            setMeasuredDimension(ancho, resolveSize(alto + paddingTop + paddingBottom, hSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (childCount < 3) { super.onLayout(changed, l, t, r, b); return }
            val ancho = r - l; val alto = b - t
            val izq = getChildAt(0); val cen = getChildAt(1); val der = getChildAt(2)
            fun poner(v: View, x: Int) { val y = (alto - v.measuredHeight) / 2; v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) }
            fun ve(v: View) = v.visibility != View.GONE && v.measuredWidth > 0
            poner(izq, paddingLeft)
            val xDer = ancho - paddingRight - der.measuredWidth
            poner(der, xDer)
            val desde = if (ve(izq)) paddingLeft + izq.measuredWidth + hueco else paddingLeft
            val hasta = if (ve(der)) xDer - hueco else ancho - paddingRight
            var x = (ancho - cen.measuredWidth) / 2
            if (x + cen.measuredWidth > hasta) x = hasta - cen.measuredWidth
            if (x < desde) x = desde
            poner(cen, x)
        }
    }

    /** Una fila del panel de un menú: la marca a la izquierda si es la elegida; enfocada, con el anillo del acento. */
    private class FilaOpcion(ctx: Context, texto: String, marcada: Boolean, cp: ColoresPanel, icono: Int? = null, valor: String? = null,
                             alPulsar: () -> Unit) : LinearLayout(ctx) {
        init {
            val d = ctx.resources.displayMetrics.density
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true; isFocusableInTouchMode = true; isClickable = true
            setPadding((10 * d).toInt(), (9 * d).toInt(), (10 * d).toInt(), (9 * d).toInt())
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(cp.foco); cornerRadius = 10 * d; setStroke((2 * d).toInt(), cp.acento) })
                addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 10 * d })
            }
            // En Ajustes, el icono de cada menú; en los demás, la marca de la elegida
            addView(ImageView(ctx).apply {
                if (icono != null) { setImageResource(icono); setColorFilter(cp.texto) }
                else { setImageResource(R.drawable.ic_op_ok); setColorFilter(cp.acento); visibility = if (marcada) View.VISIBLE else View.INVISIBLE }
            }, LayoutParams((19 * d).toInt(), (19 * d).toInt()))
            addView(TextView(ctx).apply {
                text = texto; setTextColor(cp.texto); textSize = 15.5f
                if (marcada) typeface = Typeface.DEFAULT_BOLD
            }, LayoutParams(if (valor != null) LayoutParams.WRAP_CONTENT else 0, LayoutParams.WRAP_CONTENT, if (valor != null) 0f else 1f).apply { marginStart = (10 * d).toInt() })
            if (valor != null) {
                addView(TextView(ctx).apply {
                    text = valor; setTextColor(cp.suave); textSize = 13.5f; gravity = Gravity.END
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (10 * d).toInt() })
                addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_op_chevron_der); setColorFilter(cp.suave) },
                    LayoutParams((16 * d).toInt(), (16 * d).toInt()).apply { marginStart = (4 * d).toInt() })
            }
            setOnClickListener { alPulsar() }
        }
    }

    /**
     * La línea de tiempo: fina y discreta (hallazgo (i)); enfocada, más gruesa y con su botón, e izquierda y derecha la mueven.
     * Los tramos que se saltan (patrocinios) se marcan encima, más claros.
     */
    private class LineaTiempo(ctx: Context, private val acento: Int, tramo: Int) : View(ctx) {
        private var pos = 0L; private var cargado = 0L; private var dur = 0L
        var tramos: List<LongArray> = emptyList()
            set(v) { field = v; invalidate() }
        private val d = ctx.resources.displayMetrics.density
        private val pFondo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
        private val pCargado = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88FFFFFF.toInt() }
        private val pAvance = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = acento }
        private val pTramo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tramo }
        private val pBoton = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val r = RectF()

        fun poner(p: Long, c: Long, total: Long) { pos = p; cargado = c; dur = total; invalidate() }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val alto = (if (isFocused) 7 else 3) * d
            val cy = height / 2f
            val w = width.toFloat()
            fun x(v: Long) = if (dur > 0) (v.toFloat() / dur).coerceIn(0f, 1f) * w else 0f
            r.set(0f, cy - alto / 2, w, cy + alto / 2); canvas.drawRoundRect(r, alto, alto, pFondo)
            r.set(0f, cy - alto / 2, x(cargado), cy + alto / 2); canvas.drawRoundRect(r, alto, alto, pCargado)
            r.set(0f, cy - alto / 2, x(pos), cy + alto / 2); canvas.drawRoundRect(r, alto, alto, pAvance)
            if (dur > 0) for (t in tramos) { r.set(x(t[0]), cy - alto / 2, maxOf(x(t[1]), x(t[0]) + 2 * d), cy + alto / 2); canvas.drawRect(r, pTramo) }
            if (isFocused && dur > 0) {
                canvas.drawCircle(x(pos), cy, 10 * d, pBoton)
                canvas.drawCircle(x(pos), cy, 7 * d, pAvance)
            }
        }
    }
}
