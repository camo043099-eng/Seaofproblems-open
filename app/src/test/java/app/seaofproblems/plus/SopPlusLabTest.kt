package app.seaofproblems.plus

import android.content.Context
import app.seaofproblems.Edicion
import app.seaofproblems.ItemLista
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SopPlusLabTest {

    // ---------- Helpers para fabricar contenedores FLAC y falsos en memoria ----------

    private fun be16(v: Int) = byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun be24(v: Int) = byteArrayOf(((v ushr 16) and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun be32(v: Int) = byteArrayOf(((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())
    private fun le32(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte())

    private fun construirStreamInfo(
        sampleRate: Int,
        canales: Int,
        bitsPorMuestra: Int,
        totalMuestras: Long,
        md5: ByteArray = ByteArray(16) { (it + 1).toByte() }
    ): ByteArray {
        val out = ByteArrayOutputStream(34)
        out.write(be16(4096))
        out.write(be16(4096))
        out.write(be24(16))
        out.write(be24(8192))
        val sr = sampleRate and 0xFFFFF
        val ch = (canales - 1) and 0x07
        val bps = (bitsPorMuestra - 1) and 0x1F
        val b10 = (sr ushr 12) and 0xFF
        val b11 = (sr ushr 4) and 0xFF
        val b12 = ((sr and 0x0F) shl 4) or (ch shl 1) or ((bps ushr 4) and 0x01)
        val b13 = ((bps and 0x0F) shl 4) or (((totalMuestras ushr 32) and 0x0FL).toInt())
        out.write(byteArrayOf(b10.toByte(), b11.toByte(), b12.toByte(), b13.toByte()))
        out.write(be32((totalMuestras and 0xFFFFFFFFL).toInt()))
        out.write(md5)
        return out.toByteArray()
    }

    private fun construirVorbisComment(tags: List<Pair<String, String>>, vendor: String = "SOP Lab"): ByteArray {
        val out = ByteArrayOutputStream()
        val vb = vendor.toByteArray(Charsets.UTF_8)
        out.write(le32(vb.size))
        out.write(vb)
        out.write(le32(tags.size))
        for ((k, v) in tags) {
            val e = "$k=$v".toByteArray(Charsets.UTF_8)
            out.write(le32(e.size))
            out.write(e)
        }
        return out.toByteArray()
    }

    private fun construirPicture(bytesImg: ByteArray, tipo: Int = 3): ByteArray {
        val out = ByteArrayOutputStream()
        val mime = "image/jpeg".toByteArray(Charsets.ISO_8859_1)
        out.write(be32(tipo))
        out.write(be32(mime.size))
        out.write(mime)
        out.write(be32(0)) // descripción
        out.write(be32(100))
        out.write(be32(100))
        out.write(be32(24))
        out.write(be32(0))
        out.write(be32(bytesImg.size))
        out.write(bytesImg)
        return out.toByteArray()
    }

    private fun construirFlac(
        sampleRate: Int = 44_100,
        canales: Int = 2,
        bits: Int = 16,
        durSeg: Int = 20,
        tags: List<Pair<String, String>> = emptyList(),
        portada: ByteArray? = null,
        audioSize: Int = 2_000_000,
        cuadroValido: Boolean = true
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        val bloques = ArrayList<Pair<Int, ByteArray>>()
        bloques.add(0 to construirStreamInfo(sampleRate, canales, bits, sampleRate.toLong() * durSeg))
        if (tags.isNotEmpty()) bloques.add(4 to construirVorbisComment(tags))
        if (portada != null) bloques.add(6 to construirPicture(portada))
        bloques.forEachIndexed { idx, (tipo, datos) ->
            val ultimo = if (idx == bloques.lastIndex) 0x80 else 0
            out.write(byteArrayOf((ultimo or tipo).toByte(), ((datos.size ushr 16) and 0xFF).toByte(), ((datos.size ushr 8) and 0xFF).toByte(), (datos.size and 0xFF).toByte()))
            out.write(datos)
        }
        val audio = ByteArray(audioSize)
        if (cuadroValido && audio.size >= 4) {
            // Sincronización FLAC válida: 0xFF 0xF8 + block=12(4096), rate=9(44.1kHz), ch=1(estéreo), bps=4(16b)
            audio[0] = 0xFF.toByte()
            audio[1] = 0xF8.toByte()
            audio[2] = 0xC9.toByte()
            audio[3] = 0x18.toByte()
        } else {
            audio.fill(0x41)
        }
        out.write(audio)
        return out.toByteArray()
    }

    // ---------- Pruebas de aislamiento SOP Open ----------

    @Test
    fun aislamientoDeEdicionSopPlus() {
        assertEquals("SOP Open", Edicion.CARPETA_DESCARGAS)
    }

    // ---------- Pruebas de validación FLAC y anti-FLAC falso ----------

    @Test
    fun flacCdReal16Bit44kVerificadoConMetadatosYLetra() {
        val bytes = construirFlac(
            sampleRate = 44_100,
            canales = 2,
            bits = 16,
            durSeg = 20,
            tags = listOf(
                "TITLE" to "Mar en calma",
                "ARTIST" to "Artista Prueba",
                "ALBUM" to "Laboratorio Uno",
                "DATE" to "2026-05-01",
                "TRACKNUMBER" to "3/10",
                "ISRC" to "coaa12600001",
                "LYRICS" to "[00:01.00] Hola mundo",
                "REPLAYGAIN_TRACK_GAIN" to "-4.50 dB",
                "REPLAYGAIN_TRACK_PEAK" to "0.95"
            ),
            portada = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4),
            audioSize = 2_200_000
        )
        val res = AnalizadorFlacLab.analizar(ByteArrayInputStream(bytes), "pista.flac", bytes.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.VERIFICADO_LOSSLESS, res.veredicto.estado)
        assertTrue(res.veredicto.esFlacReal)
        assertTrue(res.calidad.esLosslessReal)
        assertFalse(res.calidad.esHiResReal)
        assertEquals(16, res.calidad.bitsPorMuestra)
        assertEquals(44_100, res.calidad.frecuenciaHz)
        assertEquals(2, res.calidad.canales)
        assertEquals(880, res.calidad.bitrateKbps)
        assertEquals("Mar en calma", res.titulo)
        assertEquals("Artista Prueba", res.artista)
        assertEquals("Laboratorio Uno", res.album)
        assertEquals(2026, res.anio)
        assertEquals(3, res.pistaNumero)
        assertEquals("COAA12600001", res.isrc)
        assertTrue(res.tieneLetra)
        assertEquals(-4.50, res.rgTrackGainDb!!, 0.01)
        assertNotNull(res.portadaBytes)
    }

    @Test
    fun flacHiRes24Bit96kClasificadoCorrectamente() {
        val bytes = construirFlac(sampleRate = 96_000, canales = 2, bits = 24, durSeg = 20, audioSize = 7_500_000)
        val res = AnalizadorFlacLab.analizar(ByteArrayInputStream(bytes), "hires.flac", bytes.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.VERIFICADO_HIRES, res.veredicto.estado)
        assertTrue(res.calidad.esHiResReal)
        assertTrue(res.calidad.esLosslessReal)
        assertEquals(24, res.calidad.bitsPorMuestra)
        assertEquals(96_000, res.calidad.frecuenciaHz)
        assertEquals(3000, res.calidad.bitrateKbps)
        // Metadatos faltantes deben quedar null (sin inventar)
        assertNull(res.titulo)
        assertNull(res.artista)
        assertNull(res.album)
        assertNull(res.isrc)
        assertFalse(res.tieneLetra)
    }

    @Test
    fun portadaGiganteNoInflaBitrateRealDelAudio() {
        val portadaFake = ByteArray(1_500_000) { 7 }
        val bytes = construirFlac(sampleRate = 44_100, canales = 2, bits = 16, durSeg = 20, portada = portadaFake, audioSize = 2_000_000)
        val res = AnalizadorFlacLab.analizar(ByteArrayInputStream(bytes), "cover.flac", bytes.size.toLong(), "audio/flac", extraerPortada = false)
        assertEquals(800, res.calidad.bitrateKbps) // 2,000,000 * 8 / 20,000 = 800 kbps (NO incluye los 1.5 MB de portada)
    }

    @Test
    fun mp3RenombradoAFlacDetectadoComoFalsoContenedor() {
        val fakeMp3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 0) + ByteArray(64) { 0x55 }
        val res = AnalizadorFlacLab.analizar(ByteArrayInputStream(fakeMp3), "falso.flac", fakeMp3.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.FALSO_CONTENEDOR, res.veredicto.estado)
        assertFalse(res.veredicto.esFlacReal)
        assertFalse(res.calidad.esLosslessReal)
        assertFalse(res.calidad.esHiResReal)
        assertTrue(res.veredicto.tituloAviso.contains("MP3"))
    }

    @Test
    fun wavRenombradoAFlacDetectadoComoFalsoContenedor() {
        val wav = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.ISO_8859_1))
            write(le32(36 + 176400))
            write("WAVE".toByteArray(Charsets.ISO_8859_1))
            write("fmt ".toByteArray(Charsets.ISO_8859_1))
            write(le32(16))
            write(le16(1))
            write(le16(2))
            write(le32(44100))
            write(le32(176400))
            write(le16(4))
            write(le16(16))
            write("data".toByteArray(Charsets.ISO_8859_1))
            write(le32(176400))
        }.toByteArray()
        val res = AnalizadorFlacLab.analizar(ByteArrayInputStream(wav), "wav_en_flac.flac", wav.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.FALSO_CONTENEDOR, res.veredicto.estado)
        assertFalse(res.veredicto.esFlacReal)
        assertTrue(res.veredicto.tituloAviso.contains("WAV"))
    }

    @Test
    fun oggYHtmlRenombradosAFlacDetectados() {
        val oggOpus = "OggS\u0000\u0002\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0001\u0000\u0000\u0000OpusHead".toByteArray(Charsets.ISO_8859_1)
        val rOpus = AnalizadorFlacLab.analizar(ByteArrayInputStream(oggOpus), "opus.flac", oggOpus.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.FALSO_CONTENEDOR, rOpus.veredicto.estado)
        assertFalse(rOpus.calidad.esLosslessReal)

        val html = "<!DOCTYPE html><html><body>error</body></html>".toByteArray(Charsets.UTF_8)
        val rHtml = AnalizadorFlacLab.analizar(ByteArrayInputStream(html), "error.flac", html.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.FALSO_CONTENEDOR, rHtml.veredicto.estado)
        assertFalse(rHtml.calidad.verificada)
    }

    @Test
    fun flacConCabeceraYBasuraSinCuadroValidoSeMarcaDanado() {
        val corrupto = construirFlac(audioSize = 1000, cuadroValido = false)
        val res = AnalizadorFlacLab.analizar(ByteArrayInputStream(corrupto), "corrupto.flac", corrupto.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.ARCHIVO_DANADO, res.veredicto.estado)
        assertFalse(res.veredicto.esFlacReal)
        assertFalse(res.calidad.verificada)
    }

    @Test
    fun flacConEtiquetaEncoderLameAvisaPosibleTranscodificado() {
        val bytes = construirFlac(tags = listOf("ENCODER" to "LAME 3.100"), audioSize = 2_000_000)
        val res = AnalizadorFlacLab.analizar(ByteArrayInputStream(bytes), "sospechoso.flac", bytes.size.toLong(), "audio/flac")
        assertEquals(EstadoAutenticidad.POSIBLE_TRANSCODIFICADO, res.veredicto.estado)
        assertTrue(res.veredicto.tituloAviso.contains("transcodificado", ignoreCase = true))
    }

    // ---------- Pruebas del analizador espectral FFT Radix-2 propio ----------

    @Test
    fun espectroDetectaCorteAbrupto16kYPasaEspectroCompleto() {
        val sr = 44_100
        val n = 4096 * 4
        val rng = Random(42)

        // Señal de banda ancha con energía hasta ~21 kHz (sin corte abrupto)
        val llena = FloatArray(n) { i ->
            var s = 0.0
            val t = i.toDouble() / sr
            for (f in listOf(9000.0, 12000.0, 15000.0, 17500.0, 20500.0)) {
                s += 0.12 * sin(2.0 * PI * f * t)
            }
            (s + (rng.nextDouble() - 0.5) * 0.02).toFloat()
        }
        val rLlena = AnalizadorFlacLab.analizarEspectroPcm(llena, sr)
        assertTrue(rLlena.concluyente)
        assertFalse(rLlena.sospechaTranscodificado)

        // Señal con corte abrupto tipo MP3 128 kbps (nada sobre 15.5 kHz)
        val cortada = FloatArray(n) { i ->
            val t = i.toDouble() / sr
            (0.2 * sin(2.0 * PI * 9500.0 * t) + 0.2 * sin(2.0 * PI * 12500.0 * t) + 0.2 * sin(2.0 * PI * 14500.0 * t)).toFloat()
        }
        val rCortada = AnalizadorFlacLab.analizarEspectroPcm(cortada, sr)
        assertTrue(rCortada.concluyente)
        assertTrue(rCortada.sospechaTranscodificado)
        assertEquals(16_000, rCortada.corteDetectadoHz)
    }

    @Test
    fun espectroHiResDetectaReescaladoYNoAcusaEnSilencio() {
        val srHi = 96_000
        val n = 4096 * 4
        // 96 kHz con energía hasta ~20,5 kHz y vacío sobre 22 kHz (simula máster 44.1 reescalado)
        val upsampled = FloatArray(n) { i ->
            val t = i.toDouble() / srHi
            (0.18 * sin(2.0 * PI * 10000.0 * t) + 0.18 * sin(2.0 * PI * 17000.0 * t) + 0.18 * sin(2.0 * PI * 20500.0 * t)).toFloat()
        }
        val rUp = AnalizadorFlacLab.analizarEspectroPcm(upsampled, srHi)
        assertTrue(rUp.concluyente)
        assertTrue(rUp.sospechaTranscodificado)
        assertEquals(22_050, rUp.corteDetectadoHz)

        // Pista oscura (solo graves) -> inconcluyente, no acusa falsamente
        val oscura = FloatArray(n) { i -> (0.25 * sin(2.0 * PI * 180.0 * i / 44_100.0)).toFloat() }
        val rOsc = AnalizadorFlacLab.analizarEspectroPcm(oscura, 44_100)
        assertFalse(rOsc.concluyente)
        assertFalse(rOsc.sospechaTranscodificado)
    }

    // ---------- Puerta de fuente de audio ----------

    @Test
    fun registroPuertaPermiteConectarNuevoProveedorSinRehacerReproductor() {
        val fakeCal = CalidadAudioOption(
            id = "flac-16-44100", etiqueta = "FLAC · 16 bits · 44,1 kHz", codec = "FLAC",
            contenedor = "FLAC", esLosslessReal = true, esHiResReal = false,
            bitrateKbps = 900, bitsPorMuestra = 16, frecuenciaHz = 44_100, canales = 2,
            tamBytes = 1000L, verificada = true, notaHonesta = "Prueba"
        )
        val fakePista = PistaAudioFuente(
            id = "p1", proveedorId = "test-legal", uri = "content://test/1", nombreArchivo = "1.flac",
            titulo = "Tema 1", artista = "Banda", album = null, anio = null, pistaNumero = null,
            isrc = null, duracionMs = 10_000L, caratulaUri = null, tieneLetra = false, letraIncrustada = null,
            rgTrackGainDb = null, rgTrackPeak = null, rgAlbumGainDb = null, rgAlbumPeak = null,
            calidadesDisponibles = listOf(fakeCal),
            veredicto = VeredictoAutenticidad(EstadoAutenticidad.VERIFICADO_LOSSLESS, "OK", "OK", emptyList(), true),
            tamBytes = 1000L, fechaModMs = 0L
        )
        val prov = object : ProveedorFuenteAudio {
            override val id = "test-legal"
            override val nombreVisible = "Proveedor de prueba"
            override val descripcionHonesta = "Solo unit test"
            override val esSoloLocal = true
            override fun listar(ctx: Context) = listOf(fakePista)
            override fun buscar(ctx: Context, consulta: String) = listOf(fakePista)
            override fun obtenerDetalle(ctx: Context, id: String) = fakePista.takeIf { it.id == id }
            override fun resolverFlujo(ctx: Context, pistaId: String, calidadId: String?) =
                FlujoAudioResuelto(fakePista.uri, "audio/flac", fakeCal)
            override fun convertirAItemLista(pista: PistaAudioFuente) =
                ItemLista(pista.tituloVisible(), pista.artista, 10L, null, pista.uri, esMusica = true)
        }
        try {
            RegistroFuentesAudio.limpiar()
            RegistroFuentesAudio.registrar(prov)
            assertEquals(1, RegistroFuentesAudio.todos().size)
            assertEquals(prov, RegistroFuentesAudio.obtener("test-legal"))
            val item = prov.convertirAItemLista(fakePista)
            assertTrue(item.esMusica)
            assertEquals("Tema 1", item.titulo)
        } finally {
            RegistroFuentesAudio.limpiar()
            RegistroFuentesAudio.asegurarBase()
        }
    }
}
