package app.seaofproblems

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.services.soundcloud.linkHandler.SoundcloudSearchQueryHandlerFactory

/**
 * Sesiones del extractor por sitio, como en NewPipe: cada sitio es un StreamingService de NewPipeExtractor
 * (NewPipe.getService / ServiceList) y todos comparten el MISMO Downloader (OkHttpDownloader sobre Http.cliente),
 * que se registra una sola vez en SeaofproblemsApp con NewPipe.init.
 * Esta ronda: YouTube (siempre) y SoundCloud (solo donde la compuerta del descargador está abierta).
 */
object Sitios {
    const val YOUTUBE = "YouTube"
    const val SOUNDCLOUD = "SoundCloud"

    /** Sitio elegido en el buscador (solo cambia a SoundCloud si la compuerta está abierta). */
    @Volatile var sitioBusqueda: String = YOUTUBE

    val soundcloudDisponible: Boolean get() = Descargador.compuertaAbierta

    fun sesion(nombre: String): StreamingService = NewPipe.getService(nombre)

    val youtube: StreamingService get() = sesion(YOUTUBE)
    val soundcloud: StreamingService get() = ServiceList.SoundCloud

    fun esSoundCloud(url: String): Boolean = try {
        NewPipe.getServiceByUrl(url).serviceInfo.name == SOUNDCLOUD
    } catch (_: Exception) {
        val h = try { android.net.Uri.parse(url).host.orEmpty() } catch (_: Exception) { "" }
        h == "soundcloud.com" || h.endsWith(".soundcloud.com") || h == "on.soundcloud.com"
    }

    /** Sesión que sabe resolver esta URL; YouTube si ninguna la reconoce. SoundCloud solo con compuerta abierta. */
    fun servicioDe(url: String): StreamingService {
        val s = try { NewPipe.getServiceByUrl(url) } catch (_: Exception) { null }
        if (s != null && (s.serviceInfo.name == YOUTUBE || (s.serviceInfo.name == SOUNDCLOUD && soundcloudDisponible))) return s
        return youtube
    }

    /** Filtro de búsqueda de pistas de SoundCloud. */
    const val FILTRO_PISTAS = SoundcloudSearchQueryHandlerFactory.TRACKS
}
