package app.anre.core

import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Фоновые звуки для чтения. Считаются на телефоне, поэтому не занимают места и не требуют сети.
 * Запись замкнута в кольцо: конец плавно переходит в начало, и стыка не слышно.
 */
enum class Ambience {
    RAIN, FIRE, FOREST, SEA;

    fun make(seconds: Int = 40, rate: Int = RATE): ShortArray {
        val fade = rate * 2
        val n = seconds * rate
        val r = Random(ordinal * 7919L + 17)
        val x = FloatArray(n + fade)
        when (this) {
            RAIN -> rain(x, r, rate)
            FIRE -> fire(x, r, rate)
            FOREST -> forest(x, r, rate)
            SEA -> sea(x, r, rate)
        }
        // Хвост накладывается на начало: сумма квадратов постоянна, поэтому громкость на стыке не проваливается.
        for (i in 0 until fade) { val t = i.toDouble() / fade * PI / 2; x[i] = (x[i] * sin(t) + x[n + i] * kotlin.math.cos(t)).toFloat() }
        var peak = 1e-6f
        for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(x[i]))
        var power = 0.0
        for (i in 0 until n) power += x[i].toDouble() * x[i]
        // Все звуки одинаково громкие, но без искажений на пиках.
        val gain = minOf(0.09 / kotlin.math.sqrt(power / n), 0.95 / peak).toFloat()
        return ShortArray(n) { (x[it] * gain * 32767).toInt().coerceIn(-32768, 32767).toShort() }
    }

    private fun rain(x: FloatArray, r: Random, rate: Int) {
        val hiss = Low(6500.0, rate); val body = Low(900.0, rate); val cut = Low(250.0, rate)
        for (i in x.indices) { val w = noise(r); val h = hiss.next(w); x[i] = (h - cut.next(h)) * 0.5f + body.next(w) * 0.9f }
        // Отдельные капли по подоконнику.
        repeat(x.size / rate * 26) { drop(x, r.nextInt(x.size), 900.0 + r.nextDouble() * 2600, 0.012 + r.nextDouble() * 0.02, (0.05 + r.nextDouble().pow(3) * 0.35).toFloat(), rate) }
    }

    private fun fire(x: FloatArray, r: Random, rate: Int) {
        val rumble = Low(130.0, rate); val rumble2 = Low(130.0, rate); val breath = Low(700.0, rate); val sway = Low(0.7, rate)
        for (i in x.indices) { val w = noise(r); val s = 0.7f + sway.next(noise(r)) * 60; x[i] = rumble2.next(rumble.next(w)) * 9f * s.coerceIn(0.3f, 1.4f) + breath.next(w) * 0.12f }
        repeat(x.size / rate * 9) {
            val at = r.nextInt(x.size)
            // Треск идёт короткими очередями.
            repeat(1 + r.nextInt(4)) { k -> crack(x, at + k * (rate / 60 + r.nextInt(rate / 12)), (0.1 + r.nextDouble().pow(4) * 1.3).toFloat(), r, rate) }
        }
    }

    private fun forest(x: FloatArray, r: Random, rate: Int) {
        val wind = Low(500.0, rate); val leaves = Low(3800.0, rate); val low = Low(1200.0, rate); val sway = Low(0.18, rate); val sway2 = Low(0.18, rate)
        for (i in x.indices) {
            val w = noise(r)
            val s = (0.55f + sway2.next(sway.next(noise(r))) * 700).coerceIn(0.15f, 1.3f)
            val l = leaves.next(w)
            x[i] = (wind.next(w) * 1.1f + (l - low.next(l)) * 0.28f) * s
        }
        repeat(x.size / rate / 3) { bird(x, r.nextInt(x.size), r, rate) }
    }

    private fun sea(x: FloatArray, r: Random, rate: Int) {
        val deep = Low(220.0, rate); val foam = Low(3000.0, rate)
        // Волны набегают неровно: два медленных колебания, целое число раз за круг.
        for (i in x.indices) {
            val t = i.toDouble() / rate
            val a = (0.5 + 0.5 * sin(2 * PI * t / 9.7)).pow(2.2) * 0.8 + (0.5 + 0.5 * sin(2 * PI * t / 14.3 + 1.1)).pow(3.0) * 0.5
            val w = noise(r)
            x[i] = (deep.next(w) * (0.9 + a * 1.6) + foam.next(w) * a * 0.75).toFloat()
        }
    }

    private fun drop(x: FloatArray, at: Int, hz: Double, length: Double, loud: Float, rate: Int) {
        val n = (length * 5 * rate).toInt()
        for (i in 0 until n) { if (at + i >= x.size) return; val t = i.toDouble() / rate; x[at + i] += (sin(2 * PI * hz * t) * exp(-t / length)).toFloat() * loud }
    }

    private fun crack(x: FloatArray, at: Int, loud: Float, r: Random, rate: Int) {
        val f = Low(1500 + r.nextDouble() * 4000, rate)
        val fall = 0.0015 + r.nextDouble() * 0.006
        for (i in 0 until (fall * 6 * rate).toInt()) { if (at + i >= x.size) return; x[at + i] += f.next(noise(r)) * exp(-i / (fall * rate)).toFloat() * loud * 2 }
    }

    private fun bird(x: FloatArray, at: Int, r: Random, rate: Int) {
        val base = 2300 + r.nextDouble() * 2200
        val far = (0.03 + r.nextDouble() * 0.07).toFloat()
        var start = at
        repeat(2 + r.nextInt(5)) {
            val length = 0.05 + r.nextDouble() * 0.09
            val slide = (r.nextDouble() - 0.35) * 1400
            var phase = 0.0
            val n = (length * rate).toInt()
            for (i in 0 until n) { if (start + i >= x.size) return; val p = i.toDouble() / n; phase += 2 * PI * (base + slide * p) / rate; x[start + i] += (sin(phase) * sin(PI * p)).toFloat() * far }
            start += n + (rate * (0.04 + r.nextDouble() * 0.09)).toInt()
        }
    }

    private fun noise(r: Random) = r.nextFloat() * 2 - 1

    private class Low(hz: Double, rate: Int) {
        private val k = (1 - exp(-2 * PI * hz / rate)).toFloat()
        private var y = 0f
        fun next(v: Float): Float { y += (v - y) * k; return y }
    }

    companion object { const val RATE = 32_000 }
}
