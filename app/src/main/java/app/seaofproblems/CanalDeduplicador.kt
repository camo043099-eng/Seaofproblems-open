package app.seaofproblems

import java.net.URI

/**
 * Deduplicación canónica de canales en resultados de búsqueda (p. ej. evitar que el mismo canal
 * salga dos veces como tarjeta destacada y dentro de la primera página o paginación).
 */
object CanalDeduplicador {

    /**
     * Devuelve una clave estable de canal a partir de [url], o `null` si no parece ser un canal.
     * Prioriza `/channel/UC...`, luego `/@handle` en minúsculas, luego `/c/...` y `/user/...`,
     * quitando esquema, query, fragmento y barras finales.
     */
    fun claveCanal(url: String?, handleHint: String? = null): String? {
        val raw = url?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val path = try {
                val u = URI(if (raw.contains("://")) raw else "https://$raw")
                u.rawPath.orEmpty()
            } catch (_: Exception) {
                raw.substringAfter("://", raw).substringAfter('/', "").let { "/$it" }
            }.substringBefore('?').substringBefore('#').trimEnd('/')

            Regex("""/(channel)/(UC[A-Za-z0-9_-]{20,})""", RegexOption.IGNORE_CASE).find(path)?.let {
                return "uc:${it.groupValues[2]}"
            }
            Regex("""/(@[^/]+)""").find(path)?.let {
                return "h:${it.groupValues[1].lowercase()}"
            }
            Regex("""/(c|user)/([^/]+)""", RegexOption.IGNORE_CASE).find(path)?.let {
                return "${it.groupValues[1].lowercase()}:${it.groupValues[2].lowercase()}"
            }
            if (path.isNotBlank() && path != "/") {
                return "p:${path.lowercase()}"
            }
        }
        val h = handleHint?.trim()?.takeIf { it.startsWith("@") }
        return h?.let { "h:${it.lowercase()}" }
    }

    /**
     * Deduplica canales por identidad canónica conservando el orden de la primera aparición.
     * También evita repetir elementos con la misma URL exacta.
     *
     * Cuando una tarjeta de canal ya tiene nombre normalizado idéntico y coincide su handle
     * (uno llega con `/channel/UC...` y otro con `/@handle`), ambos se colapsan en uno solo.
     */
    fun <T> deduplicar(
        lista: List<T>,
        esCanal: (T) -> Boolean,
        urlDe: (T) -> String,
        handleDe: (T) -> String? = { null },
        nombreDe: (T) -> String = { "" }
    ): List<T> {
        val urlsVistas = HashSet<String>()
        val canalesVistos = HashSet<String>()
        val handlesVistos = HashSet<String>()
        val nombresCanalVistos = HashSet<String>()
        val salida = ArrayList<T>(lista.size)

        for (item in lista) {
            val url = urlDe(item).trim()
            if (esCanal(item)) {
                val clave = claveCanal(url, handleDe(item))
                val handle = handleDe(item)?.trim()?.lowercase()?.takeIf { it.startsWith("@") }
                    ?: Regex("""/(@[^/?#]+)""").find(url)?.groupValues?.get(1)?.lowercase()
                val nombreNorm = normalizarNombre(nombreDe(item))
                val dupClave = clave != null && clave in canalesVistos
                val dupHandle = handle != null && handle in handlesVistos
                val dupUrl = url.isNotEmpty() && url in urlsVistas
                val dupNombreYUrlSinId = nombreNorm.isNotEmpty() && nombreNorm in nombresCanalVistos &&
                    (clave == null || (dupHandle || clave.startsWith("h:") || clave.startsWith("c:") || clave.startsWith("user:")))
                // Si ambos traen el mismo nombre normalizado y uno llega como UC... y otro como @handle en la misma tanda,
                // se evita duplicar la tarjeta destacada (caso Shenhe duplicado por rutas distintas).
                val dupNombreIgual = nombreNorm.length >= 3 && nombreNorm in nombresCanalVistos &&
                    (handle == null || handle in handlesVistos || clave?.startsWith("uc:") == true)
                if (dupClave || dupHandle || dupUrl || dupNombreYUrlSinId || dupNombreIgual) continue
                if (clave != null) canalesVistos.add(clave)
                if (handle != null) handlesVistos.add(handle)
                if (url.isNotEmpty()) urlsVistas.add(url)
                if (nombreNorm.isNotEmpty()) nombresCanalVistos.add(nombreNorm)
                salida.add(item)
            } else {
                if (url.isNotEmpty() && !urlsVistas.add(url)) continue
                salida.add(item)
            }
        }
        return salida
    }

    /**
     * Filtra [nuevos] contra una colección ya visible [existentes] usando la misma regla canónica de canales.
     */
    fun <T> filtrarNuevos(
        existentes: List<T>,
        nuevos: List<T>,
        esCanal: (T) -> Boolean,
        urlDe: (T) -> String,
        handleDe: (T) -> String? = { null },
        nombreDe: (T) -> String = { "" }
    ): List<T> {
        val combinada = deduplicar(existentes + nuevos, esCanal, urlDe, handleDe, nombreDe)
        return combinada.drop(existentes.size.coerceAtMost(combinada.size))
    }

    private fun normalizarNombre(t: String): String =
        java.text.Normalizer.normalize(t.lowercase().trim(), java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
}
