package app.seaofproblems

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.Timeline

/**
 * Pieza C2 (cierre UnsupportedOperationException en PlayerView$ComponentListener.onTracksChanged ->
 * Timeline$RemotableTimeline.getIndexOfPeriod):
 *
 * MediaController expone un Timeline$RemotableTimeline que lanza UnsupportedOperationException en
 * `getIndexOfPeriod` y `getUidOfPeriod`. Cuando PlayerView recibe `onTracksChanged` con pistas
 * vacías (al cambiar de pista, reintentar tras un 403 o recargar) llama a `getIndexOfPeriod`.
 * Este envoltorio resuelve el índice inspeccionando los periodos declarados y evita el cierre
 * tanto en PRO como en AVANZADO.
 */
object ReproductorSeguro {

    fun envolverTimeline(timeline: Timeline): Timeline {
        if (timeline.isEmpty || timeline is TimelineSegura) return timeline
        return TimelineSegura(timeline)
    }

    /** Envuelve un Player (típicamente MediaController) antes de asignarlo a un PlayerView. */
    fun paraVista(base: Player): Player = object : ForwardingPlayer(base) {
        override fun getCurrentTimeline(): Timeline = envolverTimeline(super.getCurrentTimeline())
    }

    internal class TimelineSegura(private val base: Timeline) : Timeline() {
        override fun getWindowCount(): Int = base.windowCount

        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
            base.getWindow(windowIndex, window, defaultPositionProjectionUs)

        override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int =
            base.getNextWindowIndex(windowIndex, repeatMode, shuffleModeEnabled)

        override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int =
            base.getPreviousWindowIndex(windowIndex, repeatMode, shuffleModeEnabled)

        override fun getLastWindowIndex(shuffleModeEnabled: Boolean): Int =
            base.getLastWindowIndex(shuffleModeEnabled)

        override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int =
            base.getFirstWindowIndex(shuffleModeEnabled)

        override fun getPeriodCount(): Int = base.periodCount

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            base.getPeriod(periodIndex, period, setIds)

        override fun getIndexOfPeriod(uid: Any): Int {
            return try {
                base.getIndexOfPeriod(uid)
            } catch (_: UnsupportedOperationException) {
                val period = Period()
                val total = base.periodCount
                for (i in 0 until total) {
                    val cand = base.getPeriod(i, period, true).uid
                    if (cand === uid || (cand != null && cand == uid)) {
                        return i
                    }
                }
                C.INDEX_UNSET
            }
        }

        override fun getUidOfPeriod(periodIndex: Int): Any {
            return try {
                base.getUidOfPeriod(periodIndex)
            } catch (_: UnsupportedOperationException) {
                if (periodIndex in 0 until base.periodCount) {
                    base.getPeriod(periodIndex, Period(), true).uid ?: periodIndex
                } else {
                    periodIndex
                }
            }
        }
    }
}
