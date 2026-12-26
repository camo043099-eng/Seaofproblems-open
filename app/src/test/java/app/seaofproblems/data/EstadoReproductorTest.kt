package app.seaofproblems.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** E-039: el respaldo para los videos de niños se pide solo cuando el reproductor responde UNPLAYABLE. */
class EstadoReproductorTest {
    @Test
    fun leeElEstado() {
        assertEquals("UNPLAYABLE", OkHttpDownloader.estadoDe("""{"responseContext":{},"playabilityStatus":{"status":"UNPLAYABLE","reason":"Este video no está disponible"}}"""))
        assertEquals("OK", OkHttpDownloader.estadoDe("""{"playabilityStatus": { "status": "OK", "playableInEmbed": true },"streamingData":{}}"""))
        assertEquals("LOGIN_REQUIRED", OkHttpDownloader.estadoDe("""{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""))
    }

    @Test
    fun sinEstado() {
        assertNull(OkHttpDownloader.estadoDe("""{"responseContext":{}}"""))
        assertNull(OkHttpDownloader.estadoDe(""))
    }
}
