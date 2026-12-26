package app.seaofproblems

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

// Tema por perfil: Claro u Oscuro AMOLED. Se guarda con el mismo criterio que el resto de ajustes por perfil.
object Tema {
    const val CLARO = "claro"
    const val OSCURO = "oscuro"
    const val AUTO = "auto"   // sigue al sistema: Claro de día, Gris oscuro cuando el teléfono está en modo oscuro
    const val HORA = "hora"   // por horario: Gris oscuro de 19:00 a 7:00, Claro el resto del día
    const val NOCHE_DESDE = 19
    const val NOCHE_HASTA = 7

    private fun prefsNombre(idPerfil: String) = if (idPerfil == "principal") "tema" else "tema_$idPerfil"

    fun borrar(ctx: Context, idPerfil: String) {
        ctx.getSharedPreferences(prefsNombre(idPerfil), Context.MODE_PRIVATE).edit().clear().commit()
        ctx.deleteSharedPreferences(prefsNombre(idPerfil))
    }

    /** Claro (por defecto), Gris oscuro, Automático (sistema) o Por hora. AVANZADO utiliza la paleta clara de la edición. */
    fun modoDe(ctx: Context, idPerfil: String): String =
        ctx.getSharedPreferences(prefsNombre(idPerfil), Context.MODE_PRIVATE).getString("modo", CLARO).let { if (it == OSCURO || it == AUTO || it == HORA) it!! else CLARO }

    fun guardar(ctx: Context, idPerfil: String, modo: String) {
        ctx.getSharedPreferences(prefsNombre(idPerfil), Context.MODE_PRIVATE).edit().putString("modo", if (modo == OSCURO || modo == AUTO || modo == HORA) modo else CLARO).apply()
    }

    private fun esDeNoche(): Boolean {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return h >= NOCHE_DESDE || h < NOCHE_HASTA
    }

    private fun sistemaOscuro(): Boolean =
        (android.content.res.Resources.getSystem().configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** ¿Este modo se ve oscuro ahora mismo? (Automático mira al sistema; Por hora, el reloj.) */
    fun oscuroAhora(modo: String): Boolean = when (modo) { OSCURO -> true; AUTO -> sistemaOscuro(); HORA -> esDeNoche(); else -> false }

    fun aplicar(modo: String) {
        val oscuro = oscuroAhora(modo)
        Estilo.oscuro = oscuro
        AppCompatDelegate.setDefaultNightMode(if (oscuro) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO)
    }

    // Arranque: el tema del último perfil usado (también para la pantalla de apertura)
    fun aplicarDelPerfilActivo(ctx: Context) {
        val activo = ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"
        aplicar(modoDe(ctx, activo))
    }
}
