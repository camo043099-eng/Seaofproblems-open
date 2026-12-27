package app.seaofproblems.guardaprueba

import android.app.Activity
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

class Ensayo : Activity() {
    private val base = "{artist}/{album}/{tracknumber} {title}"
    private val prefs by lazy { getPreferences(MODE_PRIVATE) }
    private lateinit var estado: TextView
    private lateinit var plantilla: EditText
    private lateinit var album: CheckBox
    private lateinit var video: VideoView
    private var ocupado = false
    private var ultimo: Uri? = null

    private fun ruta(con: Boolean): String {
        val valores = mapOf("artist" to "Laboratorio", "albumartist" to "Laboratorio",
            "title" to "Pulso", "album" to if (con) "Señales" else "",
            "tracknumber" to "01", "playlist" to "Ensayo")
        val texto = plantilla.text.toString()
        require(texto.length in 1..180 && "{title}" in texto)
        val partes = valores.entries.fold(texto) { acc, (clave, valor) ->
            acc.replace("{$clave}", valor)
        }.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        require(partes.size in 1..6 && partes.all { segmento ->
            segmento.length <= 70 && segmento.all { it.isLetterOrDigit() || it in " _()-" }
        })
        return partes.joinToString("/")
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(46, 110, 46, 110)
        }
        setContentView(ScrollView(this).apply { addView(panel) })
        fun texto(s: String) = TextView(this).apply { textSize = 16f; text = s; panel.addView(this) }
        fun boton(s: String, accion: () -> Unit) {
            panel.addView(Button(this).apply { text = s; isAllCaps = false; setOnClickListener { accion() } })
        }
        texto("Guardado de prueba").textSize = 25f
        texto("Solo muestra local · Pulso, 12 s. No procesa enlaces externos ni descarga el video abierto en SOP.")
        plantilla = EditText(this).apply { setText(prefs.getString("ruta", base)); panel.addView(this) }
        val muestra = texto("")
        fun actualizar() {
            muestra.text = runCatching { "Con álbum · " + ruta(true) + "\nSin álbum · " + ruta(false) }
                .getOrDefault("Revisa la ruta e incluye {title}")
        }
        plantilla.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = actualizar()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        actualizar()
        boton("Guardar plantilla") {
            runCatching { ruta(true); ruta(false); prefs.edit().putString("ruta", plantilla.text.toString()).apply() }
                .onSuccess { estado.text = "Plantilla guardada" }.onFailure { estado.text = "Ruta inválida" }
        }
        boton("Restablecer") { plantilla.setText(base); prefs.edit().remove("ruta").apply() }
        album = CheckBox(this).apply { text = "Con álbum"; isChecked = true; panel.addView(this) }
        boton("FLAC · 16 bits · 44,1 kHz") { iniciar("flac", "audio/flac") }
        boton("M4A · AAC comprimido") { iniciar("m4a", "audio/mp4") }
        boton("Video MP4 · 360p") { iniciar("mp4", "video/mp4") }
        estado = texto("Elige un formato")
        boton("Reproducir archivo guardado") {
            ultimo?.let { video.setVideoURI(it); video.start() }
        }
        video = VideoView(this)
        panel.addView(video, -1, 420)
        video.setOnCompletionListener { estado.append("\nReproducción local completa") }
    }

    private fun iniciar(ext: String, tipo: String) {
        if (ocupado) return
        val con = album.isChecked
        val nombre = runCatching { ruta(con) }.getOrNull() ?: return
        ocupado = true
        estado.text = "Conectando…"
        thread {
            val resultado = runCatching {
                val archivo = recibir((if (con) "1." else "0.") + ext)
                val dir = "Download/SOP/" + nombre.substringBeforeLast('/', "")
                val valores = ContentValues().apply {
                    put("_display_name", nombre.substringAfterLast('/') + "." + ext)
                    put("relative_path", dir)
                    put("mime_type", tipo)
                    put("is_pending", 1)
                }
                val cr = contentResolver
                val uri = checkNotNull(cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores))
                try {
                    checkNotNull(cr.openOutputStream(uri)).use { out -> archivo.inputStream().use { it.copyTo(out) } }
                    check(cr.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null) == 1)
                } catch (e: Exception) {
                    cr.delete(uri, null, null)
                    throw e
                }
                archivo.delete()
                uri
            }
            runOnUiThread {
                ocupado = false
                ultimo = resultado.getOrNull()
                estado.append(if (ultimo != null) "\nGuardado · Download/SOP/$nombre.$ext" else "\nNo se pudo guardar. Comprueba la muestra local y vuelve a intentar.")
            }
        }
    }

    private fun recibir(nombre: String): File {
        val f = File(filesDir, "$nombre.part")
        val inicio = f.length()
        val c = URL("http://127.0.0.1:18761/$nombre").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 6000
            c.readTimeout = 15000
            if (inicio > 0) c.setRequestProperty("Range", "bytes=$inicio-")
            val codigo = c.responseCode
            if (codigo == 416) f.delete()
            require(codigo == 200 || (codigo == 206 && inicio > 0))
            val continuar = codigo == 206
            val desde = if (continuar) inicio else 0L
            val total = desde + c.contentLengthLong
            require(c.contentLengthLong > 0 && total in 42L..32_000_000L)
            if (continuar) require(c.getHeaderField("Content-Range") == "bytes $inicio-${total-1}/$total")
            val esperado = c.getHeaderField("X-SHA256")
            val t = android.os.SystemClock.elapsedRealtime()
            var n = desde
            var ultimoAviso = -500L
            c.inputStream.use { entrada ->
                java.io.FileOutputStream(f, continuar).use { salida ->
                    val bloque = ByteArray(16384)
                    while (true) {
                        val k = entrada.read(bloque)
                        if (k < 0) break
                        n += k
                        require(n <= total)
                        salida.write(bloque, 0, k)
                        val ms = (android.os.SystemClock.elapsedRealtime() - t).coerceAtLeast(1)
                        if (ms - ultimoAviso >= 250 || n == total) {
                            ultimoAviso = ms
                            val msg = "${n*100/total}% · $n/$total B · faltan ${total-n} B · ${(n-desde)/ms} kB/s"
                            runOnUiThread { estado.text = msg }
                        }
                    }
                }
            }
            check(n == total)
            val hash = MessageDigest.getInstance("SHA-256")
            val cab = ByteArray(12)
            f.inputStream().use {
                check(it.read(cab) == cab.size)
                hash.update(cab)
                val buf = ByteArray(16384)
                while (true) {
                    val k = it.read(buf)
                    if (k < 0) break
                    hash.update(buf, 0, k)
                }
            }
            val firma = if (nombre.endsWith(".flac")) String(cab, 0, 4) == "fLaC" else String(cab, 4, 4) == "ftyp"
            if (!firma || hash.digest().joinToString("") { "%02x".format(it) } != esperado) {
                f.delete()
                error("Contenido incorrecto")
            }
            return f
        } finally { c.disconnect() }
    }
}
