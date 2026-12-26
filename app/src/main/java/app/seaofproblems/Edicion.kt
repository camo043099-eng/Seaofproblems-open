package app.seaofproblems

import android.app.Activity
import android.content.Context
import android.content.Intent
import app.seaofproblems.plus.ColaLabBus
import app.seaofproblems.plus.EstadoAutenticidad
import app.seaofproblems.plus.ProveedorFlacLocalLab
import app.seaofproblems.plus.RegistroFuentesAudio
import app.seaofproblems.plus.SopPlusActivity

object Edicion : ControlesPlus by app.seaofproblems.plus.MandosPlus {
    const val CARPETA_DESCARGAS = "SOP Open"

    // Paleta fresca de la casa (sin negro AMOLED ni azul marino como base general)
    const val SOMBRA_RGB = 0x132844
    const val VELO_RGB = 0x132844
    const val LECHOSO_OSCURO_RGB = 0x203252
    const val ACENTO_RGB = 0x135AB8
    const val GRIS_ONDA_RGB = 0x5B6B8C
    const val RESALTE_RGB = 0x135AB8
    val AVATARES_CANAL = intArrayOf(
        0xFF135AB8.toInt(), 0xFF146497.toInt(), 0xFF3E6C99.toInt(),
        0xFF4F7F73.toInt(), 0xFF5B54C7.toInt(), 0xFF7A6FB0.toInt(),
        0xFF2D7D8A.toInt(), 0xFF3F6E8C.toInt(), 0xFF5C6B8A.toInt()
    )
    const val OLA_QUE_SE_FORMA = false

    fun alArrancar(@Suppress("UNUSED_PARAMETER") ctx: Context) {
        RegistroFuentesAudio.asegurarBase()
    }

    // Ganchos de laboratorio SOP Open
    fun abrirLaboratorio(act: Activity) {
        act.startActivity(Intent(act, SopPlusActivity::class.java))
    }

    fun abrirDetalleLab(act: Activity, uri: String) {
        val pista = ColaLabBus.pistaPorUri(uri) ?: ProveedorFlacLocalLab.buscarPorUri(act, uri)
        if (pista != null) {
            act.startActivity(
                Intent(act, SopPlusActivity::class.java)
                    .putExtra(SopPlusActivity.EXTRA_DETALLE_ID, pista.id)
            )
        } else {
            abrirLaboratorio(act)
        }
    }

    fun consumirColaLab(): Pair<ItemLista, List<ItemLista>>? =
        ColaLabBus.consumir()?.let { it.item to it.cola }

    fun metadatosLab(uri: String?): Triple<String?, String?, String?>? {
        val p = ColaLabBus.pistaPorUri(uri) ?: return null
        return Triple(p.artista, p.album, p.caratulaUri)
    }

    fun etiquetaCalidadLab(uri: String?, audioMime: String?, sampleRate: Int, bitrateBps: Int, pcmEncoding: Int): Pair<String, Boolean>? {
        if (uri.isNullOrBlank()) return null
        val p = ColaLabBus.pistaPorUri(uri)
        if (p == null) return app.seaofproblems.plus.calidadEntrada(audioMime, sampleRate, bitrateBps) to false
        val c = p.calidadPrincipal()
        val esAlerta = p.veredicto.estado == EstadoAutenticidad.FALSO_CONTENEDOR ||
            p.veredicto.estado == EstadoAutenticidad.POSIBLE_TRANSCODIFICADO ||
            p.veredicto.estado == EstadoAutenticidad.ARCHIVO_DANADO
        if (!audioMime.isNullOrBlank() && !esAlerta && (audioMime != "audio/flac" || c?.codec != "FLAC"))
            return app.seaofproblems.plus.calidadEntrada(audioMime, sampleRate, bitrateBps) to false
        val texto = when {
            esAlerta -> "Aviso: ${p.veredicto.tituloAviso}"
            c != null && (c.frecuenciaHz ?: 0) > 0 -> {
                val bits = c.bitsPorMuestra?.let { "$it b" } ?: when (pcmEncoding) {
                    2 -> "16 b"
                    5 -> "24 b"
                    6 -> "32 b"
                    else -> ""
                }
                val sr = app.seaofproblems.plus.AnalizadorFlacLab.formatearFrecuencia(c.frecuenciaHz!!)
                val br = (c.bitrateKbps ?: (bitrateBps / 1000).takeIf { it > 0 })?.let { " · $it kbps" } ?: ""
                listOf(c.codec, bits, sr).filter { it.isNotBlank() }.joinToString(" · ") + br
            }
            c != null && sampleRate > 0 -> {
                val bits = c.bitsPorMuestra?.let { "$it b" } ?: when (pcmEncoding) {
                    2 -> "16 b"
                    5 -> "24 b"
                    6 -> "32 b"
                    else -> ""
                }
                val sr = app.seaofproblems.plus.AnalizadorFlacLab.formatearFrecuencia(sampleRate)
                val br = (c.bitrateKbps ?: (bitrateBps / 1000).takeIf { it > 0 })?.let { " · $it kbps" } ?: ""
                listOf(c.codec, bits, sr).filter { it.isNotBlank() }.joinToString(" · ") + br
            }
            c != null -> c.etiqueta
            !audioMime.isNullOrBlank() -> audioMime
            else -> "Calidad no comprobada"
        }
        return texto to esAlerta
    }

    fun detalleCalidadLab(uri: String?): String? {
        val p = ColaLabBus.pistaPorUri(uri) ?: return null
        val c = p.calidadPrincipal()
        return buildString {
            appendLine(p.veredicto.tituloAviso)
            appendLine(p.veredicto.detalleAviso)
            if (c != null) {
                appendLine()
                appendLine("Códec real: ${c.codec}")
                appendLine("Contenedor: ${c.contenedor}")
                c.bitsPorMuestra?.let { appendLine("Profundidad real: $it bits") }
                c.frecuenciaHz?.let { appendLine("Frecuencia real: ${app.seaofproblems.plus.AnalizadorFlacLab.formatearFrecuencia(it)}") }
                c.bitrateKbps?.let { appendLine("Bitrate real de audio: $it kbps") }
                appendLine("ISRC: ${p.isrc ?: "No incluido en etiquetas"}")
            }
        }.trimEnd()
    }

    fun controlTvDisponible(@Suppress("UNUSED_PARAMETER") ctx: Context): Boolean = false
    fun controlTvEncendido(@Suppress("UNUSED_PARAMETER") ctx: Context): Boolean = false
    fun fijarControlTv(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") si: Boolean) {}
    fun abrirControlTv(@Suppress("UNUSED_PARAMETER") act: Activity) {}
    fun enviarATv(@Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") id: String, @Suppress("UNUSED_PARAMETER") seg: Int,
                  @Suppress("UNUSED_PARAMETER") titulo: String, @Suppress("UNUSED_PARAMETER") esShort: Boolean,
                  @Suppress("UNUSED_PARAMETER") siguientes: List<String> = emptyList(),
                  @Suppress("UNUSED_PARAMETER") esMusica: Boolean = false,
                  @Suppress("UNUSED_PARAMETER") canal: String = "",
                  @Suppress("UNUSED_PARAMETER") miniatura: String? = null,
                  @Suppress("UNUSED_PARAMETER") duracionSeg: Long = 0L) {}
    fun enviarLocalATv(@Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") pista: MusicaLocal.Pista,
                       @Suppress("UNUSED_PARAMETER") seg: Int = 0, @Suppress("UNUSED_PARAMETER") siguientes: List<MusicaLocal.Pista> = emptyList()) {}
    fun tvConectadaNombre(@Suppress("UNUSED_PARAMETER") ctx: Context): String? = null
    fun hayTvConectada(@Suppress("UNUSED_PARAMETER") ctx: Context): Boolean = false
    fun desconectarTv(@Suppress("UNUSED_PARAMETER") ctx: Context) {}
    fun sincronizarCuentaTv(@Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") perfil: String) {}
    fun enviarDirectoATvSiConectada(
        @Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") id: String, @Suppress("UNUSED_PARAMETER") seg: Int,
        @Suppress("UNUSED_PARAMETER") titulo: String, @Suppress("UNUSED_PARAMETER") esShort: Boolean,
        @Suppress("UNUSED_PARAMETER") siguientes: List<String> = emptyList(), @Suppress("UNUSED_PARAMETER") esMusica: Boolean = false,
        @Suppress("UNUSED_PARAMETER") canal: String = "", @Suppress("UNUSED_PARAMETER") miniatura: String? = null,
        @Suppress("UNUSED_PARAMETER") duracionSeg: Long = 0L, @Suppress("UNUSED_PARAMETER") alEnviado: (String) -> Unit = {},
        @Suppress("UNUSED_PARAMETER") alFallar: (String) -> Unit = {}
    ): Boolean = false
    fun encolarATvSiConectada(@Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") id: String,
                              @Suppress("UNUSED_PARAMETER") titulo: String, @Suppress("UNUSED_PARAMETER") canal: String = "",
                              @Suppress("UNUSED_PARAMETER") esMusica: Boolean = false, @Suppress("UNUSED_PARAMETER") siguiente: Boolean = false,
                              @Suppress("UNUSED_PARAMETER") alEnviado: (String) -> Unit = {}, @Suppress("UNUSED_PARAMETER") alFallar: (String) -> Unit = {}): Boolean = false
    fun encolarLocalATvSiConectada(@Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") pista: MusicaLocal.Pista,
                                   @Suppress("UNUSED_PARAMETER") siguiente: Boolean = false, @Suppress("UNUSED_PARAMETER") alEnviado: (String) -> Unit = {},
                                   @Suppress("UNUSED_PARAMETER") alFallar: (String) -> Unit = {}): Boolean = false
    fun enviarLocalDirectoATvSiConectada(
        @Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") pista: MusicaLocal.Pista,
        @Suppress("UNUSED_PARAMETER") seg: Int = 0, @Suppress("UNUSED_PARAMETER") siguientes: List<MusicaLocal.Pista> = emptyList(),
        @Suppress("UNUSED_PARAMETER") alEnviado: (String) -> Unit = {}, @Suppress("UNUSED_PARAMETER") alFallar: (String) -> Unit = {}
    ): Boolean = false
    fun ajustarControlTv(@Suppress("UNUSED_PARAMETER") ctx: Context) {}
    fun controlTvTexto(@Suppress("UNUSED_PARAMETER") ctx: Context): String = ""
    fun olvidarCelulares(@Suppress("UNUSED_PARAMETER") ctx: Context) {}
    fun rotarCodigoWeb(@Suppress("UNUSED_PARAMETER") ctx: Context) {}
    fun tieneInfrarrojo(@Suppress("UNUSED_PARAMETER") ctx: Context): Boolean = false
    fun tieneControlBt(@Suppress("UNUSED_PARAMETER") ctx: Context): Boolean = false
    fun abrirControlIr(@Suppress("UNUSED_PARAMETER") act: Activity) {}
    fun abrirControlBt(@Suppress("UNUSED_PARAMETER") act: Activity) {}
    fun iniciarSync(@Suppress("UNUSED_PARAMETER") ctx: Context) {}
    fun detenerSync() {}
    fun registrarCambioSync(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") perfil: String,
                            @Suppress("UNUSED_PARAMETER") categoria: String, @Suppress("UNUSED_PARAMETER") elemId: String,
                            @Suppress("UNUSED_PARAMETER") datosJson: String, @Suppress("UNUSED_PARAMETER") borrado: Boolean = false) {}

    data class SalidaAudioResumen(val id: Int, val nombre: String, val esUsb: Boolean, val soportaBitPerfect: Boolean)
    data class VideoLocalResumen(val uri: String, val carpeta: String, val nombre: String, val titulo: String, val tamBytes: Long, val durMs: Long, val ancho: Int, val alto: Int, val miniatura: String)
    data class ColaGuardadaResumen(val nombre: String, val creadaMs: Long, val itemsJson: String, val cantidad: Int)
    data class ResumenImportPerfil(val idNuevo: String, val nombre: String, val color: Int, val totalHistorial: Int, val totalFavoritos: Int, val totalListas: Int)

    fun anunciarSesionAudio(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") sessionId: Int) {}
    fun cerrarSesionAudio(@Suppress("UNUSED_PARAMETER") ctx: Context) {}
    fun buscarSalidaAudio(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") id: Int): android.media.AudioDeviceInfo? = null
    fun listarSalidasAudio(@Suppress("UNUSED_PARAMETER") ctx: Context): List<SalidaAudioResumen> = emptyList()
    fun resumenDac(@Suppress("UNUSED_PARAMETER") ctx: Context): String = ""
    fun aplicarUsbBitPerfect(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") activar: Boolean, @Suppress("UNUSED_PARAMETER") sampleRateHz: Int = 48000): String = ""
    fun abrirPanelEfectosSistema(@Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") sessionId: Int): Boolean = false
    fun enviarOrdenTvSiConectada(@Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") orden: org.json.JSONObject,
                                 @Suppress("UNUSED_PARAMETER") alTerminar: (Boolean) -> Unit = {}): Boolean = false
    fun exportarPerfil(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") perfilId: String,
                       @Suppress("UNUSED_PARAMETER") nombre: String, @Suppress("UNUSED_PARAMETER") color: Int): String? = null
    fun importarPerfil(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") json: String): ResumenImportPerfil? = null
    fun videosLocalesCarpetas(@Suppress("UNUSED_PARAMETER") ctx: Context): List<String> = emptyList()
    fun videosLocalesAgregarCarpeta(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") uriStr: String) {}
    fun videosLocalesQuitarCarpeta(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") uriStr: String) {}
    fun videosLocalesLista(@Suppress("UNUSED_PARAMETER") ctx: Context): List<VideoLocalResumen> = emptyList()
    fun videosLocalesBuscar(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") consulta: String): List<VideoLocalResumen> = emptyList()
    fun videosLocalesEscanear(@Suppress("UNUSED_PARAMETER") ctx: Context): List<VideoLocalResumen> = emptyList()
    fun videosLocalesDirMiniaturas(@Suppress("UNUSED_PARAMETER") ctx: Context): java.io.File? = null
    fun enviarVideoLocalDirectoATvSiConectada(
        @Suppress("UNUSED_PARAMETER") act: Activity, @Suppress("UNUSED_PARAMETER") uriStr: String,
        @Suppress("UNUSED_PARAMETER") seg: Int = 0, @Suppress("UNUSED_PARAMETER") alEnviado: (String) -> Unit = {},
        @Suppress("UNUSED_PARAMETER") alFallar: (String) -> Unit = {}
    ): Boolean = false
    fun buscarMejorMomentoSeg(@Suppress("UNUSED_PARAMETER") client: okhttp3.OkHttpClient, @Suppress("UNUSED_PARAMETER") videoId: String): Int? = null
    fun velocidadAutoSugerir(@Suppress("UNUSED_PARAMETER") titulo: String, @Suppress("UNUSED_PARAMETER") duracionSeg: Long,
                             @Suppress("UNUSED_PARAMETER") esMusica: Boolean, @Suppress("UNUSED_PARAMETER") esShort: Boolean): Float = 1.0f
    fun <T> mixearLista(lista: List<T>, @Suppress("UNUSED_PARAMETER") artistaDe: (T) -> String, @Suppress("UNUSED_PARAMETER") durSegDe: (T) -> Long): List<T> = lista
    fun analizarSongDnaPcm(@Suppress("UNUSED_PARAMETER") muestras: FloatArray, @Suppress("UNUSED_PARAMETER") sampleRateHz: Int): String = ""
    fun listarColasGuardadas(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") perfilId: String): List<ColaGuardadaResumen> = emptyList()
    fun guardarCola(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") perfilId: String,
                    @Suppress("UNUSED_PARAMETER") nombre: String, @Suppress("UNUSED_PARAMETER") itemsJson: String) {}
    fun borrarCola(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") perfilId: String,
                   @Suppress("UNUSED_PARAMETER") nombre: String) {}
    fun <T> combinarFlow(favoritos: List<T>, descubrimientos: List<T>, @Suppress("UNUSED_PARAMETER") claveDe: (T) -> String,
                         @Suppress("UNUSED_PARAMETER") artistaDe: (T) -> String, limite: Int = 30): List<T> = (favoritos + descubrimientos).take(limite)
    fun archivoLibretoPdf(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") album: String, @Suppress("UNUSED_PARAMETER") artista: String): java.io.File? = null
    fun guardarLibretoPdf(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") album: String,
                          @Suppress("UNUSED_PARAMETER") artista: String, @Suppress("UNUSED_PARAMETER") uri: android.net.Uri): java.io.File? = null
    fun renderizarPaginaLibreto(@Suppress("UNUSED_PARAMETER") pdf: java.io.File, @Suppress("UNUSED_PARAMETER") pagina: Int,
                               @Suppress("UNUSED_PARAMETER") anchoObjetivo: Int): Pair<android.graphics.Bitmap, Int>? = null

    data class TarjetaColeccionResumen(val titulo: String, val subtitulo: String, val url: String, val miniaturaUrl: String?, val esArtista: Boolean, val esLista: Boolean)
    data class CatalogoSeccionResumen(val items: List<ItemLista> = emptyList(), val colecciones: List<TarjetaColeccionResumen> = emptyList(), val mensajeHonesto: String = "")
    data class BloqueDjResumen(val presentacion: String, val pistas: List<ItemLista>)
    data class ResultadoFusionResumen(val nombreA: String, val nombreB: String, val porcentaje: Int, val etiqueta: String, val artistasComunes: List<String>, val cancionesComunes: List<ItemLista>, val listaMezclada: List<ItemLista>)
    data class PerfilDiaResumen(val titulo: String, val descripcion: String, val artistasPreferidos: List<String>, val consultaRespaldo: String)
    data class EventoGrupoResumen(val tipo: String, val url: String = "", val titulo: String = "", val canal: String = "", val posMs: Long = 0L, val emisor: String = "")

    fun descubreCargar(@Suppress("UNUSED_PARAMETER") clave: String, @Suppress("UNUSED_PARAMETER") forzar: Boolean = false): CatalogoSeccionResumen = CatalogoSeccionResumen()
    fun descubreCargarLista(@Suppress("UNUSED_PARAMETER") urlLista: String, @Suppress("UNUSED_PARAMETER") limite: Int = 50): List<ItemLista> = emptyList()
    fun reporteAnualTexto(@Suppress("UNUSED_PARAMETER") eventos: List<Estadisticas.Evento>, @Suppress("UNUSED_PARAMETER") anio: Int): String = ""
    fun listaDelDia(@Suppress("UNUSED_PARAMETER") eventos: List<Estadisticas.Evento>): PerfilDiaResumen? = null
    fun armarBloquesDj(@Suppress("UNUSED_PARAMETER") favoritas: List<ItemLista>, @Suppress("UNUSED_PARAMETER") descubrimientos: List<ItemLista>): List<BloqueDjResumen> = emptyList()
    fun fusionarGustos(@Suppress("UNUSED_PARAMETER") nombreA: String, @Suppress("UNUSED_PARAMETER") a: List<ItemLista>,
                       @Suppress("UNUSED_PARAMETER") nombreB: String, @Suppress("UNUSED_PARAMETER") b: List<ItemLista>): ResultadoFusionResumen? = null
    fun exportarGustosJson(@Suppress("UNUSED_PARAMETER") nombre: String, @Suppress("UNUSED_PARAMETER") items: List<ItemLista>): String? = null
    fun importarGustosJson(@Suppress("UNUSED_PARAMETER") json: String): Pair<String, List<ItemLista>>? = null
    fun ipLocalGrupo(@Suppress("UNUSED_PARAMETER") ctx: Context): String? = null
    fun grupoActivo(): Boolean = false
    fun grupoResumen(): String = ""
    fun grupoIniciarAnfitrion(@Suppress("UNUSED_PARAMETER") onEvento: (EventoGrupoResumen) -> Unit, @Suppress("UNUSED_PARAMETER") onEstado: (String) -> Unit): Pair<String, Int>? = null
    fun grupoUnirse(@Suppress("UNUSED_PARAMETER") ip: String, @Suppress("UNUSED_PARAMETER") puerto: Int, @Suppress("UNUSED_PARAMETER") codigo: String,
                    @Suppress("UNUSED_PARAMETER") nombre: String, @Suppress("UNUSED_PARAMETER") onEvento: (EventoGrupoResumen) -> Unit, @Suppress("UNUSED_PARAMETER") onEstado: (String) -> Unit): Boolean = false
    fun grupoEnviar(@Suppress("UNUSED_PARAMETER") ev: EventoGrupoResumen) {}
    fun grupoDetener() {}
}
