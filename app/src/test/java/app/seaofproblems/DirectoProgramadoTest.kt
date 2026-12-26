package app.seaofproblems

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DirectoProgramadoTest {
    private val z = TimeZone.getTimeZone("America/Bogota")
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = Calendar.getInstance(z).apply { clear(); set(y, mo - 1, d, h, mi) }.timeInMillis

    @Test fun textos() {
        val ahora = ms(2026, 12, 3, 12, 0)   // jueves 3
        assertEquals("Empieza hoy a las 18:00", DirectoProgramado.cuando(ms(2026, 12, 3, 18, 0), ahora, z))
        assertEquals("Empieza mañana a las 15:30", DirectoProgramado.cuando(ms(2026, 12, 4, 15, 30), ahora, z))
        assertEquals("Empieza el sábado 5 a las 20:00", DirectoProgramado.cuando(ms(2026, 12, 5, 20, 0), ahora, z))
        assertEquals("Faltan 2 h 14 min", DirectoProgramado.faltan(ahora + (2 * 60 + 14) * 60000L, ahora))
        assertEquals("Falta 1 día y 3 h", DirectoProgramado.faltan(ahora + (24 + 3) * 3600000L, ahora))
        assertEquals("Faltan 45 min", DirectoProgramado.faltan(ahora + 45 * 60000L, ahora))
        assertNull(DirectoProgramado.faltan(ahora - 1, ahora))
    }

    @Test fun programadoSiHayEstadoYHora() {
        val j = JSONObject("""{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE","liveStreamability":{"liveStreamabilityRenderer":{"offlineSlate":{"liveStreamOfflineSlateRenderer":{"scheduledStartTime":"1796400000"}}}}},
            "videoDetails":{"title":"Gran estreno","author":"Un canal","isUpcoming":true,"thumbnail":{"thumbnails":[{"url":"a"},{"url":"b"}]}}}""")
        val i = DirectoProgramado.parsear(j)!!
        assertEquals(1796400000_000L, i.inicioMs); assertEquals("Gran estreno", i.titulo); assertEquals("b", i.miniatura)
    }

    @Test fun respaldoPorMicroformato() {
        val j = JSONObject("""{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"},"videoDetails":{"title":"x","author":"y"},
            "microformat":{"playerMicroformatRenderer":{"liveBroadcastDetails":{"isLiveNow":false,"startTimestamp":"2026-12-05T01:00:00+00:00"}}}}""")
        assertEquals(java.time.OffsetDateTime.parse("2026-12-05T01:00:00+00:00").toInstant().toEpochMilli(), DirectoProgramado.parsear(j)!!.inicioMs)
    }

    @Test fun erroresRealesNoSonProgramados() {
        assertNull(DirectoProgramado.parsear(JSONObject("""{"playabilityStatus":{"status":"ERROR","reason":"Este video no está disponible"}}""")))
        assertNull(DirectoProgramado.parsear(JSONObject("""{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Video privado"},"videoDetails":{"title":"p"}}""")))
        assertNull(DirectoProgramado.parsear(JSONObject("""{"playabilityStatus":{"status":"OK"},"videoDetails":{"title":"normal","isUpcoming":false}}""")))
        // offline pero sin hora: no se disfraza de «aún no empieza»
        assertNull(DirectoProgramado.parsear(JSONObject("""{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"},"videoDetails":{"title":"x"}}""")))
    }
}
