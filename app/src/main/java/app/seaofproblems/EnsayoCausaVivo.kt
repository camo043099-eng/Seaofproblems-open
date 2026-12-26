package app.seaofproblems

import android.content.Context
import java.io.File

/** Stub cuando ENSAYO_CAUSA_VIVO está apagado: cero bytes del ensayo en release. */
internal object EnsayoCausaVivo {
    fun medir(context: Context, id: String, carpeta: File?) = Unit
}
