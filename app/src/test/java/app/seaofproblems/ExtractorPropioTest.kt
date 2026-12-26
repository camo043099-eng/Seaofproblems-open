package app.seaofproblems

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtractorPropioTest {
    private fun muestra(tipo:String) = JSONObject(requireNotNull(javaClass.getResourceAsStream("/propio/$tipo.json")).bufferedReader().use { it.readText() })
    private val id = "XXXXXXXXXXX"
    @Test fun video() {
        val v = ExtractorPropio.pagina(muestra("video")).filas.single()
        assertEquals(635L,v.segundos)
        assertEquals("Ejemplo",v.titulo)
        assertNotNull(v.imagen)
    }
    @Test fun cancion() {
        val m = ExtractorPropio.pagina(muestra("musica")).filas.single()
        assertEquals(211L,m.segundos)
        assertEquals("Ejemplo",m.autor)
        assertNotNull(m.imagen)
    }
    @Test fun relacionados() {
        val muestra = muestra("next")
        assertEquals(id,ExtractorPropio.pagina(muestra).filas.single().id)
        assertTrue(ExtractorPropio.pagina(muestra,id).filas.isEmpty())
    }
    @Test fun paginas() {
        val j = JSONObject().put("uno",muestra("video")).put("dos",muestra("next"))
            .put("nextContinuationData",JSONObject().put("continuation","ejemplo"))
        val p = ExtractorPropio.pagina(j)
        assertEquals(1,p.filas.size)
        assertEquals("ejemplo",p.cursor)
        assertTrue(ExtractorPropio.pagina(JSONObject().put("adSlotRenderer",j)).filas.isEmpty())
    }
    @Test fun rechazo() {
        val f = ExtractorPropio.ficha(muestra("player"),id)
        assertEquals("UNPLAYABLE",f.estado)
        assertTrue(f.formatos.isEmpty())
    }
    // Fixture sintética para el puente, nunca se pide esta URL.
    private fun respuesta() = JSONObject("""{"playabilityStatus":{"status":"OK"},
        "videoDetails":{"videoId":"XXXXXXXXXXX","title":"Ejemplo","lengthSeconds":"600"},
        "streamingData":{"formats":[{"itag":18,"mimeType":"video/mp4","height":360,"width":640,
        "url":"https://ejemplo.googlevideo.com/ficticio","bitrate":600000}]}}""")
    @Test fun respetaAltura() {
        val f = ExtractorPropio.ficha(respuesta(),id)
        assertNull(EnsayoPropio.adaptar(f,"https://example.invalid/",false,720){it})
        assertNull(EnsayoPropio.adaptar(f,"https://example.invalid/",true,null){it})
        val v = requireNotNull(EnsayoPropio.adaptar(f,"https://example.invalid/",false,null){it})
        assertEquals(id,v.id)
        assertEquals(360,v.videoStreams.single().height)
    }
    @Test fun noCruzarFichas() {
        assertTrue(ExtractorPropio.ficha(respuesta(),"YYYYYYYYYYY").formatos.isEmpty())
    }
    @Test fun sinRedireccionesNiCifrados() {
        for ((k,v) in listOf("url" to "https://ejemplo.googlevideo.com.invalid/x","signatureCipher" to "x","drmFamilies" to "x")) {
            val j = respuesta()
            j.getJSONObject("streamingData").getJSONArray("formats").getJSONObject(0).put(k,v)
            assertTrue(ExtractorPropio.ficha(j,id).formatos.isEmpty())
        }
    }
}
