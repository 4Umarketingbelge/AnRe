package app.anre.core

import org.junit.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoverColorsTest {
    private fun light(c: Int) = CoverColors.hsv(c).third

    @Test fun takesTheMainHue() {
        val red = List(300) { 0xFFC02020.toInt() } + List(60) { 0xFF2040C0.toInt() } + List(200) { 0xFF101010.toInt() }
        val c = assertNotNull(CoverColors.of(red.toIntArray()))
        assertTrue(CoverColors.hsv(c.deep).first.let { it < 15 || it > 345 })
        assertTrue(CoverColors.hsv(c.accent).first in 210f..240f, "второй по важности цвет становится акцентом")
    }

    /** Надписи поверх фона читаются при любой обложке: фон всегда тёмный, акцент всегда светлый. */
    @Test fun staysReadable() {
        val r = Random(5)
        repeat(300) {
            val base = r.nextInt()
            val c = assertNotNull(CoverColors.of(IntArray(200) { if (r.nextInt(4) == 0) r.nextInt() else base }))
            assertTrue(light(c.deep) < 0.2f && light(c.mid) < 0.4f && light(c.accent) > 0.85f)
        }
        for (flat in listOf(0xFF000000, 0xFFFFFFFF, 0xFF808080)) assertNotNull(CoverColors.of(IntArray(100) { flat.toInt() }))
        assertNull(CoverColors.of(IntArray(0)))
    }

    @Test fun colorsConvertBothWays() {
        val r = Random(1)
        repeat(1000) {
            val c = r.nextInt() or (0xFF shl 24)
            val (h, s, v) = CoverColors.hsv(c)
            val d = CoverColors.rgb(h, s, v)
            for (shift in listOf(0, 8, 16)) assertTrue(kotlin.math.abs((c shr shift and 255) - (d shr shift and 255)) <= 1)
        }
        assertEquals(0xFFFF0000.toInt(), CoverColors.rgb(0f, 1f, 1f))
    }
}
