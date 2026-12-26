package app.seaofproblems

/** Nunca persiste la excepción ni su mensaje, que pueden incluir enlaces de reproducción. */
internal object RegistroLocal {
    fun registrar(tipo: String, error: Throwable?, modulo: String) {
        if (BuildConfig.DEBUG) android.util.Log.w("SOP", "$modulo / $tipo / ${error?.javaClass?.simpleName}")
    }
}
