package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class WidgetMusicaTest {

    @Test
    fun serializaYParseaEstadoMusicaTv() {
        val original = WidgetMusica.EstadoMusicaTv(
            id = "abc123def45",
            titulo = "Tema nocturno",
            canal = "Artista SOP",
            miniatura = "https://i.ytimg.com/vi/abc123def45/maxresdefault.jpg",
            reproduciendo = true,
            posicionMs = 45_000L,
            duracionMs = 210_000L,
            listaId = "PL12345",
            actualizadoMs = 1_700_000_000L
        )
        val json = WidgetMusica.serializarEstado(original).toString()
        val parsed = WidgetMusica.parsearEstado(json)
        assertNotNull(parsed)
        assertEquals(original, parsed)
    }

    @Test
    fun resuelvePortadaYSubtitulo() {
        assertEquals(
            "https://i.ytimg.com/vi/abc123def45/hqdefault.jpg",
            WidgetMusica.urlPortadaResuelta("abc123def45", "")
        )
        assertEquals(
            "https://ejemplo.local/portada.jpg",
            WidgetMusica.urlPortadaResuelta("abc123def45", "https://ejemplo.local/portada.jpg")
        )
        assertEquals(
            "Artista · Sonando en segundo plano",
            WidgetMusica.construirSubtituloWidget(
                WidgetMusica.EstadoMusicaTv("abc123def45", "Canción", "Artista", "", true)
            )
        )
        assertEquals(
            "En pausa",
            WidgetMusica.construirSubtituloWidget(
                WidgetMusica.EstadoMusicaTv("abc123def45", "Canción", "", "", false)
            )
        )
        assertNull(WidgetMusica.parsearEstado("malo"))
    }
}
