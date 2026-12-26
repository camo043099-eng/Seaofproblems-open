package app.seaofproblems

import android.content.Context

/**
 * «Modo rendimiento» de la TV (2026-12-14, SOP: «agrega alguna opción de mejora de rendimiento real»). Apagado por defecto y
 * de este aparato (vale para todos sus perfiles: lo que pesa es la caja, no la persona). Junta solo lo que se midió o se mide
 * con el medidor de cuadros de la TV (E-020):
 *  - las animaciones propias de la interfaz apagadas (la variante D de E-020, que SOP sintió «más rápido, pero se ve algo
 *    feo»: por eso es una opción y no para todos), con las de listas, las de las tarjetas y las dibujadas, y sin sombras
 *    difuminadas (el dibujo en la GPU era el 65,6 % de los cuadros lentos en la variante E);
 *  - los saltos de los botones del reproductor;
 *  - el video sin pasar de 1080p (el lado corto: un Short vertical también llega a 1080), aunque el aparato pueda más: menos
 *    memoria y menos trabajo del decodificador. El menú de calidad tampoco ofrece más.
 */
object TvRendimiento {
    private const val PREFS = "tv_aparato"
    private const val CLAVE = "modo_rendimiento"
    /** El lado corto más alto que suena con el modo encendido. */
    const val LADO_MAXIMO = 1080

    fun activo(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(CLAVE, false)

    fun reducirMovimiento(ctx: Context): Boolean = activo(ctx) || try {
        TvFlujo.prefsPerfil(ctx, "ajustes").getBoolean("reducir_movimiento", false) ||
            android.provider.Settings.Global.getFloat(ctx.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Exception) { false }

    fun fijar(ctx: Context, si: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(CLAVE, si).apply()
    }
}
