package app.seaofproblems

import android.content.Context
import app.seaofproblems.data.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Pieza propia de atestación anónima de reproducción (`ENGAGEMENT_TYPE_PLAYBACK` + `/api/stats/atr`).
 * No usa cuentas ni cookies; todo se ejecuta en el aparato.
 */
internal object AtestacionReproduccion {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private const val ALFABETO_CPN = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
    private val rng = SecureRandom()

    fun generarCpn(): String {
        val sb = StringBuilder(16)
        repeat(16) { sb.append(ALFABETO_CPN[rng.nextInt(ALFABETO_CPN.length)]) }
        return sb.toString()
    }

    internal fun extraerParamC(challenge: String): String {
        val m = Regex("""(?:^|&)c=([^&]+)""").find(challenge)
        return m?.groupValues?.get(1) ?: "0"
    }

    internal fun construirRespuestaAtr(challenge: String, r1a: String): String {
        val cVal = extraerParamC(challenge)
        val encR1a = URLEncoder.encode(r1a, "UTF-8").replace("+", "%20")
        return "$challenge&r1a=$encR1a&r1d=5&r6a=$cVal&r6b=$cVal"
    }

    fun atestar(
        context: Context,
        videoId: String,
        cpn: String,
        visitorData: String,
        atrUrl: String,
        traza: TrazaSesion? = null
    ): Boolean {
        return try {
            val mweb = BuildConfig.ENSAYO_MWEB
            val origen = if (mweb) "https://m.youtube.com" else "https://www.youtube.com"
            val cuerpo = JSONObject()
                .put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject()
                            .put("clientName", if (mweb) PoTokenPropio.MWEB_CLIENT_NAME else "WEB")
                            .put("clientVersion", if (mweb) PoTokenPropio.MWEB_CLIENT_VERSION else PoTokenPropio.WEB_CLIENT_VERSION)
                            .put("visitorData", visitorData)
                            .put("hl", "es")
                            .put("gl", "CO")
                    )
                )
                .put("engagementType", "ENGAGEMENT_TYPE_PLAYBACK")
                .put(
                    "ids",
                    JSONArray().put(
                        JSONObject().put(
                            "playbackId",
                            JSONObject().put("videoId", videoId).put("cpn", cpn)
                        )
                    )
                )
                .toString()

            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/att/get?prettyPrint=false")
                .header("Content-Type", "application/json")
                .header("User-Agent", PoTokenPropio.userAgentUnificado())
                .header("Origin", origen)
                .post(cuerpo.toRequestBody(JSON_MEDIA))
                .build()

            val json = RecetaSesion.clienteActual().newCall(req).execute().use { resp ->
                traza?.paso("att_pb_${resp.code}")
                if (!resp.isSuccessful) return false
                JSONObject(resp.body?.string().orEmpty())
            }
            val challenge = json.optString("challenge", "")
            val bg = json.optJSONObject("botguardData") ?: return false
            val urlInterp = (bg.optJSONObject("interpreterSafeUrl") ?: bg.optJSONObject("interpreterUrl"))
                ?.optString("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue")
                .orEmpty()
            val program = bg.optString("program", "")
            val globalName = bg.optString("globalName", "").ifBlank { "trayride" }
            if (challenge.isBlank() || urlInterp.isBlank() || program.isBlank()) return false

            val r1aGecko = if (BuildConfig.ENSAYO_FASTVEIL) {
                BotGuardGecko.atestarReproduccion(
                    context = context,
                    interpreterUrl = urlInterp,
                    program = program,
                    globalName = globalName,
                    atrChallenge = "$challenge&r1b=$cpn"
                )?.also { traza?.paso("fastveil_atr_ok") }
            } else null
            val r1a = r1aGecko ?: BotGuardWebView.atestarReproduccion(
                context = context,
                interpreterUrl = urlInterp,
                program = program,
                globalName = globalName,
                atrChallenge = "$challenge&r1b=$cpn"
            )
            if (r1a.isBlank()) return false

            val atrResp = construirRespuestaAtr(challenge, r1a)
            val sep = if (atrUrl.contains('?')) '&' else '?'
            val urlDestino = "$atrUrl${sep}cpn=$cpn"
            val cuerpoForm = "atr=${URLEncoder.encode(atrResp, "UTF-8")}"
            val reqAtr = Request.Builder()
                .url(urlDestino)
                .header("User-Agent", PoTokenPropio.userAgentUnificado())
                .header("Origin", origen)
                .header("Referer", "$origen/")
                .post(cuerpoForm.toRequestBody(FORM_MEDIA))
                .build()
            RecetaSesion.clienteActual().newCall(reqAtr).execute().use { respAtr ->
                traza?.paso("atr_${respAtr.code}")
                respAtr.isSuccessful
            }
        } catch (_: Throwable) {
            traza?.paso("atr_err")
            false
        }
    }
}
