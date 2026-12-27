package app.seaofproblems.plus
/** Experimento Carlos: usar fuentes existentes por debajo, aprender y reemplazar una por una por las nuestras. */
object FuentesExperimento {
    val activas = listOf("qobuz","lossless_flac","jiosaavn","internet_archive","jamendo","webdav","youtube_music")
    fun estaActiva(id: String) = id in activas
}
