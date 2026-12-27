package app.seaofproblems.plus

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Analizador propio de contenedor, metadatos y autenticidad FLAC para SOP Open.
 *
 * Reglas:
 * - Nunca confía en la extensión `.flac`: comprueba firma mágica, bloque STREAMINFO, sincronización del primer cuadro
 *   de audio, bitrate real (descontando cabecera y carátula incrustada) y comentarios `ENCODER`.
 * - Nunca promete Hi-Res, FLAC ni lossless si el archivo no lo demuestra.
 * - Incluye analizador espectral FFT Radix-2 puro en Kotlin (bajo demanda) para detectar cortes abruptos
 *   propios de MP3/AAC transcodificados o de falso reescalado Hi-Res.
 */
object AnalizadorFlacLab {
    const val NOTA_FORMATO = "Formato de entrada. La integridad completa, el origen y la salida del dispositivo no están confirmados."
    private const val MAX_BLOQUES_FLAC = 256
    private const val MAX_META_BYTES = 32 * 1024 * 1024
    private const val MAX_PORTADA_BYTES = 16 * 1024 * 1024
    private const val MAX_LETRA_CHARS = 250_000
    private val RE_ENCODER_LOSSY = Regex("""\b(lame|libmp3lame|mp3|aac|faac|fdk-aac|opus|opusenc|vorbis|oggenc|wma|ffmpeg.*mp3)\b""", RegexOption.IGNORE_CASE)

    data class DatosAnalisis(
        val titulo: String?,
        val artista: String?,
        val album: String?,
        val albumArtista: String?,
        val anio: Int?,
        val pistaNumero: Int?,
        val isrc: String?,
        val encoder: String?,
        val duracionMs: Long?,
        val letra: String?,
        val tieneLetra: Boolean,
        val portadaBytes: ByteArray?,
        val rgTrackGainDb: Double?,
        val rgTrackPeak: Double?,
        val rgAlbumGainDb: Double?,
        val rgAlbumPeak: Double?,
        val md5Audio: String?,
        val inicioAudioBytes: Long,
        val calidad: CalidadAudioOption,
        val veredicto: VeredictoAutenticidad
    )

    private enum class FirmaReal(val nombre: String, val contenedor: String, val codec: String, val lossless: Boolean) {
        FLAC("FLAC", "FLAC", "FLAC", true),
        FLAC_CON_ID3("FLAC con cabecera ID3", "ID3 + FLAC", "FLAC", true),
        MP3("MP3", "MP3", "MP3", false),
        MP3_ID3("MP3", "MP3 / ID3", "MP3", false),
        WAV("WAV / PCM", "RIFF / WAV", "PCM", true),
        OGG_OPUS("Opus (Ogg)", "Ogg", "Opus", false),
        OGG_VORBIS("Vorbis (Ogg)", "Ogg", "Vorbis", false),
        OGG_FLAC("FLAC dentro de Ogg", "Ogg / FLAC", "FLAC", true),
        OGG_GENERICO("Ogg", "Ogg", "Ogg", false),
        MP4_M4A("MP4 / M4A", "MP4 / M4A", "AAC / ALAC", false),
        NO_AUDIO_HTML("HTML / página web", "Texto HTML", "No es audio", false),
        NO_AUDIO_TEXTO("Texto / JSON", "Texto", "No es audio", false),
        NO_AUDIO_ZIP("Archivo comprimido (ZIP)", "ZIP", "No es audio", false),
        NO_AUDIO_PDF("Documento PDF", "PDF", "No es audio", false),
        DESCONOCIDO("Formato no reconocido", "Desconocido", "Desconocido", false)
    }

    /**
     * Analiza un flujo de audio de forma determinista y sin depender de Android.
     * [extraerPortada] en `false` evita retener bytes de portada en escaneos masivos.
     */
    fun analizar(
        entrada: InputStream,
        nombreArchivo: String,
        tamBytes: Long,
        mimeDeclarado: String? = null,
        extraerPortada: Boolean = true
    ): DatosAnalisis {
        val ext = nombreArchivo.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val diceFlac = ext == "flac" || (mimeDeclarado?.contains("flac", ignoreCase = true) == true)
        val cabecera = leerHasta(entrada, 64)
        if (cabecera.isEmpty()) {
            val cal = CalidadAudioOption(
                id = "vacio",
                etiqueta = "Archivo vacío o ilegible",
                codec = "Ninguno",
                contenedor = "Vacío",
                esLosslessReal = false,
                esHiResReal = false,
                bitrateKbps = null,
                bitsPorMuestra = null,
                frecuenciaHz = null,
                canales = null,
                tamBytes = tamBytes,
                verificada = false,
                notaHonesta = "No se pudieron leer bytes del archivo."
            )
            return DatosAnalisis(
                null, null, null, null, null, null, null, null, null, null, false, null,
                null, null, null, null, null, 0L, cal,
                VeredictoAutenticidad(
                    EstadoAutenticidad.ARCHIVO_DANADO,
                    "Archivo vacío o sin acceso",
                    "SOP Open no pudo leer contenido de este archivo. Revisa que exista y tenga permiso de lectura.",
                    listOf("Bytes leídos: 0", "Extensión declarada: ${ext.ifBlank { "sin extensión" }}"),
                    esFlacReal = false
                )
            )
        }

        val firma = detectarFirma(cabecera)
        if (firma == FirmaReal.FLAC) {
            return analizarFlacStream(cabecera, entrada, nombreArchivo, ext, tamBytes, extraerPortada, id3Previo = false)
        }
        if (firma == FirmaReal.FLAC_CON_ID3) {
            val restoId3 = leerId3YSaltar(cabecera, entrada)
            if (restoId3 != null) {
                val (prefijoFlac, offsetFlac, metaId3) = restoId3
                val base = analizarFlacStream(prefijoFlac, entrada, nombreArchivo, ext, tamBytes - offsetFlac, extraerPortada, id3Previo = true)
                val evs = listOf("Advertencia: etiqueta ID3v2 de $offsetFlac bytes antepuesta a fLaC (no estándar).") + base.veredicto.evidencias
                return base.copy(
                    titulo = base.titulo ?: metaId3.titulo,
                    artista = base.artista ?: metaId3.artista,
                    album = base.album ?: metaId3.album,
                    anio = base.anio ?: metaId3.anio,
                    isrc = base.isrc ?: metaId3.isrc,
                    inicioAudioBytes = base.inicioAudioBytes + offsetFlac,
                    veredicto = base.veredicto.copy(evidencias = evs)
                )
            }
        }

        if (firma == FirmaReal.WAV) {
            return analizarWav(cabecera, entrada, ext, diceFlac, tamBytes)
        }

        val esId3Mp3 = firma == FirmaReal.MP3_ID3
        val metaId3 = if (esId3Mp3) parsearId3Ligero(cabecera, entrada, extraerPortada) else MetaId3()

        val evidencias = ArrayList<String>()
        evidencias.add("Extensión declarada: ${if (ext.isBlank()) "ninguna" else ".$ext"}")
        if (!mimeDeclarado.isNullOrBlank()) evidencias.add("Tipo declarado: $mimeDeclarado")
        evidencias.add("Firma real detectada: ${firma.nombre} (${hexInicio(cabecera, 8)})")
        if (tamBytes > 0) evidencias.add("Tamaño: ${formatearTam(tamBytes)}")

        val esAudio = firma != FirmaReal.NO_AUDIO_HTML &&
            firma != FirmaReal.NO_AUDIO_TEXTO &&
            firma != FirmaReal.NO_AUDIO_ZIP &&
            firma != FirmaReal.NO_AUDIO_PDF &&
            firma != FirmaReal.DESCONOCIDO

        val veredicto = when {
            diceFlac && !esAudio -> VeredictoAutenticidad(
                EstadoAutenticidad.FALSO_CONTENEDOR,
                "No es un archivo FLAC real",
                "Tiene extensión .flac, pero por dentro es ${firma.nombre}. No se reproduce ni se muestra como calidad sin pérdida.",
                evidencias,
                esFlacReal = false
            )
            diceFlac -> VeredictoAutenticidad(
                EstadoAutenticidad.FALSO_CONTENEDOR,
                "Etiqueta FLAC falsa: es ${firma.nombre}",
                "Este archivo se llama .$ext, pero su contenido real es ${firma.nombre} (no FLAC sin pérdida). SOP Open muestra su formato real y no promete lossless.",
                evidencias,
                esFlacReal = false
            )
            !esAudio -> VeredictoAutenticidad(
                EstadoAutenticidad.ARCHIVO_DANADO,
                "Archivo no válido como audio",
                "No se reconoció un formato de audio válido (${firma.nombre}). Prueba con otro archivo.",
                evidencias,
                esFlacReal = false
            )
            else -> VeredictoAutenticidad(
                EstadoAutenticidad.VERIFICADO_CON_PERDIDA,
                "${firma.nombre} (con pérdida)",
                "Archivo con pérdida real. SOP Open no lo etiqueta como FLAC ni como calidad sin pérdida.",
                evidencias,
                esFlacReal = false
            )
        }

        val notaCalidad = when {
            diceFlac -> "Declarado .flac, pero el contenido real es ${firma.nombre}. Sin confirmación de bitrate ni bits/frecuencia desde la cabecera."
            firma.lossless -> "Contenedor sin pérdida (${firma.nombre})."
            !esAudio -> "No es un archivo de audio reproducible."
            else -> "Audio con pérdida (${firma.nombre}). Los bits y la frecuencia se confirman al reproducir o analizar."
        }

        val cal = CalidadAudioOption(
            id = "real-${firma.name.lowercase(Locale.ROOT)}",
            etiqueta = if (!esAudio) "No válido (${firma.nombre})" else "${firma.codec} · Con pérdida",
            codec = firma.codec,
            contenedor = firma.contenedor,
            esLosslessReal = false,
            esHiResReal = false,
            bitrateKbps = null,
            bitsPorMuestra = null,
            frecuenciaHz = null,
            canales = null,
            tamBytes = tamBytes,
            verificada = esAudio,
            notaHonesta = notaCalidad
        )

        return DatosAnalisis(
            titulo = metaId3.titulo,
            artista = metaId3.artista,
            album = metaId3.album,
            albumArtista = metaId3.albumArtista,
            anio = metaId3.anio,
            pistaNumero = metaId3.pistaNumero,
            isrc = metaId3.isrc,
            encoder = metaId3.encoder,
            duracionMs = metaId3.durMs,
            letra = metaId3.letra,
            tieneLetra = !metaId3.letra.isNullOrBlank(),
            portadaBytes = metaId3.portadaBytes,
            rgTrackGainDb = null,
            rgTrackPeak = null,
            rgAlbumGainDb = null,
            rgAlbumPeak = null,
            md5Audio = null,
            inicioAudioBytes = metaId3.tamTag,
            calidad = cal,
            veredicto = veredicto
        )
    }

    private fun detectarFirma(b: ByteArray): FirmaReal {
        if (b.size >= 4 && b[0] == 'f'.code.toByte() && b[1] == 'L'.code.toByte() && b[2] == 'a'.code.toByte() && b[3] == 'C'.code.toByte()) {
            return FirmaReal.FLAC
        }
        if (b.size >= 10 && b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte()) {
            val tam = syncsafe(b, 6)
            // Si el encabezado ID3 es pequeño y los bytes justo después caben en `b`, ya podemos ver si es fLaC
            if (tam in 0..(b.size - 14)) {
                val p = 10 + tam
                if (b[p] == 'f'.code.toByte() && b[p + 1] == 'L'.code.toByte() && b[p + 2] == 'a'.code.toByte() && b[p + 3] == 'C'.code.toByte()) {
                    return FirmaReal.FLAC_CON_ID3
                }
            }
            return FirmaReal.MP3_ID3
        }
        if (b.size >= 12 &&
            b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() && b[3] == 'F'.code.toByte() &&
            b[8] == 'W'.code.toByte() && b[9] == 'A'.code.toByte() && b[10] == 'V'.code.toByte() && b[11] == 'E'.code.toByte()
        ) return FirmaReal.WAV

        if (b.size >= 4 && b[0] == 'O'.code.toByte() && b[1] == 'g'.code.toByte() && b[2] == 'g'.code.toByte() && b[3] == 'S'.code.toByte()) {
            val txt = String(b, Charsets.ISO_8859_1)
            return when {
                txt.contains("OpusHead") -> FirmaReal.OGG_OPUS
                txt.contains("vorbis") -> FirmaReal.OGG_VORBIS
                txt.contains("FLAC") -> FirmaReal.OGG_FLAC
                else -> FirmaReal.OGG_GENERICO
            }
        }
        if (b.size >= 8 && b[4] == 'f'.code.toByte() && b[5] == 't'.code.toByte() && b[6] == 'y'.code.toByte() && b[7] == 'p'.code.toByte()) {
            return FirmaReal.MP4_M4A
        }
        if (b.size >= 2 && (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xE0) == 0xE0 && (b[1].toInt() and 0x06) == 0x02) {
            return FirmaReal.MP3
        }
        if (b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() && b[2] == 3.toByte() && b[3] == 4.toByte()) {
            return FirmaReal.NO_AUDIO_ZIP
        }
        if (b.size >= 4 && b[0] == '%'.code.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'D'.code.toByte() && b[3] == 'F'.code.toByte()) {
            return FirmaReal.NO_AUDIO_PDF
        }
        val inicioTexto = String(b, 0, minOf(b.size, 32), Charsets.UTF_8).trimStart()
        if (inicioTexto.startsWith("<!DOCTYPE", ignoreCase = true) || inicioTexto.startsWith("<html", ignoreCase = true) || inicioTexto.startsWith("<?xml", ignoreCase = true)) {
            return FirmaReal.NO_AUDIO_HTML
        }
        if (inicioTexto.startsWith("{") || inicioTexto.startsWith("[") || (b.size >= 4 && b.take(16).all { it in 9..126 && it != 11.toByte() })) {
            return FirmaReal.NO_AUDIO_TEXTO
        }
        return FirmaReal.DESCONOCIDO
    }

    private fun analizarFlacStream(
        prefijo: ByteArray,
        resto: InputStream,
        nombreArchivo: String,
        ext: String,
        tamBytes: Long,
        extraerPortada: Boolean,
        id3Previo: Boolean
    ): DatosAnalisis {
        val stream = java.io.SequenceInputStream(java.io.ByteArrayInputStream(prefijo), resto)
        val magic = leerExacto(stream, 4)
        if (magic == null || String(magic, Charsets.ISO_8859_1) != "fLaC") {
            return errorFlac("Cabecera fLaC incompleta", ext, tamBytes)
        }
        var offset = 4L
        var metaTotal = 0L
        var ultimo = false
        var bloqueN = 0

        var sampleRate = 0
        var channels = 0
        var bits = 0
        var totalSamples = 0L
        var md5Hex: String? = null
        var tieneStreamInfo = false
        val comentarios = LinkedHashMap<String, MutableList<String>>()
        var portada: ByteArray? = null
        var tipoPortada = -1
        var errorEstructura: String? = null

        while (!ultimo && bloqueN++ < MAX_BLOQUES_FLAC) {
            val h = leerExacto(stream, 4)
            if (h == null) {
                errorEstructura = "Bloque de metadatos FLAC truncado."
                break
            }
            offset += 4
            ultimo = (h[0].toInt() and 0x80) != 0
            val tipo = h[0].toInt() and 0x7F
            val len = ((h[1].toInt() and 0xFF) shl 16) or ((h[2].toInt() and 0xFF) shl 8) or (h[3].toInt() and 0xFF)
            metaTotal += len
            if (metaTotal > MAX_META_BYTES) {
                errorEstructura = "Bloques de metadatos FLAC exceden el límite seguro (posible archivo corrupto)."
                break
            }
            when (tipo) {
                0 -> {
                    val b = leerExacto(stream, len)
                    if (b == null || b.size < 34) {
                        errorEstructura = "Bloque STREAMINFO incompleto o corrupto."
                        break
                    }
                    tieneStreamInfo = true
                    sampleRate = ((b[10].toInt() and 0xFF) shl 12) or ((b[11].toInt() and 0xFF) shl 4) or ((b[12].toInt() and 0xFF) ushr 4)
                    channels = ((b[12].toInt() and 0x0E) ushr 1) + 1
                    bits = (((b[12].toInt() and 0x01) shl 4) or ((b[13].toInt() and 0xF0) ushr 4)) + 1
                    totalSamples = ((b[13].toLong() and 0x0F) shl 32) or
                        ((b[14].toLong() and 0xFF) shl 24) or
                        ((b[15].toLong() and 0xFF) shl 16) or
                        ((b[16].toLong() and 0xFF) shl 8) or
                        (b[17].toLong() and 0xFF)
                    md5Hex = b.copyOfRange(18, 34).joinToString("") { "%02x".format(it) }
                }
                4 -> {
                    val b = leerExacto(stream, len)
                    if (b == null) {
                        errorEstructura = "Bloque de etiquetas FLAC truncado."
                        break
                    }
                    leerVorbisComments(b, comentarios)
                }
                6 -> {
                    if (extraerPortada && tipoPortada != 3 && len in 32..MAX_PORTADA_BYTES) {
                        val b = leerExacto(stream, len)
                        if (b != null) {
                            parsearPictureFlac(b)?.let { (t, bytes) ->
                                if (portada == null || t == 3) {
                                    portada = bytes
                                    tipoPortada = t
                                }
                            }
                        } else {
                            errorEstructura = "Bloque de portada FLAC truncado."
                            break
                        }
                    } else {
                        if (!saltarExacto(stream, len.toLong())) {
                            errorEstructura = "Salto de portada FLAC truncado."
                            break
                        }
                    }
                }
                127 -> {
                    errorEstructura = "Tipo de bloque FLAC inválido (127)."
                    break
                }
                else -> {
                    if (!saltarExacto(stream, len.toLong())) {
                        errorEstructura = "Bloque FLAC $tipo truncado."
                        break
                    }
                }
            }
            offset += len
        }

        if (!tieneStreamInfo || sampleRate <= 0 || bits !in 4..32 || channels !in 1..8 || errorEstructura != null) {
            return errorFlac(errorEstructura ?: "No se encontró un bloque STREAMINFO válido.", ext, tamBytes)
        }

        // Comprobar sincronización del primer cuadro real de audio FLAC (0xFFF8 o 0xFFF9)
        val muestraAudio = leerHasta(stream, 4096)
        val idxSync = buscarSyncCuadroFlac(muestraAudio)
        val bytesAudioReales = if (tamBytes > offset) (tamBytes - offset) else muestraAudio.size.toLong()
        val durMs = if (totalSamples > 0L) (totalSamples * 1000L) / sampleRate else null
        val bitrateKbps = if (durMs != null && durMs > 0L && bytesAudioReales > 0L) {
            ((bytesAudioReales * 8L) / durMs).toInt().coerceAtLeast(1)
        } else null
        val pcmBitrateKbps = (sampleRate.toDouble() * channels * bits) / 1000.0
        val md5Ceros = md5Hex == null || md5Hex.all { it == '0' }

        fun v(clave: String) = comentarios[clave]?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val titulo = v("TITLE")
        val artista = comentarios["ARTIST"]?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.joinToString(", ")?.takeIf { it.isNotEmpty() }
        val album = v("ALBUM")
        val albumArtista = v("ALBUMARTIST") ?: v("ALBUM ARTIST")
        val anio = extraerAnio(v("DATE") ?: v("YEAR") ?: v("ORIGINALDATE"))
        val pistaN = extraerEntero(v("TRACKNUMBER"))
        val isrc = v("ISRC")?.uppercase(Locale.ROOT)
        val encoder = v("ENCODER")
        val letra = (v("LYRICS") ?: v("UNSYNCEDLYRICS"))?.take(MAX_LETRA_CHARS)
        val rgGain = parsearNumero(v("REPLAYGAIN_TRACK_GAIN"))
        val rgPeak = parsearNumero(v("REPLAYGAIN_TRACK_PEAK"))
        val rgAGain = parsearNumero(v("REPLAYGAIN_ALBUM_GAIN"))
        val rgAPeak = parsearNumero(v("REPLAYGAIN_ALBUM_PEAK"))

        val evidencias = ArrayList<String>()
        evidencias.add("Firma real: fLaC · extensión declarada: ${if (ext.isBlank()) "ninguna" else ".$ext"}")
        evidencias.add("STREAMINFO: $bits bits · ${formatearFrecuencia(sampleRate)} · ${nombreCanales(channels)}")
        if (durMs != null) evidencias.add("Duración exacta por muestras: ${formatearDuracion(durMs)} ($totalSamples muestras)")
        if (bitrateKbps != null) {
            val pct = if (pcmBitrateKbps > 0) ((bitrateKbps / pcmBitrateKbps) * 100.0).toInt() else 0
            evidencias.add("Bitrate real de audio (sin portada/etiquetas): $bitrateKbps kbps ($pct% de PCM sin comprimir)")
        }
        evidencias.add(if (md5Ceros) "MD5 de audio: no grabado (000…000)" else "MD5 de audio: ${md5Hex!!.take(12)}…")
        if (!encoder.isNullOrBlank()) evidencias.add("Codificador declarado: $encoder")
        evidencias.add(if (idxSync >= 0) "Sincronización de cuadro FLAC válida (+$idxSync bytes tras metadatos)" else "No se encontró sincronización de cuadro FLAC en los primeros 4 KB de audio")
        if (id3Previo) evidencias.add("Contiene cabecera ID3 antepuesta al flujo FLAC")
        if (isrc != null) evidencias.add("ISRC en etiquetas: $isrc")

        val encoderSospechoso = encoder != null && RE_ENCODER_LOSSY.containsMatchIn(encoder)
        val ratioBajo = bitrateKbps != null && durMs != null && durMs >= 10_000L && pcmBitrateKbps > 0.0 && bitrateKbps < (pcmBitrateKbps * 0.14)
        val esHiRes = bits >= 24 && sampleRate > 48_000

        val veredicto = when {
            bytesAudioReales <= 0L || idxSync < 0 -> VeredictoAutenticidad(
                EstadoAutenticidad.ARCHIVO_DANADO,
                "FLAC dañado o incompleto",
                "La cabecera dice FLAC, pero los datos de audio no empiezan con cuadros FLAC válidos. Puede estar corrupto o manipulado.",
                evidencias,
                esFlacReal = false
            )
            encoderSospechoso -> VeredictoAutenticidad(
                EstadoAutenticidad.POSIBLE_TRANSCODIFICADO,
                "Sospecha de FLAC transcodificado",
                "El contenedor es FLAC real, pero la etiqueta de codificador menciona un formato con pérdida ($encoder). Revisa el espectro antes de confiar en su calidad.",
                evidencias,
                esFlacReal = true
            )
            ratioBajo -> VeredictoAutenticidad(
                EstadoAutenticidad.POSIBLE_TRANSCODIFICADO,
                "Bitrate inusualmente bajo para FLAC",
                "El contenedor es FLAC, pero el bitrate ($bitrateKbps kbps) es muy bajo frente a PCM ($bits bits / ${formatearFrecuencia(sampleRate)}). Puede ser silencio, tono puro o una fuente con pérdida; ejecuta el análisis de espectro.",
                evidencias,
                esFlacReal = true
            )
            esHiRes -> VeredictoAutenticidad(
                EstadoAutenticidad.VERIFICADO_HIRES,
                "Formato FLAC de alta resolución",
                "Entrada de $bits bits · ${formatearFrecuencia(sampleRate)}. La cabecera y el inicio del audio son compatibles con FLAC. No se confirma el origen.",
                evidencias,
                esFlacReal = true
            )
            else -> VeredictoAutenticidad(
                EstadoAutenticidad.VERIFICADO_LOSSLESS,
                "Formato FLAC detectado",
                "Entrada de $bits bits · ${formatearFrecuencia(sampleRate)}. La cabecera y el inicio del audio son compatibles con FLAC. No se confirma el origen.",
                evidencias,
                esFlacReal = true
            )
        }

        val etiquetaCal = buildString {
            append("FLAC")
            if (veredicto.esFlacReal && esHiRes && veredicto.estado == EstadoAutenticidad.VERIFICADO_HIRES) append(" · Alta resolución (entrada)")
            append(" · $bits bits · ${formatearFrecuencia(sampleRate)}")
            if (bitrateKbps != null) append(" · $bitrateKbps kbps")
        }

        val notaHonesta = when (veredicto.estado) {
            EstadoAutenticidad.ARCHIVO_DANADO -> "No se pudo validar el audio FLAC real."
            EstadoAutenticidad.POSIBLE_TRANSCODIFICADO -> "Origen sin confirmar. El espectro solo aporta indicios."
            else -> NOTA_FORMATO
        }

        val cal = CalidadAudioOption(
            id = "flac-$bits-$sampleRate",
            etiqueta = etiquetaCal,
            codec = "FLAC",
            contenedor = if (id3Previo) "ID3 + FLAC" else "FLAC",
            esLosslessReal = veredicto.esFlacReal && veredicto.estado != EstadoAutenticidad.ARCHIVO_DANADO,
            esHiResReal = esHiRes && veredicto.estado == EstadoAutenticidad.VERIFICADO_HIRES,
            bitrateKbps = bitrateKbps,
            bitsPorMuestra = bits,
            frecuenciaHz = sampleRate,
            canales = channels,
            tamBytes = tamBytes,
            verificada = veredicto.estado != EstadoAutenticidad.ARCHIVO_DANADO,
            notaHonesta = notaHonesta
        )

        return DatosAnalisis(
            titulo = titulo,
            artista = artista,
            album = album,
            albumArtista = albumArtista,
            anio = anio,
            pistaNumero = pistaN,
            isrc = isrc,
            encoder = encoder,
            duracionMs = durMs,
            letra = letra,
            tieneLetra = !letra.isNullOrBlank(),
            portadaBytes = portada,
            rgTrackGainDb = rgGain,
            rgTrackPeak = rgPeak,
            rgAlbumGainDb = rgAGain,
            rgAlbumPeak = rgAPeak,
            md5Audio = if (md5Ceros) null else md5Hex,
            inicioAudioBytes = offset,
            calidad = cal,
            veredicto = veredicto
        )
    }

    private fun analizarWav(
        prefijo: ByteArray,
        resto: InputStream,
        ext: String,
        diceFlac: Boolean,
        tamBytes: Long
    ): DatosAnalisis {
        val stream = java.io.SequenceInputStream(java.io.ByteArrayInputStream(prefijo), resto)
        val hdr = leerExacto(stream, 12) ?: return errorFlac("Cabecera WAV incompleta", ext, tamBytes)
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var dataSize = 0L
        var chunks = 0
        while (chunks++ < 64) {
            val ch = leerExacto(stream, 8) ?: break
            val id = String(ch, 0, 4, Charsets.ISO_8859_1)
            val size = le32(ch, 4).toLong() and 0xFFFFFFFFL
            if (id == "fmt " && size >= 16) {
                val fmt = leerExacto(stream, 16) ?: break
                audioFormat = le16(fmt, 0)
                channels = le16(fmt, 2)
                sampleRate = le32(fmt, 4)
                bits = le16(fmt, 14)
                if (size > 16 && !saltarExacto(stream, size - 16)) break
            } else if (id == "data") {
                dataSize = size
                break
            } else {
                val pad = if ((size and 1L) == 1L) 1L else 0L
                if (!saltarExacto(stream, size + pad)) break
            }
        }
        val esPcm = audioFormat == 1 || audioFormat == 3
        val bytesPorMuestra = if (channels > 0 && bits > 0) (channels * bits) / 8 else 0
        val durMs = if (esPcm && sampleRate > 0 && bytesPorMuestra > 0 && dataSize > 0) {
            (dataSize * 1000L) / (sampleRate.toLong() * bytesPorMuestra)
        } else null
        val bitrate = if (esPcm && sampleRate > 0 && channels > 0 && bits > 0) {
            (sampleRate.toLong() * channels * bits / 1000L).toInt()
        } else null
        val esHiRes = esPcm && bits >= 24 && sampleRate > 48_000
        val evs = ArrayList<String>().apply {
            add("Extensión declarada: ${if (ext.isBlank()) "ninguna" else ".$ext"}")
            add("Firma real: RIFF/WAVE (formato=$audioFormat)")
            if (sampleRate > 0 && bits > 0 && channels > 0) add("PCM: $bits bits · ${formatearFrecuencia(sampleRate)} · ${nombreCanales(channels)}")
            if (bitrate != null) add("Bitrate PCM: $bitrate kbps")
        }
        val veredicto = if (diceFlac) {
            VeredictoAutenticidad(
                EstadoAutenticidad.FALSO_CONTENEDOR,
                "Etiqueta FLAC falsa: es WAV sin comprimir",
                "El archivo termina en .flac, pero su contenedor real es WAV/PCM. Aunque sea sin pérdida, no es un archivo FLAC.",
                evs,
                esFlacReal = false
            )
        } else {
            VeredictoAutenticidad(
                if (esHiRes) EstadoAutenticidad.VERIFICADO_HIRES else EstadoAutenticidad.VERIFICADO_LOSSLESS,
                if (esHiRes) "WAV/PCM alta resolución (entrada)" else "WAV/PCM sin pérdida (cabecera)",
                "Audio PCM sin comprimir leído desde la cabecera RIFF/WAVE. No se confirma el origen.",
                evs,
                esFlacReal = false
            )
        }
        val cal = CalidadAudioOption(
            id = "wav-$bits-$sampleRate",
            etiqueta = if (sampleRate > 0 && bits > 0) "WAV/PCM · $bits bits · ${formatearFrecuencia(sampleRate)}" else "WAV/PCM",
            codec = "PCM",
            contenedor = "RIFF / WAV",
            esLosslessReal = esPcm,
            esHiResReal = esHiRes,
            bitrateKbps = bitrate,
            bitsPorMuestra = bits.takeIf { it > 0 },
            frecuenciaHz = sampleRate.takeIf { it > 0 },
            canales = channels.takeIf { it > 0 },
            tamBytes = tamBytes,
            verificada = esPcm && sampleRate > 0,
            notaHonesta = if (diceFlac) "Es WAV/PCM, no FLAC." else "Audio PCM sin compresión."
        )
        return DatosAnalisis(
            null, null, null, null, null, null, null, null, durMs, null, false, null,
            null, null, null, null, null, 44L, cal, veredicto
        )
    }

    private fun errorFlac(motivo: String, ext: String, tamBytes: Long): DatosAnalisis {
        val cal = CalidadAudioOption(
            id = "danado",
            etiqueta = "FLAC inválido o dañado",
            codec = "FLAC (dañado)",
            contenedor = "FLAC",
            esLosslessReal = false,
            esHiResReal = false,
            bitrateKbps = null,
            bitsPorMuestra = null,
            frecuenciaHz = null,
            canales = null,
            tamBytes = tamBytes,
            verificada = false,
            notaHonesta = motivo
        )
        return DatosAnalisis(
            null, null, null, null, null, null, null, null, null, null, false, null,
            null, null, null, null, null, 0L, cal,
            VeredictoAutenticidad(
                EstadoAutenticidad.ARCHIVO_DANADO,
                "Archivo FLAC dañado",
                "No se pudo verificar este archivo como FLAC válido: $motivo",
                listOf("Extensión declarada: ${ext.ifBlank { "ninguna" }}", "Motivo: $motivo"),
                esFlacReal = false
            )
        )
    }

    /**
     * Busca sincronización de cuadro FLAC:
     * byte 0 = 0xFF, byte 1 = 0xF8 (bloque fijo) o 0xF9 (bloque variable), y tasa/bloque reservados no válidos descartados.
     */
    internal fun buscarSyncCuadroFlac(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = bytes[i + 1].toInt() and 0xFF
            if (b0 == 0xFF && (b1 == 0xF8 || b1 == 0xF9)) {
                val b2 = bytes[i + 2].toInt() and 0xFF
                val b3 = bytes[i + 3].toInt() and 0xFF
                val blockCode = (b2 ushr 4) and 0x0F
                val rateCode = b2 and 0x0F
                val chCode = (b3 ushr 4) and 0x0F
                if (blockCode != 0 && rateCode != 0x0F && chCode <= 10) return i
            }
        }
        return -1
    }

    private class MetaId3(
        val titulo: String? = null,
        val artista: String? = null,
        val album: String? = null,
        val albumArtista: String? = null,
        val anio: Int? = null,
        val pistaNumero: Int? = null,
        val isrc: String? = null,
        val encoder: String? = null,
        val durMs: Long? = null,
        val letra: String? = null,
        val portadaBytes: ByteArray? = null,
        val tamTag: Long = 0L
    )

    private fun leerId3YSaltar(cabecera: ByteArray, resto: InputStream): Triple<ByteArray, Long, MetaId3>? {
        val tam = syncsafe(cabecera, 6)
        if (tam <= 0 || tam > MAX_META_BYTES) return null
        val totalTag = 10 + tam
        val stream = java.io.SequenceInputStream(java.io.ByteArrayInputStream(cabecera), resto)
        val tagBytes = leerExacto(stream, totalTag) ?: return null
        val meta = parsearMarcosId3(tagBytes, totalTag, extraerPortada = false)
        val sig4 = leerExacto(stream, 4) ?: return null
        if (String(sig4, Charsets.ISO_8859_1) != "fLaC") return null
        return Triple(sig4, totalTag.toLong(), meta)
    }

    private fun parsearId3Ligero(cabecera: ByteArray, resto: InputStream, extraerPortada: Boolean): MetaId3 {
        val tam = syncsafe(cabecera, 6)
        if (tam <= 0 || tam > 8 * 1024 * 1024) return MetaId3()
        val stream = java.io.SequenceInputStream(java.io.ByteArrayInputStream(cabecera), resto)
        val total = 10 + tam
        val b = leerExacto(stream, total) ?: return MetaId3()
        return parsearMarcosId3(b, total, extraerPortada)
    }

    private fun parsearMarcosId3(b: ByteArray, fin: Int, extraerPortada: Boolean): MetaId3 {
        val ver = b[3].toInt() and 0xFF
        if (ver != 3 && ver != 4) return MetaId3(tamTag = fin.toLong())
        val v4 = ver == 4
        var p = 10
        if ((b[5].toInt() and 0x40) != 0 && p + 4 <= fin) {
            p += if (v4) syncsafe(b, p) else be32(b, p) + 4
        }
        var titulo: String? = null
        var artista: String? = null
        var album: String? = null
        var aa: String? = null
        var anio: Int? = null
        var pista: Int? = null
        var isrc: String? = null
        var encoder: String? = null
        var dur: Long? = null
        var letra: String? = null
        var portada: ByteArray? = null

        while (p + 10 <= fin && p + 10 <= b.size) {
            if (b[p].toInt() == 0) break
            val id = String(b, p, 4, Charsets.ISO_8859_1)
            val sz = if (v4) syncsafe(b, p + 4) else be32(b, p + 4)
            if (sz < 0 || p + 10 + sz > fin || p + 10 + sz > b.size) break
            val c = b.copyOfRange(p + 10, p + 10 + sz)
            when (id) {
                "TIT2" -> titulo = leerTextoId3(c)
                "TPE1" -> artista = leerTextoId3(c)
                "TALB" -> album = leerTextoId3(c)
                "TPE2" -> aa = leerTextoId3(c)
                "TYER", "TDRC" -> if (anio == null) anio = extraerAnio(leerTextoId3(c))
                "TRCK" -> pista = extraerEntero(leerTextoId3(c))
                "TSRC" -> isrc = leerTextoId3(c)?.uppercase(Locale.ROOT)
                "TSSE" -> encoder = leerTextoId3(c)
                "TLEN" -> dur = leerTextoId3(c)?.toLongOrNull()
                "USLT" -> if (letra == null) letra = leerUslt(c)?.take(MAX_LETRA_CHARS)
                "APIC" -> if (extraerPortada && portada == null) portada = leerApic(c)
            }
            p += 10 + sz
        }
        return MetaId3(titulo, artista, album, aa, anio, pista, isrc, encoder, dur, letra, portada, fin.toLong())
    }

    private fun leerTextoId3(c: ByteArray): String? {
        if (c.size < 2) return null
        val enc = c[0].toInt() and 0xFF
        val raw = when (enc) {
            0 -> String(c, 1, c.size - 1, Charsets.ISO_8859_1)
            1 -> String(c, 1, c.size - 1, Charsets.UTF_16)
            2 -> String(c, 1, c.size - 1, Charsets.UTF_16BE)
            3 -> String(c, 1, c.size - 1, Charsets.UTF_8)
            else -> return null
        }
        return raw.replace("\uFEFF", "").replace('\u0000', ' ').trim().takeIf { it.isNotEmpty() }
    }

    private fun leerUslt(c: ByteArray): String? {
        if (c.size < 5) return null
        val enc = c[0].toInt() and 0xFF
        var k = 4
        if (enc == 1 || enc == 2) {
            while (k + 1 < c.size && !(c[k].toInt() == 0 && c[k + 1].toInt() == 0)) k += 2
            k += 2
        } else {
            while (k < c.size && c[k].toInt() != 0) k++
            k++
        }
        if (k >= c.size) return null
        val cs = when (enc) { 0 -> Charsets.ISO_8859_1; 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 }
        return String(c, k, c.size - k, cs).trimEnd('\u0000').replace("\r\n", "\n").takeIf { it.isNotBlank() }
    }

    private fun leerApic(c: ByteArray): ByteArray? {
        if (c.size < 4) return null
        val enc = c[0].toInt() and 0xFF
        var k = 1
        while (k < c.size && c[k].toInt() != 0) k++
        k += 2 // null + tipo imagen
        if (enc == 1 || enc == 2) {
            while (k + 1 < c.size && !(c[k].toInt() == 0 && c[k + 1].toInt() == 0)) k += 2
            k += 2
        } else {
            while (k < c.size && c[k].toInt() != 0) k++
            k++
        }
        return if (k in 1 until c.size) c.copyOfRange(k, c.size) else null
    }

    private fun leerVorbisComments(b: ByteArray, out: MutableMap<String, MutableList<String>>) {
        if (b.size < 8) return
        val vendorLen = le32(b, 0)
        if (vendorLen < 0 || 4L + vendorLen + 4 > b.size) return
        var p = 4 + vendorLen
        val count = le32(b, p); p += 4
        if (count < 0 || count > 2000) return
        for (i in 0 until count) {
            if (p + 4 > b.size) break
            val l = le32(b, p); p += 4
            if (l < 0 || p + l > b.size) break
            val entry = String(b, p, l, Charsets.UTF_8); p += l
            val eq = entry.indexOf('=')
            if (eq > 0) {
                val k = entry.substring(0, eq).uppercase(Locale.ROOT)
                val v = entry.substring(eq + 1)
                out.getOrPut(k) { ArrayList() }.add(v)
            }
        }
    }

    private fun parsearPictureFlac(b: ByteArray): Pair<Int, ByteArray>? {
        if (b.size < 32) return null
        var p = 0
        val tipo = be32(b, p); p += 4
        val ml = be32(b, p); p += 4
        if (ml < 0 || p + ml + 4 > b.size) return null
        p += ml
        val dl = be32(b, p); p += 4
        if (dl < 0 || p + dl + 20 > b.size) return null
        p += dl + 16
        val n = be32(b, p); p += 4
        if (n <= 0 || p + n > b.size) return null
        return tipo to b.copyOfRange(p, p + n)
    }

    // ---------- Análisis espectral FFT Radix-2 propio (pure Kotlin, bajo demanda) ----------

    /**
     * Evalúa ventanas PCM mono normalizadas (-1..1) para detectar cortes abruptos tipo «brick wall»
     * típicos de MP3/AAC transcodificados a FLAC o de falso reescalado Hi-Res.
     */
    fun analizarEspectroPcm(muestrasMono: FloatArray, sampleRateHz: Int): ResultadoEspectro {
        val nFft = 4096
        if (sampleRateHz < 32_000 || muestrasMono.size < nFft) {
            return ResultadoEspectro(
                concluyente = false,
                corteDetectadoHz = null,
                sospechaTranscodificado = false,
                resumen = "No hay suficientes muestras PCM para un análisis espectral confiable.",
                ventanasAnalizadas = 0,
                energiaRefDb = -120.0,
                energia16kDb = null,
                energia19kDb = null,
                energia24kPlusDb = null
            )
        }
        val maxVentanas = minOf(8, muestrasMono.size / nFft)
        val paso = if (maxVentanas <= 1) 0 else (muestrasMono.size - nFft) / (maxVentanas - 1)
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)
        val espectroMedio = DoubleArray(nFft / 2)
        val ventanaHann = DoubleArray(nFft) { i -> 0.5 * (1.0 - cos(2.0 * PI * i / (nFft - 1))) }

        var ventanasActivas = 0
        for (v in 0 until maxVentanas) {
            val ini = v * paso
            var energiaVent = 0.0
            for (i in 0 until nFft) {
                val x = muestrasMono[ini + i].toDouble()
                energiaVent += x * x
                re[i] = x * ventanaHann[i]
                im[i] = 0.0
            }
            if (energiaVent / nFft < 1e-6) continue // silencio
            fftRadix2(re, im)
            for (k in 0 until nFft / 2) {
                val mag = sqrt(re[k] * re[k] + im[k] * im[k]) / (nFft * 0.25)
                espectroMedio[k] += mag * mag
            }
            ventanasActivas++
        }

        if (ventanasActivas == 0) {
            return ResultadoEspectro(
                concluyente = false,
                corteDetectadoHz = null,
                sospechaTranscodificado = false,
                resumen = "Las ventanas analizadas estaban en silencio; no se pudo concluir sobre el espectro.",
                ventanasAnalizadas = 0,
                energiaRefDb = -120.0,
                energia16kDb = null,
                energia19kDb = null,
                energia24kPlusDb = null
            )
        }

        fun bandaDb(fMin: Double, fMax: Double): Double? {
            val nyquist = sampleRateHz * 0.5
            if (fMin >= nyquist) return null
            val k0 = ((fMin * nFft) / sampleRateHz).toInt().coerceIn(1, nFft / 2 - 1)
            val k1 = ((minOf(fMax, nyquist * 0.99) * nFft) / sampleRateHz).toInt().coerceIn(k0, nFft / 2 - 1)
            var suma = 0.0
            val count = (k1 - k0 + 1).coerceAtLeast(1)
            for (k in k0..k1) suma += espectroMedio[k] / ventanasActivas
            val rms = sqrt((suma / count).coerceAtLeast(1e-12))
            return 20.0 * log10(rms)
        }

        val refDb = bandaDb(8_000.0, 14_000.0) ?: -120.0
        val e16Db = bandaDb(16_500.0, 18_500.0)
        val e19Db = bandaDb(19_800.0, 21_200.0)
        val e24Db = if (sampleRateHz >= 88_200) bandaDb(24_000.0, 32_000.0) else null
        val refHiDb = if (sampleRateHz >= 88_200) bandaDb(14_000.0, 20_000.0) else null

        if (refDb < -58.0) {
            return ResultadoEspectro(
                concluyente = false,
                corteDetectadoHz = null,
                sospechaTranscodificado = false,
                resumen = "Pista con poca energía en agudos (${"%.0f".format(Locale.US, refDb)} dBFS en 8–14 kHz). No se acusa ni se confirma por espectro.",
                ventanasAnalizadas = ventanasActivas,
                energiaRefDb = refDb,
                energia16kDb = e16Db,
                energia19kDb = e19Db,
                energia24kPlusDb = e24Db
            )
        }

        // Corte abrupto típico de MP3 128 kbps (~16 kHz)
        if (e16Db != null && (refDb - e16Db) >= 38.0 && e16Db < -72.0) {
            return ResultadoEspectro(
                concluyente = true,
                corteDetectadoHz = 16_000,
                sospechaTranscodificado = true,
                resumen = "Corte abrupto cerca de 16 kHz (caída de ${"%.0f".format(Locale.US, refDb - e16Db)} dB). Patrón típico de audio con pérdida (tipo 128 kbps) guardado dentro de FLAC.",
                ventanasAnalizadas = ventanasActivas,
                energiaRefDb = refDb,
                energia16kDb = e16Db,
                energia19kDb = e19Db,
                energia24kPlusDb = e24Db
            )
        }

        // Corte abrupto típico de MP3 256–320 kbps / AAC (~20 kHz)
        if (e19Db != null && e16Db != null && (e16Db - e19Db) >= 35.0 && e19Db < -74.0) {
            return ResultadoEspectro(
                concluyente = true,
                corteDetectadoHz = 20_000,
                sospechaTranscodificado = true,
                resumen = "Corte abrupto cerca de 20 kHz (caída de ${"%.0f".format(Locale.US, e16Db - e19Db)} dB). Posible transcodificado desde audio con pérdida alta.",
                ventanasAnalizadas = ventanasActivas,
                energiaRefDb = refDb,
                energia16kDb = e16Db,
                energia19kDb = e19Db,
                energia24kPlusDb = e24Db
            )
        }

        // Posible falso Hi-Res (44,1/48 kHz reescalado a 88,2/96+ kHz sin contenido sobre 22 kHz)
        if (sampleRateHz >= 88_200 && refHiDb != null && e24Db != null && refHiDb > -56.0 && (refHiDb - e24Db) >= 40.0 && e24Db < -78.0) {
            return ResultadoEspectro(
                concluyente = true,
                corteDetectadoHz = 22_050,
                sospechaTranscodificado = true,
                resumen = "El archivo declara ${formatearFrecuencia(sampleRateHz)}, pero sobre 24 kHz cae ${"%.0f".format(Locale.US, refHiDb - e24Db)} dB. Posible máster 44,1/48 kHz reescalado.",
                ventanasAnalizadas = ventanasActivas,
                energiaRefDb = refDb,
                energia16kDb = e16Db,
                energia19kDb = e19Db,
                energia24kPlusDb = e24Db
            )
        }

        return ResultadoEspectro(
            concluyente = true,
            corteDetectadoHz = null,
            sospechaTranscodificado = false,
            resumen = if (sampleRateHz >= 88_200) {
                "Sin corte abrupto detectado en ${ventanasActivas} ventanas (contenido activo hasta > 24 kHz)."
            } else {
                "Sin corte abrupto detectado en ${ventanasActivas} ventanas (energía normal hasta ~20 kHz)."
            },
            ventanasAnalizadas = ventanasActivas,
            energiaRefDb = refDb,
            energia16kDb = e16Db,
            energia19kDb = e19Db,
            energia24kPlusDb = e24Db
        )
    }

    /** FFT Cooley-Tukey Radix-2 in-place (n debe ser potencia de 2). */
    internal fun fftRadix2(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                    val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe
                    im[i + k + len / 2] = uIm - vIm
                    val nextRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    // ---------- Helpers ----------

    fun formatearFrecuencia(hz: Int): String = when {
        hz <= 0 -> "—"
        hz % 1000 == 0 -> "${hz / 1000} kHz"
        else -> String.format(Locale.US, "%.1f kHz", hz / 1000.0).replace('.', ',')
    }

    fun nombreCanales(ch: Int): String = when (ch) {
        1 -> "Mono"
        2 -> "Estéreo"
        6 -> "5.1"
        8 -> "7.1"
        else -> "$ch canales"
    }

    fun formatearDuracion(ms: Long): String {
        val seg = (ms / 1000L).coerceAtLeast(0L)
        return if (seg >= 3600L) String.format(Locale.US, "%d:%02d:%02d", seg / 3600L, (seg / 60L) % 60L, seg % 60L)
        else String.format(Locale.US, "%d:%02d", seg / 60L, seg % 60L)
    }

    fun formatearTam(bytes: Long): String = when {
        bytes <= 0L -> "—"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0)).replace('.', ',')
    }

    private fun leerHasta(i: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, 64))
        val buf = ByteArray(minOf(max, 1024))
        var total = 0
        while (total < max) {
            val r = i.read(buf, 0, minOf(buf.size, max - total))
            if (r <= 0) break
            out.write(buf, 0, r)
            total += r
        }
        return out.toByteArray()
    }

    private fun leerExacto(i: InputStream, n: Int): ByteArray? {
        if (n < 0) return null
        val b = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = i.read(b, off, n - off)
            if (r < 0) return null
            off += r
        }
        return b
    }

    private fun saltarExacto(i: InputStream, bytes: Long): Boolean {
        var restante = bytes
        while (restante > 0L) {
            val s = i.skip(restante)
            if (s > 0L) restante -= s
            else {
                if (i.read() < 0) return false
                restante--
            }
        }
        return true
    }

    private fun syncsafe(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or
            ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or
            (b[o + 3].toInt() and 0x7F)

    private fun be32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun le16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun extraerAnio(s: String?): Int? =
        s?.let { Regex("""(\d{4})""").find(it)?.value?.toIntOrNull() }

    private fun extraerEntero(s: String?): Int? =
        s?.trim()?.let { Regex("""^\d+""").find(it)?.value?.toIntOrNull() }

    private fun parsearNumero(s: String?): Double? =
        s?.let { Regex("""[-+]?\d+(?:[.,]\d+)?""").find(it)?.value?.replace(',', '.')?.toDoubleOrNull() }

    private fun hexInicio(b: ByteArray, max: Int): String =
        b.take(max).joinToString(" ") { "%02X".format(it) }
}
