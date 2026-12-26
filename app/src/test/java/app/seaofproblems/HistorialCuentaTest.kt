package app.seaofproblems

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** L3 (b): la sincronización con la cuenta (cada minuto) borraba del historial lo que sonó solo en SOP (locales, descargas). */
class HistorialCuentaTest {
    private val ahora = 1_800_000_000_000L
    private fun yt(id: String, extra: String = "") = "https://www.youtube.com/watch?v=$id$extra"
    private fun item(url: String, musica: Boolean = false) = ItemLista("t $url", "c", 100L, "m", url, esMusica = musica)
    private fun entrada(url: String, hora: Long, musica: Boolean = false) =
        JSONObject().put("url", url).put("titulo", "t").put("canal", "c").put("esMusica", musica).put("hora", hora).put("posMs", 0L)
    private fun hist(vararg e: JSONObject) = JSONArray().apply { e.forEach { put(it) } }.toString()
    private fun urls(t: String) = JSONArray(t).let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("url") } }
    private fun horas(t: String) = JSONArray(t).let { a -> (0 until a.length()).map { a.getJSONObject(it).getLong("hora") } }
    private val local1 = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fa.flac"
    private fun id(i: Int) = "v" + i.toString().padStart(10, '0')

    @Test fun laLocalSobreviveAMuchasPasadasConCuentaGrande() {
        // 400 videos en la cuenta (más que el viejo tope de 300) y una local que sonó hace un minuto
        val cuenta = (0 until 400).map { item(yt(id(it))) }
        var t = hist(entrada(local1, ahora - 60_000L, true))
        for (pasada in 0 until 10) t = Almacen.mezclar(t, cuenta, ahora + pasada * 60_000L).first
        assertTrue(local1 in urls(t))
        assertEquals(401, urls(t).size)
        assertTrue(horas(t).all { it <= ahora + 9 * 60_000L })   // nunca en el futuro
    }

    @Test fun loQueSuenaDespuesQuedaArriba() {
        val cuenta = (0 until 50).map { item(yt(id(it))) }
        var t = Almacen.mezclar("[]", cuenta, ahora).first
        // suena una local un minuto después (así la apunta la app: primera, con la hora de ahora)
        val a = JSONArray(t); val nuevo = JSONArray().put(entrada(local1, ahora + 60_000L, true)); for (i in 0 until a.length()) nuevo.put(a.get(i))
        t = Almacen.mezclar(nuevo.toString(), cuenta, ahora + 120_000L).first
        assertEquals(local1, urls(t)[0])
    }

    @Test fun lasHorasDelFuturoVuelvenAntesDeAhoraEnSuOrden() {
        val t0 = hist(entrada(yt(id(1)), ahora + 10 * 3600_000L), entrada(yt(id(2)), ahora + 9 * 3600_000L), entrada(local1, ahora - 5_000L, true))
        val t = Almacen.mezclar(t0, listOf(item(yt(id(1))), item(yt(id(2)))), ahora).first
        assertTrue(horas(t).all { it <= ahora })
        assertEquals(listOf(yt(id(1)), yt(id(2)), local1), urls(t))
    }

    @Test fun loNuevoDeLaCuentaEntraArribaSinFuturo() {
        val t0 = hist(entrada(local1, ahora - 10_000L, true), entrada(yt(id(1)), ahora - 100_000L))
        val (t, nuevos) = Almacen.mezclar(t0, listOf(item(yt(id(8))), item(yt(id(9))), item(yt(id(1)))), ahora)
        assertEquals(2, nuevos)
        assertEquals(listOf(yt(id(8)), yt(id(9)), local1, yt(id(1))), urls(t))
        assertTrue(horas(t).all { it <= ahora })
    }

    @Test fun loQueYaEstabaNoSeMueveAunqueLaCuentaLoOrdeneDistinto() {
        val t0 = hist(entrada(yt(id(2)), ahora - 50_000L), entrada(yt(id(1)), ahora - 100_000L))
        val t = Almacen.mezclar(t0, listOf(item(yt(id(1))), item(yt(id(2)))), ahora).first
        assertEquals(urls(t0), urls(t)); assertEquals(horas(t0), horas(t))
    }

    @Test fun loNuevoEntreDosViejosQuedaEntreEllos() {
        val t0 = hist(entrada(yt(id(1)), ahora - 3600_000L), entrada(yt(id(2)), ahora - 7200_000L), entrada(local1, ahora - 60_000L, true))
        val t = Almacen.mezclar(t0, listOf(item(yt(id(1))), item(yt(id(5))), item(yt(id(2)))), ahora).first
        assertEquals(listOf(local1, yt(id(1)), yt(id(5)), yt(id(2))), urls(t))
    }

    @Test fun loQueSonoEnSopNoSeAtrasa() {
        // sonó en SOP hace 10 s y la cuenta aún lo muestra debajo de otro: se queda donde está
        val t0 = hist(entrada(yt(id(1)), ahora - 10_000L), entrada(yt(id(2)), ahora - 100_000L))
        val t = Almacen.mezclar(t0, listOf(item(yt(id(2))), item(yt(id(1)))), ahora).first
        assertEquals(ahora - 10_000L, JSONArray(t).getJSONObject(0).getLong("hora"))
        assertEquals(yt(id(1)), urls(t)[0])
    }

    @Test fun mismoVideoConOtroEnlaceNoSeDuplicaYConservaSusDatos() {
        val e = entrada(yt(id(1), "&t=30"), ahora - 100_000L).put("esShort", true).put("liveOffMs", 5L).put("posMs", 1234L)
        val (t, nuevos) = Almacen.mezclar(hist(e), listOf(item(yt(id(1)))), ahora)
        assertEquals(0, nuevos)
        val o = JSONArray(t).getJSONObject(0)
        assertEquals(1, JSONArray(t).length())
        assertTrue(o.getBoolean("esShort")); assertEquals(5L, o.getLong("liveOffMs")); assertEquals(1234L, o.getLong("posMs"))
    }

    @Test fun sinNovedadesNoCambiaNada() {
        val t0 = hist(entrada(local1, ahora - 10_000L, true), entrada(yt(id(1)), ahora - 100_000L), entrada(yt(id(2)), ahora - 200_000L))
        val t = Almacen.mezclar(t0, listOf(item(yt(id(1))), item(yt(id(2)))), ahora).first
        assertEquals(urls(t0), urls(t)); assertEquals(horas(t0), horas(t))
    }

    @Test fun elTopeEsElDelHistorial() {
        val muchos = (0 until 6000).map { entrada(yt(id(it)), ahora - (it + 1) * 1000L) }
        val t = Almacen.mezclar(hist(*muchos.toTypedArray()), listOf(item(yt(id(0)))), ahora).first
        assertEquals(Almacen.MAX_HISTORIAL, urls(t).size)
    }

    /**
     * La app apunta lo que suena con el mismo candado que la mezcla: algo apuntado justo entre la comprobación de la mezcla y
     * su escritura ya no se pierde. Se fuerza la ventana: la app intenta apuntar una local mientras la mezcla está escribiendo.
     */
    @Test fun loApuntadoDuranteLaEscrituraDeLaMezclaNoSePierde() {
        var guardado = hist(entrada(yt(id(1)), ahora - 100_000L))
        fun apuntar(url: String) = synchronized(Almacen.CANDADO_HISTORIAL) {   // como MainActivity.registrarHistorial
            val a = JSONArray(guardado); val n = JSONArray().put(entrada(url, ahora + 1, true)); for (i in 0 until a.length()) n.put(a.get(i))
            guardado = n.toString()
        }
        var app: Thread? = null
        val nuevos = Almacen.mezclarEn({ guardado }, { salida ->
            app = Thread { apuntar(local1) }.also { it.start(); it.join(300) }   // con el candado, la app espera a que esto termine
            guardado = salida
        }, listOf(item(yt(id(2))), item(yt(id(1)))), { ahora })
        app!!.join(5_000)
        assertEquals(1, nuevos)
        assertEquals(listOf(local1, yt(id(2)), yt(id(1))), urls(guardado))
    }
}
