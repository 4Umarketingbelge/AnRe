package app.anre.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Цвета, снятые с обложки (ARGB): тёмный фон, середина и светлый акцент. Надписи на них читаются при любой обложке. */
data class CoverColors(val deep: Int, val mid: Int, val accent: Int) {
    companion object {
        /** [pixels] — уменьшенная обложка: хватает нескольких сотен точек. */
        fun of(pixels: IntArray): CoverColors? {
            if (pixels.isEmpty()) return null
            val weight = FloatArray(HUES)
            val hue = FloatArray(HUES)
            val sat = FloatArray(HUES)
            for (p in pixels) {
                val (h, s, v) = hsv(p)
                // Блёклые и почти чёрные точки ничего не говорят о цвете обложки.
                val w = s * v * (if (s < 0.12f || v < 0.12f) 0.05f else 1f)
                val i = (h / 360 * HUES).toInt().coerceIn(0, HUES - 1)
                weight[i] += w; hue[i] += h * w; sat[i] += s * w
            }
            val main = weight.indices.maxBy { weight[it] }
            if (weight[main] < pixels.size * 0.01f) return CoverColors(rgb(225f, 0.10f, 0.17f), rgb(225f, 0.08f, 0.32f), rgb(38f, 0.25f, 0.88f))
            val h = hue[main] / weight[main]
            val s = sat[main] / weight[main]
            val other = weight.indices.filter { i -> i != main && weight[i] > weight[main] * 0.15f && far(hue[i] / weight[i], h) > 50 }.maxByOrNull { weight[it] }
            val ah = if (other == null) h else hue[other] / weight[other]
            return CoverColors(rgb(h, min(s, 0.62f), 0.17f), rgb(h, min(s, 0.55f), 0.36f), rgb(ah, min(if (other == null) s else sat[other] / weight[other], 0.48f), 0.90f))
        }

        private const val HUES = 18
        private fun far(a: Float, b: Float) = abs(a - b).let { min(it, 360 - it) }

        internal fun hsv(p: Int): Triple<Float, Float, Float> {
            val r = (p shr 16 and 255) / 255f
            val g = (p shr 8 and 255) / 255f
            val b = (p and 255) / 255f
            val hi = max(r, max(g, b))
            val d = hi - min(r, min(g, b))
            val h = when {
                d == 0f -> 0f
                hi == r -> ((g - b) / d + 6) % 6
                hi == g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            } * 60
            return Triple(h, if (hi == 0f) 0f else d / hi, hi)
        }

        internal fun rgb(h: Float, s: Float, v: Float): Int {
            fun f(n: Int): Int { val k = (n + h / 60) % 6; return ((v - v * s * max(0f, min(k, min(4 - k, 1f)))) * 255 + 0.5f).toInt() }
            return 0xFF shl 24 or (f(5) shl 16) or (f(3) shl 8) or f(1)
        }
    }
}
