package app.seaofproblems.guardaprueba

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class Guardar : Activity() {
    private val prefs by lazy { getPreferences(MODE_PRIVATE) }
    private val normal = "{artist}/{album}/{tracknumber} {title}"
    private lateinit var modelo: EditText
    private lateinit var lista: EditText
    private lateinit var estado: TextView
    private lateinit var destino: LinearLayout
    private lateinit var calidad: Spinner
    private lateinit var reproductor: VideoView
    private var ocupado = false
    private var archivo: Uri? = null
    private val titulo by lazy { intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty().take(160).ifBlank { "Título" } }
    private val artista by lazy { intent.getStringExtra("artista").orEmpty().take(160).ifBlank { "Artista" } }

    private fun ruta(formato: String, valores: Map<String,String>): String {
        require("{title}" in formato && formato.length <= 180)
        val r = Regex("""\{([a-z]+)\}""").replace(formato) { m ->
            valores.getValue(m.groupValues[1]).map { if (it.isLetterOrDigit() || it in " -_()'") it else ' ' }
                .joinToString("").trim().take(55)
        }
        val partes = r.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        require(partes.size in 1..6 && partes.all { s -> s.length <= 90 && s.all { it.isLetterOrDigit() || it in " -_()'" } })
        return partes.joinToString("/")
    }

    private fun datos(album: String, lista: String) = mapOf("artist" to artista, "albumartist" to artista,
        "title" to titulo, "album" to album, "tracknumber" to "01", "playlist" to lista)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val margen = (18 * resources.displayMetrics.density).toInt()
        raiz.setPadding(margen,margen,margen,margen)
        raiz.setOnApplyWindowInsetsListener { v,i ->
            v.setPadding(margen,i.systemWindowInsetTop + margen,margen,i.systemWindowInsetBottom + margen)
            i
        }
        raiz.addView(ScrollView(this).apply { addView(panel) },LinearLayout.LayoutParams(-1,0,1f))
        setContentView(raiz)
        fun texto(s: String) = TextView(this).apply { textSize = 16f; text = s; panel.addView(this) }
        fun campo(s: String) = EditText(this).apply { hint = s; textSize = 15f; panel.addView(this) }
        fun boton(s: String, padre: LinearLayout = panel, tarea: () -> Unit) = Button(this).apply {
            text = s; isAllCaps = false; setOnClickListener { tarea() }; padre.addView(this)
        }
        texto(titulo).textSize = 23f
        texto(artista)
        texto("Añade enlaces HTTPS directos que tengas permiso para guardar, uno por línea. Las páginas de video no son archivos.")
        val urls = campo("https://…").apply { isSaveEnabled = false; maxLines = 5 }
        calidad = Spinner(this).apply {
            adapter = ArrayAdapter(this@Guardar, android.R.layout.simple_spinner_dropdown_item,
                listOf("Sin pérdida · ≈35 MB", "Alta · ≈8 MB", "Estándar · ≈4 MB"))
            setSelection(prefs.getInt("calidad",0))
            panel.addView(this)
        }
        boton("Consultar formatos") {
            if (ocupado) return@boton
            val enlaces = urls.text.lines().map { it.trim() }.filter { it.isNotBlank() }.distinct()
            if (enlaces.size !in 1..6) { estado.text = "Introduce entre uno y seis enlaces"; return@boton }
            val nivel = calidad.selectedItemPosition
            prefs.edit().putInt("calidad",nivel).apply()
            ocupado = true
            estado.text = "Comprobando formatos…"
            destino.removeAllViews()
            thread {
                val pool = Executors.newFixedThreadPool(enlaces.size)
                val tareas = enlaces.map { enlace -> pool.submit<Opcion?> { runCatching { Transferencia.sondear(enlace) }.getOrNull() } }
                pool.shutdown()
                val resultados = tareas.map { it.get() }
                val opciones = resultados.filterNotNull().distinctBy { it.url }.sortedBy {
                    when (nivel) { 0 -> if (it.tipo=="FLAC") 0L else 1L; 1 -> -it.bytes; else -> it.bytes }
                }
                runOnUiThread {
                    ocupado = false
                    estado.text = resultados.mapIndexed { i,o ->
                        o?.resumen ?: "Enlace ${i+1} · no se verificó formato, acceso o tamaño"
                    }.joinToString("\n")
                    opciones.forEach { o ->
                        val aviso = if (o.tipo == "FLAC") "" else " · sin pérdida no verificada"
                        boton("Guardar ${o.resumen}$aviso", destino) { guardar(o) }
                    }
                }
            }
        }
        estado = texto("")
        destino = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; panel.addView(this) }
        boton("Reproducir última descarga") {
            val u = archivo ?: prefs.getString("ultimo",null)?.let { Uri.parse(it) }
            if (u != null) { reproductor.visibility = android.view.View.VISIBLE; reproductor.setVideoURI(u); reproductor.start() } else estado.text = "Sin archivos guardados"
        }
        reproductor = VideoView(this).apply { visibility = android.view.View.GONE; panel.addView(this,-1,margen*10) }
        reproductor.setOnPreparedListener { reproductor.visibility = android.view.View.VISIBLE }
        texto("Carpetas y nombre").textSize = 20f
        lista = campo("Lista de reproducción")
        modelo = campo(normal).apply { setText(prefs.getString("ruta",normal)) }
        val muestra = texto("")
        fun actualizar() {
            muestra.text = runCatching {
                val form = modelo.text.toString()
                val nombre = lista.text.toString().ifBlank { "Lista" }
                "Con álbum · " + ruta(form,datos("Álbum",nombre)) + "\nSin álbum · " + ruta(form,datos("",nombre))
            }.getOrDefault("Revisa la plantilla e incluye {title}")
        }
        val observador = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = actualizar()
            override fun beforeTextChanged(s: CharSequence?,a: Int,b: Int,c: Int) {}
            override fun onTextChanged(s: CharSequence?,a: Int,b: Int,c: Int) {}
        }
        lista.addTextChangedListener(observador); modelo.addTextChangedListener(observador); actualizar()
        boton("Por álbum") { modelo.setText("{albumartist}/{album}/{tracknumber} {title}") }
        boton("Por lista") { modelo.setText("{playlist}/{artist} - {title}") }
        val pie = LinearLayout(this)
        raiz.addView(pie)
        boton("Guardar",pie) {
            val form = modelo.text.toString()
            if (runCatching { ruta(form,datos("Álbum","Lista")) }.isSuccess) {
                prefs.edit().putString("ruta",form).apply()
                Toast.makeText(this,"Plantilla guardada",Toast.LENGTH_SHORT).show()
            } else actualizar()
        }.layoutParams = LinearLayout.LayoutParams(0,-2,1f)
        boton("Restablecer",pie) { modelo.setText(normal); prefs.edit().remove("ruta").apply() }
            .layoutParams = LinearLayout.LayoutParams(0,-2,1f)
    }

    private fun guardar(o: Opcion) {
        if (ocupado) return
        val form = modelo.text.toString()
        val nombreLista = lista.text.toString()
        if (runCatching { ruta(form,datos("Álbum",nombreLista)) }.isFailure) { estado.text="Revisa la plantilla"; return }
        ocupado = true
        estado.text = "Preparando…"
        thread {
            val resultado = runCatching {
                val f = Transferencia.recibir(filesDir,o) { n,v ->
                    runOnUiThread { estado.text = "${100*n/o.bytes}% · $n de ${o.bytes} B\nFaltan ${o.bytes-n} B · $v kB/s" }
                }
                val (ext,mime) = Transferencia.formato(f,o)
                val meta = MediaMetadataRetriever()
                val valores = datos("",nombreLista).toMutableMap()
                try {
                    meta.setDataSource(f.absolutePath)
                    fun valor(k: Int) = meta.extractMetadata(k)?.trim()?.takeIf { it.isNotEmpty() }
                    valores["title"] = valor(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: titulo
                    valores["artist"] = valor(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: artista
                    valores["albumartist"] = valor(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: valores.getValue("artist")
                    valores["album"] = valor(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()
                    valores["tracknumber"] = valor(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')
                        ?.toIntOrNull()?.toString()?.padStart(2,'0').orEmpty()
                } finally { meta.release() }
                val nombre = ruta(form,valores)
                val dir = "Download/SOP/" + nombre.substringBeforeLast('/',"")
                val cv = ContentValues().apply {
                    put("_display_name",nombre.substringAfterLast('/') + "." + ext)
                    put("relative_path",dir);put("mime_type",mime);put("is_pending",1)
                }
                val cr = contentResolver
                val uri = checkNotNull(cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv))
                try {
                    checkNotNull(cr.openOutputStream(uri)).use { out -> f.inputStream().use { check(it.copyTo(out)==o.bytes) } }
                    check(cr.update(uri,ContentValues().apply { put("is_pending",0) },null,null)==1)
                } catch (e: Exception) { cr.delete(uri,null,null);throw e }
                f.delete()
                prefs.edit().putString("ultimo",uri.toString()).apply()
                uri to "Guardada en Descargas · SOP/$nombre.$ext\n${o.resumen}" +
                    if (ext=="flac") "" else " · sin pérdida no verificada"
            }
            runOnUiThread {
                ocupado = false
                resultado.onSuccess { archivo = it.first; estado.text = it.second }
                    .onFailure { estado.text = "No se completó la descarga. Comprueba el archivo, la red y el espacio. Pulsa de nuevo para reintentar." }
            }
        }
    }
}
