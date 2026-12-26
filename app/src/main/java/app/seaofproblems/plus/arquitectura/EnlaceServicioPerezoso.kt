package app.seaofproblems.plus.arquitectura

/**
 * Política de enlace perezoso al servicio de audio:
 * al abrir la app solo para explorar biblioteca o portada, no levanta motores ni decodificadores;
 * únicamente enlaza cuando existe reproducción activa, deep link de reproducción o acción del usuario.
 */
class EnlaceServicioPerezoso {
    @Volatile
    var enlazado: Boolean = false
        private set

    fun debeEnlazarAlAbrir(servicioActivo: Boolean, esAccionReproducir: Boolean): Boolean =
        servicioActivo || esAccionReproducir

    fun solicitarEnlace(conectar: () -> Unit): Boolean {
        if (enlazado) return false
        enlazado = true
        conectar()
        return true
    }

    fun marcarDesenlazado() {
        enlazado = false
    }
}
