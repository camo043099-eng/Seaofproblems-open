package app.seaofproblems

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LabRutasClientesTest {

    @Test
    fun ordenRutasAutoYExclusionTvSimplySinPoToken() {
        val sinPot = LabRutasClientes.rutasParaModo(LabRutasClientes.ModoLab.AUTO, tienePoTokenValido = false)
        assertEquals(
            listOf(
                LabRutasClientes.RutaCliente.VISIONOS_1_02,
                LabRutasClientes.RutaCliente.TV_DASH,
                LabRutasClientes.RutaCliente.TV_SABR,
                LabRutasClientes.RutaCliente.ANDROID_VR_DASH
            ),
            sinPot
        )
        val conPot = LabRutasClientes.rutasParaModo(LabRutasClientes.ModoLab.AUTO, tienePoTokenValido = true)
        assertEquals(LabRutasClientes.RutaCliente.TV_SIMPLY, conPot.last())
        assertEquals(LabRutasClientes.ModoLab.PRINCIPAL_VISIONOS, LabRutasClientes.ModoLab.desde(null))
        assertEquals(
            listOf(LabRutasClientes.RutaCliente.VISIONOS_1_02),
            LabRutasClientes.rutasParaModo(LabRutasClientes.ModoLab.PRINCIPAL_VISIONOS)
        )
        assertTrue(LabRutasClientes.rutasParaModo(LabRutasClientes.ModoLab.OFF).isEmpty())
    }

    @Test
    fun identidadesYCabecerasCoherentes() {
        for (ruta in LabRutasClientes.RutaCliente.values()) {
            val h = LabRutasClientes.construirCabecerasPlayer(ruta)
            assertEquals(ruta.userAgent, h["User-Agent"])
            assertEquals(ruta.id.toString(), h["X-YouTube-Client-Name"])
            assertEquals(ruta.clientVersion, h["X-YouTube-Client-Version"])
            val body = JSONObject(LabRutasClientes.construirCuerpoPlayer(ruta, "QVKj3LADCnA", "vis-1", 20123))
            val cli = body.getJSONObject("context").getJSONObject("client")
            assertEquals(ruta.clientName, cli.getString("clientName"))
            assertEquals(ruta.clientVersion, cli.getString("clientVersion"))
            assertEquals(ruta.deviceMake, cli.getString("deviceMake"))
            assertEquals(ruta.deviceModel, cli.getString("deviceModel"))
            assertEquals(ruta.osName, cli.getString("osName"))
            assertEquals("vis-1", cli.getString("visitorData"))
        }
    }

    @Test
    fun tvSabrIncluyePlaybackContextCompletoYVisionOsNo() {
        val tv = JSONObject(
            LabRutasClientes.construirCuerpoPlayer(
                LabRutasClientes.RutaCliente.TV_SABR,
                "JibVXBElKL0",
                "vis-tv",
                20555
            )
        )
        val ctxTv = tv.getJSONObject("context")
        assertEquals("", ctxTv.getJSONObject("client").getJSONObject("configInfo").getString("appInstallData"))
        assertFalse(ctxTv.getJSONObject("user").getBoolean("lockedSafetyMode"))
        val pb = tv.getJSONObject("playbackContext")
        val cpc = pb.getJSONObject("contentPlaybackContext")
        assertEquals("https://www.youtube.com/tv#/watch?v=JibVXBElKL0", cpc.getString("referer"))
        assertEquals("HTML5_PREF_WANTS", cpc.getString("html5Preference"))
        assertEquals(20555, cpc.getInt("signatureTimestamp"))
        val caps = pb.getJSONObject("devicePlaybackCapabilities")
        assertTrue(caps.getBoolean("supportsVp9Encoding"))
        assertTrue(caps.getBoolean("supportXhr"))

        val vos = JSONObject(
            LabRutasClientes.construirCuerpoPlayer(
                LabRutasClientes.RutaCliente.VISIONOS_1_02,
                "JibVXBElKL0",
                "vis-vos",
                20555
            )
        )
        assertFalse(vos.has("playbackContext"))
        assertFalse(vos.has("serviceIntegrityDimensions"))
    }

    @Test
    fun tvSimplySoloPonePoTokenSiExiste() {
        val sin = JSONObject(
            LabRutasClientes.construirCuerpoPlayer(
                LabRutasClientes.RutaCliente.TV_SIMPLY, "JibVXBElKL0", "vis", 20555, poToken = null
            )
        )
        assertFalse(sin.has("serviceIntegrityDimensions"))

        val con = JSONObject(
            LabRutasClientes.construirCuerpoPlayer(
                LabRutasClientes.RutaCliente.TV_SIMPLY, "JibVXBElKL0", "vis", 20555, poToken = "pot-123"
            )
        )
        assertEquals("pot-123", con.getJSONObject("serviceIntegrityDimensions").getString("poToken"))
    }

    @Test
    fun visitorDataAisladoPorClienteYExpiraEn30Dias() {
        val mapa = mutableMapOf<String, LabRutasClientes.VisitorGuardado>()
        val t0 = 1_000_000L
        LabRutasClientes.guardarVisitorEnMemoriaYDisco(mapa, LabRutasClientes.RutaCliente.VISIONOS_1_02, "v-vos", t0)
        LabRutasClientes.guardarVisitorEnMemoriaYDisco(mapa, LabRutasClientes.RutaCliente.TV_DASH, "v-tv", t0)
        assertEquals("v-vos", LabRutasClientes.leerVisitorVigente(mapa, LabRutasClientes.RutaCliente.VISIONOS_1_02, t0 + 1000))
        assertEquals("v-tv", LabRutasClientes.leerVisitorVigente(mapa, LabRutasClientes.RutaCliente.TV_DASH, t0 + 1000))
        assertNull(LabRutasClientes.leerVisitorVigente(mapa, LabRutasClientes.RutaCliente.ANDROID_VR_DASH, t0 + 1000))
        assertNull(
            LabRutasClientes.leerVisitorVigente(
                mapa,
                LabRutasClientes.RutaCliente.VISIONOS_1_02,
                t0 + LabRutasClientes.VISITOR_TTL_MS
            )
        )
    }

    @Test
    fun parseoYConstruccionMpdDirectoYSabrOnly() {
        val jsonOk = """
            {
              "playabilityStatus": {"status": "OK"},
              "responseContext": {"visitorData": "vis-nuevo"},
              "videoDetails": {"lengthSeconds": "240"},
              "streamingData": {
                "adaptiveFormats": [
                  {"itag": 137, "url": "https://rr1.googlevideo.com/v?a=1&b=2", "mimeType": "video/mp4; codecs=\"avc1.640028\"", "bitrate": 2500000, "width": 1920, "height": 1080, "fps": 30, "initRange": {"start": "0", "end": "700"}, "indexRange": {"start": "701", "end": "1200"}},
                  {"itag": 140, "url": "https://rr1.googlevideo.com/a?a=1", "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "initRange": {"start": "0", "end": "600"}, "indexRange": {"start": "601", "end": "900"}}
                ]
              }
            }
        """.trimIndent()
        val parsed = LabRutasClientes.parsearRespuestaPlayer(jsonOk)
        assertEquals("OK", parsed.status)
        assertEquals(2, parsed.totalDirectos)
        assertEquals(0, parsed.totalCifrados)
        assertFalse(parsed.tieneSabr)
        assertEquals("vis-nuevo", parsed.visitorDataRespuesta)
        val mpd = LabRutasClientes.construirMpdXml(parsed.duracionSeg, parsed.videosAdaptativos, parsed.audiosAdaptativos, 1080)
        assertNotNull(mpd)
        assertTrue(mpd!!.first.contains("mediaPresentationDuration=\"PT240S\""))
        assertTrue(mpd.first.contains("a=1&amp;b=2"))
        assertTrue(mpd.second.contains("avc1.640028@1080p"))

        val pista = parsed.audiosAdaptativos.single()
        val ingles = pista.copy(pista = "en.3", lang = "en", nombre = "English dubbed", bitrate = 256000, predeterminada = true)
        val esp = pista.copy(pista = "es.4", lang = "es", nombre = "Español & original")
        val xml = LabRutasClientes.construirMpdXml(240, parsed.videosAdaptativos,
            listOf(ingles, esp, esp.copy(bitrate = 64000)), 1080)!!.first
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(xml.byteInputStream())
        val grupos = doc.getElementsByTagName("AdaptationSet")
        assertEquals(3, grupos.length)
        assertEquals("es", grupos.item(1).attributes.getNamedItem("lang").nodeValue)
        assertEquals("en", grupos.item(2).attributes.getNamedItem("lang").nodeValue)
        assertTrue(xml.contains("Español &amp; original"))
        assertTrue(xml.contains("value=\"main\""))
        assertTrue(xml.contains("value=\"dub\""))

        val jsonSabr = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"lengthSeconds": "240"},
              "streamingData": {
                "serverAbrStreamingUrl": "https://rr1.googlevideo.com/videoplayback?sabr=1"
              }
            }
        """.trimIndent()
        val pSabr = LabRutasClientes.parsearRespuestaPlayer(jsonSabr)
        assertTrue(pSabr.tieneSabr)
        assertEquals(0, pSabr.totalDirectos)
        assertNull(LabRutasClientes.construirMpdXml(pSabr.duracionSeg, pSabr.videosAdaptativos, pSabr.audiosAdaptativos, 1080))
    }

    @Test
    fun mpdEligeVp9SiAlcanzaMayorResolucionQueAvc() {
        val json4k = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"lengthSeconds": "300"},
              "streamingData": {
                "adaptiveFormats": [
                  {"itag": 137, "url": "https://rr1.googlevideo.com/v1080", "mimeType": "video/mp4; codecs=\"avc1.640028\"", "bitrate": 3000000, "width": 1920, "height": 1080, "fps": 30},
                  {"itag": 313, "url": "https://rr1.googlevideo.com/v2160", "mimeType": "video/webm; codecs=\"vp09.00.50.08\"", "bitrate": 12000000, "width": 3840, "height": 2160, "fps": 30},
                  {"itag": 140, "url": "https://rr1.googlevideo.com/a", "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000}
                ]
              }
            }
        """.trimIndent()
        val p = LabRutasClientes.parsearRespuestaPlayer(json4k)
        val mpd = LabRutasClientes.construirMpdXml(p.duracionSeg, p.videosAdaptativos, p.audiosAdaptativos, 2160)
        assertNotNull(mpd)
        assertTrue(mpd!!.second.contains("vp09.00.50.08@2160p/2160p"))
        val mpd1080 = LabRutasClientes.construirMpdXml(p.duracionSeg, p.videosAdaptativos, p.audiosAdaptativos, 1080)
        assertNotNull(mpd1080)
        assertTrue(mpd1080!!.second.contains("avc1.640028@1080p/2160p"))
    }
}
