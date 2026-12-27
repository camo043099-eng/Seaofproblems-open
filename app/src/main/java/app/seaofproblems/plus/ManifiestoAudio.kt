package app.seaofproblems.plus

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Inspección sin extracción, ejecución, persistencia ni permisos de red. */
internal data class ManifiestoAudio(val id: String, val version: String, val acciones: Set<String>) {
    companion object {
        fun leer(entrada: InputStream): ManifiestoAudio {
            val nombres = mutableSetOf<String>()
            var restante = 4 * 1024 * 1024
            var manifiesto: JSONObject? = null
            val bloque = ByteArray(8192)
            ZipInputStream(entrada).use { zip ->
                while (true) {
                    val archivo = zip.nextEntry ?: break
                    val ruta = archivo.name
                    require(nombres.size < 64 && nombres.add(ruta))
                    require(ruta.length in 1..240 && '\\' !in ruta && ':' !in ruta &&
                        ruta.removeSuffix("/").split('/').none { it.isBlank() || it == "." || it == ".." })
                    val salida = if (ruta == "manifest.json") ByteArrayOutputStream() else null
                    while (true) {
                        val n = zip.read(bloque)
                        if (n < 0) break
                        restante -= n
                        require(restante >= 0)
                        if (salida != null) {
                            require(salida.size() + n <= 65536)
                            salida.write(bloque, 0, n)
                        }
                    }
                    if (salida != null) manifiesto = JSONObject(salida.toString("UTF-8"))
                }
            }
            val m = requireNotNull(manifiesto)
            val id = m.getString("id")
            val version = m.getString("version")
            require(id.matches(Regex("[a-zA-Z0-9_.-]{1,120}")) && version.matches(Regex("[a-zA-Z0-9_.+-]{1,40}")))
            val principal = m.getString("main")
            require(principal in nombres && principal.endsWith(".js"))
            val lista = m.getJSONArray("actions")
            require(lista.length() in 1..64)
            val acciones = (0 until lista.length()).map {
                val nombre = lista.getJSONObject(it).getString("name")
                require(nombre.matches(Regex("[a-zA-Z0-9_.-]{1,64}")))
                nombre
            }.toSet()
            require("audio.source" in acciones)
            return ManifiestoAudio(id, version, acciones)
        }
    }
}
