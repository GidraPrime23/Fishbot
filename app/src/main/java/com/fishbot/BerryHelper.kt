package com.fishbot

import android.content.Context
import java.io.File

/** p115: хелпер ягод. Копит по каждому кусту: визиты, сборы, неудачи, время бега; хранится в fishbot_helper.txt. */
object BerryHelper {
    private class Stat(var visits: Int = 0, var ok: Int = 0, var miss: Int = 0, var walkMs: Long = 0L, var lastAt: Long = 0L, var slow: Double = 1.0)
    private val stats = HashMap<String, Stat>()
    private const val FILE = "fishbot_helper.txt"

    private fun key(x: Double, y: Double) = Math.round(x).toString() + ":" + Math.round(y)

    fun load(c: Context): Int {
        stats.clear()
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
        if (age >= 0L && age < 600000L) p += 30.0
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
        if (result == "collected" || result == "empty" || result == "no_pile") s.lastAt = System.currentTimeMillis()
        if (result == "collected") s.ok++ else if (result == "empty" || result == "no_pile") s.miss++
        try {
            val out = StringBuilder()
            for ((k, v) in stats) out.append(k).append(' ').append(v.visits).append(' ').append(v.ok).append(' ').append(v.miss).append(' ').append(v.walkMs).append(' ').append(v.lastAt).append(' ').append(v.slow).append('\n')
            File(c.filesDir, FILE).writeText(out.toString())
        } catch (e: Throwable) { Quiet.note("BerryHelper.save", e) }
        return "visits=" + s.visits + " ok=" + s.ok + " miss=" + s.miss + " avg_walk_ms=" + (s.walkMs / s.visits) + " slow=" + Math.round(s.slow * 100) / 100.0
    }
}
