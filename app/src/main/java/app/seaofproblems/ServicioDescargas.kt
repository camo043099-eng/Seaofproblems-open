package app.seaofproblems

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class ServicioDescargas : Service() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val CHANNEL_ID = "DescargasChannel"
    private val NOTIFICATION_ID = 2001 // distinto del 1001 que usa Media3 para el reproductor: con el mismo id, el sistema no retiraba la de descargas
    private val AVISO_ID = 2002
    private var huboActivas = false

    override fun onCreate() {
        super.onCreate()
        crearCanalNotificacion()
        iniciarPrimerPlano()

        val descargador = Descargador.getInstance(this)

        scope.launch {
            descargador.descargas.collectLatest { lista ->
                val activas = lista.filter { it.estado == "DESCARGANDO" || it.estado == "EN_COLA" }
                val descargando = lista.filter { it.estado == "DESCARGANDO" }

                if (activas.isNotEmpty()) {
                    huboActivas = true
                    // Progreso REAL sumando bytes de todas las descargas activas (la misma fuente que la pantalla de Descargas)
                    val hechos = descargando.sumOf { it.bytesHechos }
                    val total = descargando.sumOf { it.bytesTotal }
                    val vel = descargando.sumOf { it.velocidad }
                    val pct = if (total > 0) minOf((hechos * 100 / total).toInt(), 99) else
                        if (descargando.isNotEmpty()) descargando.sumOf { it.progreso } / descargando.size else 0
                    val reiniciada = descargando.any { it.reiniciada }
                    val titulo = "Descargando ${descargando.size} de ${activas.size} archivo(s)"
                    val detalle = Descargador.textoProgreso(pct, hechos, total, vel, reiniciada)
                    actualizarNotificacion(pct, titulo, detalle)
                } else {
                    // Cola vacía: se retira la notificación de progreso y el servicio se detiene.
                    // El aviso final (si lo hubo) es una notificación normal, descartable, sin progreso.
                    val habiaActivas = huboActivas
                    huboActivas = false
                    stopForeground(STOP_FOREGROUND_REMOVE)   // una notificación de servicio solo la retira su propio servicio; cancel() no basta
                    if (habiaActivas) {
                        val ultima = lista.lastOrNull { it.estado == "COMPLETADO" || it.estado == "ERROR" }
                        if (ultima != null) avisarFin(ultima)
                    }
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService exige llamar a startForeground de inmediato, también en cada arranque
        iniciarPrimerPlano()
        return START_NOT_STICKY
    }

    private fun iniciarPrimerPlano() {
        try {
            val n = construirNotificacion(0, "Preparando descarga…")
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
        } catch (e: Exception) {
            android.util.Log.w("ServicioDescargas", "startForeground falló: $e")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    private fun crearCanalNotificacion() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Servicio de Descargas"
            val descriptionText = "Muestra el progreso de las descargas en segundo plano"
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }
            val notificationManager: NotificationManager =
                getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun construirNotificacion(progreso: Int, texto: String, detalle: String? = null): android.app.Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SOP")
            .setContentText(detalle ?: texto)
            .setSubText(if (detalle != null) texto else null)
            .setStyle(if (detalle != null) NotificationCompat.BigTextStyle().bigText(detalle) else null)
            .setSmallIcon(android.R.drawable.stat_sys_download) // Icono del sistema de placeholder
            .setProgress(100, progreso, progreso == 0) // Indeterminado si el progreso es 0 al inicio
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE) // sin el retraso de 10 s: si no, el sistema podía mostrarla DESPUÉS de retirarla
            .build()
    }

    private fun avisarFin(d: DescargaLocal) {
        val ok = d.estado == "COMPLETADO"
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (ok) "Descarga completada" else "Descarga fallida")
            .setContentText(d.titulo)
            .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setAutoCancel(true)
            .setOngoing(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(AVISO_ID, n)
    }

    private fun actualizarNotificacion(progreso: Int, texto: String, detalle: String? = null) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, construirNotificacion(progreso, texto, detalle))
    }
}
