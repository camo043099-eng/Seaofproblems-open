package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.sin

class FirmaShazamTest {
    private fun ruido(n: Int, semilla: Long = 7): ShortArray { val r = java.util.Random(semilla); return ShortArray(n) { (r.nextGaussian() * 3000).toInt().toShort() } }
    private fun tonos(n: Int) = ShortArray(n) { i ->
        val t = i / 16000.0
        (6000 * sin(2 * PI * 440 * t) + 5000 * sin(2 * PI * 1000 * (t + 0.3 * (i / 4000))) + 4000 * sin(2 * PI * 2500 * t * (1 + (i / 32000)))).toInt().toShort()
    }
    private fun bytesDe(firma: String): ByteArray {
        assertTrue(firma.startsWith(FirmaShazam.PREFIJO))
        return Base64.getDecoder().decode(firma.removePrefix(FirmaShazam.PREFIJO))
    }
    private fun bb(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    @Test fun esDeterminista() {
        val a = ruido(16000 * 8)
        assertEquals(FirmaShazam.generar(a), FirmaShazam.generar(a.copyOf()))
    }

    @Test fun estructuraYCrc() {
        val b = bytesDe(FirmaShazam.generar(ruido(16000 * 8)))
        val x = bb(b)
        assertEquals(0xCAFE2580L, x.getInt(0).toLong() and 0xFFFFFFFFL)
        assertEquals(b.size - 48, x.getInt(8))
        assertEquals(0x94119C00L, x.getInt(12).toLong() and 0xFFFFFFFFL)
        assertEquals(3 shl 27, x.getInt(28))
        assertEquals(0x40000000, x.getInt(48))
        assertEquals(b.size - 56, x.getInt(52))
        val crc = CRC32().apply { update(b, 8, b.size - 8) }.value
        assertEquals(crc, x.getInt(4).toLong() and 0xFFFFFFFFL)
        assertEquals(0, b.size % 4)
    }

    @Test fun elRuidoDaPicos() {
        val p = FirmaShazam.picos(ruido(16000 * 8))
        assertTrue("picos: ${p.size}", p.size > 50)
        assertTrue(p.all { it.banda in 0..3 && it.bin in 0..0xFFFF && it.magnitud in 0..0xFFFF })
    }

    @Test fun losTonosDanPicosEnSuBanda() {
        val p = FirmaShazam.picos(tonos(16000 * 8))
        assertTrue(p.any { it.banda == 1 })   // 1000 Hz cae en la banda 520–1450
    }

    @Test fun silencioNoDaPicos() {
        assertTrue(FirmaShazam.picos(ShortArray(16000 * 4)).isEmpty())
    }

    @Test fun audioMuyCortoNoFalla() {
        val b = bytesDe(FirmaShazam.generar(ShortArray(100)))
        assertEquals(56, b.size)
    }

    @Test fun remuestrearDe44100a16000() {
        val r = FirmaShazam.remuestrear(ShortArray(44100) { 1000 }, 44100, 44100)
        assertEquals(16000, r.size)
        assertTrue(r.all { it.toInt() == 1000 })
    }
}
