package app.seaofproblems

internal object PoliticaRutaTv {
    fun usar(musica: Boolean, local: Boolean, corto: Boolean, vivo: Boolean) = !musica && !local && !corto && !vivo
    fun alturaAdmitida(alto: Int, techo: Int?) = alto > 0 && (techo == null || alto <= techo)
}
