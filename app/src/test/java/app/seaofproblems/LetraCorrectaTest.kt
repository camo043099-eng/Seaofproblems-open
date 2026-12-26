package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Karaoke, fallos del 2026-12-06: la letra tiene que ser la de la canción que suena y los créditos nunca se muestran. */
class LetraCorrectaTest {
    private fun t(titulo: String, artista: String) = Letras.variantes(titulo, artista).first

    // ---------- Fallo 1: otra canción del mismo artista ----------
    @Test fun otraCancionDelMismoArtistaNoEntra() {
        // «Smooth Criminal» traía la letra de «Much Too Soon» (mismo artista, duración parecida)
        assertFalse(Letras.cuadra("Much Too Soon", listOf("Michael Jackson"), 255.0, t("Smooth Criminal", "Michael Jackson"), "Michael Jackson", 258.0))
        assertTrue(Letras.cuadra("Smooth Criminal", listOf("Michael Jackson"), 257.0, t("Smooth Criminal", "Michael Jackson"), "Michael Jackson", 258.0))
        // «REDASH : Daybreak» traía la de «Call My Name, Again»
        val redash = t("REDASH : Daybreak", "LEVEL NINE, Cosmograph, Varien")
        assertFalse(Letras.cuadra("Call My Name, Again", listOf("Cosmograph", "LEVEL NINE"), 240.0, redash, "LEVEL NINE, Cosmograph, Varien", 242.0))
        assertTrue(Letras.cuadra("REDASH : Daybreak", listOf("LEVEL NINE", "Cosmograph", "Varien"), 241.0, redash, "LEVEL NINE, Cosmograph, Varien", 242.0))
        // La fuente la guarda sin el prefijo: «Daybreak», de Cosmograph, 281 s (NetEase, visto el 2026-12-06)
        assertTrue(Letras.cuadra("Daybreak", listOf("Cosmograph"), 281.24, redash, "LEVEL NINE, Cosmograph, Varien", 281.0))
        assertFalse(Letras.cuadra("Call My Name, Again", listOf("Cosmograph", "LEVEL NINE"), 281.0, redash, "LEVEL NINE, Cosmograph, Varien", 281.0))
    }

    @Test fun tituloConParentesisYFeatSigueEntrando() {
        assertTrue(Letras.cuadra("We Are Empire", listOf("STARSET"), 230.0, t("We Are Empire (Official Video)", "STARSET"), "STARSET", 232.0))
        assertTrue(Letras.cuadra("Rakata", listOf("Wisin & Yandel"), 172.0, t("Rakata", "Wisin & Yandel"), "Wisin & Yandel", 172.0))
        assertTrue(Letras.cuadra("Angels", listOf("Within Temptation"), 241.0, t("Angels - Remastered 2011", "Within Temptation"), "Within Temptation", 240.0))
        assertTrue(Letras.cuadra("Smooth Criminal", listOf("Michael Jackson"), 257.0, t("Smooth Criminal (feat. Nadie)", "Michael Jackson"), "Michael Jackson", 258.0))
    }

    @Test fun canalConNombrePegadoOTopic() {
        // El canal escribe «MichaelJackson» (ya sin «VEVO») y la fuente «Michael Jackson»
        assertTrue(Letras.cuadra("Smooth Criminal", listOf("Michael Jackson"), 257.0, t("Smooth Criminal", "MichaelJackson"), "MichaelJackson", 258.0))
        assertTrue(Letras.mismoArtista(listOf("B.E.R."), "B.E.R. - Topic"))
    }

    @Test fun tituloDeVideoArtistaGuionTitulo() {
        // El video lo subió otro canal: el título trae «Artista - Título»
        val tit = t("Wisin & Yandel - Rakata", "Canal de letras")
        assertTrue(Letras.cuadra("Rakata", listOf("Wisin & Yandel"), 172.0, tit, "Canal de letras", 175.0))
        // Otro artista con el mismo título solo vale con la duración casi idéntica
        assertFalse(Letras.cuadra("Rakata", listOf("Otra Banda"), 190.0, t("Rakata", "Wisin & Yandel"), "Wisin & Yandel", 172.0))
        assertTrue(Letras.cuadra("Rakata", listOf("Otra Banda"), 173.0, t("Rakata", "Wisin & Yandel"), "Wisin & Yandel", 172.0))
    }

    @Test fun duracionFueraDeMargenNoEntra() {
        // Otra versión de la misma canción (más corta): otra letra y otros tiempos
        assertFalse(Letras.cuadra("The Night Begins to Shine", listOf("B.E.R."), 129.0, t("The Night Begins to Shine", "B.E.R."), "B.E.R.", 210.0))
        assertTrue(Letras.cuadra("The Night Begins to Shine", listOf("B.E.R."), 211.0, t("The Night Begins to Shine", "B.E.R."), "B.E.R.", 210.0))
    }

    // ---------- Fallo 3: créditos como letra ----------
    @Test fun creditosFuera() {
        val lrc = "[00:00.00]作词 : Cosmograph/N.U.\n[00:00.50]作曲 : Cosmograph\n[00:01.00]编曲 : Varien\n[00:16.20]I saw you dance from the corner\n[00:20.00]Composed by：B.E.R.\n[00:24.00]Shine"
        val l = Letras.parsearLRC(lrc)
        assertEquals(listOf("I saw you dance from the corner", "Shine"), l.map { it.txt })
        assertTrue(Letras.esCredito("Lyrics by: Alguien"))
        assertTrue(Letras.esCredito("Written by Alguien"))
        assertTrue(Letras.esCredito("작사 : 누군가"))
        assertFalse(Letras.esCredito("I saw you dance from the corner"))
        assertFalse(Letras.esCredito("Music is my life"))   // sin «:» ni «by» es letra
    }

    @Test fun cabeceraTituloArtistaFuera() {
        val lrc = "[00:00.00]The Night Begins to Shine - B.E.R.\n[00:16.20]I saw you dance from the corner"
        val limpio = Letras.quitarCreditos(lrc, t("The Night Begins to Shine", "B.E.R."), "B.E.R.")
        assertEquals("[00:16.20]I saw you dance from the corner", limpio)
        // Una línea cantada que coincide con el título más adelante se queda
        val estribillo = "[01:10.00]The night begins to shine"
        assertEquals(estribillo, Letras.quitarCreditos(estribillo, t("The Night Begins to Shine", "B.E.R."), "B.E.R."))
    }

    // ---------- B2: título genérico Mix, rango de duración y japonés original ----------
    @Test fun tituloGenericoMixNoSeBuscaComoCancion() {
        assertTrue(Letras.esTituloGenerico("Mix"))
        assertTrue(Letras.esTituloGenerico("Mi Mix"))
        assertTrue(Letras.esTituloGenerico("Mi mix 2"))
        assertTrue(Letras.esTituloGenerico("Supermix"))
        assertFalse(Letras.esTituloGenerico("THE NIGHT THE STARS LEFT NO TRAIL"))
        assertFalse(Letras.esTituloGenerico("A Small Miracle"))
        assertFalse(Letras.cuadra("Mix", listOf("Otro"), 225.0, t("Mix", ""), "", 225.0))
    }

    @Test fun cancionJaponesaRechazaLetraSoloEnInglesYVersionOtroIdioma() {
        assertTrue(Letras.esPistaJaponesa("カナタハルカ", "RADWIMPS"))
        assertTrue(Letras.esVersionOtroIdioma("Idol (English Version)", "Idol"))
        assertFalse(Letras.cuadra("Idol (English Version)", listOf("YOASOBI"), 213.0, t("Idol", "YOASOBI"), "YOASOBI", 213.0))

        val letraIngles = Letras.Letra(
            sincronizada = "[00:12.00]Even if we are far apart\n[02:18.00]I will reach for your hand\n[05:30.00]Under the sky",
            plana = ""
        )
        assertFalse(Letras.letraEsValidaParaPista(letraIngles, "カナタハルカ", "RADWIMPS", 355.0))

        val letraJaponesa = Letras.Letra(
            sincronizada = "[00:12.00]君の声がする\n[02:18.00]まだ遠くても\n[05:30.00]カナタハルカ",
            plana = ""
        )
        assertTrue(Letras.letraEsValidaParaPista(letraJaponesa, "カナタハルカ", "RADWIMPS", 355.0))
    }

    @Test fun lrcConCabeceraOTiemposDeOtraCancionSeRechaza() {
        val otra = Letras.Letra(
            sincronizada = "[ti:Other Song]\n[00:10.00]Linea 1\n[03:40.00]Linea 2\n[05:30.00]Linea 3",
            plana = ""
        )
        assertFalse(Letras.letraEsValidaParaPista(otra, "THE NIGHT THE STARS LEFT NO TRAIL", "Artista", 225.0))

        val correcta = Letras.Letra(
            sincronizada = "[ti:THE NIGHT THE STARS LEFT NO TRAIL]\n[00:12.00]Line 1\n[01:50.00]Line 2\n[03:30.00]Line 3",
            plana = ""
        )
        assertTrue(Letras.letraEsValidaParaPista(correcta, "THE NIGHT THE STARS LEFT NO TRAIL", "Artista", 225.0))
    }
}
