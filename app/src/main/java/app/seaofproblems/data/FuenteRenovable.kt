package app.seaofproblems.data

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import app.seaofproblems.Renovador

/**
 * E-038: envuelve la red del reproductor. Cada pedido va a la dirección vigente de su pista ([Renovador.actual]); si una
 * dirección apuntada por la TV da 403/410, se pide una fresca y se repite el mismo pedido (mismo punto, misma longitud) en
 * el hilo de carga, sin parar lo que suena. Las listas de variante HLS apuntadas se leen al pasar para apuntar sus segmentos.
 * Lo que no es de una dirección apuntada pasa igual que antes.
 */
@UnstableApi
class FuenteRenovable(private val dentro: DataSource) : DataSource {
    private var lista: java.io.ByteArrayOutputStream? = null
    private var listaUrl = ""

    override fun addTransferListener(transferListener: TransferListener) = dentro.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val pedida = dataSpec.uri.toString()
        if (!pedida.startsWith("http")) return dentro.open(dataSpec)
        var abierta = pedida
        // Renovación anticipada (SOP, 2026-12-24): a los 50 s se piden direcciones frescas antes de que caduquen
        val n = Renovador.abrir(Renovador.anticipada(pedida),
            abre = { u ->
                abierta = u
                val spec = if (u == pedida) dataSpec else dataSpec.withUri(Uri.parse(u))
                // La prueba del vigía: este pedido se da por rechazado (403) sin salir a la red, una sola vez
                if (Renovador.tocaPrueba(u)) throw HttpDataSource.InvalidResponseCodeException(403, "prueba del vigía", null, emptyMap(), spec, ByteArray(0))
                dentro.open(spec)
            },
            cierra = { try { dentro.close() } catch (_: Exception) { } },
            codigo = { e ->
                val code = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                if (code == 403) app.seaofproblems.PoTokenPropio.alRecibir403(null)
                code
            })
        if (Renovador.esListaHls(abierta)) { lista = java.io.ByteArrayOutputStream(); listaUrl = abierta }
        return n
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = dentro.read(buffer, offset, length)
        if (n > 0) lista?.let { if (it.size() < (4 shl 20)) it.write(buffer, offset, n) }
        return n
    }

    override fun getUri(): Uri? = dentro.uri
    override fun getResponseHeaders(): Map<String, List<String>> = dentro.responseHeaders
    override fun close() {
        lista?.let { b -> lista = null; try { Renovador.alLeerListaHls(listaUrl, b.toString("UTF-8")) } catch (_: Throwable) { } }
        dentro.close()
    }
}
