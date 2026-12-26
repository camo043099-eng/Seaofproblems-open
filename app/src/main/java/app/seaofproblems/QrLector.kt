package app.seaofproblems

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lector propio de códigos QR en Kotlin puro (ISO 18004, versiones 1–10, corrección L/M/Q/H).
 * Sin dependencias externas ni conexión a internet: lee luminancia YUV de cámara o bitmap.
 */
object QrLector {

    private val EXP = IntArray(512)
    private val LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            EXP[i] = x
            LOG[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]
    private fun gfDiv(a: Int, b: Int): Int = if (a == 0) 0 else EXP[(LOG[a] - LOG[b] + 255) % 255]

    private data class SpecEcc(val total: Int, val ec: Int, val b1: Int, val d1: Int, val b2: Int, val d2: Int)

    // Niveles de corrección en formato QR: 1=L, 0=M, 3=Q, 2=H
    private val ECC = mapOf(
        // v1
        (1 to 1) to SpecEcc(26, 7, 1, 19, 0, 0), (1 to 0) to SpecEcc(26, 10, 1, 16, 0, 0),
        (1 to 3) to SpecEcc(26, 13, 1, 13, 0, 0), (1 to 2) to SpecEcc(26, 17, 1, 9, 0, 0),
        // v2
        (2 to 1) to SpecEcc(44, 10, 1, 34, 0, 0), (2 to 0) to SpecEcc(44, 16, 1, 28, 0, 0),
        (2 to 3) to SpecEcc(44, 22, 1, 22, 0, 0), (2 to 2) to SpecEcc(44, 28, 1, 16, 0, 0),
        // v3
        (3 to 1) to SpecEcc(70, 15, 1, 55, 0, 0), (3 to 0) to SpecEcc(70, 26, 1, 44, 0, 0),
        (3 to 3) to SpecEcc(70, 18, 2, 17, 0, 0), (3 to 2) to SpecEcc(70, 22, 2, 13, 0, 0),
        // v4
        (4 to 1) to SpecEcc(100, 20, 1, 80, 0, 0), (4 to 0) to SpecEcc(100, 18, 2, 32, 0, 0),
        (4 to 3) to SpecEcc(100, 26, 2, 24, 0, 0), (4 to 2) to SpecEcc(100, 16, 4, 9, 0, 0),
        // v5
        (5 to 1) to SpecEcc(134, 26, 1, 108, 0, 0), (5 to 0) to SpecEcc(134, 24, 2, 43, 0, 0),
        (5 to 3) to SpecEcc(134, 18, 2, 15, 2, 16), (5 to 2) to SpecEcc(134, 22, 2, 11, 2, 12),
        // v6
        (6 to 1) to SpecEcc(172, 18, 2, 68, 0, 0), (6 to 0) to SpecEcc(172, 16, 4, 27, 0, 0),
        (6 to 3) to SpecEcc(172, 24, 4, 19, 0, 0), (6 to 2) to SpecEcc(172, 28, 4, 15, 0, 0),
        // v7
        (7 to 1) to SpecEcc(196, 20, 2, 78, 0, 0), (7 to 0) to SpecEcc(196, 18, 4, 31, 0, 0),
        (7 to 3) to SpecEcc(196, 18, 2, 14, 4, 15), (7 to 2) to SpecEcc(196, 26, 4, 13, 1, 14),
        // v8
        (8 to 1) to SpecEcc(242, 24, 2, 97, 0, 0), (8 to 0) to SpecEcc(242, 22, 2, 38, 2, 39),
        (8 to 3) to SpecEcc(8 * 0 + 242, 22, 4, 18, 2, 19), (8 to 2) to SpecEcc(242, 26, 4, 14, 2, 15),
        // v9
        (9 to 1) to SpecEcc(292, 30, 2, 116, 0, 0), (9 to 0) to SpecEcc(292, 22, 3, 36, 2, 37),
        (9 to 3) to SpecEcc(292, 20, 4, 16, 4, 17), (9 to 2) to SpecEcc(292, 24, 4, 12, 4, 13),
        // v10
        (10 to 1) to SpecEcc(346, 18, 2, 68, 2, 69), (10 to 0) to SpecEcc(346, 26, 4, 43, 1, 44),
        (10 to 3) to SpecEcc(346, 24, 6, 19, 2, 20), (10 to 2) to SpecEcc(346, 28, 6, 15, 2, 16)
    )

    private val ALIGN = arrayOf(
        intArrayOf(),
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
        intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50)
    )

    private val FORMAT_INFO = Array(32) { raw ->
        var d = raw shl 10
        for (i in 4 downTo 0) {
            if (((d shr (i + 10)) and 1) != 0) d = d xor (0x537 shl i)
        }
        ((raw shl 10) or d) xor 0x5412
    }

    private data class Patron(val x: Float, val y: Float, val mod: Float, var count: Int = 1)

    /** Extrae y decodifica el primer código QR válido a partir de un plano de luminancia [w]×[h]. */
    fun decodificarLuma(luma: ByteArray, w: Int, h: Int): String? {
        if (w < 40 || h < 40 || luma.size < w * h) return null
        val oscuro = binarizar(luma, w, h)
        val patrones = buscarPatrones(oscuro, w, h)
        if (patrones.size < 3) return null

        val top = patrones.sortedByDescending { it.count }.take(8)
        for (i in 0 until top.size) {
            for (j in i + 1 until top.size) {
                for (k in j + 1 until top.size) {
                    val res = intentarTerna(oscuro, w, h, top[i], top[j], top[k])
                    if (res != null) return res
                }
            }
        }
        return null
    }

    private fun binarizar(luma: ByteArray, w: Int, h: Int): BooleanArray {
        val bx = max(1, (w + 7) shr 3)
        val by = max(1, (h + 7) shr 3)
        val medias = IntArray(bx * by)
        for (gy in 0 until by) {
            val y0 = gy * 8
            val y1 = min(h, y0 + 8)
            for (gx in 0 until bx) {
                val x0 = gx * 8
                val x1 = min(w, x0 + 8)
                var sum = 0
                var mn = 255
                var mx = 0
                var cnt = 0
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) {
                        val v = luma[row + x].toInt() and 0xFF
                        sum += v
                        if (v < mn) mn = v
                        if (v > mx) mx = v
                        cnt++
                    }
                }
                val mean = sum / max(1, cnt)
                medias[gy * bx + gx] = if (mx - mn <= 24) (mn / 2) else mean
            }
        }
        val out = BooleanArray(w * h)
        for (gy in 0 until by) {
            val y0 = gy * 8
            val y1 = min(h, y0 + 8)
            val gyA = max(0, min(by - 5, gy - 2))
            for (gx in 0 until bx) {
                val gxA = max(0, min(bx - 5, gx - 2))
                var acc = 0
                for (dy in 0 until 5) {
                    val off = (gyA + dy) * bx + gxA
                    for (dx in 0 until 5) acc += medias[off + dx]
                }
                val thr = acc / 25
                val x0 = gx * 8
                val x1 = min(w, x0 + 8)
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) {
                        out[row + x] = (luma[row + x].toInt() and 0xFF) < thr
                    }
                }
            }
        }
        return out
    }

    private fun proporcionesOk(c: IntArray): Boolean {
        val total = c[0] + c[1] + c[2] + c[3] + c[4]
        if (total < 7) return false
        val u = total / 7f
        val tol = u * 0.55f
        return abs(u - c[0]) < tol && abs(u - c[1]) < tol &&
            abs(3f * u - c[2]) < 3f * tol &&
            abs(u - c[3]) < tol && abs(u - c[4]) < tol
    }

    private fun verificarVertical(osc: BooleanArray, w: Int, h: Int, cy: Int, cx: Int, maxCount: Int, origTotal: Int): Float? {
        val s = IntArray(5)
        var i = cy
        while (i >= 0 && osc[i * w + cx]) { s[2]++; i-- }
        if (i < 0) return null
        while (i >= 0 && !osc[i * w + cx] && s[1] <= maxCount) { s[1]++; i-- }
        if (i < 0 || s[1] > maxCount) return null
        while (i >= 0 && osc[i * w + cx] && s[0] <= maxCount) { s[0]++; i-- }
        if (s[0] > maxCount) return null

        i = cy + 1
        while (i < h && osc[i * w + cx]) { s[2]++; i++ }
        if (i == h) return null
        while (i < h && !osc[i * w + cx] && s[3] <= maxCount) { s[3]++; i++ }
        if (i == h || s[3] > maxCount) return null
        while (i < h && osc[i * w + cx] && s[4] <= maxCount) { s[4]++; i++ }
        if (s[4] > maxCount) return null

        val tot = s[0] + s[1] + s[2] + s[3] + s[4]
        if (5 * abs(tot - origTotal) >= 2 * origTotal) return null
        return if (proporcionesOk(s)) (i - s[4] - s[3] - s[2] / 2f) else null
    }

    private fun verificarHorizontal(osc: BooleanArray, w: Int, cy: Int, cx: Int, maxCount: Int, origTotal: Int): Float? {
        val s = IntArray(5)
        val row = cy * w
        var j = cx
        while (j >= 0 && osc[row + j]) { s[2]++; j-- }
        if (j < 0) return null
        while (j >= 0 && !osc[row + j] && s[1] <= maxCount) { s[1]++; j-- }
        if (j < 0 || s[1] > maxCount) return null
        while (j >= 0 && osc[row + j] && s[0] <= maxCount) { s[0]++; j-- }
        if (s[0] > maxCount) return null

        j = cx + 1
        while (j < w && osc[row + j]) { s[2]++; j++ }
        if (j == w) return null
        while (j < w && !osc[row + j] && s[3] <= maxCount) { s[3]++; j++ }
        if (j == w || s[3] > maxCount) return null
        while (j < w && osc[row + j] && s[4] <= maxCount) { s[4]++; j++ }
        if (s[4] > maxCount) return null

        val tot = s[0] + s[1] + s[2] + s[3] + s[4]
        if (5 * abs(tot - origTotal) >= 2 * origTotal) return null
        return if (proporcionesOk(s)) (j - s[4] - s[3] - s[2] / 2f) else null
    }

    private fun buscarPatrones(osc: BooleanArray, w: Int, h: Int): List<Patron> {
        val res = ArrayList<Patron>()
        val step = max(1, min(h, w) / 180)
        val s = IntArray(5)
        var y = step
        while (y < h) {
            s.fill(0)
            var state = 0
            val row = y * w
            for (x in 0 until w) {
                if (osc[row + x]) {
                    if ((state and 1) == 1) state++
                    s[state]++
                } else {
                    if ((state and 1) == 0) {
                        if (state == 4) {
                            if (proporcionesOk(s)) {
                                registrarSiValido(osc, w, h, res, s, x, y)
                                state = 3
                                s[0] = s[2]; s[1] = s[3]; s[2] = s[4]; s[3] = 1; s[4] = 0
                                continue
                            } else {
                                s[0] = s[2]; s[1] = s[3]; s[2] = s[4]; s[3] = 1; s[4] = 0
                                state = 3
                                continue
                            }
                        } else {
                            state++
                            s[state]++
                        }
                    } else {
                        s[state]++
                    }
                }
            }
            if (proporcionesOk(s)) registrarSiValido(osc, w, h, res, s, w, y)
            y += step
        }
        return res
    }

    private fun registrarSiValido(osc: BooleanArray, w: Int, h: Int, lista: MutableList<Patron>, s: IntArray, xFin: Int, y: Int) {
        val tot = s[0] + s[1] + s[2] + s[3] + s[4]
        var cx = xFin - s[4] - s[3] - s[2] / 2f
        val cy = verificarVertical(osc, w, h, y, cx.toInt(), s[2], tot) ?: return
        cx = verificarHorizontal(osc, w, cy.toInt(), cx.toInt(), s[2], tot) ?: return
        val mod = tot / 7f
        for (p in lista) {
            if (abs(p.y - cy) < mod * 1.5f && abs(p.x - cx) < mod * 1.5f && abs(p.mod - mod) <= max(1f, p.mod * 0.35f)) {
                val n = p.count + 1
                lista[lista.indexOf(p)] = Patron((p.x * p.count + cx) / n, (p.y * p.count + cy) / n, (p.mod * p.count + mod) / n, n)
                return
            }
        }
        lista.add(Patron(cx, cy, mod, 1))
    }

    private fun intentarTerna(osc: BooleanArray, w: Int, h: Int, p1: Patron, p2: Patron, p3: Patron): String? {
        val d12 = hypot((p1.x - p2.x).toDouble(), (p1.y - p2.y).toDouble())
        val d23 = hypot((p2.x - p3.x).toDouble(), (p2.y - p3.y).toDouble())
        val d13 = hypot((p1.x - p3.x).toDouble(), (p1.y - p3.y).toDouble())

        // El vértice opuesto al lado más largo es el superior-izquierdo (TL)
        var tl: Patron
        var b1: Patron
        var b2: Patron
        when {
            d23 >= d12 && d23 >= d13 -> { tl = p1; b1 = p2; b2 = p3 }
            d13 >= d12 && d13 >= d23 -> { tl = p2; b1 = p1; b2 = p3 }
            else -> { tl = p3; b1 = p1; b2 = p2 }
        }
        // Orientación: en coordenadas de pantalla (x→, y↓), (TR - TL) × (BL - TL) > 0
        val cross = (b1.x - tl.x) * (b2.y - tl.y) - (b1.y - tl.y) * (b2.x - tl.x)
        val bl: Patron
        val tr: Patron
        if (cross > 0f) { tr = b1; bl = b2 } else { tr = b2; bl = b1 }

        val distTop = hypot((tr.x - tl.x).toDouble(), (tr.y - tl.y).toDouble())
        val distLeft = hypot((bl.x - tl.x).toDouble(), (bl.y - tl.y).toDouble())
        if (distTop < 20.0 || distLeft < 20.0) return null
        if (abs(distTop - distLeft) > max(distTop, distLeft) * 0.25) return null

        val modEst = (tl.mod + tr.mod + bl.mod) / 3.0
        val dimEst = (((distTop + distLeft) / 2.0) / modEst + 7.0).roundToInt()
        val verEst = ((dimEst - 17) / 4.0).roundToInt().coerceIn(1, 10)

        for (v in listOf(verEst, verEst - 1, verEst + 1).distinct()) {
            if (v !in 1..10) continue
            val n = 17 + 4 * v
            // Estimación inicial de la 4ta esquina por paralelogramo (o patrón de alineación en (n-6.5, n-6.5))
            val estAx = tr.x + bl.x - tl.x
            val estAy = tr.y + bl.y - tl.y
            val cor = if (v >= 2) {
                val cToBottomRight = 3.0f / (n - 7)
                val alignEstX = estAx - (estAx - tl.x) * 0f
                // Centro teórico del patrón de alineación: (n - 6.5, n - 6.5) mientras los finders están en 3.5 y n - 3.5
                val scale = (n - 10f) / (n - 7f)
                val ax = tl.x + (estAx - tl.x) * scale
                val ay = tl.y + (estAy - tl.y) * scale
                val hallado = buscarAlineacion(osc, w, h, ax, ay, modEst.toFloat())
                if (hallado != null) {
                    val m = homografia(
                        3.5f, 3.5f, tl.x, tl.y,
                        n - 3.5f, 3.5f, tr.x, tr.y,
                        3.5f, n - 3.5f, bl.x, bl.y,
                        n - 6.5f, n - 6.5f, hallado.first, hallado.second
                    )
                    if (m != null) decodificarConHomografia(osc, w, h, n, v, m)?.let { return it }
                }
                cToBottomRight
            } else 0f
            if (cor >= 0f) {
                val m = homografia(
                    3.5f, 3.5f, tl.x, tl.y,
                    n - 3.5f, 3.5f, tr.x, tr.y,
                    3.5f, n - 3.5f, bl.x, bl.y,
                    n - 3.5f, n - 3.5f, estAx, estAy
                )
                if (m != null) decodificarConHomografia(osc, w, h, n, v, m)?.let { return it }
            }
        }
        return null
    }

    private fun buscarAlineacion(osc: BooleanArray, w: Int, h: Int, ax: Float, ay: Float, mod: Float): Pair<Float, Float>? {
        val radio = (mod * 4.5f).roundToInt().coerceIn(4, 50)
        val yMin = max(2, ay.roundToInt() - radio)
        val yMax = min(h - 3, ay.roundToInt() + radio)
        val xMin = max(2, ax.roundToInt() - radio)
        val xMax = min(w - 3, ax.roundToInt() + radio)
        for (y in yMin..yMax) {
            var estado = 0
            val s = IntArray(3)
            for (x in xMin..xMax) {
                val d = osc[y * w + x]
                when (estado) {
                    0 -> if (!d) s[0]++ else if (s[0] > 0) { estado = 1; s[1] = 1 }
                    1 -> if (d) s[1]++ else {
                        estado = 2; s[2] = 1
                    }
                    2 -> if (!d) s[2]++ else {
                        if (s[0] >= 1 && s[1] >= 1 && s[2] >= 1) {
                            val tot = s[0] + s[1] + s[2]
                            val u = tot / 3f
                            if (abs(u - mod) < mod * 0.6f && abs(s[0] - s[1]) <= max(2, s[1])) {
                                val cx = x - s[2] - s[1] / 2f
                                return cx to y.toFloat()
                            }
                        }
                        s[0] = s[2]; s[1] = 1; s[2] = 0; estado = 1
                    }
                }
            }
        }
        return null
    }

    private fun homografia(
        u0: Float, v0: Float, x0: Float, y0: Float,
        u1: Float, v1: Float, x1: Float, y1: Float,
        u2: Float, v2: Float, x2: Float, y2: Float,
        u3: Float, v3: Float, x3: Float, y3: Float
    ): FloatArray? {
        // Resuelve matriz 8x8 para [a, b, c, d, e, f, g, h] tal que x=(au+bv+c)/(gu+hv+1), y=(du+ev+f)/(gu+hv+1)
        val pts = arrayOf(
            floatArrayOf(u0, v0, x0, y0), floatArrayOf(u1, v1, x1, y1),
            floatArrayOf(u2, v2, x2, y2), floatArrayOf(u3, v3, x3, y3)
        )
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val u = pts[i][0].toDouble(); val v = pts[i][1].toDouble()
            val x = pts[i][2].toDouble(); val y = pts[i][3].toDouble()
            val r0 = 2 * i; val r1 = r0 + 1
            a[r0][0] = u; a[r0][1] = v; a[r0][2] = 1.0; a[r0][6] = -u * x; a[r0][7] = -v * x; a[r0][8] = x
            a[r1][3] = u; a[r1][4] = v; a[r1][5] = 1.0; a[r1][6] = -u * y; a[r1][7] = -v * y; a[r1][8] = y
        }
        for (col in 0 until 8) {
            var piv = col
            for (r in col + 1 until 8) if (abs(a[r][col]) > abs(a[piv][col])) piv = r
            if (abs(a[piv][col]) < 1e-9) return null
            val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp
            val div = a[col][col]
            for (c in col..8) a[col][c] /= div
            for (r in 0 until 8) {
                if (r == col) continue
                val fac = a[r][col]
                for (c in col..8) a[r][c] -= fac * a[col][c]
            }
        }
        return FloatArray(8) { i -> a[i][8].toFloat() }
    }

    private fun decodificarConHomografia(osc: BooleanArray, w: Int, h: Int, n: Int, ver: Int, hm: FloatArray): String? {
        val mat = Array(n) { r ->
            IntArray(n) { c ->
                val u = c + 0.5f
                val v = r + 0.5f
                val den = hm[6] * u + hm[7] * v + 1f
                if (abs(den) < 1e-6f) return null
                val ix = ((hm[0] * u + hm[1] * v + hm[2]) / den).roundToInt()
                val iy = ((hm[3] * u + hm[4] * v + hm[5]) / den).roundToInt()
                if (ix !in 0 until w || iy !in 0 until h) return null
                if (osc[iy * w + ix]) 1 else 0
            }
        }

        // Lee copia 1 de formato (alrededor de TL) y copia 2 (TR + BL)
        var fmtA = 0
        for (c in 0..5) fmtA = (fmtA shl 1) or mat[8][c]
        fmtA = (fmtA shl 1) or mat[8][7]
        fmtA = (fmtA shl 1) or mat[8][8]
        fmtA = (fmtA shl 1) or mat[7][8]
        for (r in 5 downTo 0) fmtA = (fmtA shl 1) or mat[r][8]

        var fmtB = 0
        for (r in (n - 1) downTo (n - 7)) fmtB = (fmtB shl 1) or mat[r][8]
        for (c in (n - 8) until n) fmtB = (fmtB shl 1) or mat[8][c]

        val fmtRaw = decodificarFormato(fmtA, fmtB) ?: return null
        val ecBits = (fmtRaw shr 3) and 3
        val maskId = fmtRaw and 7
        val spec = ECC[ver to ecBits] ?: return null

        val func = Array(n) { BooleanArray(n) }
        fun marcar(r0: Int, c0: Int, hh: Int, ww: Int) {
            for (r in max(0, r0) until min(n, r0 + hh)) {
                for (c in max(0, c0) until min(n, c0 + ww)) func[r][c] = true
            }
        }
        marcar(0, 0, 9, 9)
        marcar(0, n - 8, 9, 8)
        marcar(n - 8, 0, 8, 9)
        for (i in 0 until n) { func[6][i] = true; func[i][6] = true }
        func[n - 8][8] = true
        if (ver >= 7) { marcar(0, n - 11, 6, 3); marcar(n - 11, 0, 3, 6) }
        val ap = ALIGN[ver]
        for (ar in ap) for (ac in ap) {
            if ((ar == 6 && ac == 6) || (ar == 6 && ac == n - 7) || (ar == n - 7 && ac == 6)) continue
            marcar(ar - 2, ac - 2, 5, 5)
        }

        fun enmascarado(r: Int, c: Int): Boolean = when (maskId) {
            0 -> (r + c) % 2 == 0
            1 -> r % 2 == 0
            2 -> c % 3 == 0
            3 -> (r + c) % 3 == 0
            4 -> (r / 2 + c / 3) % 2 == 0
            5 -> ((r * c) % 2) + ((r * c) % 3) == 0
            6 -> (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
            else -> (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
        }

        val bits = IntArray(spec.total * 8)
        var bIdx = 0
        var c = n - 1
        var arriba = true
        while (c > 0 && bIdx < bits.size) {
            if (c == 6) c--
            val rows = if (arriba) (n - 1 downTo 0) else (0 until n)
            for (r in rows) {
                for (cc in intArrayOf(c, c - 1)) {
                    if (!func[r][cc] && bIdx < bits.size) {
                        bits[bIdx++] = mat[r][cc] xor (if (enmascarado(r, cc)) 1 else 0)
                    }
                }
            }
            c -= 2
            arriba = !arriba
        }
        if (bIdx < bits.size) return null

        val cws = IntArray(spec.total) { i ->
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[i * 8 + b]
            v
        }

        val dataLens = IntArray(spec.b1 + spec.b2) { idx -> if (idx < spec.b1) spec.d1 else spec.d2 }
        val numBlk = dataLens.size
        val blocks = Array(numBlk) { idx -> IntArray(dataLens[idx] + spec.ec) }
        var p = 0
        val maxD = dataLens.max()
        for (col in 0 until maxD) for (bi in 0 until numBlk) {
            if (col < dataLens[bi]) blocks[bi][col] = cws[p++]
        }
        for (col in 0 until spec.ec) for (bi in 0 until numBlk) {
            blocks[bi][dataLens[bi] + col] = cws[p++]
        }

        val decoded = ArrayList<Int>(spec.b1 * spec.d1 + spec.b2 * spec.d2)
        for (bi in 0 until numBlk) {
            val d = rsDecode(blocks[bi], spec.ec) ?: return null
            for (byte in d) decoded.add(byte)
        }
        return parsearDatos(decoded, ver)
    }

    private fun decodificarFormato(a: Int, b: Int): Int? {
        var mejor = -1
        var distMejor = 4
        for (idx in 0 until 32) {
            val pat = FORMAT_INFO[idx]
            val da = Integer.bitCount(a xor pat)
            if (da < distMejor) { distMejor = da; mejor = idx }
            val db = Integer.bitCount(b xor pat)
            if (db < distMejor) { distMejor = db; mejor = idx }
        }
        return if (mejor >= 0) mejor else null
    }

    private fun polyEval(p: IntArray, x: Int): Int {
        var y = p[0]
        for (i in 1 until p.size) y = gfMul(y, x) xor p[i]
        return y
    }

    private fun rsDecode(msg: IntArray, nsym: Int): IntArray? {
        val synd = IntArray(nsym) { i -> polyEval(msg, EXP[i]) }
        if (synd.all { it == 0 }) return msg.copyOf(msg.size - nsym)

        var errLoc = intArrayOf(1)
        var oldLoc = intArrayOf(1)
        for (i in 0 until nsym) {
            var delta = synd[i]
            for (j in 1 until errLoc.size) delta = delta xor gfMul(errLoc[errLoc.size - 1 - j], synd[i - j])
            oldLoc = oldLoc + 0
            if (delta != 0) {
                if (oldLoc.size > errLoc.size) {
                    val newLoc = IntArray(oldLoc.size) { gfMul(oldLoc[it], delta) }
                    val invD = gfDiv(1, delta)
                    oldLoc = IntArray(errLoc.size) { gfMul(errLoc[it], invD) }
                    errLoc = newLoc
                }
                for (j in oldLoc.indices) {
                    errLoc[errLoc.size - 1 - j] = errLoc[errLoc.size - 1 - j] xor gfMul(oldLoc[oldLoc.size - 1 - j], delta)
                }
            }
        }
        val errs = errLoc.size - 1
        if (errs * 2 > nsym || errs == 0) return null

        val errPos = ArrayList<Int>(errs)
        val n = msg.size
        for (i in 0 until n) {
            if (polyEval(errLoc, EXP[(255 - i) % 255]) == 0) errPos.add(n - 1 - i)
        }
        if (errPos.size != errs) return null

        val errLocAsc = errLoc.reversedArray()
        val omega = IntArray(nsym) { i ->
            var s = 0
            for (j in 0 until min(i + 1, errLocAsc.size)) s = s xor gfMul(synd[i - j], errLocAsc[j])
            s
        }
        val res = msg.copyOf()
        for (pos in errPos) {
            val xiInv = EXP[(255 - ((n - 1 - pos) % 255)) % 255]
            var num = 0
            var xp = 1
            for (c in omega) { num = num xor gfMul(c, xp); xp = gfMul(xp, xiInv) }
            var den = 0
            xp = 1
            val xiInv2 = gfMul(xiInv, xiInv)
            var j = 1
            while (j < errLocAsc.size) {
                den = den xor gfMul(errLocAsc[j], xp)
                xp = gfMul(xp, xiInv2)
                j += 2
            }
            if (den == 0) return null
            val xi = EXP[(n - 1 - pos) % 255]
            res[pos] = res[pos] xor gfMul(xi, gfDiv(num, den))
        }
        for (i in 0 until nsym) if (polyEval(res, EXP[i]) != 0) return null
        return res.copyOf(n - nsym)
    }

    private fun parsearDatos(bytes: List<Int>, ver: Int): String? {
        val db = IntArray(bytes.size * 8)
        for (i in bytes.indices) for (b in 0 until 8) db[i * 8 + b] = (bytes[i] shr (7 - b)) and 1
        var pos = 0
        fun leer(k: Int): Int {
            if (pos + k > db.size) return -1
            var v = 0
            repeat(k) { v = (v shl 1) or db[pos++] }
            return v
        }
        val alnum = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
        val sb = StringBuilder()
        while (pos + 4 <= db.size) {
            when (val mode = leer(4)) {
                0 -> break
                1 -> { // Numérico
                    val cnt = leer(if (ver <= 9) 10 else 12)
                    if (cnt < 0) return null
                    var rem = cnt
                    while (rem >= 3) { val v = leer(10); if (v < 0) return null; sb.append(v.toString().padStart(3, '0')); rem -= 3 }
                    if (rem == 2) { val v = leer(7); if (v < 0) return null; sb.append(v.toString().padStart(2, '0')) }
                    if (rem == 1) { val v = leer(4); if (v < 0) return null; sb.append(v.toString()) }
                }
                2 -> { // Alfanumérico
                    val cnt = leer(if (ver <= 9) 9 else 11)
                    if (cnt < 0) return null
                    var rem = cnt
                    while (rem >= 2) {
                        val v = leer(11); if (v < 0) return null
                        sb.append(alnum[v / 45]).append(alnum[v % 45]); rem -= 2
                    }
                    if (rem == 1) { val v = leer(6); if (v < 0) return null; sb.append(alnum[v]) }
                }
                4 -> { // Bytes (UTF-8)
                    val cnt = leer(if (ver <= 9) 8 else 16)
                    if (cnt < 0) return null
                    val raw = ByteArray(cnt) {
                        val b = leer(8); if (b < 0) return null; b.toByte()
                    }
                    sb.append(String(raw, Charsets.UTF_8))
                }
                7 -> { // ECI
                    val b = leer(8); if (b < 0) return null
                    if ((b and 0x80) != 0 && leer(8) < 0) return null
                }
                else -> return null
            }
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }
}
