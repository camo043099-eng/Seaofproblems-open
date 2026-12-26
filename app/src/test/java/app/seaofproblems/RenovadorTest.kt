package app.seaofproblems

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** E-038: la dirección que caduca a mitad se cambia por una fresca de la misma pista, sin parar lo que suena. */
class RenovadorTest {
    private class Http(val codigo: Int) : RuntimeException("HTTP $codigo")

    private var reloj = 1_000_000L
    private var pedidos = 0
    private val video = "https://r1.example/videoplayback?expire=1&id=o-AAA&itag=137&sig=vieja"
    private val audio = "https://r1.example/videoplayback?expire=1&id=o-AAA&itag=140&sig=vieja"
    private val videoFresco = "https://r2.example/videoplayback?expire=9&id=o-AAA&itag=137&sig=nueva"
    private val audioFresco = "https://r2.example/videoplayback?expire=9&id=o-AAA&itag=140&sig=nueva"

    @Before fun antes() {
        Renovador.olvidarTodo()
        Renovador.ahora = { reloj }
        Renovador.proveedor = { id -> pedidos++; if (id == "abc") mapOf(137 to videoFresco, 140 to audioFresco) else emptyMap() }
        Renovador.alRenovar = null
        Renovador.apuntar("abc", listOf(video to 137, audio to 140))
    }

    @After fun despues() {
        Renovador.olvidarTodo(); Renovador.proveedor = null; Renovador.proveedorHls = null; Renovador.leer = null
        Renovador.ahora = { System.currentTimeMillis() }
    }

    @Test fun hlsElSegmentoRechazadoPasaAlDeLaMismaPosicionEnLaListaFresca() {
        val lista1080 = "https://m.example/api/manifest/hls_playlist/id/abc/itag/137/sig/vieja/index.m3u8"
        val lista720 = "https://m.example/api/manifest/hls_playlist/id/abc/itag/136/sig/vieja/index.m3u8"
        Renovador.apuntarHls("abc", listOf(lista1080 to "1080|avc1|30", lista720 to "720|avc1|30"))
        assertTrue(Renovador.esListaHls(lista1080))
        Renovador.alLeerListaHls(lista1080, "#EXTM3U\n#EXT-X-MAP:URI=\"https://s.example/vieja/init\"\n#EXTINF:5,\nhttps://s.example/vieja/sq/0\n#EXTINF:5,\nhttps://s.example/vieja/sq/1\n#EXT-X-ENDLIST\n")
        val fresca1080 = "https://m.example/api/manifest/hls_playlist/id/abc/itag/137/sig/nueva/index.m3u8"
        val fresca720 = "https://m.example/api/manifest/hls_playlist/id/abc/itag/136/sig/nueva/index.m3u8"
        Renovador.proveedorHls = { pedidos++; mapOf("1080|avc1|30" to fresca1080, "720|avc1|30" to fresca720) }
        Renovador.leer = { u -> if (u == fresca1080) "#EXTM3U\n#EXT-X-MAP:URI=\"init\"\n#EXTINF:5,\nhttps://s.example/nueva/sq/0\n#EXTINF:5,\nhttps://s.example/nueva/sq/1\n" else null }
        assertEquals("https://s.example/nueva/sq/1", Renovador.renovar("https://s.example/vieja/sq/1"))
        assertEquals("https://s.example/nueva/sq/0", Renovador.actual("https://s.example/vieja/sq/0"))
        assertEquals("https://m.example/api/manifest/hls_playlist/id/abc/itag/137/sig/nueva/init", Renovador.actual("https://s.example/vieja/init"))
        assertEquals(fresca720, Renovador.actual(lista720))     // la lista de la otra variante también pasa a la fresca
        assertEquals(1, pedidos)
    }

    @Test fun laPruebaDelVigiaTocaUnaSolaVezALos20s() {
        assertTrue(!Renovador.tocaPrueba(video))               // sin armar
        Renovador.pruebaArmada = true
        assertTrue(!Renovador.tocaPrueba(video))               // aún no pasan 20 s desde el primer pedido
        reloj += Renovador.PRUEBA_A_LOS_MS
        assertTrue(!Renovador.tocaPrueba("https://otra.example/x"))   // una dirección que no es de un video apuntado
        assertTrue(Renovador.tocaPrueba(video))
        assertTrue(!Renovador.tocaPrueba(video))               // una sola vez
        var prueba = false
        Renovador.alRenovar = { _, _, p -> prueba = p }
        assertEquals(videoFresco, Renovador.renovar(video))
        assertTrue(prueba)
    }

    @Test fun laClaveNoDependeDelOrdenNiDelRango() {
        assertEquals(Renovador.clave("https://h/v?b=2&a=1"), Renovador.clave("https://h/v?a=1&range=0-99&b=2&rn=3"))
        assertTrue(Renovador.conoce("https://r1.example/videoplayback?itag=137&id=o-AAA&sig=vieja&expire=1&range=100-200"))
    }

    @Test fun una403CambiaTodasLasPistasDelVideo() {
        assertEquals(videoFresco, Renovador.renovar(video))
        assertEquals(1, pedidos)
        assertEquals(videoFresco, Renovador.actual(video))
        assertEquals(audioFresco, Renovador.actual(audio))   // el audio pasa a la fresca sin otro pedido a la fuente
        assertEquals(audioFresco, Renovador.renovar(audio))  // ya renovada por el otro hilo: no vuelve a pedir
        assertEquals(1, pedidos)
    }

    @Test fun noSeRenuevaDosVecesSeguidas() {
        Renovador.renovar(video)
        reloj += 10_000
        assertNull(Renovador.renovar(videoFresco))           // la fresca también falla al poco: el error sigue su camino
        reloj += Renovador.ENTRE_MS
        assertEquals(videoFresco, Renovador.renovar(videoFresco))
        assertEquals(2, pedidos)
    }

    @Test fun unaDireccionDesconocidaNoSeToca() {
        val otra = "https://r1.example/videoplayback?id=o-ZZZ&itag=22"
        assertNull(Renovador.renovar(otra))
        assertEquals(otra, Renovador.actual(otra))
        assertEquals(0, pedidos)
    }

    @Test fun sinLaMismaPistaEnLaFuenteSeAvisaYNoSeCambia() {
        Renovador.apuntar("xyz", listOf("https://r1.example/videoplayback?id=o-XYZ&itag=18" to 18))
        var aviso: Pair<String, Boolean>? = null
        Renovador.alRenovar = { v, ok, _ -> aviso = v to ok }
        assertNull(Renovador.renovar("https://r1.example/videoplayback?id=o-XYZ&itag=18"))
        assertEquals("xyz" to false, aviso)
    }

    @Test fun abrirRepiteConLaFrescaSoloCon403o410() {
        val abiertas = mutableListOf<String>()
        var cerradas = 0
        val r = Renovador.abrir(video, { u -> abiertas += u; if (u == video) throw Http(403) else 42L }, { cerradas++ }, { (it as? Http)?.codigo })
        assertEquals(42L, r)
        assertEquals(listOf(video, videoFresco), abiertas)
        assertEquals(1, cerradas)

        Renovador.olvidarTodo(); Renovador.apuntar("abc", listOf(video to 137))
        val e404 = runCatching { Renovador.abrir(video, { throw Http(404) }, { }, { (it as? Http)?.codigo }) }.exceptionOrNull()
        assertTrue(e404 is Http && e404.codigo == 404)
        assertEquals(1, pedidos)                              // un 404 no pide nada a la fuente
    }

    @Test fun anticipadaConRespuestaVaciaNoAvisaExito() {
        var avisoOk: Boolean? = null
        Renovador.alRenovar = { _, ok, _ -> avisoOk = ok }
        Renovador.proveedor = { emptyMap() }
        reloj += Renovador.ANTICIPADA_MS
        assertEquals(video, Renovador.anticipada(video))
        Thread.sleep(150)
        assertNull(avisoOk)
    }
}
