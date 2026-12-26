package com.fishbot

import android.content.Context
import java.io.File

/** p115: хелпер ягод. Копит по каждому кусту: визиты, сборы, неудачи, время бега; хранится в fishbot_helper.txt. */
object BerryHelper {
    private class Stat(var visits: Int = 0, var ok: Int = 0, var miss: Int = 0, var walkMs: Long = 0L, var lastAt: Long = 0L, var slow: Double = 1.0)
    private val stats = HashMap<String, Stat>()
    private const val FILE = "fishbot_helper.txt"

    // p119: самообучение. Начальные счётчики отрастания взяты из тестовых логов p116..p118.
    private const val LEARN = "fishbot_learn.txt"
    private var gapMs = 280.0
    private var cps = 5.1
    private val emptyN = intArrayOf(8, 3, 2)   // возраст после сбора: до 3 мин, 3..15 мин, дольше
    private val fullN = intArrayOf(4, 3, 3)
    private var sx = 0
    private var sy = 0
    private var sT = 0L
    private var lastT = 0L

    private fun bucket(age: Long) = if (age < 180000L) 0 else if (age < 900000L) 1 else 2
    private fun pEmpty(b: Int) = emptyN[b].toDouble() / (emptyN[b] + fullN[b])

    /** Порог «стоим»: 2,7 обычного интервала обновления координат на этом телефоне, 750..1200 мс. */
    fun repressMs(): Long = (gapMs * 2.7).toLong().coerceIn(750L, 1200L)

    /** Скорость бега, клеток в секунду (выучена по прямым участкам). */
    fun walkCps(): Double = cps

    /** Вызывается при каждой смене координат на бегу. gap: сколько мс координаты не менялись. */
    fun sample(x: Int, y: Int, now: Long, gap: Long) {
        if (gap in 150L..600L) gapMs = gapMs * 0.95 + gap * 0.05
        if (sT == 0L || now - lastT > 600L || gap > 600L) {
            sx = x; sy = y; sT = now
        } else if (now - sT >= 2000L) {
            val v = Math.hypot((x - sx).toDouble(), (y - sy).toDouble()) * 1000.0 / (now - sT)
            if (v in 4.3..6.0) cps = (cps * 0.9 + v * 0.1).coerceIn(4.6, 5.8)
            sx = x; sy = y; sT = now
        }
        lastT = now
    }

    fun learned(): String = "gap=" + gapMs.toInt() + " repress=" + repressMs() + " cps=" + Math.round(cps * 100) / 100.0 +
        " p_empty=" + Math.round(pEmpty(0) * 100) + "/" + Math.round(pEmpty(1) * 100) + "/" + Math.round(pEmpty(2) * 100)

    private fun loadLearned(c: Context) {
        try {
            val f = File(c.filesDir, LEARN)
            if (!f.isFile) return
            val p = f.readText().trim().split(' ')
            if (p.size == 8) {
                gapMs = p[0].toDouble()
                cps = p[1].toDouble()
                for (i in 0..2) { emptyN[i] = p[2 + i].toInt(); fullN[i] = p[5 + i].toInt() }
            }
        } catch (e: Throwable) { Quiet.note("BerryHelper.loadLearned", e) }
    }

    private fun saveLearned(c: Context) {
        try {
            File(c.filesDir, LEARN).writeText("" + gapMs + " " + cps + " " + emptyN.joinToString(" ") + " " + fullN.joinToString(" "))
        } catch (e: Throwable) { Quiet.note("BerryHelper.saveLearned", e) }
    }

    private fun key(x: Double, y: Double) = Math.round(x).toString() + ":" + Math.round(y)

    fun load(c: Context): Int {
        stats.clear()
        loadLearned(c)
        try {
            val f = File(c.filesDir, FILE)
            if (f.isFile) for (line in f.readLines()) {
                val p = line.split(' ')
                if (p.size >= 5) stats[p[0]] = Stat(p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toLong(),
                    p.getOrNull(5)?.toLongOrNull() ?: 0L, p.getOrNull(6)?.toDoubleOrNull() ?: 1.0)
            }
        } catch (e: Throwable) { Quiet.note("BerryHelper.load", e) }
        return stats.size
    }

    /** p117: надбавка в клетках: медленная дорога, пустой куст, обобран меньше 10 минут назад. Ни один куст не выбрасывается. */
    fun penalty(x: Double, y: Double, dist: Double): Double {
        val s = stats[key(x, y)] ?: return 0.0
        var p = dist * (s.slow - 1.0)
        if (s.visits >= 2) p += 12.0 * s.miss / s.visits
        val age = System.currentTimeMillis() - s.lastAt
        // p119: надбавка по выученной вероятности, что куст ещё не отрос
        if (s.lastAt > 0L && age >= 0L) p += 40.0 * Math.max(0.0, pEmpty(bucket(age)) - pEmpty(2))
        return p
    }

    fun record(c: Context, x: Double, y: Double, result: String, walk: Long, dist: Double): String {
        val s = stats.getOrPut(key(x, y)) { Stat() }
        // старые визиты постепенно забываются: кусты в игре отрастают
        if (s.visits >= 20) { s.visits /= 2; s.ok /= 2; s.miss /= 2; s.walkMs /= 2 }
        s.visits++
        s.walkMs += walk
        // во сколько раз дорога дольше прямой (короткие перегоны не считаем)
        if (dist >= 4.0) s.slow = (s.slow + (walk / (dist * 196.0 + 300.0)).coerceIn(1.0, 2.5)) / 2.0
        // p119: учимся, через сколько после сбора куст снова полный
        val nowMs = System.currentTimeMillis()
        val isEmpty = result == "empty" || result == "no_pile"
        if (s.lastAt > 0L && (isEmpty || result == "collected")) {
            val b = bucket(nowMs - s.lastAt)
            if (isEmpty) emptyN[b]++ else fullN[b]++
            if (emptyN[b] + fullN[b] > 60) { emptyN[b] /= 2; fullN[b] /= 2 }
        }
        if (result == "collected" || (isEmpty && s.lastAt == 0L)) s.lastAt = nowMs
        saveLearned(c)
        if (result == "collected") s.ok++ else if (result == "empty" || result == "no_pile") s.miss++
        try {
            val out = StringBuilder()
            for ((k, v) in stats) out.append(k).append(' ').append(v.visits).append(' ').append(v.ok).append(' ').append(v.miss).append(' ').append(v.walkMs).append(' ').append(v.lastAt).append(' ').append(v.slow).append('\n')
            File(c.filesDir, FILE).writeText(out.toString())
        } catch (e: Throwable) { Quiet.note("BerryHelper.save", e) }
        return "visits=" + s.visits + " ok=" + s.ok + " miss=" + s.miss + " avg_walk_ms=" + (s.walkMs / s.visits) + " slow=" + Math.round(s.slow * 100) / 100.0
    }
}
