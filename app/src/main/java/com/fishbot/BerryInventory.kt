package com.fishbot

import android.content.Context
import android.os.SystemClock
import java.io.File

/** p120: быстрый честный счёт красных ягод в инвентаре. Нажимает только «рюкзак» и «закрыть». Координаты для кадра шириной 2712 px. */
object BerryInventory {
    private const val DIGITS = "1111000355762894"
    private val VEC = arrayOf("289720899930017930006930006930006930006930005930236953599999", "989700999900239900008900006900006900006900006900338942999997", "799600999900239900009900005900005900005900005900338953999999", "059990579990999990059990059990059990059990059990579995999999", "059980699997992079990069990039960039970039960039983368079991", "056762699997992069990039990039990039970039960039883369069991", "058980589995993289990069990067990066590066590066593386049970", "588860999995001379000068036681059990013372000066233376599971", "296886699999593010590000597660599993233379000067233376599991", "999999996555993000993000997660555580000069000069555585999990", "788865999999993287990066000066000066000066000066000066000066", "039762589993993020990000597662599996594359590039594359049992", "999960555683000399000399036773068530996000996000998553999998", "039960268683996399996399368773058680996399996399588695039960", "009960258583996099996099338699005599000099000099005595009960", "993099993099993099993099995299999999000099000099000099000097")
    private val ASP = intArrayOf(57, 57, 53, 54, 57, 57, 60, 60, 60, 66, 60, 57, 70, 70, 70, 69)
    private val ICON = intArrayOf(2959658, 3808286, 13927809, 15040375, 12736080, 12146264, 10184799, 2238504, 3090987, 3025450, 3025449, 3025449, 3025449, 8018774, 14842490, 13129040, 12141114, 12468539, 12206644, 11159362, 8404536, 1646108, 3222827, 3025449, 3157035, 3222828, 11035742, 13852499, 12404286, 12009530, 12074542, 11680571, 11159106, 8535363, 3739403, 3544845, 2756110, 3091243, 3420461, 7673621, 12801106, 11877942, 12009528, 12074296, 11748924, 1900544, 16307927, 11153706, 8067077, 12539988, 16766419, 3487278, 9117472, 8268841, 11879481, 11419181, 13126741, 5056805, 16688798, 15100253, 14701642, 10169384, 14766411, 15354950, 14898766, 9783361, 12205880, 12205618, 11746099, 4129024, 14990774, 12145481, 14435137, 14173244, 12932938, 13187123, 15420489, 14700108, 4923686, 10300456, 11091770, 11288627, 3802884, 15175564, 14635595, 13649984, 13714493, 13451835, 13517628, 12992571, 12338749, 4276800, 4262930, 8859432, 9972770, 3145984, 14709106, 14701386, 13977665, 13714493, 13582907, 13386555, 13124413, 12664627, 5129542, 5524811, 5919569, 1179648, 1024, 5509126, 12271664, 13846079, 13517114, 13517627, 12729395, 12665658, 12600127, 5196620, 5196620, 4933448, 5065034, 4670276, 3151123, 11222312, 13518143, 13320764, 13188407, 13321794, 12270902, 8727594, 5459792, 5459792, 5459792, 5459792, 5459792, 5460310, 2752770, 10893104, 11551034, 11746613, 11946052, 9977914, 4145734)

    private fun rr(p: Int) = (p shr 16) and 255
    private fun gg(p: Int) = (p shr 8) and 255
    private fun bb(p: Int) = p and 255
    private fun isRed(p: Int) = rr(p) >= 120 && gg(p) * 100 <= 55 * rr(p) && bb(p) * 100 <= 60 * rr(p)
    private fun isWhite(p: Int): Boolean {
        val mn = minOf(rr(p), gg(p), bb(p))
        return mn >= 165 && maxOf(rr(p), gg(p), bb(p)) - mn <= 60
    }

    private fun at(f: ScanFrame, x: Int, y: Int): Int {
        val s = f.w / 2712.0
        val px = (x * s).toInt().coerceIn(0, f.w - 1)
        val py = (y * s).toInt().coerceIn(0, f.h - 1)
        return f.px[py * f.w + px]
    }

    private fun share(f: ScanFrame, x0: Int, y0: Int, x1: Int, y1: Int, ok: (Int) -> Boolean): Double {
        var n = 0
        var t = 0
        for (y in y0 until y1 step 3) for (x in x0 until x1 step 3) { t++; if (ok(at(f, x, y))) n++ }
        return n.toDouble() / t
    }

    /** Открыт ли инвентарь: шапка окна, тёмная панель и красная кнопка закрытия. */
    fun isOpen(f: ScanFrame): Boolean {
        if (f.px.size < f.w * f.h) return false
        return share(f, 2310, 55, 2375, 115) { p -> rr(p) in 80..190 && rr(p) > gg(p) + 30 && rr(p) > bb(p) + 30 } > 0.12 &&
            share(f, 360, 190, 1400, 215) { p -> rr(p) < 70 && gg(p) < 70 && bb(p) < 85 } > 0.75 &&
            share(f, 1000, 50, 1500, 110) { p -> Math.abs(rr(p) - 71) < 25 && Math.abs(gg(p) - 75) < 25 && Math.abs(bb(p) - 90) < 25 } > 0.75
    }

    private fun score(f: ScanFrame, x: Int, y: Int): Double {
        var sc = 0
        var n = 0
        for (r in 0 until 11) for (c in 0 until 13) {
            val t = ICON[r * 13 + c]
            val p = at(f, x + 4 + 8 * c, y + 4 + 8 * r)
            if (isRed(t)) {
                n++
                sc += (Math.abs(rr(p) - rr(t)) + Math.abs(gg(p) - gg(t)) + Math.abs(bb(p) - bb(t))) / 3
            } else if (isRed(p)) sc += 80
        }
        return sc.toDouble() / maxOf(1, n)
    }

    private fun digit(m: Array<BooleanArray>): Char? {
        val h = m.size
        val w = m[0].size
        val v = IntArray(60)
        for (gy in 0 until 10) {
            val ya = gy * h / 10
            val yb = maxOf(ya + 1, (gy + 1) * h / 10)
            for (gx in 0 until 6) {
                val xa = gx * w / 6
                val xb = maxOf(xa + 1, (gx + 1) * w / 6)
                var n = 0
                for (y in ya until yb) for (x in xa until xb) if (m[y][x]) n++
                v[gy * 6 + gx] = (n * 9.0 / ((yb - ya) * (xb - xa)) + 0.5).toInt()
            }
        }
        val asp = w * 100 / h
        var best = 1e9
        var bd: Char? = null
        for (i in VEC.indices) {
            var d = 0
            for (k in 0 until 60) d += Math.abs(v[k] - (VEC[i][k] - '0'))
            val sc = d / 60.0 + Math.abs(asp - ASP[i]) / 40.0
            if (sc < best) { best = sc; bd = DIGITS[i] }
        }
        return if (best <= 1.4) bd else null
    }

    /** Число под значком; -1, если цифры не разобраны. */
    private fun number(f: ScanFrame, x0: Int, y0: Int): Int {
        val w = 160
        val h = 44
        val m = Array(h) { y -> BooleanArray(w) { x -> isWhite(at(f, x0 - 20 + x, y0 + 70 + y)) } }
        val out = StringBuilder()
        var i = 0
        while (i < w) {
            if ((0 until h).none { m[it][i] }) { i++; continue }
            var j = i
            while (j < w && (0 until h).any { m[it][j] }) j++
            var top = h
            var bot = -1
            for (y in 0 until h) if ((i until j).any { m[y][it] }) { if (y < top) top = y; bot = y }
            if (bot - top + 1 in 18..40 && j - i in 4..26) {
                val g = Array(bot - top + 1) { y -> BooleanArray(j - i) { x -> m[top + y][i + x] } }
                out.append(digit(g) ?: return -1)
            }
            i = j
        }
        return out.toString().toIntOrNull() ?: -1
    }

    /** Сумма всех видимых стопок красных ягод. -1: стопка не найдена на экране, -2: число не прочиталось. */
    fun read(f: ScanFrame): Int {
        var sum = 0
        var found = false
        for (col in 0 until 5) {
            val hits = ArrayList<DoubleArray>()
            var y = 560
            while (y < 1080) {
                for (dx in -6..6 step 3) {
                    val sc = score(f, 400 + 217 * col + dx, y)
                    if (sc < 25.0) hits.add(doubleArrayOf(sc, (400 + 217 * col + dx).toDouble(), y.toDouble()))
                }
                y += 3
            }
            hits.sortBy { it[0] }
            val used = ArrayList<Double>()
            for (hit in hits) {
                if (used.any { Math.abs(it - hit[2]) < 100.0 }) continue
                used.add(hit[2])
                val n = number(f, hit[1].toInt(), hit[2].toInt())
                if (n < 0) return -2
                sum += n
                found = true
            }
        }
        return if (found) sum else -1
    }

    /** p122: тёмная середина экрана: поверх игры открыто окно, даже если шапка не распознана. */
    private fun isDark(f: ScanFrame): Boolean =
        f.px.size >= f.w * f.h && share(f, 407, 183, 2305, 1159) { p -> maxOf(rr(p), gg(p), bb(p)) < 70 } > 0.45

    private fun waitOpen(host: FeatureHost, open: Boolean, ms: Long): ScanFrame? {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            SystemClock.sleep(60L)
            val f = host.grabFrame() ?: continue
            if (isOpen(f) == open) return f
        }
        return null
    }

    /** Открыть, прочитать, закрыть. p122: две раскладки рюкзака; на время счёта панель скрыта. */
    fun count(host: FeatureHost, acc: BotAccessibilityService, w: Int, h: Int, alive: () -> Boolean, log: (String) -> Unit): Int {
        val t0 = SystemClock.elapsedRealtime()
        var res = -3
        try {
            host.setPanelHidden(true)
            SystemClock.sleep(150L)
            val first = host.grabFrame()
            if (first == null) {
                log("INV no_frame " + host.grabWhy())
            } else {
                var open: ScanFrame? = if (isOpen(first)) first else null
                var unknown = false   // после нажатия появилось окно, которое не распознано
                val wasDark = isDark(first)
                val fx = floatArrayOf(0.957f, 0.900f)
                val fy = floatArrayOf(0.919f, 0.903f)
                var i = 0
                while (open == null && !unknown && i < fx.size && alive()) {
                    acc.tap(w * fx[i], h * fy[i])
                    open = waitOpen(host, true, 2500L)
                    if (open == null) {
                        val g = host.grabFrame()
                        unknown = !wasDark && g != null && isDark(g)
                    }
                    log("INV bag layout=" + (i + 1) + " open=" + (open != null) + " unknown_window=" + unknown)
                    i++
                }
                if (open != null && alive()) {
                    SystemClock.sleep(150L)
                    res = read(host.grabFrame() ?: open)
                }
                if (open != null || unknown) {
                    for (attempt in 0..1) {
                        acc.tap(w * 0.8636f, h * 0.0689f)
                        if (open != null) {
                            if (waitOpen(host, false, 1500L) != null) break
                        } else {
                            SystemClock.sleep(700L)
                            val g = host.grabFrame()
                            if (g != null && !isDark(g)) break
                        }
                        log("INV close_retry")
                    }
                }
            }
        } catch (e: Throwable) { Quiet.note("BerryInventory.count", e) }
        finally { host.setPanelHidden(false) }
        log("INV count=" + res + " ms=" + (SystemClock.elapsedRealtime() - t0))
        return res
    }

    fun journal(c: Context, line: String) {
        try {
            val f = File(c.filesDir, "fishbot_journal.txt")
            if (f.length() > 200000L) f.writeText(f.readLines().takeLast(500).joinToString("\n") + "\n")
            f.appendText(line + "\n")
        } catch (e: Throwable) { Quiet.note("BerryInventory.journal", e) }
    }
}
