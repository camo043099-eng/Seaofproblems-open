package app.seaofproblems

import java.io.InputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SesionSabrTest {
    @get:Rule val tmp=TemporaryFolder()
    private val recibidas=mutableListOf<ParteSabr>()
    private val formatos=listOf(FormatoSabr(140,1),FormatoSabr(137,2))
    private fun nueva()=SesionSabr("local",formatos,byteArrayOf(1),byteArrayOf(2),tmp.root) { parte,file ->
        assertEquals(3L,file.length())
        recibidas.add(parte)
    }
    private fun ump(tipo:Int,b:ByteArray):ByteArray {
        require(b.size<128)
        return byteArrayOf(tipo.toByte(),b.size.toByte())+b
    }
    private fun segmento(itag:Long,serie:Long,inicio:Boolean=false,longitud:Long=3,desde:Long=serie*5000):ByteArray {
        val cab=mensajeSabr {
            n(1,2);n(3,itag);n(8,if(inicio) 1 else 0);n(9,serie)
            n(11,desde);n(12,5000);n(14,longitud)
        }
        return ump(20,cab)+ump(21,byteArrayOf(2,1,2,3))+ump(22,byteArrayOf(2))
    }
    private fun inicial()=segmento(140,0,true)+segmento(137,0,true)
    private fun par(serie:Long)=segmento(140,serie)+segmento(137,serie)
    private fun SesionSabr.leer(bytes:ByteArray)=recibir(bytes.inputStream())

    @Test fun cambioDeServidorSoloConConsumidor() {
        val url = "https://test.googlevideo.com/videoplayback"
        val control = ump(43, mensajeSabr { b(1, url.toByteArray()) })
        assertThrows(ProtocoloInvalido::class.java) { nueva().leer(control) }
        var recibido = ""
        val s = SesionSabr("local", formatos, byteArrayOf(1), byteArrayOf(2), tmp.root,
            redirigir = { recibido = it }) { _, _ -> fail() }
        s.leer(control)
        assertEquals(url, recibido)
        assertThrows(IllegalArgumentException::class.java) { RedSabr("https://otro.invalid/videoplayback") }
        assertThrows(IllegalArgumentException::class.java) { RedSabr("http://test.googlevideo.com/videoplayback") }
    }

    @Test fun continuidadEnDosPistasConEsperaYContexto() {
        val s=nueva()
        var ronda=0
        var cerrada=false
        val pausas=mutableListOf<Long>()
        val red=object:TransporteSabr {
            override fun post(datos:ByteArray,recibir:(InputStream)->Unit) {
                val p=CamposSabr(datos)
                assertEquals(140L,CamposSabr(p.b(16)!!).n(1))
                assertEquals(137L,CamposSabr(p.b(17)!!).n(1))
                assertEquals(ronda*5000L,p.n(4))
                val previo=if(ronda==0) {
                    inicial()+ump(35,mensajeSabr { n(4,11);b(7,byteArrayOf(3)) })+
                    ump(57,mensajeSabr { n(1,6);b(3,byteArrayOf(4));n(4,1) })
                } else {
                    val ctx=CamposSabr(p.b(19)!!)
                    assertArrayEquals(byteArrayOf(3),ctx.b(3))
                    assertEquals(6L,CamposSabr(ctx.b(5)!!).n(1))
                    assertEquals(ronda*5000L,CamposSabr(p.b(3)!!).n(3))
                    byteArrayOf()
                }
                recibir((previo+par(ronda++.toLong())).inputStream())
            }
            override fun close(){cerrada=true}
        }
        ClienteSabr(red,s).reproducir(75000,{ s.hasta() },{pausas.add(it)})
        assertTrue(cerrada)
        assertEquals(15,ronda)
        assertEquals(32,recibidas.size)
        assertEquals(listOf(11L),pausas)
        assertTrue(tmp.root.list()!!.isEmpty())
    }
    @Test fun saltoSinIntervalosViejos() {
        val s=nueva()
        s.leer(inicial()+par(0))
        for(ms in listOf(1L,315000L,610000L)) {
            val p=CamposSabr(nueva().peticion(ms))
            assertNull(p.b(3))
            assertEquals(ms,CamposSabr(p.b(1)!!).n(28))
        }
    }
    @Test fun recargaEn22872SinMezclarIntervalosDelInicio() {
        val anterior = nueva()
        anterior.leer(inicial() + par(0))
        val fallo = assertThrows(ProtocoloInvalido::class.java) { anterior.leer(par(4)) }
        assertEquals("discontinuidad", fallo.fase)
        val actual = nueva()
        val solicitud = CamposSabr(actual.peticion(22872L))
        assertNull(solicitud.b(3))
        assertEquals(22872L, solicitud.n(4))
        actual.leer(inicial() + par(4) + par(5))
        assertEquals(30000L, actual.hasta())
        assertTrue(tmp.root.list()!!.isEmpty())
    }

    @Test fun noDuplica() {
        val s=nueva()
        s.leer(inicial()+par(0)+par(0))
        assertEquals(4,recibidas.size)
    }
    @Test fun borraTemporalAlTruncar() {
        val bytes=segmento(140,0,true)
        try { nueva().leer(bytes.copyOf(bytes.size-3));fail() }
        catch(e:ProtocoloInvalido) { assertEquals("media_incompleta",e.fase) }
        assertTrue(tmp.root.list()!!.isEmpty())
        assertTrue(recibidas.isEmpty())
    }
    @Test(expected=ProtocoloInvalido::class) fun rechazaSinPermiso() {
        nueva().leer(ump(58,byteArrayOf(8,3)))
    }
    @Test(expected=ProtocoloInvalido::class) fun rechazaSaltoDeSecuencia() {
        nueva().leer(inicial()+par(0)+par(2))
    }
    @Test(expected=ProtocoloInvalido::class) fun rechazaTamano() {
        nueva().leer(segmento(140,0,true,4))
    }
    @Test(expected=ProtocoloInvalido::class) fun dosRespuestasSinAvance() {
        val s=nueva()
        repeat(2) { s.leer(byteArrayOf()) }
    }
    @Test(expected=ProtocoloInvalido::class) fun varintTruncado() {
        CamposSabr(byteArrayOf(8,-128))
    }
    @Test(expected=IllegalArgumentException::class) fun noEnviaSesionAOtroHost() {
        RedSabr("https://example.invalid/videoplayback")
    }
    @Test fun cajasMp4() {
        val file=tmp.newFile()
        file.writeBytes(byteArrayOf(0,0,0,9)+"moof".toByteArray()+byteArrayOf(1,0,0,0,9)+"mdat".toByteArray()+byteArrayOf(2))
        EnsayoSabr.verificarMp4(file,false)
        try { EnsayoSabr.verificarMp4(file,true);fail() } catch(_:ProtocoloInvalido){}
    }
    @Test fun reemisionEnMismaSesionAcotadaAnteAtestacionPendiente() {
        var reemisiones=0
        val sesion=SesionSabr(
            "abc123def45",
            listOf(FormatoSabr(140,1)),
            byteArrayOf(1),
            "tok0".toByteArray(),
            tmp.newFolder(),
            alPendienteAtestacion={
                reemisiones++
                "tok$reemisiones".toByteArray()
            }
        ) { _,_ -> }
        val pendiente=ump(58,mensajeSabr { n(1,2) })
        repeat(4) { sesion.recibir(pendiente.inputStream()) }
        assertEquals(3,reemisiones)
        val cuerpoFinal=CamposSabr(sesion.peticion(0)).b(19)!!
        assertEquals("tok3",CamposSabr(cuerpoFinal).b(2)?.decodeToString())
    }
}
