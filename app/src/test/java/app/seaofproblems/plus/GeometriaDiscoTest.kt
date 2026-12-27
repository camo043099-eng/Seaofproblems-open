package app.seaofproblems.plus

import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class GeometriaDiscoTest {
    @Test fun laCintaSeConserva() {
        for (i in 0..100) {
            val a = GeometriaDisco.bobina(i/100f)
            val b = GeometriaDisco.bobina(1f-i/100f)
            assertEquals(.455f*.455f+.93f*.93f, a*a+b*b, .00001f)
        }
    }
    @Test fun noSeTocanLosCarretes() {
        for (h in listOf(720f,890f,1230f,1400f,1600f)) {
            val r = GeometriaDisco.radioCinta(1000f,h)
            assertTrue(hypot(620f,h-2*r) >= r*2f)
        }
    }
    @Test fun agujaEnElSurco() {
        for (h in listOf(880f,1150f,1400f,1600f)) {
            val g = GeometriaDisco.Brazo(1000f,h)
            for (i in 0..100) {
                val a = g.angulo(i/100f)
                val x = g.x+g.alcance*cos(a)
                val y = g.y+g.alcance*sin(a)
                assertEquals((.952f-.387f*i/100)*g.r,hypot(x-g.centro,y-g.r),.01f)
            }
        }
    }
    @Test fun limitesDelIndicador() {
        assertEquals(20f, GeometriaDisco.arco(-1f),.001f)
        assertEquals(165f, GeometriaDisco.arco(1.1f),.001f)
        assertEquals(620f, GeometriaDisco.borde(1000f,1f),.001f)
    }
}
