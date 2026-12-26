package app.seaofproblems.plus

import app.seaofproblems.plus.arquitectura.GeometriaVuelo
import app.seaofproblems.plus.arquitectura.ModoDosEnUnoControl
import app.seaofproblems.plus.arquitectura.ModoRepetirPlus
import app.seaofproblems.plus.arquitectura.ModoVistaDosEnUno
import app.seaofproblems.plus.arquitectura.NivelRendimiento
import app.seaofproblems.plus.arquitectura.PoliticaRendimiento
import app.seaofproblems.plus.arquitectura.QueueHelperPlus
import app.seaofproblems.plus.arquitectura.RectSimple
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SopPlusVisibleTest {

    @Test
    fun geometriaVueloCalculaTransformExactaYProtegeCero() {
        val origen = RectSimple(left = 20f, top = 800f, right = 120f, bottom = 900f)
        val destino = RectSimple(left = 100f, top = 200f, right = 500f, bottom = 600f)
        val t = GeometriaVuelo.calcular(origen, destino)
        assertNotNull(t)
        assertEquals(70f - 300f, t!!.startTranslationX, 0.01f)
        assertEquals(850f - 400f, t.startTranslationY, 0.01f)
        assertEquals(0.25f, t.startScaleX, 0.001f)
        assertEquals(0.25f, t.startScaleY, 0.001f)

        assertNull(GeometriaVuelo.calcular(RectSimple(0f, 0f, 0f, 50f), destino))
        assertNull(GeometriaVuelo.calcular(origen, RectSimple(10f, 10f, 10.5f, 100f)))

        val diminuto = RectSimple(0f, 0f, 2f, 2f)
        val gigante = RectSimple(0f, 0f, 1000f, 1000f)
        val tClamp = GeometriaVuelo.calcular(diminuto, gigante)!!
        assertEquals(0.08f, tClamp.startScaleX, 0.001f)
        assertEquals(4f, GeometriaVuelo.calcular(gigante, diminuto)!!.startScaleX, 0.001f)
    }

    @Test
    fun queueHelperFormateaTiemposYSaltaConRepeticion() {
        assertEquals("0:00", QueueHelperPlus.formatearTiempo(-500L))
        assertEquals("0:05", QueueHelperPlus.formatearTiempo(5_400L))
        assertEquals("3:42", QueueHelperPlus.formatearTiempo(222_000L))
        assertEquals("1:02:03", QueueHelperPlus.formatearTiempo(3_723_000L))

        assertEquals(1, QueueHelperPlus.indiceSalto(0, +1, 3, ModoRepetirPlus.NINGUNO))
        assertNull(QueueHelperPlus.indiceSalto(2, +1, 3, ModoRepetirPlus.NINGUNO))
        assertEquals(0, QueueHelperPlus.indiceSalto(2, +1, 3, ModoRepetirPlus.TODO))
        assertEquals(2, QueueHelperPlus.indiceSalto(0, -1, 3, ModoRepetirPlus.TODO))
        assertNull(QueueHelperPlus.indiceSalto(0, -1, 0, ModoRepetirPlus.TODO))

        assertEquals(0f, QueueHelperPlus.fraccionProgreso(5_000L, 0L), 0.001f)
        assertEquals(0.5f, QueueHelperPlus.fraccionProgreso(50_000L, 100_000L), 0.001f)
        assertEquals(1f, QueueHelperPlus.fraccionProgreso(150_000L, 100_000L), 0.001f)
    }

    @Test
    fun descripcionFluidoYReglaTresSonHonestosYLimpios() {
        val pFluido = PoliticaRendimiento.presupuestoPara(NivelRendimiento.FLUIDO, 256L shl 20)
        val descFluido = PoliticaRendimiento.descripcionCorta(pFluido)
        assertTrue(descFluido.contains("placas claras sólidas"))
        assertFalse(descFluido.contains("cristal ligero"))

        val textos = listOf(
            PoliticaRendimiento.descripcionCorta(pFluido),
            PoliticaRendimiento.descripcionCorta(PoliticaRendimiento.presupuestoPara(NivelRendimiento.EQUILIBRADO, 128L shl 20)),
            PoliticaRendimiento.descripcionCorta(PoliticaRendimiento.presupuestoPara(NivelRendimiento.AHORRO, 128L shl 20)),
            PoliticaRendimiento.descripcionCorta(PoliticaRendimiento.presupuestoPara(NivelRendimiento.TV, 128L shl 20)),
            ModoDosEnUnoControl.planificarCambio("a", ModoVistaDosEnUno.VIDEO, 0L, false, true).avisoUsuario.orEmpty(),
            ModoDosEnUnoControl.planificarCambio("b", ModoVistaDosEnUno.VIDEO, 0L, true, false, 800, 800).avisoUsuario.orEmpty()
        )
        val prohibidos = listOf("bitchord", "umtify", "rechord", "mornye", "spotify", "youtube", "metrolist", "echo music")
        for (t in textos) {
            val low = t.lowercase()
            for (p in prohibidos) {
                assertFalse("Texto visible no debe mencionar terceros ($p): $t", low.contains(p))
            }
        }
    }
}
