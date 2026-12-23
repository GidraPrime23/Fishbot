package com.fishbot

import android.content.Context
import java.io.File

/** p115: хелпер ягод. Копит по каждому кусту: визиты, сборы, неудачи, время бега; хранится в fishbot_helper.txt. */
object BerryHelper {
    private class Stat(var visits: Int = 0, var ok: Int = 0, var miss: Int = 0, var walkMs: Long = 0L)
    private val stats = HashMap<String, Stat>()
    private const val FILE = "fishbot_helper.txt"

    private fun key(x: Double, y: Double) = Math.round(x).toString() + ":" + Math.round(y)

    fun load(c: Context): Int {
        stats.clear()
        try {
            val f = File(c.filesDir, FILE)
            if (f.isFile) for (line in f.readLines()) {
                val p = line.split(' ')
                if (p.size == 5) stats[p[0]] = Stat(p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toLong())
            }
        } catch (e: Throwable) { Quiet.note("BerryHelper.load", e) }
        return stats.size
    }

    /** Надбавка к расстоянию в клетках: чем чаще куст пустой, тем позже к нему идём. Ни один куст не выбрасывается. */
    fun penalty(x: Double, y: Double): Double {
        val s = stats[key(x, y)] ?: return 0.0
        if (s.visits < 2) return 0.0
        return 12.0 * s.miss / s.visits
    }

    fun record(c: Context, x: Double, y: Double, result: String, walk: Long): String {
        val s = stats.getOrPut(key(x, y)) { Stat() }
        // старые визиты постепенно забываются: кусты в игре отрастают
        if (s.visits >= 20) { s.visits /= 2; s.ok /= 2; s.miss /= 2; s.walkMs /= 2 }
        s.visits++
        s.walkMs += walk
        if (result == "collected") s.ok++ else if (result == "empty" || result == "no_pile") s.miss++
        try {
            val out = StringBuilder()
            for ((k, v) in stats) out.append(k).append(' ').append(v.visits).append(' ').append(v.ok).append(' ').append(v.miss).append(' ').append(v.walkMs).append('\n')
            File(c.filesDir, FILE).writeText(out.toString())
        } catch (e: Throwable) { Quiet.note("BerryHelper.save", e) }
        return "visits=" + s.visits + " ok=" + s.ok + " miss=" + s.miss + " avg_walk_ms=" + (s.walkMs / s.visits)
    }
}
