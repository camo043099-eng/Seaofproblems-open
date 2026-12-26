package app.seaofproblems

/** En Automática se deja la escalera completa a Media3. */
internal object CalidadInicial {
    fun objetivo(guardada:Int, temporal:Int?, techo:Int?):Int? {
        val elegida=temporal?.takeIf { it>0 } ?: guardada.takeIf { it>0 } ?: return null
        return techo?.let { minOf(it,elegida) } ?: elegida
    }

    fun altura(objetivo:Int?, disponibles:List<Int>):Int? {
        if(objetivo==null) return null
        val validas=disponibles.filter { it>0 }
        return validas.filter { it<=objetivo }.maxOrNull() ?: validas.minOrNull()
    }

    fun priorizarDash(objetivo:Int?,hls:List<Int>,dash:List<Int>):Boolean {
        val mejor=altura(objetivo,hls+dash) ?: return false
        return mejor in dash && mejor !in hls
    }
}
