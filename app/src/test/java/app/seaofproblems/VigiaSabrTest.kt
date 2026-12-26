package app.seaofproblems

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test

class VigiaSabrTest {
    private class MemoriaPrefs : SharedPreferences {
        val datos = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = datos
        override fun getString(key: String?, defValue: String?): String? = datos[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (datos[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (datos[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (datos[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (datos[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = datos.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val cambios = linkedMapOf<String, Any?>()
            private var limpiar = false
            override fun putString(k: String?, v: String?) = apply { if (k != null) cambios[k] = v }
            override fun putStringSet(k: String?, v: MutableSet<String>?) = this
            override fun putInt(k: String?, v: Int) = apply { if (k != null) cambios[k] = v }
            override fun putLong(k: String?, v: Long) = apply { if (k != null) cambios[k] = v }
            override fun putFloat(k: String?, v: Float) = apply { if (k != null) cambios[k] = v }
            override fun putBoolean(k: String?, v: Boolean) = apply { if (k != null) cambios[k] = v }
            override fun remove(k: String?) = apply { if (k != null) cambios[k] = null }
            override fun clear() = apply { limpiar = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (limpiar) datos.clear()
                for ((k, v) in cambios) if (v == null) datos.remove(k) else datos[k] = v
            }
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun silencioTotalCuandoCortaEn62200Ms() {
        val prefs = MemoriaPrefs()
        val abierta = VigiaSabr.evaluarYGuardar(prefs, 62_200L, sinCorte = false, estado = "sabr_autorizacion_3", fecha = "2026-12-24")
        assertFalse(abierta)
        assertFalse(prefs.getBoolean("aviso_pendiente", false))
        assertTrue(prefs.getString("registro", "")!!.contains("2026-12-24 | 62200ms | sinCorte=false"))
    }

    @Test
    fun avisoUnicoCuandoSupera62200MsSinCorte() {
        val prefs = MemoriaPrefs()
        val abierta1 = VigiaSabr.evaluarYGuardar(prefs, 75_000L, sinCorte = true, estado = "ok", fecha = "2026-12-24")
        assertTrue(abierta1)
        assertTrue(prefs.getBoolean("aviso_pendiente", false))
        val texto = prefs.getString("aviso_texto", "")!!
        assertEquals("La puerta SABR se abrió: hoy entregó 75000 ms (75,0 s) sin corte (2026-12-24).", texto)

        // Simular que ya se mostró una vez
        prefs.edit().putBoolean("aviso_pendiente", false).putBoolean("aviso_mostrado", true).apply()
        val abierta2 = VigiaSabr.evaluarYGuardar(prefs, 75_000L, sinCorte = true, estado = "ok", fecha = "2026-12-27")
        assertTrue(abierta2)
        assertFalse(prefs.getBoolean("aviso_pendiente", false))
    }
}
