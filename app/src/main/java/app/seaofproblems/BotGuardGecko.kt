package app.seaofproblems

import android.content.Context

/** Stub cuando ENSAYO_FASTVEIL está apagado: cero dependencias de navegador en SOP. */
internal object BotGuardGecko {
    fun ejecutar(
        context: Context,
        interpreterUrl: String,
        program: String,
        globalName: String,
        visitorData: String,
        videoId: String?,
        intercambiarPorIntegridad: (String) -> String
    ): BotGuardWebView.Resultado? = null

    fun atestarReproduccion(
        context: Context,
        interpreterUrl: String,
        program: String,
        globalName: String,
        atrChallenge: String
    ): String? = null
}
