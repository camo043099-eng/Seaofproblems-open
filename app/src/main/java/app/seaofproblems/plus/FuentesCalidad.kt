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
    val ordenInterno = FuentesInternas.ORDEN_DEFECTO.map { requireNotNull(FuentesInternas.fuenteCalidadDe(it)) }
    fun esFlacVerificado(c: CandidatoCalidad): Boolean =
        c.urlHttps.startsWith("https://") && c.codec.equals("flac", true) && (c.bits ?: 0) in 16..32 && (c.frecuenciaHz ?: 0) in 1..655350
}
