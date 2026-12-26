package app.seaofproblems

import java.io.File
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.stream.*

internal fun ExtractorPropio.Pagina.items(musica:Boolean) = filas.map {
    ItemLista(it.titulo,it.autor,it.segundos,it.imagen,"https://www.youtube.com/watch?v=${it.id}",musica)
}

/** Puente temporal al reproductor actual. El núcleo no requiere la biblioteca. */
internal class EnsayoPropio private constructor(val preferir:Boolean, private val registro:File) {
    companion object {
        fun abrir(dir:File?,tipo:String):EnsayoPropio? {
            if (!BuildConfig.ENSAYO_PROPIO || dir==null) return null
            return runCatching {
                val marca = File(dir,"propio-$tipo.una")
                if (!marca.isFile || marca.length()>16) return null
                val preferir = marca.readText().trim()=="preferir"
                if (!marca.delete()) return null
                EnsayoPropio(preferir,File(dir,"propio-$tipo.txt"))
            }.getOrNull()
        }
        fun adaptar(f:ExtractorPropio.Ficha,url:String,musica:Boolean,altura:Int?,firmar:(String)->String):StreamInfo? {
            val fila = f.fila ?: return null
            if (f.estado!="OK" || fila.segundos<=0) return null
            val audios = mutableListOf<AudioStream>()
            val videos = mutableListOf<VideoStream>()
            val mixtos = mutableListOf<VideoStream>()
            for (p in f.formatos) {
                val d = p.datos
                val id = d.getInt("itag")
                val mime = d.getString("mimeType")
                val formato = when(mime.substringBefore(';')) {
                    "audio/mp4" -> MediaFormat.M4A
                    "audio/webm" -> MediaFormat.WEBMA_OPUS
                    "video/mp4" -> MediaFormat.MPEG_4
                    else -> MediaFormat.WEBM
                }
                val kb = d.optInt("bitrate")/1000
                val fps = d.optInt("fps",30)
                val calidad = "${p.alto}p"
                val tag = if (p.audio) ItagItem(id,ItagItem.ItagType.AUDIO,formato,kb)
                    else ItagItem(id,if (p.separado) ItagItem.ItagType.VIDEO_ONLY else ItagItem.ItagType.VIDEO,formato,calidad,fps)
                tag.setBitrate(d.optInt("bitrate"))
                tag.setCodec(mime.substringAfter('"',"").substringBefore('"').substringBefore(','))
                tag.setContentLength(d.optLong("contentLength",-1))
                tag.setApproxDurationMs(d.optLong("approxDurationMs",fila.segundos*1000))
                if (p.separado) {
                    val ini = d.getJSONObject("initRange")
                    val idx = d.getJSONObject("indexRange")
                    tag.setInitStart(ini.getInt("start"))
                    tag.setInitEnd(ini.getInt("end"))
                    tag.setIndexStart(idx.getInt("start"))
                    tag.setIndexEnd(idx.getInt("end"))
                }
                if (p.audio) {
                    if (d.optJSONObject("audioTrack")?.optBoolean("audioIsDefault")==false) continue
                    tag.setSampleRate(d.optInt("audioSampleRate"))
                    tag.setAudioChannels(d.optInt("audioChannels"))
                    audios.add(AudioStream.Builder().setId(id.toString()).setContent(firmar(p.url),true)
                        .setMediaFormat(formato).setAverageBitrate(kb).setItagItem(tag).build())
                } else if (p.alto>0) {
                    tag.setWidth(d.optInt("width"))
                    tag.setHeight(p.alto)
                    tag.setFps(fps)
                    val v = VideoStream.Builder().setId(id.toString()).setContent(firmar(p.url),true)
                        .setMediaFormat(formato).setResolution(calidad).setIsVideoOnly(p.separado).setItagItem(tag).build()
                    if (p.separado) videos.add(v) else mixtos.add(v)
                }
            }
            if (musica && audios.isEmpty()) return null
            if (!musica && (mixtos + (if (audios.isEmpty()) emptyList() else videos)).none { altura==null || it.height==altura }) return null
            return StreamInfo(0,url,url,StreamType.VIDEO_STREAM,fila.id,fila.titulo,0).apply {
                setDuration(fila.segundos)
                setUploaderName(fila.autor)
                setThumbnails(listOfNotNull(fila.imagen?.let { Image(it,-1,-1,Image.ResolutionLevel.UNKNOWN) }))
                setAudioStreams(audios)
                setVideoStreams(mixtos)
                setVideoOnlyStreams(videos)
            }
        }
    }
    fun medio(mime:String?,altura:Int) = anotar("guardada=$altura medio=${mime ?: "directo_o_ausente"}")
    private fun anotar(linea:String) { runCatching { registro.appendText(linea+"\n") } }
    fun comparar(tipo:String,propios:List<ItemLista>,actuales:List<ItemLista>) {
        val ref = actuales.associateBy { it.url.substringAfter("v=").substringBefore('&') }
        val pares = propios.mapNotNull { p -> ref[p.url.substringAfter("v=")]?.let { p to it } }
        anotar("$tipo propios=${propios.size} actuales=${actuales.size} comunes=${pares.size} duracionIgual=${pares.count { it.first.duracionSeg>0 && it.first.duracionSeg==it.second.duracionSeg }} miniaturas=${propios.count { it.miniaturaUrl!=null }}")
    }
    fun resolver(id:String,url:String,musica:Boolean,altura:Int?,estable:()->StreamInfo):StreamInfo {
        val inicio = System.nanoTime()
        val anterior = if (preferir) null else estable()
        val propia = runCatching {
            val sesion = PoTokenPropio.getWebClientPoToken(id)
            val f = ConsultasPropias.ficha(id) { json -> if (sesion==null) json else PoTokenPropio.inyectarEnPlayerRequest(json,sesion) }
            anotar("musica=$musica sesion=${sesion!=null} estado=${f.estado} directos=${f.formatos.size} segundos=${f.fila?.segundos} objetivo=${altura?:"auto"}")
            adaptar(f,url,musica,altura) { PoTokenPropio.agregarPotSiFalta(it,sesion?.streamingDataPoToken) }
        }.onFailure { anotar("fallo=${it.javaClass.simpleName}") }.getOrNull()
        val elegido = anterior ?: propia ?: estable()
        anotar("propia=${elegido===propia} video=${elegido.videoStreams.size+elegido.videoOnlyStreams.size} audio=${elegido.audioStreams.size} segundos=${elegido.duration} ms=${(System.nanoTime()-inicio)/1000000}")
        return elegido
    }
}
