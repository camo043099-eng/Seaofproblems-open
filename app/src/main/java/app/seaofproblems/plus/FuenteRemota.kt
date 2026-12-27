package app.seaofproblems.plus

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.seaofproblems.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.json.JSONArray
import android.widget.LinearLayout
import android.view.View
import java.util.concurrent.TimeUnit

/** Adaptador de datos. No ejecuta programas ni comparte las cookies de la cuenta. */
object FuenteRemota {
    private fun ipNoPermitida(ip: java.net.InetAddress): Boolean =
        ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress ||
            ip.isAnyLocalAddress || ip.isMulticastAddress ||
            (ip.address.size == 16 && (ip.address[0].toInt() and 254) == 252)

    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).also { ips ->
                if (ips.any(::ipNoPermitida)) throw java.net.UnknownHostException()
            }
        })
        // Segunda defensa contra DNS rebinding: valida la IP real del socket conectado.
        .addNetworkInterceptor { chain ->
            val remota = chain.connection()?.route()?.socketAddress?.address
            if (remota == null || ipNoPermitida(remota)) throw java.io.IOException("Dirección de red no permitida")
            chain.proceed(chain.request())
        }.build()

    private fun prefs(a: Activity) = a.getSharedPreferences("fuente_audio", 0)
    private fun url(s: String) = s.toHttpUrl().also {
        require(it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null)
    }
    private fun leer(u: HttpUrl): JSONObject = http.newCall(Request.Builder().url(u).build()).execute().use {
        require(it.isSuccessful)
        val fuente = requireNotNull(it.body).source()
        require(!fuente.request(524289))
        JSONObject(fuente.readUtf8())
    }
    private fun aviso(a: Activity, s: String) = Toast.makeText(a, s, Toast.LENGTH_LONG).show()


    private fun fuentes(a: Activity): List<Fuente> {
        val datos = runCatching { JSONArray(prefs(a).getString("fuentes", "[]") ?: "[]") }.getOrElse { JSONArray() }
        return (0 until datos.length()).mapNotNull { n ->
            val f = datos.optJSONObject(n) ?: return@mapNotNull null
            Fuente(f.optString("id"), f.optString("nombre"), f.optString("base"),
                f.optBoolean("activa"), f.optBoolean("buscar"), f.optBoolean("audio"), f.optInt("fallos"))
        }
    }

    private fun guardar(a: Activity, lista: List<Fuente>) {
        val datos = JSONArray()
        lista.forEach { f ->
            datos.put(JSONObject().put("id", f.id).put("nombre", f.nombre).put("base", f.base)
                .put("activa", f.activa).put("buscar", f.buscar).put("audio", f.reproducir).put("fallos", f.fallos))
        }
        prefs(a).edit().putString("fuentes", datos.toString()).apply()
    }

    private fun actual(a: Activity, id: String?) = fuentes(a).find { it.id == id && it.disponible }
    private fun resultado(a: Activity, id: String, exito: Boolean) {
        guardar(a, fuentes(a).map { if (it.id == id) it.resultado(exito) else it })
    }

    fun abrir(a: AppCompatActivity) {
        val lista = fuentes(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val dialogo = DialogoCasa(a).setTitle("Extensiones de audio").setView(col).setNegativeButton("Cerrar", null)
        fun accion(titulo: String, detalle: String, tarea: () -> Unit) {
            col.addView(UiCasa.accion(a, titulo, null, false, detalle) { dialogo.dismiss(); tarea() })
        }
        col.addView(UiCasa.texto(a, "Catálogo de música · Siempre activo"))
        if (lista.isNotEmpty()) {
            col.addView(UiCasa.texto(a, "Arrastra para ordenar. Toca una fuente para cambiar sus permisos."))
            val filas = lista.map { ItemLista(it.nombre, it.estado(), 0L, null, it.id, true) }
            val rv = ListaOrdenable.crear(a, filas, { vista, _ -> vista.visibility = View.GONE }, { orden ->
                val vivas = fuentes(a).associateBy { it.id }
                guardar(a, orden.mapNotNull { vivas[it.url] })
            }, alTocar = { fila ->
                dialogo.dismiss()
                fuentes(a).find { it.id == fila.url }?.let { editar(a, it) }
            })
            col.addView(rv, -1, (a.resources.displayMetrics.density * minOf(260, 82 * filas.size)).toInt())
            if (lista.any { it.disponible && it.buscar && it.reproducir })
                accion("Buscar canciones", "Consultar las fuentes autorizadas en orden") { consultar(a) }
        }
        if (lista.size < 12) accion("Añadir extensión", "Conectar un catálogo HTTPS por su manifiesto") { instalar(a) }
        dialogo.show()
    }

    private fun editar(a: AppCompatActivity, f: Fuente) {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        var cambio = f
        col.addView(UiCasa.texto(a, url(f.base).host + " · " + f.estado()))
        col.addView(UiCasa.interruptor(a, "Activa", "Apagar detiene las nuevas consultas.", f.activa) { cambio = cambio.copy(activa = it) })
        col.addView(UiCasa.interruptor(a, "Búsquedas", "Puede recibir el texto que escribas en esta sección.", f.buscar) { cambio = cambio.copy(buscar = it) })
        col.addView(UiCasa.interruptor(a, "Reproducción", "Puede recibir el identificador de la canción.", f.reproducir) { cambio = cambio.copy(reproducir = it) })
        if (f.cuarentena) col.addView(UiCasa.interruptor(a, "Retirar de cuarentena", "Volver a permitir consultas tras tres fallos.", false) {
            cambio = cambio.copy(fallos = if (it) 0 else f.fallos)
        })
        DialogoCasa(a).setTitle(f.nombre).setView(col).setPositiveButton("Aplicar") { _, _ ->
            guardar(a, fuentes(a).map { if (it.id != f.id) it else cambio.copy(fallos = if (f.cuarentena) cambio.fallos else it.fallos) })
            abrir(a)
        }.setNeutralButton("Quitar") { _, _ ->
            DialogoCasa(a).setTitle("¿Quitar ${f.nombre}?").setMessage("Las canciones de esta fuente dejarán de abrirse.")
                .setPositiveButton("Quitar") { _, _ -> guardar(a, fuentes(a).filterNot { it.id == f.id }); abrir(a) }
                .setNegativeButton("Cancelar", null).show()
        }.setNegativeButton("Volver") { _, _ -> abrir(a) }.show()
    }

    private fun instalar(a: AppCompatActivity) {
        val campo = EditText(a).apply { hint = "https://…/manifest.json"; setSingleLine() }
        DialogoCasa(a).setTitle("Añadir extensión").setView(campo)
            .setMessage("SOP consultará la dirección indicada. No introduzcas claves ni enlaces privados.")
            .setNegativeButton("Cancelar", null).setPositiveButton("Revisar") { _, _ ->
                val entrada = campo.text.toString().trim()
                a.lifecycleScope.launch {
                    try {
                        val raiz = url(entrada.removeSuffix("/").removeSuffix("/manifest.json").removeSuffix("/"))
                        if (raiz.host == "raw.githubusercontent.com") {
                            aviso(a, "Esta dirección contiene archivos del repositorio. Hace falta la URL del servicio de búsqueda y reproducción.")
                            return@launch
                        }
                        require(raiz.query == null && fuentes(a).none { it.base == raiz.toString() })
                        val manifiesto = withContext(Dispatchers.IO) { leer(raiz.newBuilder().addPathSegment("manifest.json").build()) }
                        val nombre = manifiesto.getString("name").replace(Regex("[\\p{Cc}\\p{Cf}]"), "").trim().take(48)
                        require(nombre.isNotEmpty())
                        DialogoCasa(a).setTitle(nombre).setMessage("${raiz.host}\n\nPodrá recibir búsquedas y solicitudes de reproducción. Sin acceso a tus archivos ni a tu cuenta de SOP.")
                            .setPositiveButton("Permitir y añadir") { _, _ ->
                                val anteriores = fuentes(a)
                                if (anteriores.size < 12 && anteriores.none { it.base == raiz.toString() })
                                    guardar(a, anteriores + Fuente(java.util.UUID.randomUUID().toString(), nombre, raiz.toString()))
                                abrir(a)
                            }.setNegativeButton("Cancelar", null).show()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { aviso(a, "No se pudo añadir. Comprueba el manifiesto y que la fuente no esté repetida.") }
                }
            }.show()
    }

    private fun consultar(a: AppCompatActivity) {
        val campo = EditText(a).apply { hint = "Artista o canción"; setSingleLine() }
        DialogoCasa(a).setTitle("Buscar en extensiones").setView(campo)
            .setPositiveButton("Buscar") { _, _ ->
                val texto = campo.text.toString().trim().take(160)
                if (texto.isBlank()) return@setPositiveButton
                a.lifecycleScope.launch {
                    val elegidas = fuentes(a).filter { it.disponible && it.buscar && it.reproducir }
                    val lista = elegidas.map { f ->
                        async(Dispatchers.IO) {
                            runCatching {
                                val pistas = leer(url(f.base).newBuilder().addPathSegment("search").addQueryParameter("q", texto).build()).getJSONArray("tracks")
                                (0 until minOf(24, pistas.length())).mapNotNull { i ->
                                    val pista = pistas.optJSONObject(i) ?: return@mapNotNull null
                                    val clave = pista.optString("id")
                                    val titulo = pista.optString("title").trim()
                                    if (clave.length !in 1..512 || clave in listOf(".", "..") || titulo.isEmpty() || pista.optBoolean("preview")) return@mapNotNull null
                                    ItemLista(titulo.take(160), pista.optString("artist").take(100), pista.optLong("duration").coerceAtLeast(0),
                                        null, "sop-audio://${f.id}/${Uri.encode(clave)}", true)
                                }
                            }
                        }
                    }.awaitAll().flatMapIndexed { i, respuesta ->
                        val id = elegidas[i].id
                        resultado(a, id, respuesta.isSuccess)
                        if (actual(a, id)?.buscar == true) respuesta.getOrNull().orEmpty() else emptyList()
                    }.distinctBy { it.url }
                    if (lista.isEmpty()) { aviso(a, "Sin canciones. Puedes revisar el estado de tus fuentes."); return@launch }
                    DialogoCasa(a).setTitle("Canciones").setItems(lista.map { it.titulo + " · " + it.canal.orEmpty() }.toTypedArray()) { _, i ->
                        ColaLabBus.publicarRemota(lista[i], lista)
                        a.startActivity(Intent(a, MainActivity::class.java).setAction("app.seaofproblems.plus.REPRODUCIR")
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    }.show()
                }
            }.setNegativeButton("Cerrar", null).show()
    }

    fun resolver(a: MainActivity, item: ItemLista, listo: (String?) -> Unit) {
        val uri = Uri.parse(item.url)
        val f = actual(a, uri.host)?.takeIf { it.reproducir } ?: return listo(null)
        a.lifecycleScope.launch {
            val flujo = withContext(Dispatchers.IO) {
                runCatching {
                    val raiz = url(f.base)
                    val clave = uri.pathSegments.single()
                    require(clave.isNotBlank() && clave !in listOf(".", ".."))
                    val respuesta = leer(raiz.newBuilder().addPathSegment("stream").addPathSegment(clave).build())
                    require(!respuesta.optBoolean("preview"))
                    val ref = Grabacion(item.titulo, item.canal.orEmpty(), item.duracionSeg)
                    if (respuesta.has("title") || respuesta.has("artist") || respuesta.has("duration")) {
                        require(ref.coincide(Grabacion(respuesta.optString("title", ref.titulo),
                            respuesta.optString("artist", ref.artista), respuesta.optLong("duration", ref.seg))))
                    }
                    val medio = url(respuesta.getString("url"))
                    require(medio.host == raiz.host && medio.port == raiz.port)
                    http.dns.lookup(medio.host)
                    medio.toString()
                }.getOrNull()
            }
            resultado(a, f.id, flujo != null)
            listo(flujo.takeIf { actual(a, f.id)?.reproducir == true })
        }
    }
}
