package app.seaofproblems.plus

import android.content.Context
import app.seaofproblems.ItemLista

/**
 * Puerta interna propia de fuente de audio de SOP Open.
 *
 * Separa al proveedor del reproductor, la cola, el miniplayer y el ecualizador.
 * Hoy en el laboratorio solo se registra [ProveedorFlacLocalLab] (archivos locales de SOP).
 * Mañana puede entrar una fuente legal/autorizada implementando [ProveedorFuenteAudio]
 * sin rehacer la reproducción ni la interfaz de cola.
 */
enum class EstadoAutenticidad {
    VERIFICADO_HIRES,
    VERIFICADO_LOSSLESS,
    VERIFICADO_CON_PERDIDA,
    FALSO_CONTENEDOR,
    POSIBLE_TRANSCODIFICADO,
    ARCHIVO_DANADO,
    NO_VERIFICADO
}

data class CalidadAudioOption(
    val id: String,
    val etiqueta: String,
    val codec: String,
    val contenedor: String,
    val esLosslessReal: Boolean,
    val esHiResReal: Boolean,
    val bitrateKbps: Int?,
    val bitsPorMuestra: Int?,
    val frecuenciaHz: Int?,
    val canales: Int?,
    val tamBytes: Long,
    val verificada: Boolean,
    val notaHonesta: String
)

data class ResultadoEspectro(
    val concluyente: Boolean,
    val corteDetectadoHz: Int?,
    val sospechaTranscodificado: Boolean,
    val resumen: String,
    val ventanasAnalizadas: Int,
    val energiaRefDb: Double,
    val energia16kDb: Double?,
    val energia19kDb: Double?,
    val energia24kPlusDb: Double?
)

data class VeredictoAutenticidad(
    val estado: EstadoAutenticidad,
    val tituloAviso: String,
    val detalleAviso: String,
    val evidencias: List<String>,
    val esFlacReal: Boolean
)

data class PistaAudioFuente(
    val id: String,
    val proveedorId: String,
    val uri: String,
    val nombreArchivo: String,
    val titulo: String?,
    val artista: String?,
    val album: String?,
    val anio: Int?,
    val pistaNumero: Int?,
    val isrc: String?,
    val duracionMs: Long?,
    val caratulaUri: String?,
    val tieneLetra: Boolean,
    val letraIncrustada: String?,
    val rgTrackGainDb: Double?,
    val rgTrackPeak: Double?,
    val rgAlbumGainDb: Double?,
    val rgAlbumPeak: Double?,
    val calidadesDisponibles: List<CalidadAudioOption>,
    val veredicto: VeredictoAutenticidad,
    val tamBytes: Long,
    val fechaModMs: Long,
    val md5Audio: String? = null,
    val encoder: String? = null,
    val espectro: ResultadoEspectro? = null
) {
    /** Texto visible de título: nunca inventa un título si la etiqueta y el nombre están vacíos. */
    fun tituloVisible(): String = titulo?.takeIf { it.isNotBlank() } ?: nombreArchivo.substringBeforeLast('.').ifBlank { nombreArchivo }
    fun artistaVisible(): String = artista?.takeIf { it.isNotBlank() } ?: "Sin artista en etiquetas"
    fun albumVisible(): String = album?.takeIf { it.isNotBlank() } ?: "Sin álbum en etiquetas"
    fun calidadPrincipal(): CalidadAudioOption? = calidadesDisponibles.firstOrNull()
}

data class FlujoAudioResuelto(
    val uri: String,
    val mimeType: String?,
    val calidad: CalidadAudioOption,
    val headers: Map<String, String> = emptyMap(),
    val esLocal: Boolean = true
)

/** Contrato interno para proveedores de audio (local hoy; legal/autorizado mañana). */
interface ProveedorFuenteAudio {
    val id: String
    val nombreVisible: String
    val descripcionHonesta: String
    val esSoloLocal: Boolean
    fun listar(ctx: Context): List<PistaAudioFuente>
    fun buscar(ctx: Context, consulta: String): List<PistaAudioFuente>
    fun obtenerDetalle(ctx: Context, id: String): PistaAudioFuente?
    fun resolverFlujo(ctx: Context, pistaId: String, calidadId: String? = null): FlujoAudioResuelto?
    fun convertirAItemLista(pista: PistaAudioFuente): ItemLista
}

/** Registro en memoria de proveedores de la puerta de fuente de audio. */
object RegistroFuentesAudio {
    private val proveedores = LinkedHashMap<String, ProveedorFuenteAudio>()

    @Synchronized
    fun registrar(proveedor: ProveedorFuenteAudio) {
        proveedores[proveedor.id] = proveedor
    }

    @Synchronized
    fun limpiar() {
        proveedores.clear()
    }

    @Synchronized
    fun todos(): List<ProveedorFuenteAudio> = proveedores.values.toList()

    @Synchronized
    fun obtener(id: String): ProveedorFuenteAudio? = proveedores[id]

    @Synchronized
    fun asegurarBase() {
        if (proveedores.isEmpty()) {
            proveedores[ProveedorFlacLocalLab.id] = ProveedorFlacLocalLab
        }
    }
}

/** Canal interno para enviar una cola del laboratorio al reproductor principal de SOP sin tocar archivos reales. */
object ColaLabBus {
    data class Pedido(val item: ItemLista, val cola: List<ItemLista>, val pistaId: String)

    @Volatile private var pendiente: Pedido? = null
    @Volatile private var calidadesPorUri: Map<String, PistaAudioFuente> = emptyMap()

    fun publicar(pista: PistaAudioFuente, colaPistas: List<PistaAudioFuente>, convertir: (PistaAudioFuente) -> ItemLista) {
        val mapa = LinkedHashMap<String, PistaAudioFuente>(colaPistas.size + 1)
        colaPistas.forEach { mapa[it.uri] = it }
        mapa[pista.uri] = pista
        calidadesPorUri = mapa
        val items = colaPistas.map(convertir)
        val elegido = items.firstOrNull { it.url == pista.uri } ?: convertir(pista)
        pendiente = Pedido(elegido, items.ifEmpty { listOf(elegido) }, pista.id)
    }

    fun publicarRemota(item: ItemLista, cola: List<ItemLista>) {
        pendiente = Pedido(item, cola, item.url)
    }

    fun consumir(): Pedido? {
        val p = pendiente
        pendiente = null
        return p
    }

    fun pistaPorUri(uri: String?): PistaAudioFuente? = if (uri.isNullOrBlank()) null else calidadesPorUri[uri]

    fun actualizarCache(pista: PistaAudioFuente) {
        val m = LinkedHashMap(calidadesPorUri)
        m[pista.uri] = pista
        calidadesPorUri = m
    }
}
