package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.linkhandler.LinkHandler
import org.schabi.newpipe.extractor.stream.*

class InfoVideoMovilTest {
    private val id = "wFGEMfyAQtI"
    private val url = "https://www.youtube.com/watch?v=$id"

    private fun sinPistas(tipo: StreamType = StreamType.VIDEO_STREAM): StreamExtractor {
        if (NewPipe.getDownloader() == null) NewPipe.init(object : Downloader() {
            override fun execute(request: Request) = error("Prueba sin red")
        })
        return object : StreamExtractor(ServiceList.YouTube, LinkHandler(url, url, id)) {
            override fun onFetchPage(downloader: Downloader) {}
            override fun getName() = "Video local"
            override fun getLength() = 126L
            override fun getUploaderName() = "Canal"
            override fun getUploaderUrl() = ""
            override fun getThumbnails() = emptyList<org.schabi.newpipe.extractor.Image>()
            override fun getStreamType() = tipo
            override fun getVideoStreams() = emptyList<VideoStream>()
            override fun getVideoOnlyStreams() = emptyList<VideoStream>()
            override fun getAudioStreams() = emptyList<AudioStream>()
        }
    }

    @Test fun extractorSinPistasPermiteConsultarRutaMovil() {
        val e = sinPistas()
        assertThrows(StreamInfo.StreamExtractException::class.java) { StreamInfo.getInfo(e) }
        val info = infoVideoMovil({ StreamInfo.getInfo(e) }) { e.metadatosVideo(id, url) }
        assertEquals(id, info.id)
        assertEquals(126L, info.duration)
        assertEquals("Canal", info.uploaderName)
        assertTrue(info.videoStreams.isEmpty())
        assertTrue(info.audioStreams.isEmpty())
        assertTrue(info.subtitles.isEmpty())
    }

    @Test fun noSustituyeDirectosNiOtroId() {
        assertNull(sinPistas(StreamType.LIVE_STREAM).metadatosVideo(id, url))
        assertNull(sinPistas().metadatosVideo("c7nRTF2SowQ", url))
    }

    @Test fun conservaRechazoExplicito() {
        assertThrows(ContentNotAvailableException::class.java) {
            infoVideoMovil({ throw ContentNotAvailableException("rechazo") }) { error("inesperado") }
        }
    }
}
