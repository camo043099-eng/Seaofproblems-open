package app.seaofproblems

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Letra dentro de un archivo de «Tu música local» (L3): leerla (MP3 con USLT en ID3v2.3/2.4, FLAC con LYRICS o UNSYNCEDLYRICS)
 * y escribir dentro del archivo la que se encuentre en la red (decisión de SOP, 2026-12-04).
 *
 * Al escribir, el archivo nunca queda a medias: primero se intenta en su sitio (la cabecera nueva ocupa lo mismo gracias al
 * relleno que ya trae); si no cabe, se arma el archivo nuevo aparte desde una copia, se comprueba y se copia encima, y si algo
 * falla se restaura la copia. Solo se toca la letra: el resto de etiquetas y el audio quedan igual. Lo que no se sabe escribir
 * sin riesgo (ID3v2.2, etiquetas desincronizadas o con tamaños rotos, M4A, OGG…) no se toca: la letra queda solo en la caché.
 */
object LetraLocal {
    private const val TOPE_CABECERA = 24_000_000      // cabeceras más grandes (imágenes enormes) no se reescriben
    private const val TOPE_ARCHIVO = 400L * 1024 * 1024
    private const val RELLENO = 4096

    // ---------- leer ----------

    fun leer(ctx: Context, uri: String): String? =
        try { ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { leer(it) } } catch (_: Exception) { null }

    /** La letra incrustada, o null. */
    fun leer(i: InputStream): String? = leerCrudo(i)?.first

    fun leerConTraduccion(ctx: Context, uri: String): Pair<String, String?>? =
        try { ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { leerConTraduccion(it) } } catch (_: Exception) { null }

    /**
     * Lee la letra incrustada y, si el archivo trae una segunda pista de letra o traducción (segundo marco USLT en MP3
     * o comentario LYRICS_TRANSLATION / TRANSLATION en FLAC, o LRC bilingüe con marcas repetidas), la devuelve como
     * segundo elemento del par.
     */
    fun leerConTraduccion(i: InputStream): Pair<String, String?>? {
        val crudo = leerCrudo(i) ?: return null
        if (crudo.second != null) return crudo
        val (orig, trad) = Letras.separarLrcBilingue(crudo.first)
        return if (trad.isNotBlank()) orig to trad else crudo
    }

    private fun leerCrudo(i: InputStream): Pair<String, String?>? {
        val cab = leerN(i, 4) ?: return null
        return when {
            esId3(cab) -> {
                val h = cab + (leerN(i, 6) ?: return null)
                val tam = sync(h, 6)
                if (tam <= 0 || tam > TOPE_CABECERA) return null
                val cuerpo = leerN(i, tam) ?: return null
                val uslts = marcosId3(h, cuerpo)?.filter { it.id == "USLT" }?.mapNotNull { textoUslt(it.cuerpo) }.orEmpty()
                val primera = uslts.firstOrNull() ?: return null
                val segunda = uslts.drop(1).firstOrNull { it != primera }
                primera to segunda
            }
            String(cab, Charsets.ISO_8859_1) == "fLaC" -> {
                val bloques = bloquesFlac(i) ?: return null
                val vc = bloques.firstOrNull { it.tipo == 4 } ?: return null
                val c = comentarios(vc.datos) ?: return null
                val primera = (c.second.firstOrNull { it.first.equals("LYRICS", true) } ?: c.second.firstOrNull { it.first.equals("UNSYNCEDLYRICS", true) })
                    ?.second?.takeIf { it.isNotBlank() } ?: return null
                val segunda = c.second.firstOrNull {
                    it.first.equals("LYRICS_TRANSLATION", true) || it.first.equals("TRANSLATION", true)
                }?.second?.takeIf { it.isNotBlank() && it != primera }
                primera to segunda
            }
            else -> null
        }
    }

    // ---------- escribir (con cola: nunca mientras la canción suena) ----------

    private fun cola(ctx: Context) = ctx.getSharedPreferences("letra_local_pendiente", Context.MODE_PRIVATE)
    private val escribiendo = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Deja anotada la letra para escribirla en el archivo cuando no esté sonando (al reescribir la cabecera, un reproductor que
     * lo tenga abierto podría leer a medias). Queda guardada aunque se cierre la app.
     */
    fun encolar(ctx: Context, uri: String, letra: String) {
        if (letra.isBlank()) return
        cola(ctx).edit().putString(uri, letra).apply()
    }

    /** Escribe, en segundo plano, todo lo anotado salvo lo que suena ahora. Un intento por archivo: si no se pudo, queda solo en la caché. */
    fun escribirPendientes(ctx: Context, sonando: String?) {
        val p = cola(ctx)
        if (p.all.keys.none { it != sonando } || !escribiendo.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        Thread {
            try {
                for ((uri, v) in p.all) {
                    if (uri == sonando) continue
                    val letra = v as? String
                    p.edit().remove(uri).apply()
                    if (letra.isNullOrBlank() || leer(app, uri) != null) continue      // ya tiene letra: la del archivo no se pisa
                    val ok = escribir(app, uri, paraArchivo(letra))
                    android.util.Log.d("LETRA_LOCAL", "escrita=$ok ${uri.substringAfterLast("%2F")}")
                }
            } catch (_: Throwable) {
            } finally { escribiendo.set(false) }
        }.start()
    }

    // ---------- escribir ----------

    /**
     * Lo que va al archivo: tiempos por línea (LRC de siempre, que entienden los demás reproductores), sin las marcas de cada
     * palabra (<mm:ss.xx>), que otros mostrarían como texto. El karaoke por palabra de SOP sale de su caché.
     */
    internal fun paraArchivo(letra: String): String =
        letra.lines().joinToString("\n") { it.replace(Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>"""), "").replace(Regex(" {2,}"), " ").trimEnd() }.trim()

    /** Escribe [letra] dentro del archivo. true si quedó escrita y comprobada; false si no se pudo o no se sabe hacer sin riesgo. */
    fun escribir(ctx: Context, uri: String, letra: String, cache: File = ctx.cacheDir): Boolean {
        if (letra.isBlank()) return false
        val u = Uri.parse(uri)
        val cr = ctx.contentResolver
        return try {
            val tamArchivo = cr.openFileDescriptor(u, "r")?.use { it.statSize } ?: return false
            if (tamArchivo <= 0 || tamArchivo > TOPE_ARCHIVO) return false
            // La cabecera actual (etiquetas) y dónde empieza el audio
            val (vieja, nueva, finVieja) = cr.openInputStream(u)?.use { cabeceras(it, letra) } ?: return false
            if (nueva == null) return false
            val ok = if (nueva.size == vieja.size) enSuSitio(ctx, u, vieja, nueva) else completo(ctx, u, nueva, finVieja, tamArchivo, cache)
            ok && normalizar(leer(ctx, uri)) == normalizar(letra)
        } catch (_: Throwable) { false }
    }

    private fun normalizar(t: String?) = t?.replace("\r\n", "\n")?.trim()

    /**
     * (cabecera actual, cabecera nueva con la letra o null si no se sabe escribir, fin de la cabecera actual).
     * La nueva mide lo mismo que la vieja cuando cabe en el relleno (se escribe en su sitio).
     */
    internal fun cabeceras(i: InputStream, letra: String): Triple<ByteArray, ByteArray?, Long> {
        val cab = leerN(i, 4) ?: return Triple(ByteArray(0), null, 0)
        if (esId3(cab)) {
            val h = cab + (leerN(i, 6) ?: return Triple(ByteArray(0), null, 0))
            val ver = h[3].toInt()
            if (ver != 3 && ver != 4) return Triple(h, null, 0)                       // ID3v2.2 u otra: no se toca
            if ((h[5].toInt() and 0x80) != 0) return Triple(h, null, 0)            // desincronizada entera: no se toca
            if (ver == 4 && (h[5].toInt() and 0x10) != 0) return Triple(h, null, 0) // con pie (sin sitio para relleno): no se toca
            val tam = sync(h, 6)
            if (tam <= 0 || tam > TOPE_CABECERA) return Triple(h, null, 0)
            val cuerpo = leerN(i, tam) ?: return Triple(h, null, 0)
            val vieja = h + cuerpo
            if (String(leerN(i, 4) ?: ByteArray(0), Charsets.ISO_8859_1) == "fLaC") return Triple(vieja, null, 0)   // FLAC con ID3 delante: no
            val crudos = marcosCrudos(h, cuerpo) ?: return Triple(vieja, null, 0)
            val datos = ByteArrayOutputStream().apply { crudos.forEach { write(it) }; write(marcoUslt(letra, ver)) }.toByteArray()
            val cuerpoNuevo = if (datos.size <= tam) datos + ByteArray(tam - datos.size) else datos + ByteArray(RELLENO)
            return Triple(vieja, cabeceraId3(cuerpoNuevo, ver), vieja.size.toLong())
        }
        if (esMpeg3(cab)) {                                                             // MP3 sin etiquetas: se le pone una con solo la letra
            return Triple(ByteArray(0), cabeceraId3(marcoUslt(letra, 3) + ByteArray(RELLENO), 3), 0)
        }
        if (String(cab, Charsets.ISO_8859_1) == "fLaC") {
            val bloques = bloquesFlac(i) ?: return Triple(cab, null, 0)
            // Tal cual estaba (el último bloque con su marca de último): sirve para volver atrás si falla la escritura en su sitio
            val vieja = ByteArrayOutputStream().apply { write(cab); bloques.forEachIndexed { j, b -> write(b.cabecera(ultimo = j == bloques.size - 1)); write(b.datos) } }.toByteArray()
            val vcVieja = bloques.firstOrNull { it.tipo == 4 }
            val (vendor, lista) = vcVieja?.let { comentarios(it.datos) } ?: ("Sea of Problems" to emptyList())
            val vcNueva = Bloque(4, codificarComentarios(vendor, lista.filterNot { it.first.equals("LYRICS", true) || it.first.equals("UNSYNCEDLYRICS", true) } + ("LYRICS" to letra)))
            val nuevos = ArrayList<Bloque>()
            for (b in bloques) if (b.tipo == 4) nuevos.add(vcNueva) else nuevos.add(b)
            if (vcVieja == null) nuevos.add(if (nuevos.isNotEmpty() && nuevos[0].tipo == 0) 1 else 0, vcNueva)
            val crece = vcNueva.datos.size - (vcVieja?.datos?.size ?: -4)              // sin comentario previo también suma su cabecera
            val k = nuevos.indexOfFirst { it.tipo == 1 }
            val enSitio = k >= 0 && nuevos[k].datos.size >= crece
            val finales = if (enSitio) nuevos.mapIndexed { j, b -> if (j == k) Bloque(1, ByteArray(b.datos.size - crece)) else b }
                else nuevos.filter { it.tipo != 1 } + Bloque(1, ByteArray(RELLENO))
            val nueva = ByteArrayOutputStream().apply {
                write(cab)
                finales.forEachIndexed { j, b -> write(b.cabecera(ultimo = j == finales.size - 1)); write(b.datos) }
            }.toByteArray()
            return Triple(vieja, nueva, vieja.size.toLong())
        }
        return Triple(cab, null, 0)                                                     // M4A, OGG, MP3 sin ID3v2…: no se toca
    }

    /** Misma medida: se escribe solo la cabecera, sin mover el audio. Si falla a mitad, se vuelve a poner la vieja. */
    private fun enSuSitio(ctx: Context, u: Uri, vieja: ByteArray, nueva: ByteArray): Boolean {
        val cr = ctx.contentResolver
        fun poner(b: ByteArray) = cr.openFileDescriptor(u, "rw")!!.use { pfd ->
            java.io.FileOutputStream(pfd.fileDescriptor).channel.use { ch -> ch.position(0); val bb = java.nio.ByteBuffer.wrap(b); while (bb.hasRemaining()) ch.write(bb) }
        }
        return try { poner(nueva); true } catch (_: Throwable) { try { poner(vieja) } catch (_: Throwable) {}; false }
    }

    /** No cabe: archivo nuevo aparte (cabecera nueva + el mismo audio), comprobado, y copiado encima; si algo falla, se restaura la copia. */
    private fun completo(ctx: Context, u: Uri, nueva: ByteArray, finVieja: Long, tam: Long, cache: File): Boolean {
        if (cache.usableSpace < tam * 2 + 50L * 1024 * 1024) return false
        val cr = ctx.contentResolver
        val respaldo = File(cache, "letra_respaldo.tmp")
        val armado = File(cache, "letra_nueva.tmp")
        try {
            cr.openInputStream(u)!!.use { ent -> respaldo.outputStream().use { ent.copyTo(it) } }
            if (respaldo.length() != tam) return false
            armado.outputStream().use { o ->
                o.write(nueva)
                respaldo.inputStream().use { ent -> var s = finVieja; while (s > 0) { val k = ent.skip(s); if (k <= 0) return false; s -= k }; ent.copyTo(o) }
            }
            // Antes de tocar el original: el armado tiene que leerse bien y medir lo que debe
            if (armado.length() != tam - finVieja + nueva.size) return false
            val enArmado = armado.inputStream().use { leer(it) } ?: return false
            if (enArmado.isBlank()) return false
            try {
                cr.openOutputStream(u, "wt")!!.use { o -> armado.inputStream().use { it.copyTo(o) } }
                val final = cr.openFileDescriptor(u, "r")?.use { it.statSize } ?: -1L
                if (final != armado.length()) throw java.io.IOException("medida distinta")
            } catch (e: Throwable) {
                try { cr.openOutputStream(u, "wt")!!.use { o -> respaldo.inputStream().use { it.copyTo(o) } } } catch (_: Throwable) {}
                return false
            }
            return true
        } catch (_: Throwable) {
            return false
        } finally { respaldo.delete(); armado.delete() }
    }

    // ---------- ID3 ----------

    private fun esId3(b: ByteArray) = b.size >= 3 && b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte()

    private class MarcoId3(val id: String, val cuerpo: ByteArray)

    /** Cuadro MPEG capa III (no AAC/ADTS, que también empieza con 0xFFF…). */
    private fun esMpeg3(b: ByteArray) = b.size >= 2 && (b[0].toInt() and 255) == 0xFF && (b[1].toInt() and 0xE0) == 0xE0 && (b[1].toInt() and 0x06) == 0x02

    /** Marco USLT (UTF-16 con BOM, válido en v2.3 y v2.4); en v2.4 el tamaño del marco va sincronizado. */
    private fun marcoUslt(letra: String, ver: Int): ByteArray {
        val m = Etiquetas.marcoLetra(letra)
        val t = m.cuerpo.size
        val tam = if (ver == 4) byteArrayOf(((t shr 21) and 0x7F).toByte(), ((t shr 14) and 0x7F).toByte(), ((t shr 7) and 0x7F).toByte(), (t and 0x7F).toByte()) else be32(t)
        return m.id.toByteArray(Charsets.ISO_8859_1) + tam + byteArrayOf(0, 0) + m.cuerpo
    }

    /**
     * Los marcos de un ID3v2.3 o v2.4 tal como están (cabecera de 10 bytes, banderas y cuerpo), menos los USLT, para volver a
     * escribirlos sin cambiar nada. null si el recorrido no acaba limpio (tamaños mal escritos por otro programa): ahí no se toca
     * el archivo, para no perder etiquetas. La cabecera extendida, si la hay, se deja fuera (es opcional).
     */
    private fun marcosCrudos(h: ByteArray, b: ByteArray): List<ByteArray>? {
        val v4 = h[3].toInt() == 4
        var p = 0
        if ((h[5].toInt() and 0x40) != 0) { if (b.size < 4) return null; p += if (v4) sync(b, 0) else 4 + u32(b, 0) }
        val l = ArrayList<ByteArray>()
        while (p + 10 <= b.size) {
            if (b[p].toInt() == 0) break
            val id = String(b, p, 4, Charsets.ISO_8859_1)
            if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) return null
            val t = if (v4) sync(b, p + 4) else u32(b, p + 4)
            if (t < 0 || p + 10 + t > b.size) return null
            if (id != "USLT") l.add(b.copyOfRange(p, p + 10 + t))
            p += 10 + t
        }
        for (k in p until b.size) if (b[k].toInt() != 0) return null          // tras los marcos solo puede haber relleno
        return l
    }

    /** Marcos de un ID3v2.3 o v2.4 (los tamaños de v2.4 van sincronizados; se respetan la desincronización y el indicador de largo). */
    private fun marcosId3(h: ByteArray, b0: ByteArray): List<MarcoId3>? {
        val ver = h[3].toInt()
        if (ver != 3 && ver != 4) return null
        val b = if (ver == 3 && (h[5].toInt() and 0x80) != 0) sinDesincronizar(b0) else b0
        var p = 0
        if ((h[5].toInt() and 0x40) != 0 && b.size >= 4) p += if (ver == 4) sync(b, 0) else 4 + u32(b, 0)
        val l = ArrayList<MarcoId3>()
        while (p + 10 <= b.size) {
            if (b[p].toInt() == 0) break
            val id = String(b, p, 4, Charsets.ISO_8859_1)
            val t = if (ver == 4) sync(b, p + 4) else u32(b, p + 4)
            if (t < 0 || p + 10 + t > b.size) break
            val f2 = b[p + 9].toInt()
            var c = b.copyOfRange(p + 10, p + 10 + t)
            val cifrado = if (ver == 4) (f2 and 0x0C) != 0 else (f2 and 0xC0) != 0
            if (!cifrado) {
                if (ver == 4 && (f2 and 0x02) != 0) c = sinDesincronizar(c)
                if (ver == 4 && (f2 and 0x01) != 0 && c.size >= 4) c = c.copyOfRange(4, c.size)
                l.add(MarcoId3(id, c))
            }
            p += 10 + t
        }
        return l
    }

    /** Texto de un USLT en cualquiera de sus codificaciones (Latin-1, UTF-16 con BOM, UTF-16BE, UTF-8). */
    internal fun textoUslt(c: ByteArray): String? = try {
        if (c.size < 5) null else {
            val enc = c[0].toInt()
            var k = 4
            if (enc == 1 || enc == 2) { while (k + 1 < c.size && !(c[k].toInt() == 0 && c[k + 1].toInt() == 0)) k += 2; k += 2 }
            else { while (k < c.size && c[k].toInt() != 0) k++; k++ }
            if (k > c.size) null else {
                val cs = when (enc) { 0 -> Charsets.ISO_8859_1; 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 }
                String(c, k, c.size - k, cs).trimEnd('\u0000').replace("\r\n", "\n").takeIf { it.isNotBlank() }
            }
        }
    } catch (_: Exception) { null }

    private fun cabeceraId3(cuerpo: ByteArray, ver: Int): ByteArray {
        val t = cuerpo.size
        return "ID3".toByteArray() + byteArrayOf(ver.toByte(), 0, 0, ((t shr 21) and 0x7F).toByte(), ((t shr 14) and 0x7F).toByte(), ((t shr 7) and 0x7F).toByte(), (t and 0x7F).toByte()) + cuerpo
    }

    private fun sinDesincronizar(b: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(b.size)
        var k = 0
        while (k < b.size) { o.write(b[k].toInt()); if (b[k] == 0xFF.toByte() && k + 1 < b.size && b[k + 1].toInt() == 0) k++; k++ }
        return o.toByteArray()
    }

    // ---------- FLAC ----------

    internal class Bloque(val tipo: Int, val datos: ByteArray) {
        fun cabecera(ultimo: Boolean = false) = byteArrayOf(((if (ultimo) 0x80 else 0) or tipo).toByte(), (datos.size ushr 16).toByte(), (datos.size ushr 8).toByte(), datos.size.toByte())
    }

    /** Los bloques de metadatos tras «fLaC», hasta el último. */
    private fun bloquesFlac(i: InputStream): List<Bloque>? {
        val l = ArrayList<Bloque>()
        var total = 0L
        while (l.size < 256) {
            val h = leerN(i, 4) ?: return null
            val ultimo = (h[0].toInt() and 0x80) != 0
            val len = ((h[1].toInt() and 255) shl 16) or ((h[2].toInt() and 255) shl 8) or (h[3].toInt() and 255)
            total += len
            if (total > TOPE_CABECERA) return null
            l.add(Bloque(h[0].toInt() and 0x7F, leerN(i, len) ?: return null))
            if (ultimo) return l
        }
        return null
    }

    /** (vendor, [(clave, valor)]) en su orden. */
    private fun comentarios(b: ByteArray): Pair<String, List<Pair<String, String>>>? = try {
        fun le(o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8) or ((b[o + 2].toInt() and 255) shl 16) or ((b[o + 3].toInt() and 255) shl 24)
        val vl = le(0)
        val vendor = String(b, 4, vl, Charsets.UTF_8)
        var p = 4 + vl
        val n = le(p); p += 4
        val l = ArrayList<Pair<String, String>>()
        for (k in 0 until n) {
            val t = le(p); p += 4
            if (t < 0 || p + t > b.size) break
            val s = String(b, p, t, Charsets.UTF_8); p += t
            val e = s.indexOf('=')
            if (e > 0) l.add(s.substring(0, e) to s.substring(e + 1))
        }
        vendor to l
    } catch (_: Exception) { null }

    private fun codificarComentarios(vendor: String, l: List<Pair<String, String>>): ByteArray {
        val o = ByteArrayOutputStream()
        fun le32(v: Int) { o.write(v); o.write(v ushr 8); o.write(v ushr 16); o.write(v ushr 24) }
        val v = vendor.toByteArray(Charsets.UTF_8)
        le32(v.size); o.write(v); le32(l.size)
        for ((k, x) in l) { val t = "$k=$x".toByteArray(Charsets.UTF_8); le32(t.size); o.write(t) }
        return o.toByteArray()
    }

    // ---------- bytes ----------

    private fun leerN(i: InputStream, n: Int): ByteArray? {
        val b = ByteArray(n); var t = 0
        while (t < n) { val r = i.read(b, t, n - t); if (r < 0) return null; t += r }
        return b
    }
    private fun sync(b: ByteArray, o: Int) = ((b[o].toInt() and 0x7F) shl 21) or ((b[o + 1].toInt() and 0x7F) shl 14) or ((b[o + 2].toInt() and 0x7F) shl 7) or (b[o + 3].toInt() and 0x7F)
    private fun u32(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 24) or ((b[o + 1].toInt() and 255) shl 16) or ((b[o + 2].toInt() and 255) shl 8) or (b[o + 3].toInt() and 255)
    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
}
