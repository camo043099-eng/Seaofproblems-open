package app.seaofproblems

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

internal data class FormatoSabr(val itag:Int,val modificado:Long,val etiquetas:String="") {
    fun codificar()=mensajeSabr {
        n(1,itag.toLong())
        if(modificado>0) n(2,modificado)
        if(etiquetas.isNotBlank()) b(3,etiquetas.toByteArray())
    }
}

internal data class ParteSabr(val itag:Int,val inicio:Boolean,val serie:Long,val desde:Long,val duracion:Long)
internal fun interface ConsumidorSabr {
    // El archivo solo vive durante la llamada. Bloquear para aplicar presión de retorno.
    fun aceptar(parte:ParteSabr,archivo:File)
}

/** Estado exclusivo de un vídeo bajo demanda. Un solo hilo productor por generación. */
internal class SesionSabr(
    private val video:String,
    private val formatos:List<FormatoSabr>,
    private val config:ByteArray,
    private var prueba:ByteArray,
    private val carpeta:File,
    private val clienteId:Long=1L,
    private val clienteVer:String=PoTokenPropio.WEB_CLIENT_VERSION,
    private val visionOs:Boolean=false,
    private val traza:TrazaSesion?=null,
    private val alPendienteAtestacion:(()->ByteArray?)?=null,
    private val uhd:Boolean=false,
    private val redirigir: ((String) -> Unit)? = null,
    private val salida:ConsumidorSabr
) {
    private class Pista(val formato:FormatoSabr) {
        var lista=false
        var primera=-1L
        var ultima=-1L
        var inicio=0L
        var fin=0L
    }
    private val pistas=formatos.associate { it.itag to Pista(it) }
    private val contextos=mutableMapOf<Long,ByteArray>()
    private val enviar=mutableSetOf<Long>()
    private var continuidad:ByteArray?=null
    private var vacias=0
    private var aplazadas=0
    private var trazo20=false
    private var trazo21=false
    private var trazoMedia=false
    private var atestacionPendiente=false
    private var reemisiones=0
    private val maxReemisiones=3
    private val maxParte = (if (uhd) 40L else 16L)*1024*1024
    private val maxMedios = (if (uhd) 72L else 24L)*1024*1024
    private val lector=LectorUmp(maxMedios + 8L*1024*1024)
    var espera=0L
        private set
    init {
        require(formatos.size in 1..2 && pistas.size==formatos.size && formatos.all { it.itag>0 })
        require(config.isNotEmpty() && prueba.isNotEmpty())
    }

    fun hasta()=pistas.values.minOf { it.fin }
    fun peticion(posicion:Long):ByteArray {
        require(posicion>=0)
        return mensajeSabr {
            b(1,mensajeSabr {
                n(28,posicion)
                n(40,if(formatos.size==1) 1L else 0L)
                if (visionOs) {
                    n(21, 1L)
                    n(34, 5_000_000L)
                    n(43, 360L)
                    n(48, 640L)
                    n(49, 360L)
                }
            })
            for(p in pistas.values) {
                val id=p.formato.codificar()
                if(p.lista) b(2,id)
                if(p.ultima>=0) b(3,mensajeSabr {
                    b(1,id);n(2,p.inicio);n(3,p.fin-p.inicio);n(4,p.primera);n(5,p.ultima)
                })
            }
            n(4,posicion)
            b(5,config)
            formatos.forEachIndexed { i,f -> b(16+i,f.codificar()) }
            b(19,mensajeSabr {
                b(1,mensajeSabr {
                    if (visionOs) {
                        b(12, "Apple".toByteArray())
                        b(13, "RealityDevice14,1".toByteArray())
                        n(16, 101L)
                        b(17, "1.02".toByteArray())
                        b(18, "visionOS".toByteArray())
                        b(19, "25.6.0.23O471".toByteArray())
                    } else {
                        n(16,clienteId);b(17,clienteVer.toByteArray())
                    }
                })
                b(2,prueba)
                continuidad?.let { b(3,it) }
                for((tipo,valor) in contextos) {
                    if(tipo in enviar) b(5,mensajeSabr { n(1,tipo);b(2,valor) })
                    else n(6,tipo)
                }
            })
        }
    }

    private fun politica(tipo:Long,c:CamposSabr) {
        when(tipo) {
            35L -> {
                comprobarSabr(c.n(4) in 0L..30000L,"espera")
                espera=c.n(4)
                c.b(7)?.let { continuidad=it }
            }
            57L -> {
                val clave=c.n(1)
                val valor=c.b(3) ?: throw ProtocoloInvalido("contexto")
                comprobarSabr(clave>0 && valor.size<=8192 && (clave in contextos || contextos.size<16),"contexto")
                if(c.n(5)!=2L || clave !in contextos) contextos[clave]=valor
                if(c.n(4)==1L) enviar.add(clave)
            }
            58L -> {
                val st=c.n(1)
                traza?.paso("ump58_"+st)
                if(st==2L) atestacionPendiente=true
                comprobarSabr(st in 1L..2L,"autorizacion_"+st)
            }
            59L -> {
                enviar.addAll(c.lista(1))
                enviar.removeAll(c.lista(2).toSet())
                for(k in c.lista(3)) { enviar.remove(k);contextos.remove(k) }
                comprobarSabr(enviar.size<=64,"politica")
            }
        }
    }
    private inner class Pendiente(val parte:ParteSabr,val longitud:Long) {
        val archivo=File.createTempFile("sabr-", ".tmp",carpeta)
        var escritos=0L
        val out:OutputStream=try { archivo.outputStream().buffered() }
            catch(e:Exception) { archivo.delete();throw e }
        fun limpiar() { try { out.close() } finally { archivo.delete() } }
    }
    private fun iniciar(c:CamposSabr):Pendiente {
        val id=c.b(13)?.let { CamposSabr(it) }
        val itag=(id?.n(1) ?: c.n(3)).toInt()
        val p=pistas[itag] ?: throw ProtocoloInvalido("pista")
        comprobarSabr(c.b(2)?.decodeToString()?.let { it==video }!=false,"video")
        comprobarSabr(c.n(7)==0L && c.n(17)==0L,"fragmento_parcial")
        val inicio=c.n(8)!=0L
        val duracion=c.n(12)
        val desde=c.n(11)
        val serie=c.n(9)
        comprobarSabr(c.n(14) in 0L..maxParte && serie>=0 && desde>=0 && desde<=Long.MAX_VALUE-86400000L,"tamano")
        if(!inicio) comprobarSabr(p.lista && duracion in 1L..86400000L,"tiempo")
        return Pendiente(ParteSabr(itag,inicio,serie,desde,duracion),c.n(14))
    }

    private fun completar(a:Pendiente):Boolean {
        a.out.close()
        comprobarSabr(a.escritos>0 && (a.longitud==0L || a.escritos==a.longitud),"longitud_media")
        val f=a.parte
        val p=pistas.getValue(f.itag)
        if(if(f.inicio) p.lista else f.serie<=p.ultima) return false
        if(!f.inicio && p.ultima>=0) {
            comprobarSabr(f.serie==p.ultima+1 && kotlin.math.abs(f.desde-p.fin)<=5,"discontinuidad")
        }
        salida.aceptar(f,a.archivo)
        if(f.inicio) p.lista=true
        else {
            if(!trazoMedia) { trazoMedia=true; traza?.paso("seg_media_ok") }
            if(p.primera<0) { p.primera=f.serie;p.inicio=f.desde }
            p.fin=f.desde+f.duracion
            p.ultima=f.serie
        }
        return true
    }

    /** Una respuesta inválida invalida la sesión entera. Nunca se reanuda una parte truncada. */
    fun recibir(entrada:InputStream) {
        val abiertos=mutableMapOf<Int,Pendiente>()
        val control=ByteArrayOutputStream()
        var actual:Pendiente?=null
        var avance=false
        var total=0L
        espera=0
        atestacionPendiente=false
        try {
            lector.leer(entrada) { tipo,bytes,n,fin ->
                when(tipo) {
                    21L -> {
                        if(!trazo21) { trazo21=true; traza?.paso("ump_21_ok") }
                        val prefijo=if(actual==null) 1 else 0
                        comprobarSabr(n>=prefijo,"media")
                        val a=actual ?: abiertos[bytes[0].toInt() and 255] ?: throw ProtocoloInvalido("sin_cabecera")
                        total+=n-prefijo
                        a.escritos+=n-prefijo
                        comprobarSabr(total<=maxMedios && a.escritos<=maxParte,"limite_disco")
                        a.out.write(bytes,prefijo,n-prefijo)
                        actual=if(fin) null else a
                    }
                    20L,22L,35L,43L,57L,58L,59L -> {
                        comprobarSabr(control.size()+n<=65536,"control")
                        control.write(bytes,0,n)
                        if(fin) {
                            val datos=control.toByteArray()
                            control.reset()
                            when(tipo) {
                                20L -> {
                                    if(!trazo20) { trazo20=true; traza?.paso("ump_20_ok") }
                                    val c=CamposSabr(datos)
                                    val clave=c.n(1)
                                    comprobarSabr(clave in 0..255 && clave.toInt() !in abiertos && abiertos.size<4,"cabecera")
                                    abiertos[clave.toInt()]=iniciar(c)
                                }
                                43L -> {
                                    val destino = CamposSabr(datos).b(1)?.decodeToString()
                                    if (destino.isNullOrBlank() || destino.length > 16384 || redirigir == null)
                                        throw ProtocoloInvalido("control_43")
                                    redirigir.invoke(destino)
                                    avance = true
                                }
                                22L -> {
                                    comprobarSabr(datos.size==1,"cierre")
                                    val a=abiertos[datos[0].toInt() and 255] ?: throw ProtocoloInvalido("sin_cabecera")
                                    if(completar(a)) avance=true
                                    abiertos.remove(datos[0].toInt() and 255)
                                    a.limpiar()
                                }
                                else -> {
                                    traza?.paso("ump_"+tipo)
                                    politica(tipo,CamposSabr(datos))
                                }
                            }
                        }
                    }
                    44L,45L,46L -> { traza?.paso("ump_"+tipo); throw ProtocoloInvalido("control_$tipo") }
                    else -> if(fin) traza?.paso("ump_"+tipo)
                }
            }
            comprobarSabr(abiertos.isEmpty(),"media_incompleta")
            var reemitido=false
            if(atestacionPendiente && reemisiones<maxReemisiones && alPendienteAtestacion!=null) {
                val nuevo=alPendienteAtestacion.invoke()
                if(nuevo!=null && nuevo.isNotEmpty()) {
                    prueba=nuevo
                    reemisiones++
                    reemitido=true
                    traza?.paso("reemision_"+reemisiones)
                } else {
                    traza?.paso("reemision_fallida")
                }
            }
            aplazadas=if(avance || espera==0L) 0 else aplazadas+1
            comprobarSabr(aplazadas<=8,"espera_agotada")
            vacias=if(avance || reemitido || espera>0) 0 else vacias+1
            comprobarSabr(vacias<2,"sin_avance")
        } finally { abiertos.values.forEach { runCatching { it.limpiar() } } }
    }
}
