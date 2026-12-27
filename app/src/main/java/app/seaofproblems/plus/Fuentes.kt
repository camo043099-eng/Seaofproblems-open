package app.seaofproblems.plus

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Las preferencias guardan capacidades concedidas por la persona, nunca credenciales. */
internal data class Fuente(
    val id: String,
    val nombre: String,
    val base: String,
    val activa: Boolean = true,
    val buscar: Boolean = true,
    val reproducir: Boolean = true,
    val fallos: Int = 0
) {
    val cuarentena get() = fallos >= 3
    val soloRepositorio get() = runCatching {
        java.net.URI(base).host.equals("raw.githubusercontent.com", true)
    }.getOrDefault(false)
    val disponible get() = activa && !cuarentena && !soloRepositorio
    fun resultado(exito: Boolean) = if (!disponible) this else copy(fallos = if (exito) 0 else (fallos + 1).coerceAtMost(3))
    fun estado() = when {
        soloRepositorio -> "Solo manifiesto · falta la API del catálogo"
        cuarentena -> "Cuarentena · 3 fallos"
        !activa -> "Desactivada"
        fallos > 0 -> "Fallos · $fallos de 3"
        !buscar && !reproducir -> "Sin permisos"
        else -> "Activa"
    }
}

internal data class Grabacion(val titulo: String, val artista: String, val seg: Long, val isrc: String = "", val muestra: Boolean = false) {
    private fun limpio(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    fun coincide(otra: Grabacion): Boolean {
        if (muestra || otra.muestra || seg <= 0 || otra.seg <= 0 || abs(seg - otra.seg) > 3) return false
        if (isrc.isNotBlank() && otra.isrc.isNotBlank() && !isrc.trim().equals(otra.isrc.trim(), true)) return false
        val nombre = limpio(titulo)
        val autor = limpio(artista)
        return nombre.isNotBlank() && autor.isNotBlank() && nombre == limpio(otra.titulo) && autor == limpio(otra.artista)
    }
}
