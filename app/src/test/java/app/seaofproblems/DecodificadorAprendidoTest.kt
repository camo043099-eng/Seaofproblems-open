package app.seaofproblems

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DecodificadorAprendidoTest {
    private fun audio(mime: String, hz: Int, bitrate: Int = Format.NO_VALUE) =
        Format.Builder().setSampleMimeType(mime).setSampleRate(hz).setChannelCount(2).setAverageBitrate(bitrate).build()

    // La salida de audio que no acepta el PCM no es una pista que el selector pueda dejar fuera: lo arregla el paso a 16 bits
    @Test fun elPcmDeLaSalidaNoSeApunta() {
        assertNull(DecodificadorAprendido.apuntar(audio(MimeTypes.AUDIO_RAW, 44_100)))
        assertNull(DecodificadorAprendido.apuntar(audio(MimeTypes.AUDIO_RAW, 44_100)))
    }

    // E-014: la pista AAC a 22.050 Hz que el decodificador rechaza se apunta una sola vez (la segunda, sin reintento: sin bucles)
    @Test fun unaPistaRechazadaSeApuntaUnaVez() {
        val f = audio(MimeTypes.AUDIO_AAC, 22_050, 48_123)
        assertNotNull(DecodificadorAprendido.apuntar(f))
        assertNull(DecodificadorAprendido.apuntar(f))
    }
}
