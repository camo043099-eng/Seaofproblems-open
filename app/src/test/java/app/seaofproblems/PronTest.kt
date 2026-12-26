package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File

class PronTest {
    @Before fun f() { Pronunciacion.fuente = { n -> File("src/main/assets/pron/$n").takeIf { it.exists() }?.inputStream() } }
    private fun p(l: String, c: Boolean = false) = Pronunciacion.linea(l, c)

    @Test fun muestras() {
        val ls = listOf("मैं तुमसे प्यार करता हूँ", "राम कमल लड़की ज़िंदगी सत्य क्षमा", "我爱你 中国 银行 重要 长大", "你好嗎 我哋一齊去", "ਮੈਂ ਤੈਨੂੰ ਪਿਆਰ ਕਰਦਾ ਹਾਂ ਪੰਜਾਬ", "நான் உன்னை காதலிக்கிறேன் தமிழ்",
            "నేను నిన్ను ప్రేమిస్తున్నాను", "ما أحبك في الليل يا حبيبي", "میں تم سے پیار کرتا ہوں", "আমি তোমাকে ভালোবাসি", "สวัสดีครับ ฉันรักคุณ ประเทศไทย", "Я люблю тебя, щука", "Σ'αγαπώ γειά σου ουρανός μπαίνω",
            "ನಾನು ನಿನ್ನನ್ನು ಪ್ರೀತಿಸುತ್ತೇನೆ", "ഞാൻ നിന്നെ സ്നേഹിക്കുന്നു", "Hello mundo", "こんにちは 世界")
        File("build/pron_out.txt").writeText(ls.joinToString("\n") { l -> l + "  =>  " + p(l, l.contains("哋")) }, Charsets.UTF_8)
        assertEquals("rām", p("राम"))
    }
}
