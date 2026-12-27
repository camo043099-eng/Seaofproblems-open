package app.seaofproblems

/** Una sola oportunidad de cambiar de recurso por apertura. Nunca vuelve al Opus rechazado. */
internal class RespaldoAudio {
    var falloOpus = false
        private set

    fun nuevaApertura() { falloOpus = false }
    fun iniciar(): Boolean {
        if (falloOpus) return false
        falloOpus = true
        return true
    }

    fun <T> candidatos(modelo: String, todos: List<T>, compatible: (T) -> Boolean): List<T> {
        if (!falloOpus && !modelo.equals("RMX3231", ignoreCase = true)) return todos
        val seguros = todos.filter(compatible)
        return if (seguros.isEmpty() && !falloOpus) todos else seguros
    }
}
