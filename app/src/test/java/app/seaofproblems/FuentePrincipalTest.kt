package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class FuentePrincipalTest {
    private val muestra="""{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"a","title":"Título","lengthSeconds":"74"},
        "streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","itag":140},{"mimeType":"video/mp4","itag":137}],
        "serverAbrStreamingUrl":"https://example.invalid/s"},"captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[{"languageCode":"es"}]}},
        "playerConfig":{"mediaCommonConfig":{"mediaUstreamerRequestConfig":{"videoPlaybackUstreamerConfig":"x"}}}}"""
    @Test fun sinEnlacesIndividuales() {
        val f=Fichas.leer("a",muestra)
        assertEquals(74L,f.duracion)
        assertEquals(listOf(140,137),f.pistas.map { it.itag })
        assertEquals(listOf("es"),f.subtitulos)
        assertNotNull(f.destinoSabr)
        assertEquals("x",f.configuracion)
    }
    @Test(expected=RechazoFuente::class) fun rechazo() { Fichas.leer("a",muestra.replace("OK","LOGIN_REQUIRED")) }
    @Test(expected=FichaIncompleta::class) fun cruzada() { Fichas.leer("b",muestra) }
    @Test(expected=FichaIncompleta::class) fun truncada() { Fichas.leer("a","{") }
    @Test fun bloques() {
        var total=0
        val tipos=mutableListOf<Long>()
        val bytes=byteArrayOf(21,0xc0.toByte(),0,2)+ByteArray(16384)+byteArrayOf(0x80.toByte(),2,0)
        LectorUmp().leer(bytes.inputStream()) { tipo,_,n,fin -> total+=n; if(fin) tipos.add(tipo) }
        assertEquals(16384,total)
        assertEquals(listOf(21L,128L),tipos)
    }
    @Test(expected=java.io.EOFException::class) fun parteIncompleta() {
        LectorUmp().leer(byteArrayOf(21,3).inputStream()) { _,_,_,_->fail() }
    }
    @Test(expected=java.io.IOException::class) fun limite() {
        LectorUmp().leer(byteArrayOf(21,0xf0.toByte(),0,0,0,3).inputStream()) { _,_,_,_->fail() }
    }
}
