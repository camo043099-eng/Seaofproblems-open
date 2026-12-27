/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Adaptación de ReChord v1.32.5, 9f867e437995d933cf0aed4cc83610789883eadf.
 * BitChord Project / Kushagra Singh y colaboradores. ReChord, dabestakoh y colaboradores.
 * Vinilo y póster inspirados originalmente por Mochy Music (realidkroo).
 * SOP Open, 26-12-2026. Conversión de Compose a Views, controles y dibujo propios.
 * Ver avisos/ReChord.md y LICENSE.
 */
package app.seaofproblems.plus

import kotlin.math.*

/** RecordGeometry, ReelsGeometry, reelPackFraction, SpeakerArc y posterRimPoint, en unidades de lienzo. */
internal object GeometriaDisco {
    const val RADIO_TORNILLO = .962f
    const val RADIO_ARCO = .915f
    const val RADIO_CONO = .72f
    const val RADIO_TAPA = .33f
    fun arco(p: Float) = 20f + p.coerceIn(0f, 1f) * 145f
    fun borde(alto: Float, fraccion: Float) = alto * (.95f - .33f * fraccion * fraccion)
    fun bobina(progreso: Float): Float {
        val p = progreso.coerceIn(0f, 1f)
        val core2 = .455f * .455f
        val full2 = .93f * .93f
        return sqrt(core2 + (full2 - core2) * (1f - p))
    }
    fun radioCinta(w: Float, bottom: Float): Float {
        var r = minOf(w * .40f, bottom * .5f)
        while (r > w * .18f && hypot(w * .62f, bottom - r * 2) < r * 2.04f) r *= .97f
        return r.coerceAtLeast(0f)
    }
    class Brazo(ancho: Float, alto: Float) {
        val r = minOf(ancho * .703f, alto * .5f)
        val alcance = (r * 1.39f).coerceAtLeast(1f)
        val x = ancho * .895f
        val y = minOf(ancho * .125f, r * 1.6f)
        private val maxDist = alcance + r * (.565f - .02f)
        val centro = maxOf(ancho * .163f, x - sqrt((maxDist * maxDist - (r - y) * (r - y)).coerceAtLeast(0f)))
        private val distancia = hypot(centro - x, r - y)
        private val direccion = atan2(r - y, centro - x)
        fun angulo(p: Float): Float {
            val surco = r * (.952f - .387f * p.coerceIn(0f, 1f))
            val coseno = (alcance * alcance + distancia * distancia - surco * surco) /
                (2f * alcance * distancia).coerceAtLeast(1f)
            return direccion - acos(coseno.coerceIn(-1f, 1f))
        }
    }
}
