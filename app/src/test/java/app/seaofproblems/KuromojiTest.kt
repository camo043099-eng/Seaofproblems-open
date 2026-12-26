package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Test

/** E-034: lectura del japonés con kanji (diccionario sin red). */
class KuromojiTest {
    private val casos = linkedMapOf(
        "君の名は" to "kimi no na wa",
        "今日は雨が降っている" to "kyō wa ame ga futte iru",
        "夢を追いかけて" to "yume o oikakete",
        "東京の空へ" to "tōkyō no sora e",
        "愛してる" to "aishiteru",
        "心が叫んでいる" to "kokoro ga sakende iru",
        "一人じゃない" to "hitori janai",
        "二人で歩こう" to "futari de arukou",
        "言ってた" to "itteta",
        "やっとく" to "yattoku",
        "生きていく" to "ikite iku",
        "涙を拭いて" to "namida o fuite",
        "空っぽの世界" to "karappo no sekai",
        "行こう" to "ikou",
    )

    @Test fun leeLineasJaponesas() {
        val r = Letras.pronunciacionDeLetra(casos.keys.toList())
        casos.values.zip(r).forEach { (esperado, obtenido) -> assertEquals(esperado, obtenido) }
    }
}
