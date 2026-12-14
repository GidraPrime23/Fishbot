package com.fishbot

import android.content.ContentValues
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore

/** Ягоды, p96: дойти от текущего места до ближайшего куста из списка и остановиться. Ничего не собирает. */
object BerryFarmFeature : Feature {
    override val id = "berryfarm"
    override val title = "Ягоды: идти к кусту (тест)"
    override val needs = setOf(Need.CAPTURE, Need.TAPS)
    override val defaultOn = false

    @Volatile private var runId = 0

    override fun onEnable(host: FeatureHost) {
        host.stopWork()
        val my = ++runId
        val acc = BotAccessibilityService.instance
        if (acc == null) { host.toast("Включите службу спецвозможностей FishBot"); return }
        val (w, h) = host.screenSize()
        if (w < h) { host.toast("Поверните телефон в ландшафт"); return }
        host.toast("Старт через 8 с: закройте меню")
        val th = Thread { walk(host, acc, my, w, h) }
        th.isDaemon = true
        th.start()
    }

    override fun onDisable(host: FeatureHost) {
        runId++
        try { BotAccessibilityService.instance?.joyRelease() } catch (_: Throwable) {}
    }

    private fun r1(v: Double): String = (Math.round(v * 10.0) / 10.0).toString()

    private fun walk(host: FeatureHost, acc: BotAccessibilityService, my: Int, w: Int, h: Int) {
        val sb = StringBuilder()
        val t0 = SystemClock.elapsedRealtime()
        fun log(s: String) { sb.append(SystemClock.elapsedRealtime() - t0).append(' ').append(s).append('\n') }
        var why = "disabled"
        try {
            log("START p96 screen=" + w + "x" + h)
            while (runId == my && SystemClock.elapsedRealtime() - t0 < 8000L) Thread.sleep(50)
            val bushes = BerryScanFeature.bushPoints(host)
            if (bushes.isEmpty()) { why = "no_bushes"; return }
            val ax = 0.160f * w
            val ay = 0.730f * h
            val travel = 0.110f * h * 0.62f
            acc.joyReset()
            var tx = 0.0
            var ty = 0.0
            var have = false
            var lastX = 0
            var lastY = 0
            var lastT = 0L
            var fails = 0
            var best = 1e9
            var bestT = 0L
            var limit = 0L
            var jumps = 0
            var seenT = SystemClock.elapsedRealtime()
            while (runId == my) {
                val f = host.grabFrame()
                var p = if (f == null) null else BerryScanFeature.xyAt(f)
                val now = SystemClock.elapsedRealtime()
                if (p != null && lastT != 0L) {
                    val max = 8.0 * (now - lastT) / 1000.0 + 4.0
                    if (Math.hypot((p[0] - lastX).toDouble(), (p[1] - lastY).toDouble()) > max && jumps < 3) {
                        log("jump " + p[0] + "," + p[1])
                        jumps++
                        p = null
                    }
                }
                if (p == null) {
                    fails++
                    log("xy=? " + fails)
                    if (fails == 2) acc.joyRelease()
                    if (now - seenT > 10000L) { why = "no_xy"; break }
                    if (limit != 0L && now > limit) { why = "timeout"; break }
                    Thread.sleep(200)
                    continue
                }
                if (fails >= 2) bestT = now
                fails = 0
                jumps = 0
                seenT = now
                lastX = p[0]
                lastY = p[1]
                lastT = now
                if (!have) {
                    var bd = 1e9
                    var bi = 0
                    for (i in bushes.indices) {
                        val d = Math.hypot(bushes[i][0] - p[0], bushes[i][1] - p[1])
                        if (d < bd) { bd = d; bi = i }
                    }
                    tx = bushes[bi][0]
                    ty = bushes[bi][1]
                    have = true
                    bestT = now
                    limit = now + Math.min(120000L, (bd / 6.0 * 2000.0).toLong() + 10000L)
                    log("TARGET #" + (bi + 1) + " " + r1(tx) + "," + r1(ty) + " from=" + p[0] + "," + p[1] + " dist=" + r1(bd))
                    host.toast("Иду к кусту #" + (bi + 1) + ", расстояние " + bd.toInt())
                }
                val dx = tx - p[0]
                val dy = ty - p[1]
                val dist = Math.hypot(dx, dy)
                log("xy=" + p[0] + "," + p[1] + " dist=" + r1(dist) + " dir=" + r1(dx) + "," + r1(dy))
                if (dist <= 1.2) { why = "arrived"; break }
                if (dist < best - 1.0) { best = dist; bestT = now }
                if (now - bestT > 4000L) { why = "no_progress"; break }
                if (now > limit) { why = "timeout"; break }
                if (runId != my) break
                val ex = ax + (dx / dist).toFloat() * travel
                val ey = ay - (dy / dist).toFloat() * travel
                if (dist > 4.0) {
                    acc.joyMove(ax, ay, ex, ey, 2, 1200L)
                    Thread.sleep(250)
                } else {
                    acc.joyMove(ax, ay, ex, ey, 2, 200L)
                    Thread.sleep(600)
                }
            }
        } catch (e: Throwable) {
            why = "error"
            log("ERROR " + e)
        } finally {
            if (runId == my) acc.joyRelease()
            log("END why=" + why + " " + acc.joyStats())
            save(host, sb)
            if (runId == my) host.toast("Ходьба окончена: " + why)
        }
    }

    private fun save(host: FeatureHost, sb: StringBuilder) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            val ctx = host.appContext()
            val cv = ContentValues()
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "fishbot_farm_" + System.currentTimeMillis() + ".txt")
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        } catch (_: Throwable) {}
    }
}
