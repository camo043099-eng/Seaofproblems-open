package app.seaofproblems

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReproductorSeguroTest {

    private fun remotableDePrueba(uid0: Any, uid1: Any): Timeline.RemotableTimeline {
        val w0 = Timeline.Window().apply {
            uid = "w0"
            mediaItem = MediaItem.Builder().setMediaId("v0").build()
            firstPeriodIndex = 0
            lastPeriodIndex = 0
        }
        val w1 = Timeline.Window().apply {
            uid = "w1"
            mediaItem = MediaItem.Builder().setMediaId("v1").build()
            firstPeriodIndex = 1
            lastPeriodIndex = 1
        }
        val p0 = Timeline.Period().set("id0", uid0, 0, C.TIME_UNSET, 0L)
        val p1 = Timeline.Period().set("id1", uid1, 1, C.TIME_UNSET, 0L)
        return Timeline.RemotableTimeline(
            ImmutableList.of(w0, w1),
            ImmutableList.of(p0, p1),
            intArrayOf(0, 1)
        )
    }

    @Test
    fun remotableTimelineOriginalLanzaUnsupportedYTimelineSeguraResuelveSinCerrar() {
        val uid0 = Any()
        val uid1 = Any()
        val remota = remotableDePrueba(uid0, uid1)

        var lanzo = false
        try {
            remota.getIndexOfPeriod(uid0)
        } catch (_: UnsupportedOperationException) {
            lanzo = true
        }
        assertTrue("Se esperaba que RemotableTimeline lanzara UnsupportedOperationException", lanzo)

        val segura = ReproductorSeguro.envolverTimeline(remota)
        assertEquals(0, segura.getIndexOfPeriod(uid0))
        assertEquals(1, segura.getIndexOfPeriod(uid1))
        assertEquals(C.INDEX_UNSET, segura.getIndexOfPeriod("desconocido"))
        assertSame(uid0, segura.getUidOfPeriod(0))
        assertSame(uid1, segura.getUidOfPeriod(1))
        assertEquals(2, segura.windowCount)
        assertEquals(2, segura.periodCount)
    }

    @Test
    fun timelineVacioSeDevuelveTalCualSinEnvolver() {
        val envuelto = ReproductorSeguro.envolverTimeline(Timeline.EMPTY)
        assertTrue(envuelto.isEmpty)
    }
}
