package app.seaofproblems

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource

/**
 * Fallo de fuente clasificado (E-011, E-012): el «Source error» del reproductor trae siempre las mismas tres primeras líneas,
 * así que el reportero los fundía todos en un solo aviso. Aquí se lee la causa y se pone en el mensaje, que encabeza el rastro:
 * clase (red, url caducada, formato, códec, región, fuente sin datos), código del reproductor, estado HTTP y qué hizo SOP después.
 * Sin datos personales: ni dirección, ni título, ni cuenta.
 */
class FalloFuente(mensaje: String, causa: Throwable) : RuntimeException(mensaje) {
    init { stackTrace = causa.stackTrace }

    companion object {
        const val RED = "red"
        const val URL_CADUCADA = "url caducada"
        const val FORMATO = "formato"
        const val CODEC = "códec"
        const val REGION = "región"
        const val SIN_DATOS = "fuente sin datos"
        const val FUENTE = "fuente"

        private fun cadena(e: Throwable): List<Throwable> {
            val l = ArrayList<Throwable>(); var c: Throwable? = e
            while (c != null && l.size < 8 && c !in l) { l.add(c); c = c.cause }
            return l
        }

        fun httpDe(e: Throwable): Int? = cadena(e).firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }

        private fun esDeRed(e: Throwable) = cadena(e).any {
            it is java.net.UnknownHostException || it is java.net.SocketTimeoutException || it is java.net.ConnectException ||
                it is java.net.NoRouteToHostException || it is javax.net.ssl.SSLException || it is java.net.SocketException
        }

        /** La clase del fallo, de lo más concreto a lo más general. */
        fun clase(e: Throwable): String {
            val cad = cadena(e)
            if (cad.any { it is ProtocoloInvalido && it.fase in setOf("http_403", "http_410") }) return URL_CADUCADA
            if (cad.any { it is org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException || it is org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException }) return REGION
            if (cad.any { it is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException }) return SIN_DATOS
            if (e is PlaybackException) {
                val c = e.errorCode
                when (c) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> return RED
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> return when (httpDe(e)) {
                        403, 410 -> URL_CADUCADA
                        404 -> SIN_DATOS
                        429 -> RED
                        else -> FUENTE
                    }
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> return SIN_DATOS
                }
                if (c in 3000..3999) return FORMATO          // contenedor o manifiesto roto o no soportado
                if (c in 4000..5999) return CODEC            // decodificador o salida de audio del aparato
                if (esDeRed(e)) return RED
                return FUENTE
            }
            if (esDeRed(e)) return RED
            return FUENTE
        }

        /** Envuelve el fallo con su clase para el reportero. [origen]: video, música o TV; [salida]: qué hizo SOP después. */
        fun envolver(e: Throwable, origen: String, salida: String): FalloFuente {
            val partes = mutableListOf("Fallo de fuente", clase(e))
            if (e is PlaybackException) partes.add(e.errorCodeName)
            httpDe(e)?.let { partes.add("http $it") }
            cadena(e).drop(1).lastOrNull()?.let { partes.add("causa ${it.javaClass.simpleName}") }
            partes.add(origen); partes.add(salida)
            return FalloFuente(partes.joinToString(" · "), e)
        }

        /** Clave estable para agrupar avisos repetidos con la misma huella (tipo + código + causa + ruta). */
        internal fun claveGrupo(mensaje: String, rastro: String): String {
            if (mensaje.startsWith("Fallo de fuente · ")) {
                val segs = mensaje.split(" · ").filter { !it.startsWith("agrupados x") }
                val clase = segs.getOrNull(1).orEmpty()
                val codigo = segs.getOrNull(2).orEmpty()
                val http = segs.firstOrNull { it.startsWith("http ") }.orEmpty()
                val causa = segs.firstOrNull { it.startsWith("causa ") }.orEmpty()
                val ruta = segs.filter {
                    it != "Fallo de fuente" && it != clase && it != codigo &&
                        !it.startsWith("http ") && !it.startsWith("causa ")
                }.joinToString("|")
                return listOf("Fallo de fuente", clase, codigo, http, causa, ruta)
                    .filter { it.isNotEmpty() }
                    .joinToString("|")
            }
            return rastro.lines().take(3).joinToString("\n")
        }
    }
}
