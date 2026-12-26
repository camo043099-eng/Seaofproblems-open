package app.seaofproblems

import android.app.Application
import app.seaofproblems.data.OkHttpDownloader
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.Localization

class SeaofproblemsApp : Application() {
    companion object {
        lateinit var instancia: SeaofproblemsApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instancia = this
        Edicion.alArrancar(this)   
        Descargador.init(this)
        try { RecordatoriosDirectos.reprogramarTodos(this) } catch (_: Throwable) {}   // las alarmas se pierden al reiniciar el aparato
        // Una notificación de progreso huérfana (de una ejecución anterior) no debe quedarse eternamente: una notificación de
        // servicio en primer plano solo la puede retirar su propio servicio, así que se le da un arranque que la limpia al vaciarse la cola
        try {
            val nm = getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            if (nm.activeNotifications.any { it.id == 2001 } &&
                Descargador.getInstance(this).descargas.value.none { it.estado == "DESCARGANDO" || it.estado == "EN_COLA" })
                androidx.core.content.ContextCompat.startForegroundService(this, android.content.Intent(this, ServicioDescargas::class.java))
        } catch (_: Exception) {}
        Tema.aplicarDelPerfilActivo(this)
        // Una sola inicialización del extractor: todos los sitios (YouTube, SoundCloud…) son sesiones del mismo extractor
        // y comparten este Downloader (OkHttpDownloader sobre Http.cliente), como en NewPipe
        // Español de Colombia (es-CO) desde el arranque: YouTube devuelve el título ORIGINAL (no autotraducido al inglés) en búsqueda, inicio, canales y ficha
        NewPipe.init(OkHttpDownloader(), Localization("es", "CO"), org.schabi.newpipe.extractor.localization.ContentCountry("CO"))
        PoTokenPropio.inicializar(this)
        try {
            org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor.setPoTokenProvider(PoTokenPropio)
        } catch (_: Throwable) {}
        // Los enlaces de SoundCloud solo se ofrecen donde la compuerta del descargador está abierta (64 bits, no gama baja)
    }
}
