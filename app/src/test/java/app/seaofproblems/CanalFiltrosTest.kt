package app.seaofproblems

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanalFiltrosTest {

    @Test
    fun parseaVistasEnEspanolEIngles() {
        assertEquals(1_400_000L, CanalFiltros.parsearVistas("1.4 M de vistas"))
        assertEquals(1_400_000L, CanalFiltros.parsearVistas("1,4M views"))
        assertEquals(320_000L, CanalFiltros.parsearVistas("320 K visualizaciones"))
        assertEquals(45_231L, CanalFiltros.parsearVistas("45.231 vistas"))
        assertEquals(0L, CanalFiltros.parsearVistas("Sin visualizaciones"))
    }

    @Test
    fun parseaChipsDeOrdenYVideosShortsDeInnertube() {
        val json = JSONObject(
            """
            {
              "header": {
                "feedFilterChipBarRenderer": {
                  "contents": [
                    { "chipCloudChipRenderer": { "text": { "runs": [{"text": "Lo más reciente"}] }, "navigationEndpoint": { "continuationCommand": { "token": "tok_rec" } } } },
                    { "chipCloudChipRenderer": { "text": { "runs": [{"text": "Populares"}] }, "navigationEndpoint": { "continuationCommand": { "token": "tok_pop" } } } },
                    { "chipCloudChipRenderer": { "text": { "runs": [{"text": "Más antiguos"}] }, "navigationEndpoint": { "continuationCommand": { "token": "tok_old" } } } }
                  ]
                }
              },
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "richGridRenderer": {
                          "contents": [
                            { "richItemRenderer": { "content": { "videoRenderer": {
                              "videoId": "abcdefghijk",
                              "title": { "runs": [{"text": "Video clásico"}] },
                              "publishedTimeText": { "simpleText": "hace 5 años" },
                              "lengthText": { "simpleText": "12:34" },
                              "viewCountText": { "simpleText": "2,5 M de vistas" }
                            } } } },
                            { "richItemRenderer": { "content": { "shortsLockupViewModel": {
                              "onTap": { "innertubeCommand": { "reelWatchEndpoint": { "videoId": "12345678901" } } },
                              "overlayMetadata": { "primaryText": { "content": "Short viral" }, "secondaryText": { "content": "800 K vistas" } }
                            } } } },
                            { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "tok_sig" } } } }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        )
        val res = CanalFiltros.parsearRespuesta(json, "Mi Canal", "https://www.youtube.com/channel/UC1234567890123456789012", false)
        assertEquals("tok_rec", res.tokensPorOrden["recientes"])
        assertEquals("tok_pop", res.tokensPorOrden["populares"])
        assertEquals("tok_old", res.tokensPorOrden["antiguos"])
        assertEquals("tok_sig", res.continuacion)
        assertEquals(2, res.items.size)
        assertEquals(2_500_000L, res.items[0].vistas)
        assertEquals(754L, res.items[0].duracionSeg)
        assertTrue(res.items[1].esShortMarca)
        assertEquals(800_000L, res.items[1].vistas)
    }

    @Test
    fun parseaChipViewModelYLockupViewModelActuales() {
        val json = JSONObject(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "richGridRenderer": {
                          "header": {
                            "chipBarViewModel": {
                              "chips": [
                                { "chipViewModel": { "text": "Más recientes", "tapCommand": { "innertubeCommand": { "continuationCommand": { "token": "tok_new2" } } } } },
                                { "chipViewModel": { "text": "Populares", "tapCommand": { "innertubeCommand": { "continuationCommand": { "token": "tok_pop2" } } } } },
                                { "chipViewModel": { "text": "Más antiguos", "tapCommand": { "innertubeCommand": { "continuationCommand": { "token": "tok_old2" } } } } }
                              ]
                            }
                          },
                          "contents": [
                            { "richItemRenderer": { "content": { "lockupViewModel": {
                              "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                              "contentId": "zxcvbnmasdf",
                              "contentImage": {
                                "thumbnailViewModel": {
                                  "image": { "sources": [{ "url": "https://i.ytimg.com/vi/zxcvbnmasdf/hqdefault.jpg", "width": 480 }] },
                                  "overlays": [{ "thumbnailOverlayBadgeViewModel": { "thumbnailBadges": [{ "thumbnailBadgeViewModel": { "text": "18:45" } }] } }]
                                }
                              },
                              "metadata": {
                                "lockupMetadataViewModel": {
                                  "title": { "content": "Video antiguo lockup" },
                                  "metadata": {
                                    "contentMetadataViewModel": {
                                      "metadataRows": [{
                                        "metadataParts": [
                                          { "text": { "content": "142 M de visualizaciones" } },
                                          { "text": { "content": "hace 7 años" } }
                                        ]
                                      }]
                                    }
                                  }
                                }
                              }
                            } } } }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        )
        val res = CanalFiltros.parsearRespuesta(json, "Canal", "https://www.youtube.com/channel/UC1234567890123456789012", false)
        assertEquals("tok_new2", res.tokensPorOrden["recientes"])
        assertEquals("tok_pop2", res.tokensPorOrden["populares"])
        assertEquals("tok_old2", res.tokensPorOrden["antiguos"])
        assertEquals(1, res.items.size)
        assertEquals("Video antiguo lockup", res.items[0].titulo)
        assertEquals(142_000_000L, res.items[0].vistas)
        assertEquals(1125L, res.items[0].duracionSeg)
        assertEquals("hace 7 años", res.items[0].fechaTexto)
    }
}
