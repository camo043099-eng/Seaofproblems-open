package app.seaofproblems.plus

import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.media3.common.Player
import app.seaofproblems.*
import app.seaofproblems.plus.arquitectura.*

internal fun calidadEntrada(mime: String?, hz: Int, bitsSegundo: Int): String {
    val codec = when (mime) {
        "audio/mp4a-latm", "audio/aac" -> "AAC"
        "audio/mpeg" -> "MP3"
        "audio/flac" -> "FLAC"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        "audio/raw" -> "PCM"
        "audio/ac3" -> "AC-3"
        else -> null
    }
    return listOfNotNull(codec, hz.takeIf { it > 0 }?.let { AnalizadorFlacLab.formatearFrecuencia(it) },
        bitsSegundo.takeIf { it >= 1000 }?.let { "${it / 1000} kbps" })
        .joinToString(" · ").ifEmpty { "Calidad por comprobar" }
}

@androidx.media3.common.util.UnstableApi
object MandosPlus : ControlesPlus {
    override fun letra(act: MainActivity, motor: Player, portada: ImageView, reducir: Boolean,
                       datos: () -> EstadoLetraPlus?, traducir: () -> Unit, ajustar: (Double) -> Unit) {
        LetraInmersiva(act, motor, portada, reducir, datos, traducir, ajustar).abrir()
    }

    override fun completar(act: MainActivity, artistas: List<String>, red: Boolean, listo: (Map<String, List<ItemLista>>) -> Unit) =
        CatalogoPlus.cargar(act, artistas, red, listo)

    override fun dock(barra: LinearLayout, activo: Int, plegado: Boolean, reducir: Boolean, foto: android.graphics.drawable.Drawable?, elegir: (Int) -> Unit) =
        InicioPlus.dock(barra, activo, plegado, reducir, foto, elegir)

    override fun portada(act: MainActivity, tipo: String, lista: List<ItemLista>, cargar: (ImageView, ItemLista) -> Unit,
        elegir: (ItemLista) -> Unit, buscar: (String) -> Unit) = InicioPlus.portada(act, tipo, lista, cargar, elegir, buscar)

    override fun modo(motor: Player, id: String, solo: Boolean) {
        val objetivo = if (solo) ModoVistaDosEnUno.SOLO_MUSICA else ModoVistaDosEnUno.VIDEO
        val plan = ModoDosEnUnoControl.planificarCambio(id, objetivo, motor.currentPosition, true, false)
        ModoDosEnUnoControl.aplicarEnReproductor(motor, plan)
    }

    override fun resolver(act: MainActivity, item: ItemLista, listo: (String?) -> Unit) =
        FuenteRemota.resolver(act, item, listo)

    override fun descargar(act: MainActivity, item: ItemLista?) {
        val pedido = Intent("app.seaofproblems.plus.GUARDAR")
        val candidatos = act.packageManager.queryIntentActivities(pedido, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.exported && it.activityInfo.packageName != act.packageName }
        val enlace = item?.url?.let(android.net.Uri::parse)
        if (candidatos.size != 1 || enlace?.scheme != "https" || enlace.queryParameterNames.any { it != "v" }) {
            val aviso = when {
                candidatos.isEmpty() -> "Instala una extensión compatible para guardar canciones o videos."
                candidatos.size > 1 -> "Deja activa una sola extensión de descarga."
                else -> "Esta pista no admite descarga con la extensión instalada."
            }
            DialogoCasa(act).setTitle("Descargas").setMessage(aviso).setPositiveButton("Entendido", null).show()
            return
        }
        val destino = candidatos.single().activityInfo
        DialogoCasa(act).setTitle("Guardar en el teléfono")
            .setMessage("La extensión instalada recibirá el título, artista y enlace de esta pista. Continúa solo si confías en ella.")
            .setPositiveButton("Continuar") { _, _ ->
                runCatching {
                    act.startActivity(pedido.setClassName(destino.packageName, destino.name)
                        .putExtra(Intent.EXTRA_TITLE, item?.titulo).putExtra("artista", item?.canal)
                        .putExtra(Intent.EXTRA_TEXT, enlace.toString()))
                }.onFailure { Toast.makeText(act, "No se pudo abrir la extensión.", Toast.LENGTH_LONG).show() }
            }.setNegativeButton("Cancelar", null).show()
    }

    override fun ecualizador(act: MainActivity, prefs: SharedPreferences, avanzado: () -> Unit) = with(act) {
        val eq = Ecualizador
        fun px(n: Int) = (resources.displayMetrics.density * n).toInt()
        fun etiqueta(s: String) = TextView(act).apply {
            text = s
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.mar_texto))
            setTypeface(null, Typeface.BOLD)
        }
        val raiz = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val acento = getColor(R.color.mar_acento)
        val activar = androidx.appcompat.widget.SwitchCompat(act).apply {
            text = "Ecualizador   ·   " + eq.nombreRuta()
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.mar_texto))
            minHeight = px(48)
            isChecked = eq.encendido
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(acento, getColor(R.color.mar_texto_suave))
            )
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf((acento and 0x00FFFFFF) or 0x66000000, getColor(R.color.mar_borde))
            )
            setOnCheckedChangeListener { _, valor -> eq.encender(valor, prefs) }
        }
        raiz.addView(activar)
        val curva = CurvaEqVista(act, getColor(R.color.mar_acento), getColor(R.color.mar_texto_suave))
        curva.background = act.vidrioSop(20)
        curva.setPadding(px(8), px(8), px(8), px(8))
        raiz.addView(curva, LinearLayout.LayoutParams(-1, px(154)).apply { topMargin = px(10) })
        val margen = etiqueta("")
        raiz.addView(margen, -1, px(48))
        val previoManual = SeekBar(act).apply {
            contentDescription = "Preamplificador en decibelios"
            max = 72
        }
        raiz.addView(previoManual, -1, px(48))
        fun respuesta(): FloatArray = EqAvanzado.calcularCurvaRespuesta(
            doubleArrayOf(), floatArrayOf(), 0.0, eq.grave, eq.tfG, eq.agudo, eq.tfA, EqAvanzado.bassBoost,
            filtrosExtra = eq.filtrosActuales().take(Ecualizador.MAX_FILTROS).map {
                Triple(it.codigo, doubleArrayOf(it.f, it.q), it.g)
            })
        fun actualizar() {
            val forma = respuesta()
            val db = eq.preamp.toFloat()
            previoManual.progress = ((db + 24f) * 2f).toInt().coerceIn(0, 72)
            curva.actualizar(FloatArray(forma.size) { if (eq.encendido) forma[it] + db else 0f })
            margen.text = if (eq.encendido) "Previo %.1f dB · Ajustar margen".format(db) else "Sin ecualización"
        }
        previoManual.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
            override fun onProgressChanged(bar: SeekBar, p: Int, usuario: Boolean) {
                if (!usuario) return
                activar.isChecked = true
                eq.cambiar(prefs) { eq.preamp = p / 2.0 - 24.0 }
                actualizar()
            }
        })
        activar.setOnCheckedChangeListener { _, valor -> eq.encender(valor, prefs); actualizar() }
        val posicion = etiqueta("")
        fun rotularBalance() {
            val lado = if (eq.balance < 0) "Izquierda" else if (eq.balance > 0) "Derecha" else "Centro"
            posicion.text = "Balance · $lado · ${kotlin.math.abs(eq.balance * 100).toInt()} %"
        }
        rotularBalance()
        raiz.addView(posicion)
        raiz.addView(SeekBar(act).apply {
            max = 200
            progress = (100 + eq.balance * 100).toInt()
            contentDescription = "Balance izquierdo y derecho"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) { activar.isChecked = true }
                override fun onStopTrackingTouch(bar: SeekBar) { eq.guardar(prefs) }
                override fun onProgressChanged(bar: SeekBar, v: Int, usuario: Boolean) {
                    if (usuario) { eq.cambiar(prefs) { eq.balance = (v-100)/100.0 }; rotularBalance() }
                }
            })
        }, -1, px(44))
        val tono = etiqueta("")
        fun rotularTono() {
            tono.text = "Graves %+.1f dB · Agudos %+.1f dB".format(eq.grave, eq.agudo)
        }
        rotularTono()
        raiz.addView(tono)
        raiz.addView(object : View(act) {
            private val lapiz = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            init {
                background = act.vidrioSop(16)
                contentDescription = "Mapa de tono. Horizontal para graves y vertical para agudos"
                setOnTouchListener { vista, evento ->
                    when (evento.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                            vista.parent.requestDisallowInterceptTouchEvent(true)
                            activar.isChecked = true
                            val x = (evento.x / width.coerceAtLeast(1)).coerceIn(0f,1f)
                            val y = (evento.y / height.coerceAtLeast(1)).coerceIn(0f,1f)
                            eq.cambiar(prefs) { eq.grave = x * 24.0 - 12; eq.agudo = 12 - y * 24.0 }
                            rotularTono()
                            actualizar()
                            invalidate()
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            vista.parent.requestDisallowInterceptTouchEvent(false)
                            eq.guardar(prefs)
                        }
                    }
                    true
                }
            }
            override fun onDraw(c: android.graphics.Canvas) {
                lapiz.color = acento
                lapiz.alpha = 70
                lapiz.strokeWidth = px(1).toFloat()
                c.drawLine(0f,height/2f,width.toFloat(),height/2f,lapiz)
                c.drawLine(width/2f,0f,width/2f,height.toFloat(),lapiz)
                lapiz.alpha = 255
                c.drawCircle(((eq.grave+12)*width/24).toFloat(), ((12-eq.agudo)*height/24).toFloat(),px(7).toFloat(),lapiz)
            }
        }, -1, px(94))
        margen.setOnClickListener {
            val previo = -((respuesta().maxOrNull() ?: 0f).coerceAtLeast(0f) + 1f).coerceAtMost(24f)
            eq.cambiar(prefs) { eq.preamp = previo.toDouble() }
            activar.isChecked = true
            actualizar()
        }
        activar.setOnCheckedChangeListener { _, valor -> eq.encender(valor, prefs); actualizar() }
        raiz.addView(UiCasa.interruptor(act, "Perfil por salida", "Auriculares, altavoz y dispositivos externos", eq.porSalida) {
            eq.ponerPorSalida(it, prefs)
        })
        val modos = LinearLayout(act)
        modos.background = GradientDrawable().apply {
            cornerRadius = px(24).toFloat()
            setColor(getColor(R.color.mar_elevada))
        }
        modos.setPadding(px(4), px(4), px(4), px(4))
        raiz.addView(modos, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12); topMargin = px(10) })
        val perfiles = LinearLayout(act)
        raiz.addView(HorizontalScrollView(act).apply { addView(perfiles); isHorizontalScrollBarEnabled = false })
        val bandas = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        raiz.addView(bandas)
        fun pintar() {
            modos.removeAllViews()
            listOf("Dinámico", "Manual", "PEQ").forEachIndexed { index, titulo ->
                val seleccionado = when (index) {
                    0 -> eq.modo != "param" && EqAvanzado.realceAutoBitrate
                    1 -> eq.modo != "param" && !EqAvanzado.realceAutoBitrate
                    else -> eq.modo == "param"
                }
                modos.addView(etiqueta(titulo).apply {
                    if (seleccionado) {
                        setTextColor(getColor(R.color.mar_acento))
                        background = GradientDrawable().apply {
                            cornerRadius = px(18).toFloat()
                            setColor(getColor(R.color.pastel_lila))
                        }
                    }
                    setOnClickListener {
                        EqAvanzado.realceAutoBitrate = index == 0
                        eq.cambiar(prefs) {
                            if (index == 2 && eq.filtros.isEmpty()) eq.filtros = eq.filtrosDelGrafico().toMutableList()
                            eq.modo = if (index == 2) "param" else "grafico"
                        }
                        eq.guardarAvanzado(prefs)
                        activar.isChecked = true
                        pintar()
                    }
                }, LinearLayout.LayoutParams(0, px(48), 1f))
            }
            actualizar()
            bandas.removeAllViews()
            perfiles.removeAllViews()
            eq.PRESETS.keys.forEach { nombre ->
                perfiles.addView(etiqueta(nombre).apply {
                    setPadding(px(14), px(10), px(14), px(10))
                    background = GradientDrawable().apply {
                        cornerRadius = px(22).toFloat()
                        setColor(getColor(if (eq.preset == nombre) R.color.pastel_menta else R.color.mar_superficie))
                        setStroke(px(1), getColor(R.color.mar_borde))
                    }
                    setOnClickListener { EqAvanzado.realceAutoBitrate = false; eq.guardarAvanzado(prefs); eq.usarPreset(nombre, prefs); activar.isChecked = true; pintar() }
                }, LinearLayout.LayoutParams(-2, px(48)).apply { marginEnd = px(6) })
            }
            if (eq.modo == "param") {
                if (eq.filtros.size < Ecualizador.MAX_FILTROS) {
                    bandas.addView(UiCasa.accion(act, "Añadir filtro", "${eq.filtros.size}/${Ecualizador.MAX_FILTROS}", false, "Agrega una banda paramétrica ajustable") {
                        eq.cambiar(prefs) { eq.filtros.add(FiltroEq(1000.0, 0.0, 1.0, 0)) }
                        activar.isChecked = true
                        pintar()
                    })
                }
                eq.filtros.take(Ecualizador.MAX_FILTROS).forEachIndexed { i, filtro ->
                    val tipos = listOf("Pico", "Estante grave", "Estante agudo", "Pasa bajos", "Pasa altos", "Rechazo")
                    val nombreTipo = tipos.getOrElse(filtro.t) { "Pico" }
                    val datos = if (filtro.t >= 3) "Q %.2f".format(filtro.q) else "%.1f dB · Q %.2f".format(filtro.g, filtro.q)
                    bandas.addView(UiCasa.accion(act, "%.0f Hz · %s".format(filtro.f, nombreTipo), datos) {
                        val editor = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                        var tipoElegido = filtro.t.coerceIn(0, 5)
                        val grupos = List(2) { LinearLayout(act).also { editor.addView(it) } }
                        var campoGanancia: EditText? = null
                        fun pintarTipos() {
                            grupos.forEach { it.removeAllViews() }
                            campoGanancia?.isEnabled = tipoElegido < 3
                            tipos.forEachIndexed { tIdx, tNombre ->
                                val filaTipos = grupos[tIdx / 3]
                                filaTipos.addView(etiqueta(tNombre).apply {
                                    textSize = 13f
                                    setTextColor(getColor(if (tipoElegido == tIdx) R.color.mar_acento else R.color.mar_texto_suave))
                                    background = GradientDrawable().apply {
                                        cornerRadius = px(16).toFloat()
                                        setColor(getColor(if (tipoElegido == tIdx) R.color.pastel_menta else R.color.mar_superficie))
                                        setStroke(px(1), getColor(R.color.mar_borde))
                                    }
                                    setOnClickListener { tipoElegido = tIdx; pintarTipos() }
                                }, LinearLayout.LayoutParams(0, px(44), 1f).apply { if (tIdx > 0) marginStart = px(6) })
                            }
                        }
                        pintarTipos()
                        fun campo(titulo: String, valor: Double): EditText {
                            editor.addView(etiqueta(titulo))
                            return EditText(act).apply {
                                setSingleLine()
                                setText(valor.toString())
                                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                                editor.addView(this)
                            }
                        }
                        val hz = campo("Frecuencia · 20–20000 Hz", filtro.f)
                        val gain = campo("Ganancia · −12 a 12 dB", filtro.g)
                        campoGanancia = gain
                        gain.isEnabled = tipoElegido < 3
                        val q = campo("Q · 0,1 a 18", filtro.q)
                        fun EditText.valor() = text.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
                        val hoja = DialogoCasa(act).setTitle("Filtro ${i + 1}").setView(editor)
                        hoja.setPositiveButtonSinCerrar("Aplicar") {
                            val a = hz.valor(); val b = if (tipoElegido >= 3) 0.0 else gain.valor(); val c = q.valor()
                            if (a == null || a !in 20.0..20000.0 || b == null || b !in -12.0..12.0 || c == null || c !in 0.1..18.0 || eq.filtros.getOrNull(i) != filtro) {
                                Toast.makeText(act, "Revisa los límites del filtro.", Toast.LENGTH_SHORT).show()
                            } else {
                                eq.cambiar(prefs) { eq.filtros[i] = filtro.copy(f = a, g = b, q = c, t = tipoElegido) }
                                activar.isChecked = true
                                hoja.dismiss()
                                pintar()
                            }
                        }.setNeutralButton("Eliminar") { _, _ ->
                            if (i in eq.filtros.indices) {
                                eq.cambiar(prefs) { eq.filtros.removeAt(i) }
                                pintar()
                            }
                        }.setNegativeButton("Cancelar", null).show()
                    })
                }
                return
            }
            if (EqAvanzado.realceAutoBitrate) bandas.addView(UiCasa.texto(act, "El realce se adapta a la tasa de bits disponible. La curva estima los filtros a 48 kHz."))
            val selector = LinearLayout(act)
            for (n in listOf(10, 31)) {
                selector.addView(etiqueta("$n bandas").apply {
                    isSelected = eq.nb == n
                    if (isSelected) setTextColor(acento)
                    setOnClickListener {
                        if (eq.nb != n) { eq.usarNb(n, prefs); pintar() }
                    }
                }, LinearLayout.LayoutParams(0, px(48), 1f))
            }
            bandas.addView(selector)
            val valores = eq.gananciasActuales()
            eq.etiquetasBandas().forEachIndexed { i, hz ->
                val fila = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
                val db = etiqueta("%.1f dB".format(valores[i])).apply { textSize = 13f }
                fila.addView(etiqueta(hz), px(56), -2)
                fila.addView(SeekBar(act).apply {
                    contentDescription = "Frecuencia $hz"
                    max = 48
                    progress = (valores[i] * 2).toInt() + 24
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onStartTrackingTouch(b: SeekBar) { activar.isChecked = true }
                        override fun onStopTrackingTouch(b: SeekBar) {}
                        override fun onProgressChanged(b: SeekBar, v: Int, usuario: Boolean) {
                            if (!usuario) return
                            eq.ponerBanda(i, (v - 24) / 2f, prefs)
                            actualizar()
                            db.text = "%.1f dB".format((v - 24) / 2f)
                            for (k in 0 until perfiles.childCount)
                                (perfiles.getChildAt(k).background as GradientDrawable).setColor(getColor(R.color.mar_superficie))
                        }
                    })
                }, LinearLayout.LayoutParams(0, px(48), 1f))
                fila.addView(db, px(60), -2)
                bandas.addView(fila)
            }
        }
        pintar()
        DialogoCasa(act).setView(raiz).accionesFijas(curva)
            .setPositiveButton("Guardar") { _, _ -> eq.guardar(prefs); eq.guardarAvanzado(prefs) }
            .setNegativeButton("Restablecer") { _, _ ->
                eq.cambiar(prefs) {
                    eq.preamp = 0.0
                    eq.balance = 0.0
                    eq.grave = 0.0
                    eq.agudo = 0.0
                    eq.filtros.clear()
                    eq.g31.fill(0f)
                    EqAvanzado.realceAutoBitrate = false
                    EqAvanzado.bassBoost = 0.0
                }
                eq.usarPreset("Plano", prefs)
                eq.guardarAvanzado(prefs)
                actualizar()
                Toast.makeText(act, "Ecualizador restablecido", Toast.LENGTH_SHORT).show()
            }.setNeutralButton("Avanzado") { _, _ -> avanzado() }.show()
        Unit
    }
}
