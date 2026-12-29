package app.seaofproblems

import org.schabi.newpipe.extractor.stream.StreamExtractor
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType

// Solo para video bajo demanda con una ruta de medios independiente del extractor.
internal inline fun infoVideoMovil(
    completa: () -> StreamInfo,
    metadatos: () -> StreamInfo?
): StreamInfo = try {
    completa()
} catch (sinPistas: StreamInfo.StreamExtractException) {
    metadatos() ?: throw sinPistas
}

internal fun StreamExtractor.metadatosVideo(idEsperado: String, urlVideo: String): StreamInfo? {
    if (id != idEsperado || streamType != StreamType.VIDEO_STREAM) return null
    val extractor = this
    return StreamInfo(serviceId, urlVideo, urlVideo, StreamType.VIDEO_STREAM, idEsperado, name, 0).apply {
        setDuration(runCatching { extractor.length }.getOrDefault(-1L))
        setUploaderName(runCatching { extractor.uploaderName }.getOrDefault(""))
        setThumbnails(runCatching { extractor.thumbnails }.getOrNull().orEmpty())
        setStreamSegments(runCatching { extractor.streamSegments }.getOrNull().orEmpty())
        setSubtitles(runCatching { extractor.subtitlesDefault }.getOrNull().orEmpty())
        setRelatedItems(runCatching { extractor.relatedItems?.items }.getOrNull().orEmpty())
    }
}
