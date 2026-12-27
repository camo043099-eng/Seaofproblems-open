package app.seaofproblems.plus

/** Fuentes internas de calidad por debajo de SOP Open. Experimento: usar las existentes, aprender y crear las nuestras. */
enum class FuenteCalidad(val visible: Boolean, val activaPorDefecto: Boolean) {
    INTERNET_ARCHIVE(false, true),
    JAMENDO(false, false),
    WEBDAV_PERSONAL(false, false),
    QOBUZ_EXPERIMENTO(false, false),
    LOSSLESS_EXPERIMENTO(false, false),
    JIOSAAVN_EXPERIMENTO(false, false),
    YOUTUBE_MUSIC_BASE(false, true)
}

data class CandidatoCalidad(val fuente: FuenteCalidad, val urlHttps: String, val codec: String, val bits: Int?, val frecuenciaHz: Int?)

object FuentesCalidad {
    val ordenInterno = listOf(
        FuenteCalidad.INTERNET_ARCHIVE,
        FuenteCalidad.JAMENDO,
        FuenteCalidad.WEBDAV_PERSONAL,
        FuenteCalidad.QOBUZ_EXPERIMENTO,
        FuenteCalidad.LOSSLESS_EXPERIMENTO,
        FuenteCalidad.JIOSAAVN_EXPERIMENTO,
        FuenteCalidad.YOUTUBE_MUSIC_BASE
    )
    fun esFlacVerificado(c: CandidatoCalidad): Boolean =
        c.urlHttps.startsWith("https://") && c.codec.equals("flac", true) && (c.bits ?: 0) >= 16
}
