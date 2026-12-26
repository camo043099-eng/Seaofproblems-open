package app.seaofproblems

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SincronizacionCuentaTest {

    private fun vidId(i: Int): String {
        val base = i.toString(36).padStart(11, '0')
        return base.takeLast(11)
    }

    private fun ytUrl(i: Int, esShort: Boolean = false) =
        if (esShort) "https://www.youtube.com/shorts/${vidId(i)}" else "https://www.youtube.com/watch?v=${vidId(i)}"

    private fun aplicarUnoAUno(lista: MutableList<ItemLista>, item: ItemLista): Boolean {
        val targetId = ShortsDetector.idVideo(item.url) ?: item.url
        val idx = lista.indexOfFirst { (ShortsDetector.idVideo(it.url) ?: it.url) == targetId }
        return if (idx >= 0) {
            val ex = lista[idx]
            val (actualizado, promo) = Almacen.actualizarExistente(ex, item)
            lista[idx] = actualizado
            promo
        } else {
            lista.add(0, item)
            true
        }
    }

    @Test
    fun lote5000ElementosIdenticoAUnoPorUnoYMideTiempo() {
        val iniciales = (0 until 1000).map { i ->
            ItemLista(
                titulo = "Previo $i",
                canal = "Canal ${i % 20}",
                duracionSeg = 120L + (i % 60),
                miniaturaUrl = null,
                url = ytUrl(i),
                esMusica = (i % 5 == 0),
                esShortMarca = (i % 7 == 0 && i % 5 != 0)
            )
        }
        // 5.000 elementos con solapamiento, promociones a música, duplicados internos y Shorts
        val entrantes = (0 until 5000).map { i ->
            val idNum = when {
                i < 500 -> i * 2 // solapan con iniciales
                i in 2000..2100 -> i - 500 // duplicados dentro del mismo lote
                else -> 10_000 + i
            }
            ItemLista(
                titulo = if (i % 13 == 0) "" else "Nuevo $i",
                canal = "Canal ${i % 35}",
                duracionSeg = if (i % 4 == 0) 0L else 200L,
                miniaturaUrl = "https://i.ytimg.com/vi/${vidId(idNum)}/hqdefault.jpg",
                url = ytUrl(idNum, esShort = (i % 19 == 0)),
                esMusica = (i % 6 == 0),
                esShortMarca = (i % 11 == 0 && i % 6 != 0)
            )
        }

        // 1) Uno por uno (en orden de aplicación: entrantes.reversed())
        val t0Uno = System.nanoTime()
        val listaUno = iniciales.toMutableList()
        var nuevosUno = 0
        for (it in entrantes.asReversed()) {
            if (aplicarUnoAUno(listaUno, it)) nuevosUno++
        }
        val msUno = (System.nanoTime() - t0Uno) / 1_000_000.0

        // 2) En lote
        val t0Lote = System.nanoTime()
        val resLote = Almacen.aplicarLoteEnMemoria(iniciales, entrantes)
        val msLote = (System.nanoTime() - t0Lote) / 1_000_000.0

        println("Pieza4 5000 elementos: unoAUno=${msUno}ms, lote=${msLote}ms")
        assertEquals(nuevosUno, resLote.nuevos)
        assertEquals(listaUno.size, resLote.items.size)
        assertEquals(listaUno, resLote.items)
    }

    @Test
    fun paginacionConAnclaMantieneOrdenEntreOleadasSinPisarLoNuevoLocal() {
        val localViejo = ItemLista("Viejo", "C", 60, null, ytUrl(9001))
        val p1 = (1..3).map { ItemLista("P1-$it", "C", 60, null, ytUrl(it)) }
        val r1 = Almacen.aplicarLoteEnMemoria(listOf(localViejo), p1)
        assertEquals(listOf(ytUrl(1), ytUrl(2), ytUrl(3), ytUrl(9001)), r1.items.map { it.url })

        // La persona agrega uno nuevo localmente entre la 1.ª y la 2.ª oleada
        val localNuevo = ItemLista("Local ahora", "C", 60, null, ytUrl(9002))
        val trasLocal = Almacen.aplicarLoteEnMemoria(r1.items, listOf(localNuevo)).items

        // Llega página 2 con ancla al último de página 1
        val p2 = (4..6).map { ItemLista("P2-$it", "C", 60, null, ytUrl(it)) }
        val anclas = p1.takeLast(2).asReversed().map { ShortsDetector.idVideo(it.url)!! }
        val r2 = Almacen.aplicarLoteEnMemoria(trasLocal, p2, despuesDeIds = anclas)
        assertEquals(
            listOf(ytUrl(9002), ytUrl(1), ytUrl(2), ytUrl(3), ytUrl(4), ytUrl(5), ytUrl(6), ytUrl(9001)),
            r2.items.map { it.url }
        )
    }

    @Test
    fun historialPaginadoConAnclaQuedaDebajoDePagina1() {
        val ahora = 1_800_000_000_000L
        val p1 = listOf(
            ItemLista("H1", "C", 60, null, ytUrl(1)),
            ItemLista("H2", "C", 60, null, ytUrl(2))
        )
        val (t1, n1) = Almacen.mezclar("[]", p1, ahora)
        assertEquals(2, n1)

        val anclas = listOf(Almacen.claveHistorial(ytUrl(2), false))
        val p2 = listOf(
            ItemLista("H3", "C", 60, null, ytUrl(3)),
            ItemLista("H4", "C", 60, null, ytUrl(4))
        )
        val (t2, n2) = Almacen.mezclar(t1, p2, ahora + 5_000L, antesDeClaves = anclas)
        assertEquals(2, n2)

        val arr = JSONArray(t2)
        val urls = (0 until arr.length()).map { arr.getJSONObject(it).getString("url") }
        assertEquals(listOf(ytUrl(1), ytUrl(2), ytUrl(3), ytUrl(4)), urls)
    }

    @Test
    fun deteccionEstructuralShortsSinFiltrosDeDuracionNiTitulo() {
        val normalTituloShorts = JSONObject(
            """
            {
              "videoRenderer": {
                "videoId": "aaaaaaaaaaa",
                "title": { "runs": [{ "text": "BEST SHORTS COMPILATION 2026" }] },
                "lengthSeconds": "45"
              }
            }
            """.trimIndent()
        )
        val shortConEndpoint = JSONObject(
            """
            {
              "videoRenderer": {
                "videoId": "bbbbbbbbbbb",
                "title": { "runs": [{ "text": "Clip rapido" }] },
                "navigationEndpoint": { "reelWatchEndpoint": { "videoId": "bbbbbbbbbbb" } }
              }
            }
            """.trimIndent()
        )
        val items = CuentaGoogle.leerVideos(
            JSONObject().put("items", JSONArray().put(normalTituloShorts).put(shortConEndpoint))
        )
        assertEquals(2, items.size)
        assertFalse("No debe marcar Short por título ni duración", items[0].esShortMarca)
        assertTrue("Debe marcar Short por reelWatchEndpoint", items[1].esShortMarca)
        assertTrue(items[1].url.contains("/shorts/bbbbbbbbbbb"))
    }

    @Test
    fun clasificadorShortsFondoRespeta2HilosOrdenYRetroceso429() {
        val ids = (0 until 10).map { vidId(it) }
        val enVuelo = AtomicInteger(0)
        val picoHilos = AtomicInteger(0)
        val guardados = java.util.Collections.synchronizedMap(LinkedHashMap<String, Boolean>())
        val suenos = java.util.Collections.synchronizedList(ArrayList<Long>())
        val intento = AtomicInteger(0)
        val reloj = java.util.concurrent.atomic.AtomicLong(1_000_000L)

        val resueltos = ShortsDetector.ejecutarClasificacionEnCola(
            pendientes = ids,
            maxHilos = 2,
            consultar = { vid ->
                val activos = enVuelo.incrementAndGet()
                picoHilos.updateAndGet { maxOf(it, activos) }
                try {
                    Thread.sleep(15)
                    val n = intento.incrementAndGet()
                    if (n == 3) {
                        ShortsDetector.ResultadoHead(null, codigoHttp = 429, retryAfterMs = 500L)
                    } else {
                        val idx = ids.indexOf(vid)
                        ShortsDetector.ResultadoHead(esShort = (idx < 5), codigoHttp = if (idx < 5) 200 else 303)
                    }
                } finally {
                    enVuelo.decrementAndGet()
                }
            },
            guardarCache = { vid, esShort -> guardados[vid] = esShort },
            dormir = { ms -> suenos.add(ms); reloj.addAndGet(ms) },
            cancelar = { false },
            ahoraMs = { reloj.get() }
        )

        assertTrue("Concurrencia acotada a <= 2 hilos (pico=${picoHilos.get()})", picoHilos.get() <= 2)
        assertTrue("Debe registrar espera ante 429", suenos.any { it >= 500L })
        assertEquals(9, resueltos)
        assertEquals(9, guardados.size)
    }

    @Test
    fun paginarStreamingReintentaYSeDetieneAlCancelar() {
        val llamadas = AtomicInteger(0)
        val cancelado = AtomicBoolean(false)
        val paginasAplicadas = ArrayList<Int>()
        val fallos = AtomicInteger(0)

        val res = CuentaGoogle.paginarStreaming(
            tokenInicial = "t1",
            paginaInicial = 1,
            maxPaginas = 10,
            pedir = { tk ->
                val c = llamadas.incrementAndGet()
                when {
                    tk == "t1" && c == 1 -> CuentaGoogle.RespRed(null, codigoHttp = 503, retryAfterMs = 10L)
                    tk == "t1" -> CuentaGoogle.RespRed(JSONObject().put("p", 2).put("next", "t2"), 200)
                    tk == "t2" -> {
                        cancelado.set(true) // cancela tras recibir página 2
                        CuentaGoogle.RespRed(JSONObject().put("p", 3).put("next", "t3"), 200)
                    }
                    else -> CuentaGoogle.RespRed(JSONObject().put("p", 4), 200)
                }
            },
            extraer = { j ->
                val p = j.getInt("p")
                val tk = j.optString("next").takeIf { it.isNotBlank() }
                CuentaGoogle.PaginaCruda(listOf(p), tk)
            },
            alPagina = { paginasAplicadas.addAll(it) },
            cancelado = { cancelado.get() },
            abortarPorRed = { false },
            registrarFallo = { fallos.incrementAndGet(); false },
            resetearFallos = { fallos.set(0) },
            esperarSiPausa = {},
            dormir = {}
        )

        assertFalse("Cancelado no se declara completo", res.completado)
        assertEquals(listOf(2, 3), paginasAplicadas)
        assertEquals(3, llamadas.get()) // p1 fallo + p1 reintento + p2 -> cancelado antes de p3
    }

    @Test
    fun estadoSyncFormatoProgresoHonestoYRegla3() {
        val st = CuentaGoogle.EstadoSync(
            perfil = "principal",
            enCurso = true,
            fase = CuentaGoogle.FaseSync.WAVE2,
            historial = 120,
            megusta = 45,
            listas = 30
        )
        val texto = st.textoProgreso()
        assertEquals("Trayendo tus datos · historial 120 · me gusta 45 · listas 30", texto)
        assertFalse(texto.contains("youtube", ignoreCase = true))
        assertFalse(texto.contains("google", ignoreCase = true))
    }
}
