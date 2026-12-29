package app.seaofproblems

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.media3.common.MimeTypes
import app.seaofproblems.data.OkHttpDownloader
import app.seaofproblems.LabRutasClientes.ResultadoRuta
import app.seaofproblems.LabRutasClientes.RutaCliente

internal fun alturasDeVideo(movil: List<Int>, respaldo: List<Int>, real: Int?, limite: Int): List<Int> =
    (movil + respaldo + listOfNotNull(real)).filter { it in 1..limite }.distinct().sortedDescending()

internal enum class PasoVideo { MOVIL, HLS, PRODUCTOR, RESPALDO }

internal fun siguientesVideo(actual: PasoVideo, hls: Boolean, caducada: Boolean) = buildList {
    if (actual != PasoVideo.HLS && hls) add(PasoVideo.HLS)
    else if (actual == PasoVideo.MOVIL && caducada) add(PasoVideo.MOVIL)
    if (actual != PasoVideo.PRODUCTOR) add(PasoVideo.PRODUCTOR)
    add(PasoVideo.RESPALDO)
}

/** Se crea por apertura y se descarta al cambiar de vídeo. Nunca se persisten URLs ni pruebas. */
internal class RelevoVideo(val id: String, private val probarMovil: Boolean) {
    private val usados = mutableSetOf<PasoVideo>()
    private var reserva: String? = null
    private var agente: String? = null
    var paso = PasoVideo.MOVIL
        private set
    private var renovada = false
    var requiereVerificarEdad = false
        private set
    @Volatile var alturasMoviles: List<Int> = emptyList()
        private set
    @Volatile var alturasReserva: List<Int>? = null
        private set
    private val consultando = java.util.concurrent.atomic.AtomicBoolean()

    fun pedirAlturas() = alturasReserva == null && consultando.compareAndSet(false, true)

    // Solo se consulta al abrir la hoja. No activar la ruta ni cambiar las credenciales del medio.
    fun completarAlturas(ctx: Context, duracion: Long) {
        try {
            val respuesta = LabRutasClientes.respaldoMovil(ctx, id, 2160, duracion)
            if (respuesta.ok) alturasReserva = respuesta.alturas
        } catch (_: Exception) {
            // Se mantienen las calidades ya comprobadas.
        } finally {
            consultando.set(false)
        }
    }

    fun activar() {
        LabRutasClientes.rutaActivaActual = if (paso == PasoVideo.RESPALDO) RutaCliente.VISIONOS_1_02 else null
        LabRutasClientes.uaMediosActual = agente
    }

    fun abrir(ctx: Context, techo: Int?, duracion: Long, vigente: () -> Boolean, aviso: (Int) -> Unit, posicionMs: Long = 0L): ResultadoRuta {
        require(id.matches(Regex("[a-zA-Z0-9_-]{11}")))
        if (probarMovil) {
            movil(ctx, techo, vigente, aviso, posicionMs)?.let { return it }
            if (vigente() && reserva != null) return hls()
        }
        if (!vigente()) throw InterruptedException()
        return respaldo(ctx, techo, duracion)
    }

    fun siguiente(ctx: Context, techo: Int?, duracion: Long, caducada: Boolean, posicionMs: Long,
                  vigente: () -> Boolean, aviso: (Int) -> Unit): ResultadoRuta? {
        for (p in siguientesVideo(paso, reserva != null, caducada && !renovada)) {
            if (!vigente()) break
            if (p != PasoVideo.MOVIL && !usados.add(p)) continue
            val res = when (p) {
                PasoVideo.MOVIL -> {
                    renovada = true
                    movil(ctx, techo, vigente, aviso, posicionMs)
                }
                PasoVideo.HLS -> hls()
                PasoVideo.PRODUCTOR -> productor(techo, duracion)
                PasoVideo.RESPALDO -> respaldo(ctx, techo, duracion)
            }
            if (res?.ok == true) return res
        }
        return null
    }

    private fun respaldo(ctx: Context, techo: Int?, duracion: Long): ResultadoRuta {
        paso = PasoVideo.RESPALDO
        agente = RutaCliente.VISIONOS_1_02.userAgent
        val res = LabRutasClientes.respaldoMovil(ctx, id, techo, duracion)
        reserva = res.hlsReserva
        if (res.ok) alturasReserva = res.alturas
        else if (requiereEdad(res.status, res.motivo)) requiereVerificarEdad = true
        return res
    }

    private fun hls(): ResultadoRuta {
        usados.add(PasoVideo.HLS)
        paso = PasoVideo.HLS
        return ResultadoRuta(RutaCliente.VISIONOS_1_02, true, Uri.parse(requireNotNull(reserva)), MimeTypes.APPLICATION_M3U8)
    }

    private fun productor(techo: Int?, duracion: Long): ResultadoRuta? {
        val texto = OkHttpDownloader().reintentarProductor(id) ?: return null
        val p = try { LabRutasClientes.parsearRespuestaPlayer(texto) } catch (_: Exception) { return null }
        if (p.status != "OK" || org.json.JSONObject(texto).optJSONObject("videoDetails")?.optString("videoId") != id) return null
        agente = OkHttpDownloader.UA_PRODUCTOR
        paso = PasoVideo.PRODUCTOR
        reserva = p.hlsManifestUrl
        if (reserva != null) return hls()
        val mpd = LabRutasClientes.construirMpdXml(p.duracionSeg.takeIf { it > 0 } ?: duracion,
            p.videosAdaptativos, p.audiosAdaptativos, techo) ?: return null
        val uri = Uri.parse("data:application/dash+xml;base64," + Base64.encodeToString(mpd.first.toByteArray(), Base64.NO_WRAP))
        return ResultadoRuta(RutaCliente.VISIONOS_1_02, true, uri, MimeTypes.APPLICATION_MPD)
    }

    private fun movil(ctx: Context, techo: Int?, vigente: () -> Boolean, aviso: (Int) -> Unit, posicionMs: Long = 0L): ResultadoRuta? {
        val traza = TrazaSesion()
        try {
            val inicio = android.os.SystemClock.elapsedRealtime()
            fun fase(nombre: String) {
                if (BuildConfig.DEBUG) Log.i("SopPerfil", "$nombre ms=${android.os.SystemClock.elapsedRealtime()-inicio}")
            }
            val par = PoTokenPropio.parMovil(id, traza, renovar = renovada)
            if (!vigente()) return null
            fase("sesion")
            val f = FichaDirecta(traza, true) { _, json -> PoTokenPropio.inyectarEnPlayerRequest(json, par) }.ficha(id)
            fase("ficha")
            if (f.directo || (f.duracion ?: 0) <= 0) return null
            agente = PoTokenPropio.userAgentMweb()
            reserva = f.hls?.let { PoTokenPropio.agregarPotSiFalta(it, par.streamingDataPoToken) }
            traza.paso("ficha_ok")
            val alta = techo != null && techo > 1080
            val ofrecidas = f.pistas.filter { it.adaptativa && it.alto > 0 && it.mime.startsWith("video/") }
            if (BuildConfig.DEBUG) Log.i("SopVideo", "movil techo=$techo pistas=" +
                ofrecidas.map { "${it.itag}/${it.alto}/${it.mime.substringBefore(';')}" })
            val codecs by lazy { android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos }
            fun admite(p: PistaFuente): Boolean {
                val mime = when {
                    "av01" in p.mime -> "video/av01"
                    "vp09" in p.mime -> "video/x-vnd.on2.vp9"
                    else -> return false
                }
                return codecs.any { codec ->
                    !codec.isEncoder && android.os.Build.VERSION.SDK_INT >= 29 && codec.isHardwareAccelerated &&
                        mime in codec.supportedTypes && runCatching {
                            codec.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(p.ancho, p.alto) == true
                        }.getOrDefault(false)
                }
            }
            alturasMoviles = ofrecidas.filter {
                it.alto <= 2160 && it.ancho > 0 && it.tasa > 0 && it.mime.startsWith("video/mp4") &&
                    ("avc1" in it.mime || admite(it))
            }.map { it.alto }.distinct()
            val pistas = pistasMoviles(f, techo, ::admite)
            val candidata = pistas.last()
            if (BuildConfig.DEBUG) Log.i("SopVideo", "candidata=${candidata.itag} alto=${candidata.alto}")
            if (techo != null && candidata.alto < techo && vigente()) {
                // No sacrificar la mejor pista móvil si la otra fuente ofrece aún menos.
                val otra = runCatching { LabRutasClientes.respaldoMovil(ctx, id, techo, f.duracion ?: 0L) }.getOrNull()
                if (otra?.ok == true) alturasReserva = otra.alturas
                if (otra?.ok == true && (otra.alturaElegida ?: 0) in candidata.alto..techo) {
                    paso = PasoVideo.RESPALDO
                    agente = RutaCliente.VISIONOS_1_02.userAgent
                    reserva = otra.hlsReserva
                    Log.i("SopVideo", "respaldo por calidad techo=$techo alto=${otra.alturaElegida}")
                    return otra
                }
            }
            if (!vigente()) throw InterruptedException()
            val origen = "https://m.youtube.com"
            val red = RedSabr(ResolvedorN.transformarUrl(requireNotNull(f.destinoSabr)), requireNotNull(agente), origen, "$origen/", uhd = alta)
            fase("destino")
            val puente = PuenteSabr(f, pistas, Base64.decode(par.streamingDataPoToken, Base64.URL_SAFE),
                red, ctx.cacheDir, traza.versionMovil ?: PoTokenPropio.MWEB_CLIENT_VERSION, aviso, vigente)
            val uri = try { puente.manifiesto(posicionMs) } catch (e: Exception) { red.close(); throw e }
            fase("manifiesto")
            if (BuildConfig.DEBUG) Log.i("SopRelevo", "inicio=" + traza.resumen())
            paso = PasoVideo.MOVIL
            return ResultadoRuta(RutaCliente.VISIONOS_1_02, true, uri, MimeTypes.APPLICATION_MPD)
        } catch (e: Exception) {
            if (e is RechazoFuente && e.porEdad) requiereVerificarEdad = true
            val fase = (e as? ProtocoloInvalido)?.fase ?: e.javaClass.simpleName
            traza.fallo(e)
            if (BuildConfig.DEBUG) Log.i("SopRelevo", "pasos=" + traza.resumen())
            Log.i("SopRelevo", "movil=$fase")
            if (fase in setOf("http_403", "http_410") && reserva == null && !renovada && vigente()) {
                renovada = true
                return movil(ctx, techo, vigente, aviso, posicionMs)
            }
            return null
        } finally { aviso(0) }
    }
}
