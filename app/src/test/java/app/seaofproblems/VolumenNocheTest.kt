package app.seaofproblems

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

/**
 * SOP, Punto 8: «Volumen de noche» (22:00–07:00), techo máximo bajo y ataque rápido en [EqProcesador],
 * compatibilidad con «Volumen estable» y ReplayGain («Normalizar»), y bloqueo total en PRO (![false]).
 */
class VolumenNocheTest {
    private val hz = 44100

    @After
    fun apagar() {
        EqProcesador.estable = false
        EqProcesador.voces = false
        EqProcesador.noche = false
        EqProcesador.nocheAuto = false
        EqProcesador.rgLineal = 1.0
    }

    private fun pasar(entrada: FloatArray, canales: Int = 2, p: EqProcesador = EqProcesador()): FloatArray {
        p.configure(AudioProcessor.AudioFormat(hz, canales, C.ENCODING_PCM_FLOAT))
        p.flush()
        val salida = FloatArray(entrada.size)
        var hecho = 0
        var i = 0
        val bloque = 1024 * canales
        while (i < entrada.size) {
            val n = minOf(bloque, entrada.size - i)
            val b = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (k in 0 until n) b.putFloat(entrada[i + k])
            b.flip()
            p.queueInput(b)
            val o = p.output.order(ByteOrder.nativeOrder())
            while (o.hasRemaining()) salida[hecho++] = o.getFloat()
            i += n
        }
        assertEquals(entrada.size, hecho)
        return salida
    }

    private fun tono(f: Double, a: Double, seg: Double): FloatArray {
        val n = (hz * seg).toInt()
        val x = FloatArray(n * 2)
        for (k in 0 until n) {
            val v = (a * sin(2 * PI * f * k / hz)).toFloat()
            x[2 * k] = v
            x[2 * k + 1] = v
        }
        return x
    }

    private fun dbfs(x: FloatArray, desde: Double, hasta: Double): Double {
        val a = (desde * hz).toInt() * 2
        val b = (hasta * hz).toInt() * 2
        var s = 0.0
        for (k in a until b) s += x[k].toDouble() * x[k]
        return 10 * log10(s / (b - a))
    }

    private fun picoEnTramo(x: FloatArray, desde: Double, hasta: Double): Float {
        val a = (desde * hz).toInt() * 2
        val b = (hasta * hz).toInt() * 2
        var p = 0f
        for (k in a until b) p = maxOf(p, abs(x[k]))
        return p
    }

    private fun cal(hora: Int, minuto: Int): Calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hora)
        set(Calendar.MINUTE, minuto)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    @Test
    fun horarioNocturno22a07CruzaMedianoche() {
        assertEquals(22, Ecualizador.HORA_NOCHE_INICIO)
        assertEquals(7, Ecualizador.HORA_NOCHE_FIN)
        assertEquals("volumen_noche", Ecualizador.VOLUMEN_NOCHE)

        // Límites exactos requeridos: 21:59 off, 22:00 on, 02:00 on, 06:59 on, 07:00 off
        assertFalse("21:59 debe estar fuera de horario", Ecualizador.enHorarioNocturno(21, 59))
        assertTrue("22:00 debe activar horario", Ecualizador.enHorarioNocturno(22, 0))
        assertTrue("23:59 debe seguir activo", Ecualizador.enHorarioNocturno(23, 59))
        assertTrue("00:00 debe cruzar medianoche activo", Ecualizador.enHorarioNocturno(0, 0))
        assertTrue("02:00 debe estar activo", Ecualizador.enHorarioNocturno(2, 0))
        assertTrue("06:59 debe seguir activo", Ecualizador.enHorarioNocturno(6, 59))
        assertFalse("07:00 debe apagar horario", Ecualizador.enHorarioNocturno(7, 0))
        assertFalse("15:30 debe estar fuera de horario", Ecualizador.enHorarioNocturno(15, 30))

        // Variante Calendar
        assertFalse(Ecualizador.enHorarioNocturno(cal(21, 59)))
        assertTrue(Ecualizador.enHorarioNocturno(cal(22, 0)))
        assertTrue(Ecualizador.enHorarioNocturno(cal(2, 0)))
        assertTrue(Ecualizador.enHorarioNocturno(cal(6, 59)))
        assertFalse(Ecualizador.enHorarioNocturno(cal(7, 0)))
    }

    @Test
    fun volumenNocturnoSeControlaConElHorarioYElInterruptor() {
        val prefs = PrefsMemoria()

        // Apagado por defecto
        Ecualizador.cargarSonidoAvanzado(prefs, 23, 0)
        assertFalse(Ecualizador.volumenNocheActivo(prefs))
        assertFalse(Ecualizador.volumenNocheAplicando(prefs, 23, 0))
        assertFalse(EqProcesador.noche)

        prefs.edit().putBoolean(Ecualizador.VOLUMEN_NOCHE, true).apply()
        Ecualizador.cargarSonidoAvanzado(prefs, 21, 59)
        assertFalse("A las 21:59 nunca aplica", EqProcesador.noche)

        Ecualizador.cargarSonidoAvanzado(prefs, 22, 0)
        assertEquals(true, Ecualizador.volumenNocheActivo(prefs))
        assertEquals(true, Ecualizador.volumenNocheAplicando(prefs, 22, 0))
        assertEquals(true, EqProcesador.noche)

        Ecualizador.cargarSonidoAvanzado(prefs, cal(2, 0))
        assertEquals(true, EqProcesador.noche)

        Ecualizador.cargarSonidoAvanzado(prefs, cal(6, 59))
        assertEquals(true, EqProcesador.noche)

        Ecualizador.cargarSonidoAvanzado(prefs, cal(7, 0))
        assertFalse("A las 07:00 se desactiva en ambas ediciones", EqProcesador.noche)

        // Método de Ajustes fijarVolumenNoche
        val fijado = Ecualizador.fijarVolumenNoche(prefs, true)
        assertEquals(true, fijado)
        assertEquals(true, prefs.getBoolean(Ecualizador.VOLUMEN_NOCHE, false))
        run {
            assertTrue(EqProcesador.nocheAuto)
            Ecualizador.fijarVolumenNoche(prefs, false)
            assertFalse(prefs.getBoolean(Ecualizador.VOLUMEN_NOCHE, false))
            assertFalse(EqProcesador.noche)
            assertFalse(EqProcesador.nocheAuto)
        }
    }

    @Test
    fun volumenNocheSuavizaGolpesConTechoBajoYMantieneDialogoSuave() {
        EqProcesador.noche = true
        val dialogo = tono(1000.0, 0.04, 3.0)   // ≈ −31 dBFS
        val golpe = tono(1000.0, 0.90, 2.0)     // ≈ −3.9 dBFS (explosión o anuncio repentino)
        val entrada = dialogo + golpe
        val salida = pasar(entrada)

        val rmsDialogoIn = dbfs(entrada, 1.5, 3.0)
        val rmsDialogoOut = dbfs(salida, 1.5, 3.0)
        val rmsGolpeIn = dbfs(entrada, 3.2, 5.0)
        val rmsGolpeOut = dbfs(salida, 3.2, 5.0)
        val picoTransicion = picoEnTramo(salida, 3.0, 3.05)
        val picoGolpe = picoEnTramo(salida, 3.0, 5.0)

        println(
            "Volumen noche: diálogo %.1f → %.1f dBFS; golpe %.1f → %.1f dBFS; pico transición %.3f, pico golpe %.3f (techo %.3f)"
                .format(rmsDialogoIn, rmsDialogoOut, rmsGolpeIn, rmsGolpeOut, picoTransicion, picoGolpe, EqProcesador.TECHO_NOCHE)
        )

        assertTrue("El diálogo suave debe seguir audible (no aplastado)", rmsDialogoOut >= rmsDialogoIn + 2.0)
        assertTrue("El golpe fuerte debe bajar de forma marcada", rmsGolpeIn - rmsGolpeOut > 8.0)
        assertTrue("Incluso en los primeros ms del golpe no debe superar el techo nocturno", picoTransicion <= EqProcesador.TECHO_NOCHE.toFloat() + 1e-4f)
        assertTrue("Todo el tramo fuerte debe quedar bajo el techo nocturno", picoGolpe <= EqProcesador.TECHO_NOCHE.toFloat() + 1e-4f)
    }

    @Test
    fun volumenNocheNoSubeElSilencio() {
        EqProcesador.noche = true
        val silencio = tono(1000.0, 0.001, 2.0)   // ≈ −63 dBFS
        val salida = pasar(silencio)
        val diff = abs(dbfs(salida, 1.0, 2.0) - dbfs(silencio, 1.0, 2.0))
        assertTrue("El silencio no debe amplificarse (diff=$diff)", diff < 1.0)
    }

    @Test
    fun compatibleConVolumenEstableYNormalizar() {
        EqProcesador.estable = true
        EqProcesador.noche = true
        EqProcesador.rgLineal = 1.4   // simula ReplayGain subiendo una pista en «Normalizar»

        val dialogo = tono(1000.0, 0.04, 4.0)
        val explosion = tono(1000.0, 0.85, 2.0)
        val entrada = dialogo + explosion
        val salida = pasar(entrada)

        val rmsDialogoIn = dbfs(entrada, 2.0, 4.0)
        val rmsDialogoOut = dbfs(salida, 2.0, 4.0)
        val picoExplosion = picoEnTramo(salida, 4.0, 6.0)

        assertTrue("Con Volumen estable + Normalizar + Noche el diálogo suave sigue audible", rmsDialogoOut > rmsDialogoIn + 5.0)
        assertTrue("Con Volumen estable + Normalizar + Noche el techo nocturno se respeta ($picoExplosion)", picoExplosion <= EqProcesador.TECHO_NOCHE.toFloat() + 1e-4f)
    }

    @Test
    fun cambioDePistaConVolumenNocheNoExplotaAlArranque() {
        EqProcesador.noche = true
        val p = EqProcesador()
        p.configure(AudioProcessor.AudioFormat(hz, 2, C.ENCODING_PCM_FLOAT))
        p.flush()
        fun correr(entrada: FloatArray): FloatArray {
            val out = FloatArray(entrada.size)
            var hecho = 0
            var i = 0
            val blk = 1024 * 2
            while (i < entrada.size) {
                val n = minOf(blk, entrada.size - i)
                val b = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (k in 0 until n) b.putFloat(entrada[i + k])
                b.flip()
                p.queueInput(b)
                val o = p.output.order(ByteOrder.nativeOrder())
                while (o.hasRemaining()) out[hecho++] = o.getFloat()
                i += n
            }
            return out
        }

        correr(tono(1000.0, 0.03, 2.5))
        EqProcesador.alCambiarPista()
        p.flush()

        val y2 = correr(tono(1000.0, 0.85, 1.0))
        val picoArranque = picoEnTramo(y2, 0.0, 0.05)
        assertTrue("El arranque de pista fuerte no debe explotar (pico=$picoArranque)", picoArranque < 0.34f)
    }

    /** Implementación mínima en memoria de [SharedPreferences] para pruebas unitarias JVM. */
    private class PrefsMemoria : SharedPreferences {
        private val datos = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = datos.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = (datos[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (datos[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (datos[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (datos[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (datos[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (datos[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = datos.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val cambios = linkedMapOf<String, Any?>()
            private var limpiar = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) cambios[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) cambios[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) cambios[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) cambios[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) cambios[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) cambios[key] = value }
            override fun remove(key: String?) = apply { if (key != null) cambios[key] = null }
            override fun clear() = apply { limpiar = true }
            override fun commit(): Boolean {
                if (limpiar) datos.clear()
                for ((k, v) in cambios) if (v == null) datos.remove(k) else datos[k] = v
                return true
            }
            override fun apply() { commit() }
        }
    }
}
