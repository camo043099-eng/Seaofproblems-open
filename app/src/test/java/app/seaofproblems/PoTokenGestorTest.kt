package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoTokenGestorTest {
    @org.junit.Test fun seleccionaSolicitudWebSoloDentroDelBloque() {
        val alternativa = "a".repeat(20)
        val web = "b".repeat(20)
        val seleccion = """return b?b:a.dc()?"$alternativa":"$web"}"""
        val marca = "html5_web_po_request_key"
        org.junit.Assert.assertEquals(web, PoTokenPropio.solicitudPublica(marca + seleccion))
        org.junit.Assert.assertNull(PoTokenPropio.solicitudPublica(seleccion))
        org.junit.Assert.assertNull(PoTokenPropio.solicitudPublica(marca + "}" + seleccion))
    }


    @Test
    fun cacheReutilizaTokenVigenteYRenuevaAlExpirar() {
        var reloj = 1_000_000L
        var llamadas = 0
        val gestor = PoTokenGestor(ahora = { reloj })

        val t1 = gestor.obtener("vidAAA11111") { id ->
            llamadas++
            PoTokenGestor.TokenMinteado(
                visitorData = "vis1",
                playerRequestPoToken = "pot_vis_$llamadas",
                streamingDataPoToken = "pot_${id}_$llamadas",
                expiraEnMs = reloj + 300_000L
            )
        }
        assertNotNull(t1)
        assertEquals(1, llamadas)
        assertTrue(gestor.integridadVigente())

        // Dentro de TTL: usa caché sin volver a generar
        reloj += 100_000L
        val t2 = gestor.obtener("vidAAA11111") {
            llamadas++
            error("No debía regenerar antes de expirar")
        }
        assertEquals(t1, t2)
        assertEquals(1, llamadas)

        // Al entrar en la ventana de expiración: renueva automáticamente
        reloj += 150_000L // 250s >= 300s - 60s margen
        val t3 = gestor.obtener("vidAAA11111") { id ->
            llamadas++
            PoTokenGestor.TokenMinteado(
                visitorData = "vis2",
                playerRequestPoToken = "pot_vis_$llamadas",
                streamingDataPoToken = "pot_${id}_$llamadas",
                expiraEnMs = reloj + 300_000L
            )
        }
        assertNotNull(t3)
        assertEquals(2, llamadas)
        assertEquals("pot_vidAAA11111_2", t3?.streamingDataPoToken)
    }

    @Test
    fun invalidacionPor403RenuevaVideoYTrasDos403LimpiaIntegridad() {
        var reloj = 1_000_000L
        var llamadas = 0
        val gestor = PoTokenGestor(ahora = { reloj })

        gestor.obtener("vid1") {
            llamadas++
            PoTokenGestor.TokenMinteado("v1", "p1", "s1", reloj + 600_000L)
        }
        gestor.obtener("vid2") {
            llamadas++
            PoTokenGestor.TokenMinteado("v1", "p2", "s2", reloj + 600_000L)
        }
        assertEquals(2, gestor.cantidadEnCache())

        // Primer 403 en vid1: solo invalida vid1
        gestor.invalidarPor403("vid1")
        assertEquals(1, gestor.cantidadEnCache())
        assertTrue(gestor.integridadVigente())

        // Segundo 403: invalida toda la caché de integridad
        gestor.invalidarPor403("vid2")
        assertEquals(0, gestor.cantidadEnCache())
        assertFalse(gestor.integridadVigente())
    }

    @Test
    fun siFallaGeneracionDevuelveNullYGuardaCausaRealSinCulparRed() {
        val gestor = PoTokenGestor(ahora = { 1_000_000L })
        val fallido = gestor.obtener("vidErr") {
            throw IllegalStateException("BotGuard GenerateIT rechazado (HTTP 403)")
        }
        assertNull(fallido)
        assertEquals("BotGuard GenerateIT rechazado (HTTP 403)", gestor.ultimoErrorReal)

        // Cuando luego funciona, limpia ultimoErrorReal
        val ok = gestor.obtener("vidErr") {
            PoTokenGestor.TokenMinteado("v", "p", "s", 2_000_000L)
        }
        assertNotNull(ok)
        assertNull(gestor.ultimoErrorReal)
    }

    @Test
    fun lruAcotaMemoriaParaCajasPequenas() {
        val gestor = PoTokenGestor(ahora = { 1_000_000L }, topeVideos = 3)
        for (i in 1..5) {
            gestor.obtener("vid$i") { id ->
                PoTokenGestor.TokenMinteado("v", "p", "s_$id", 2_000_000L)
            }
        }
        assertEquals(3, gestor.cantidadEnCache())
    }

    @Test
    fun longitudEstandarDePoTokenRechazaAnomalos() {
        assertFalse(PoTokenPropio.esLongitudEstandar(""))
        assertFalse(PoTokenPropio.esLongitudEstandar("a".repeat(50)))
        assertFalse(PoTokenPropio.esLongitudEstandar("a".repeat(300)))
        assertTrue(PoTokenPropio.esLongitudEstandar("a".repeat(126)))
        assertTrue(PoTokenPropio.esLongitudEstandar("a".repeat(176)))
    }

    @Test
    fun normalizarUserAgentQuitaMarcaWvYConservaChrome() {
        val conWv = "Mozilla/5.0 (Linux; Android 15; 2412DPC0AG Build/AP3A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/159.0.8154.107 Mobile Safari/537.36"
        val limpio = PoTokenPropio.normalizarUserAgentSinWv(conWv)
        assertFalse(limpio.contains("wv", ignoreCase = true))
        assertTrue(limpio.contains("Chrome/159.0.8154.107"))
        assertTrue(limpio.contains("Mobile Safari/537.36"))
        assertEquals(PoTokenPropio.USER_AGENT_WEB, PoTokenPropio.normalizarUserAgentSinWv("   "))
    }

    @Test
    fun reintentoAcunadorDescartaTodoHastaTresVeces() {
        var reloj = 1_000_000L
        val gestor = PoTokenGestor(ahora = { reloj })
        var descartes = 0
        var intentos = 0

        val okAlTercero = gestor.obtenerConReintentoAcunador(
            videoId = "vidMweb1111",
            maxIntentos = 3,
            descartarAcunador = { descartes++ }
        ) { _, intento ->
            intentos = intento
            if (intento < 3) throw IllegalStateException("rechazo $intento")
            PoTokenGestor.TokenMinteado("vis3", "p3", "s3", reloj + 600_000L)
        }
        assertNotNull(okAlTercero)
        assertEquals(3, intentos)
        assertEquals(2, descartes)
        assertNull(gestor.ultimoErrorReal)

        descartes = 0
        val agotado = gestor.obtenerConReintentoAcunador(
            videoId = "vidFail1111",
            maxIntentos = 3,
            descartarAcunador = { descartes++ }
        ) { _, _ -> null }
        assertNull(agotado)
        assertEquals(3, descartes)
        assertNotNull(gestor.ultimoErrorReal)
    }
}
