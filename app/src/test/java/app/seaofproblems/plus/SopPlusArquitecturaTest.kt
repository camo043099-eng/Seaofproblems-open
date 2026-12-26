package app.seaofproblems.plus

import app.seaofproblems.plus.arquitectura.AlmacenSwr
import app.seaofproblems.plus.arquitectura.ArbitroGestoMini
import app.seaofproblems.plus.arquitectura.CabeceraSwr
import app.seaofproblems.plus.arquitectura.CacheNegativa404
import app.seaofproblems.plus.arquitectura.ColorAmbienteCasa
import app.seaofproblems.plus.arquitectura.EnlaceServicioPerezoso
import app.seaofproblems.plus.arquitectura.EscaleraImagenes
import app.seaofproblems.plus.arquitectura.EstadoColapsoDock
import app.seaofproblems.plus.arquitectura.EstadoEquipo
import app.seaofproblems.plus.arquitectura.EstadoSwr
import app.seaofproblems.plus.arquitectura.GestoMini
import app.seaofproblems.plus.arquitectura.ModoDosEnUnoControl
import app.seaofproblems.plus.arquitectura.ModoVistaDosEnUno
import app.seaofproblems.plus.arquitectura.NivelRendimiento
import app.seaofproblems.plus.arquitectura.PisoInsets
import app.seaofproblems.plus.arquitectura.PoliticaRendimiento
import app.seaofproblems.plus.arquitectura.PreferenciaManualModo
import app.seaofproblems.plus.arquitectura.PreferenciasManualesLru
import app.seaofproblems.plus.arquitectura.RelojCongelacion
import app.seaofproblems.plus.arquitectura.RolImagen
import app.seaofproblems.plus.arquitectura.TemporizadorGraciaSuperficie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SopPlusArquitecturaTest {

    // ---------- PoliticaRendimiento ----------

    @Test
    fun nivelesRendimientoYTermicoDegradanConGracia() {
        val gamaAlta = EstadoEquipo(
            sdkInt = 35, esTv = false, esLowRamOem = false, ramTotalMb = 8_000L,
            heapMaxMb = 256L, ahorroEnergia = false, nivelTermico = 0, modoRendimientoUsuario = false
        )
        assertEquals(NivelRendimiento.FLUIDO, PoliticaRendimiento.calcularNivel(gamaAlta))

        // Equipo humilde 3 GB (no Go): cae a EQUILIBRADO sin blur en vivo
        val humilde = gamaAlta.copy(ramTotalMb = 2_800L)
        assertEquals(NivelRendimiento.EQUILIBRADO, PoliticaRendimiento.calcularNivel(humilde))

        // Térmico moderado degrada FLUIDO -> EQUILIBRADO; severo -> AHORRO
        assertEquals(NivelRendimiento.EQUILIBRADO, PoliticaRendimiento.calcularNivel(gamaAlta.copy(nivelTermico = 2)))
        assertEquals(NivelRendimiento.AHORRO, PoliticaRendimiento.calcularNivel(gamaAlta.copy(nivelTermico = 3)))

        // Ahorro de energía o Go o ajuste manual -> AHORRO
        assertEquals(NivelRendimiento.AHORRO, PoliticaRendimiento.calcularNivel(gamaAlta.copy(ahorroEnergia = true)))
        assertEquals(NivelRendimiento.AHORRO, PoliticaRendimiento.calcularNivel(gamaAlta.copy(esLowRamOem = true)))
        assertEquals(NivelRendimiento.AHORRO, PoliticaRendimiento.calcularNivel(gamaAlta.copy(modoRendimientoUsuario = true)))

        // TV siempre tiene su propio nivel sin blur
        assertEquals(NivelRendimiento.TV, PoliticaRendimiento.calcularNivel(gamaAlta.copy(esTv = true)))
        assertFalse(PoliticaRendimiento.presupuestoPara(NivelRendimiento.TV, 128L shl 20).cristalEnVivo)
    }

    @Test
    fun presupuestosMemoriaYWakeModeYTrimSonAcotados() {
        val pFluido = PoliticaRendimiento.presupuestoPara(NivelRendimiento.FLUIDO, 256L shl 20)
        val pAhorro = PoliticaRendimiento.presupuestoPara(NivelRendimiento.AHORRO, 128L shl 20)
        assertTrue(pFluido.cristalEnVivo)
        assertEquals(0.25f, pFluido.escalaCapturaCristal, 0.001f)
        assertFalse(pAhorro.cristalEnVivo)
        assertTrue(pAhorro.usarRgb565)
        assertTrue(pAhorro.topeCacheImagenesBytes < pFluido.topeCacheImagenesBytes)
        assertEquals(640, pAhorro.ladoMaxImagenPx)

        assertEquals(PoliticaRendimiento.WAKE_MODE_LOCAL, PoliticaRendimiento.wakeModePara("file:///musica/a.flac"))
        assertEquals(PoliticaRendimiento.WAKE_MODE_LOCAL, PoliticaRendimiento.wakeModePara("content://media/1"))
        assertEquals(PoliticaRendimiento.WAKE_MODE_LOCAL, PoliticaRendimiento.wakeModePara("sinconexion://abc"))
        assertEquals(PoliticaRendimiento.WAKE_MODE_NETWORK, PoliticaRendimiento.wakeModePara("https://ejemplo.org/a.m4a"))

        assertEquals(75, PoliticaRendimiento.porcentajeRetencionTrim(PoliticaRendimiento.TRIM_RUNNING_MODERATE))
        assertEquals(50, PoliticaRendimiento.porcentajeRetencionTrim(PoliticaRendimiento.TRIM_UI_HIDDEN))
        assertEquals(25, PoliticaRendimiento.porcentajeRetencionTrim(PoliticaRendimiento.TRIM_BACKGROUND))
        assertEquals(10, PoliticaRendimiento.porcentajeRetencionTrim(PoliticaRendimiento.TRIM_MODERATE))
        assertEquals(0, PoliticaRendimiento.porcentajeRetencionTrim(PoliticaRendimiento.TRIM_COMPLETE))
    }

    // ---------- PortadaSwrCache ----------

    @Test
    fun swrEvitaResucitarDatosTrasLimpiarYEntregaObsoletoUtil() {
        val swr = AlmacenSwr<String>(esquemaVersion = 1, maxAgeMs = 1_000L, maxElementos = 2)
        val g1 = swr.generacionActual()
        val cab1 = CabeceraSwr(1, 93, "principal", g1, guardadoMs = 10_000L)
        assertTrue(swr.confirmarGuardado(g1, cab1, "ok"))

        assertEquals(EstadoSwr.FRESCO, swr.leerMemoria(93, "principal", 10_500L).estado)
        assertEquals(EstadoSwr.OBSOLETO_UTIL, swr.leerMemoria(93, "principal", 15_000L).estado)
        assertEquals(EstadoSwr.INCOMPATIBLE, swr.leerMemoria(94, "principal", 10_500L).estado)
        assertEquals(EstadoSwr.INCOMPATIBLE, swr.leerMemoria(93, "otro", 10_500L).estado)

        val g2 = swr.limpiar()
        assertTrue(g2 > g1)
        // Guardado rezagado de la generación vieja debe rechazarse
        assertFalse(swr.confirmarGuardado(g1, cab1, "viejo"))
        assertEquals(EstadoSwr.VACIO, swr.leerMemoria(93, "principal", 10_500L).estado)
        assertEquals(listOf("a", "b"), swr.recortarEstantes(listOf("a", "b", "c")))
    }

    // ---------- CargadorImagenesCasa ----------

    @Test
    fun escaleraImagenesInSampleSizeYCacheNegativaYAlbumArt() {
        val pFluido = PoliticaRendimiento.presupuestoPara(NivelRendimiento.FLUIDO, 256L shl 20)
        val pAhorro = PoliticaRendimiento.presupuestoPara(NivelRendimiento.AHORRO, 128L shl 20)

        assertEquals(160, EscaleraImagenes.ladoObjetivoPx(RolImagen.MINI, pFluido))
        assertEquals(360, EscaleraImagenes.ladoObjetivoPx(RolImagen.FILA, pAhorro))
        assertEquals(640, EscaleraImagenes.ladoObjetivoPx(RolImagen.PORTADA, pAhorro))
        assertEquals(1080, EscaleraImagenes.ladoObjetivoPx(RolImagen.PORTADA, pFluido))

        assertEquals(8, EscaleraImagenes.calcularInSampleSize(1280, 720, 160))
        assertEquals(2, EscaleraImagenes.calcularInSampleSize(1280, 720, 480))
        assertEquals(1, EscaleraImagenes.calcularInSampleSize(400, 400, 480))

        assertTrue(EscaleraImagenes.esMarcadorNoExiste(120, 90))
        assertFalse(EscaleraImagenes.esMarcadorNoExiste(640, 480))
        assertTrue(EscaleraImagenes.esUriAlbumArtCarpeta("content://media/external/audio/albumart/12"))
        assertFalse(EscaleraImagenes.esUriAlbumArtCarpeta("file:///storage/emulated/0/cover.jpg"))

        assertEquals(listOf("3:abc#0", "3:abc#1", "1:x#0"), EscaleraImagenes.clavesConOcurrencia(listOf("abc", "abc", "x")))

        val c404 = CacheNegativa404(capacidad = 2)
        c404.registrar("u1")
        c404.registrar("u2")
        assertTrue(c404.contiene("u1")) // acceso reciente
        c404.registrar("u3")
        assertEquals(2, c404.tamano())
        assertFalse(c404.contiene("u2")) // menos usado expulsado
        assertTrue(c404.contiene("u1"))
        assertTrue(c404.contiene("u3"))
    }

    // ---------- CristalCasa ----------

    @Test
    fun relojCongelacionYGuardaNeutraYBoxBlur() {
        val reloj = RelojCongelacion(450L)
        assertFalse(reloj.estaCongelado(1_000L))
        reloj.marcarMovimiento(1_000L)
        assertTrue(reloj.estaCongelado(1_200L))
        assertTrue(reloj.estaCongelado(1_449L))
        assertFalse(reloj.estaCongelado(1_450L))

        val grises = IntArray(16) { 0xFF808080.toInt() }
        assertNull(ColorAmbienteCasa.dominanteConGuardaNeutra(grises))
        val azules = IntArray(16) { 0xFF135AB8.toInt() }
        assertNotNull(ColorAmbienteCasa.dominanteConGuardaNeutra(azules))

        val claro = IntArray(10) { 0xFFFFFFFF.toInt() }
        val oscuro = IntArray(10) { 0xFF000000.toInt() }
        assertTrue(ColorAmbienteCasa.luminanciaSuperior(claro, 2, 5) > 0.9)
        assertTrue(ColorAmbienteCasa.luminanciaSuperior(oscuro, 2, 5) < 0.05)

        val entrada = IntArray(16) { i -> if (i == 5) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        val salida = ColorAmbienteCasa.difuminarCaja(entrada, 4, 4, radio = 1)
        assertEquals(16, salida.size)
        // La luz se repartió entre vecinos (ya no es 0 puro en el vecino)
        assertTrue(((salida[4] ushr 16) and 0xFF) > 0)
    }

    // ---------- DockFlotanteControl ----------

    @Test
    fun dockColapsaConHisteresisYReiniciaAlCambiarDireccion() {
        val dock = EstadoColapsoDock(umbralColapsarPx = 100f, umbralExpandirPx = 60f)
        assertFalse(dock.colapsado)
        assertFalse(dock.alDesplazar(70f, enInicio = false))
        assertFalse(dock.colapsado)
        // Cambia dirección: reinicia acumulado
        assertFalse(dock.alDesplazar(-10f, enInicio = false))
        assertFalse(dock.alDesplazar(70f, enInicio = false))
        assertTrue(dock.alDesplazar(40f, enInicio = false))
        assertTrue(dock.colapsado)
        // Sube poco: sigue recogido
        assertFalse(dock.alDesplazar(-40f, enInicio = false))
        assertTrue(dock.alDesplazar(-30f, enInicio = false))
        assertFalse(dock.colapsado)
        // Vuelve a colapsar y expandir al llegar arriba
        assertTrue(dock.colapsar())
        assertTrue(dock.alDesplazar(0f, enInicio = true))
        assertFalse(dock.colapsado)

        assertEquals(30, PisoInsets.margenInferiorPx(0, 2f))
        assertEquals(48, PisoInsets.margenInferiorPx(48, 2f))
    }

    @Test
    fun arbitroGestosMiniDistingueEjeVerticalYHorizontal() {
        val a = ArbitroGestoMini(touchSlopPx = 8f, sesgoVertical = 1.5f, umbralHorizontalPx = 100f, umbralVerticalPx = 80f)
        a.iniciar(100f, 500f)
        a.mover(105f, 400f)
        assertEquals(GestoMini.ABRIR_REPRODUCTOR, a.soltar(105f, 400f))

        a.iniciar(100f, 500f)
        a.mover(220f, 505f)
        assertEquals(GestoMini.ANTERIOR, a.soltar(220f, 505f))

        a.iniciar(300f, 500f)
        a.mover(160f, 502f)
        assertEquals(GestoMini.SIGUIENTE, a.soltar(160f, 502f))
    }

    // ---------- ModoDosEnUnoControl y EnlaceServicioPerezoso ----------

    @Test
    fun modoDosEnUnoConservaPosicionYRechazaFalsosVideos() {
        val pSolo = ModoDosEnUnoControl.planificarCambio(
            itemId = "v1", objetivo = ModoVistaDosEnUno.SOLO_MUSICA,
            posicionActualMs = 62_500L, tienePistaVideo = true, esSoloLocal = false, anchoVideo = 1920, altoVideo = 1080
        )
        assertEquals(ModoVistaDosEnUno.SOLO_MUSICA, pSolo.modoFinal)
        assertTrue(pSolo.desactivarPistaVideo)
        assertEquals(62_500L, pSolo.conservarPosicionMs)

        val pLocal = ModoDosEnUnoControl.planificarCambio(
            itemId = "l1", objetivo = ModoVistaDosEnUno.VIDEO,
            posicionActualMs = 15_000L, tienePistaVideo = false, esSoloLocal = true
        )
        assertEquals(ModoVistaDosEnUno.SOLO_MUSICA, pLocal.modoFinal)
        assertNotNull(pLocal.avisoUsuario)

        val pFalso = ModoDosEnUnoControl.planificarCambio(
            itemId = "f1", objetivo = ModoVistaDosEnUno.VIDEO,
            posicionActualMs = 8_000L, tienePistaVideo = true, esSoloLocal = false, anchoVideo = 1000, altoVideo = 1000
        )
        assertEquals(ModoVistaDosEnUno.SOLO_MUSICA, pFalso.modoFinal)
        assertTrue(pFalso.desactivarPistaVideo)

        val pVideo = ModoDosEnUnoControl.planificarCambio(
            itemId = "v2", objetivo = ModoVistaDosEnUno.VIDEO,
            posicionActualMs = 45_000L, tienePistaVideo = true, esSoloLocal = false, anchoVideo = 1920, altoVideo = 1080
        )
        assertEquals(ModoVistaDosEnUno.VIDEO, pVideo.modoFinal)
        assertFalse(pVideo.desactivarPistaVideo)
        assertEquals(45_000L, pVideo.conservarPosicionMs)

        assertEquals(480, ModoDosEnUnoControl.techoAlturaRed(redMedida = true, nivel = NivelRendimiento.FLUIDO))
        assertEquals(720, ModoDosEnUnoControl.techoAlturaRed(redMedida = false, nivel = NivelRendimiento.AHORRO))
        assertEquals(1080, ModoDosEnUnoControl.techoAlturaRed(redMedida = false, nivel = NivelRendimiento.FLUIDO))

        val prefs = PreferenciasManualesLru(maxEntradas = 2)
        prefs.fijar("a", PreferenciaManualModo.FORZAR_VIDEO)
        prefs.fijar("b", PreferenciaManualModo.FORZAR_MUSICA)
        prefs.fijar("c", PreferenciaManualModo.FORZAR_VIDEO)
        assertEquals(PreferenciaManualModo.AUTO, prefs.obtener("a"))
        assertEquals(PreferenciaManualModo.FORZAR_MUSICA, prefs.obtener("b"))

        val gracia = TemporizadorGraciaSuperficie(4_000L)
        gracia.alDesconectar(10_000L)
        assertFalse(gracia.debeLiberarVideo(13_999L))
        assertTrue(gracia.debeLiberarVideo(14_000L))
        gracia.alConectar()
        assertFalse(gracia.debeLiberarVideo(20_000L))

        val enlace = EnlaceServicioPerezoso()
        assertFalse(enlace.debeEnlazarAlAbrir(servicioActivo = false, esAccionReproducir = false))
        assertTrue(enlace.debeEnlazarAlAbrir(servicioActivo = false, esAccionReproducir = true))
        var llamadas = 0
        assertTrue(enlace.solicitarEnlace { llamadas++ })
        assertFalse(enlace.solicitarEnlace { llamadas++ })
        assertEquals(1, llamadas)
    }
}
