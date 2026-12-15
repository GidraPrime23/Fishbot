package com.fishbot

import android.content.ContentValues
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore

/** Ягоды, p97: дойти до ближайшего куста из списка и остановиться (обход препятствий, ходьба при потере X/Y). Ничего не собирает. */
object BerryFarmFeature : Feature {
    override val id = "berryfarm"
    override val title = "Ягоды: идти к кусту (тест)"
    override val needs = setOf(Need.CAPTURE, Need.TAPS)
    override val defaultOn = false

    @Volatile private var runId = 0
    private val DETOUR = doubleArrayOf(45.0, -45.0, 90.0, -90.0, 135.0, -135.0)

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
            log("START p97 screen=" + w + "x" + h)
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
            var released = false
            var lastEx = ax
            var lastEy = ay
            var lastDist = 0.0
            var winBest = 1e9
            var winT = 0L
            var bestP = 1e9
            var detourN = 0
            var detourUntil = 0L
            var detourAng = 0.0
            var limit = 0L
            var jumps = 0
            var seenT = SystemClock.elapsedRealtime()
            while (runId == my) {
                val f = host.grabFrame()
                var p: IntArray? = null
                var bad = "frame"
                if (f != null) {
                    p = BerryScanFeature.xyAt(f)
                    if (p == null) bad = BerryScanFeature.xyWhy(f)
                }
                val now = SystemClock.elapsedRealtime()
                if (p != null && lastT != 0L) {
                    val max = 8.0 * (now - lastT) / 1000.0 + 4.0
                    if (Math.hypot((p[0] - lastX).toDouble(), (p[1] - lastY).toDouble()) > max && jumps < 3) {
                        log("jump " + p[0] + "," + p[1])
                        jumps++
                        p = null
                        bad = "jump"
                    }
                }
                if (p == null) {
                    fails++
                    val blind = have && lastDist > 25.0 && now - seenT < 4000L
                    log("xy=? " + fails + " " + bad + (if (blind) " blind" else ""))
                    if (blind) {
                        acc.joyMove(ax, ay, lastEx, lastEy, 2, 1200L)
                    } else if (!released) {
                        acc.joyRelease()
                        released = true
                    }
                    if (now - seenT > 10000L) { why = "no_xy"; break }
                    if (limit != 0L && now > limit) { why = "timeout"; break }
                    Thread.sleep(200)
                    continue
                }
                if (fails >= 2) { winT = now; winBest = lastDist }
                fails = 0
                released = false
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
                    winT = now
                    winBest = bd
                    bestP = bd
                    limit = now + Math.min(120000L, (bd / 6.0 * 2000.0).toLong() + 20000L)
                    log("TARGET #" + (bi + 1) + " " + r1(tx) + "," + r1(ty) + " from=" + p[0] + "," + p[1] + " dist=" + r1(bd))
                    host.toast("Иду к кусту #" + (bi + 1) + ", расстояние " + bd.toInt())
                }
                val dx = tx - p[0]
                val dy = ty - p[1]
                val dist = Math.hypot(dx, dy)
                lastDist = dist
                if (dist <= 1.2) { why = "arrived"; log("xy=" + p[0] + "," + p[1] + " dist=" + r1(dist)); break }
                if (dist < bestP - 3.0) { bestP = dist; detourN = 0 }
                var inDetour = now < detourUntil
                if (!inDetour) {
                    if (detourAng != 0.0) { detourAng = 0.0; winT = now; winBest = dist }
                    if (dist < winBest - 0.9) {
                        winBest = dist
                        winT = now
                    } else if (now - winT > 1500L) {
                        if (detourN >= DETOUR.size) { why = "no_progress"; log("xy=" + p[0] + "," + p[1] + " dist=" + r1(dist)); break }
                        detourAng = DETOUR[detourN]
                        detourN++
                        detourUntil = now + 1200L
                        inDetour = true
                        log("DETOUR " + detourN + " ang=" + detourAng.toInt())
                    }
                }
                log("xy=" + p[0] + "," + p[1] + " dist=" + r1(dist) + " dir=" + r1(dx) + "," + r1(dy) + (if (inDetour) " det=" + detourAng.toInt() else ""))
                if (now > limit) { why = "timeout"; break }
                if (runId != my) break
                val a = Math.toRadians(if (inDetour) detourAng else 0.0)
                val rx = dx * Math.cos(a) - dy * Math.sin(a)
                val ry = dx * Math.sin(a) + dy * Math.cos(a)
                val ex = ax + (rx / dist).toFloat() * travel
                val ey = ay - (ry / dist).toFloat() * travel
                lastEx = ex
                lastEy = ey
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
