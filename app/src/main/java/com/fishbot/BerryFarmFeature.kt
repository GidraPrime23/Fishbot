package com.fishbot

import android.content.ContentValues
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore

/**
 * Ягоды, p98: дойти до ближайшего куста, наступить на него, понаблюдать, подобрать упавшие ягоды.
 * Лог fishbot_farm_<stamp>.txt и кадры fishbot_scan_<stamp>_fN.png (+ _fN_xy.png) в «Загрузках».
 */
object BerryFarmFeature : Feature {
    override val id = "berryfarm"
    override val title = "Ягоды: куст и сбор (тест)"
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
        val th = Thread { session(host, acc, my, w, h) }
        th.isDaemon = true
        th.start()
    }

    override fun onDisable(host: FeatureHost) {
        runId++
        try { BotAccessibilityService.instance?.joyRelease() } catch (_: Throwable) {}
    }

    private class Run(val host: FeatureHost, val acc: BotAccessibilityService, val w: Int, val h: Int, val alive: () -> Boolean) {
        val sb = StringBuilder()
        val t0 = SystemClock.elapsedRealtime()
        val stamp = System.currentTimeMillis()
        val ax = 0.160f * w
        val ay = 0.730f * h
        val travel = 0.110f * h * 0.62f
        var curX = 0
        var curY = 0
        var haveXy = false
        var lastX = 0
        var lastY = 0
        var lastT = 0L
        var seenT = SystemClock.elapsedRealtime()
        var fails = 0
        var jumps = 0
        var failWhy = ""
        var frame: ScanFrame? = null
        var lastEx = 0f
        var lastEy = 0f
        var pngN = 0
        var ticks = 0

        fun log(s: String) { sb.append(SystemClock.elapsedRealtime() - t0).append(' ').append(s).append('\n') }

        fun r1(v: Double): String = if (v.isNaN()) "?" else (Math.round(v * 10.0) / 10.0).toString()

        fun tick(): Boolean {
            ticks++
            val f = host.grabFrame()
            frame = f
            var p: IntArray? = null
            var bad = "frame " + host.grabWhy()
            if (f != null) {
                p = BerryScanFeature.xyAt(f)
                if (p == null) bad = BerryScanFeature.xyWhy(f)
            }
            val now = SystemClock.elapsedRealtime()
            if (p != null && lastT != 0L) {
                val mx = 8.0 * (now - lastT) / 1000.0 + 4.0
                if (Math.hypot((p[0] - lastX).toDouble(), (p[1] - lastY).toDouble()) > mx && jumps < 3) {
                    log("jump " + p[0] + "," + p[1] + " last=" + lastX + "," + lastY)
                    jumps++
                    p = null
                    bad = "jump"
                }
            }
            if (p == null) {
                fails++
                haveXy = false
                failWhy = bad
                return false
            }
            fails = 0
            jumps = 0
            failWhy = ""
            seenT = now
            lastX = p[0]
            lastY = p[1]
            lastT = now
            curX = p[0]
            curY = p[1]
            haveXy = true
            return true
        }

        fun scene(tag: String): List<BerryScanFeature.SceneItem> {
            val f = frame ?: return emptyList<BerryScanFeature.SceneItem>()
            val t1 = SystemClock.elapsedRealtime()
            var items: List<BerryScanFeature.SceneItem> = emptyList()
            try {
                items = BerryScanFeature.scene(f, curX, curY, haveXy)
            } catch (e: Throwable) {
                log("scene_error " + e)
            }
            log("SCENE " + tag + " xy=" + (if (haveXy) curX.toString() + "," + curY else "?") + " n=" + items.size + " ms=" + (SystemClock.elapsedRealtime() - t1))
            for (si in items) log("  " + si.kind + " world=" + r1(si.wx) + "," + r1(si.wy) + " " + si.info)
            return items
        }

        fun dump(tag: String) {
            val f = frame ?: return
            if (pngN >= 16) { log("PNG skipped (limit) tag=" + tag); return }
            val n = pngN++
            log("PNG fi=" + n + " tag=" + tag + " file=fishbot_scan_" + stamp + "_f" + n + ".png (+_f" + n + "_xy.png)")
            BerryScanFeature.dumpFrame(host, f, n, stamp) { s -> log(s) }
            frame = null
        }

        fun sendDir(dx: Double, dy: Double, hold: Long) {
            val len = Math.hypot(dx, dy)
            if (len < 1e-6) return
            val ex = ax + (dx / len).toFloat() * travel
            val ey = ay - (dy / len).toFloat() * travel
            lastEx = ex
            lastEy = ey
            acc.joyMove(ax, ay, ex, ey, 2, hold)
        }

        fun goTo(tx: Double, ty: Double, stopDist: Double, maxMs: Long, tag: String): String {
            val tStart = SystemClock.elapsedRealtime()
            var winBest = 1e9
            var winT = tStart
            var bestP = 1e9
            var detourN = 0
            var detourUntil = 0L
            var detourAng = 0.0
            var lastDist = 0.0
            var released = false
            var miss = 0
            var first = true
            var n = 0
            lastEx = ax
            lastEy = ay
            while (alive()) {
                val ok = tick()
                val now = SystemClock.elapsedRealtime()
                if (!ok) {
                    miss++
                    val blind = !first && lastDist > 25.0 && now - seenT < 4000L
                    log(tag + " xy=? " + miss + " " + failWhy + (if (blind) " blind" else ""))
                    if (blind) {
                        acc.joyMove(ax, ay, lastEx, lastEy, 2, 1200L)
                    } else if (!released) {
                        acc.joyRelease()
                        released = true
                    }
                    if (now - seenT > 10000L) return "no_xy"
                    if (now - tStart > maxMs) return "timeout"
                    Thread.sleep(200)
                    continue
                }
                if (miss >= 2) { winT = now; winBest = lastDist }
                miss = 0
                released = false
                val dx = tx - curX
                val dy = ty - curY
                val dist = Math.hypot(dx, dy)
                lastDist = dist
                if (first) { first = false; winBest = dist; bestP = dist; winT = now }
                if (dist <= stopDist) {
                    log(tag + " xy=" + curX + "," + curY + " dist=" + r1(dist) + " ARRIVED")
                    acc.joyRelease()
                    return "arrived"
                }
                if (dist < bestP - 3.0) { bestP = dist; detourN = 0 }
                var inDetour = now < detourUntil
                if (!inDetour) {
                    if (detourAng != 0.0) { detourAng = 0.0; winT = now; winBest = dist }
                    if (dist < winBest - 0.9) {
                        winBest = dist
                        winT = now
                    } else if (now - winT > 1500L) {
                        if (detourN >= DETOUR.size) {
                            log(tag + " xy=" + curX + "," + curY + " dist=" + r1(dist) + " STUCK")
                            acc.joyRelease()
                            return "no_progress"
                        }
                        detourAng = DETOUR[detourN]
                        detourN++
                        detourUntil = now + 1200L
                        inDetour = true
                        log(tag + " DETOUR " + detourN + " ang=" + detourAng.toInt())
                    }
                }
                log(tag + " xy=" + curX + "," + curY + " dist=" + r1(dist) + " dir=" + r1(dx) + "," + r1(dy) + (if (inDetour) " det=" + detourAng.toInt() else ""))
                n++
                if (n % 4 == 1) scene(tag)
                if (now - tStart > maxMs) { acc.joyRelease(); return "timeout" }
                val a = Math.toRadians(if (inDetour) detourAng else 0.0)
                val rx = dx * Math.cos(a) - dy * Math.sin(a)
                val ry = dx * Math.sin(a) + dy * Math.cos(a)
                if (dist > 4.0) {
                    sendDir(rx, ry, 1200L)
                    Thread.sleep(250)
                } else {
                    sendDir(rx, ry, 200L)
                    Thread.sleep(600)
                }
            }
            acc.joyRelease()
            return "disabled"
        }

        fun stepOn(cx: Int, cy: Int, maxMs: Long, tag: String): String {
            val tStart = SystemClock.elapsedRealtime()
            var miss = 0
            var res = "timeout"
            while (alive()) {
                if (SystemClock.elapsedRealtime() - tStart > maxMs) break
                if (!tick()) {
                    miss++
                    log(tag + " xy=? " + miss + " " + failWhy)
                    if (miss > 12) { res = "no_xy"; break }
                    Thread.sleep(200)
                    continue
                }
                miss = 0
                val dx = (cx - curX).toDouble()
                val dy = (cy - curY).toDouble()
                log(tag + " xy=" + curX + "," + curY + " cell=" + cx + "," + cy + " d=" + dx.toInt() + "," + dy.toInt())
                val items = scene(tag)
                var seen = ""
                for (si in items) {
                    val d = Math.hypot(si.wx - cx, si.wy - cy)
                    if (si.kind == "DROP" && d < 4.0) seen = "drop_seen"
                    if (si.kind == "EMPTY" && d < 2.0) seen = "empty_seen"
                }
                if (seen.isNotEmpty()) { res = seen; break }
                if (dx == 0.0 && dy == 0.0) { res = "on_cell"; break }
                sendDir(dx, dy, 200L)
                Thread.sleep(500)
            }
            acc.joyRelease()
            return res
        }
    }

    private fun session(host: FeatureHost, acc: BotAccessibilityService, my: Int, w: Int, h: Int) {
        val r = Run(host, acc, w, h) { runId == my }
        var why = "disabled"
        try {
            val rt = Runtime.getRuntime()
            r.log("START p98 stamp=" + r.stamp + " model=" + Build.MODEL + " mfr=" + Build.MANUFACTURER + " sdk=" + Build.VERSION.SDK_INT + " screen=" + w + "x" + h +
                " mem_free_mb=" + rt.freeMemory() / 1048576L + " mem_total_mb=" + rt.totalMemory() / 1048576L + " mem_max_mb=" + rt.maxMemory() / 1048576L)
            while (runId == my && SystemClock.elapsedRealtime() - r.t0 < 8000L) Thread.sleep(50)
            val bushes = BerryScanFeature.bushPoints(host)
            r.log("BUSHES n=" + bushes.size)
            for (i in bushes.indices) r.log("  #" + (i + 1) + " " + r.r1(bushes[i][0]) + "," + r.r1(bushes[i][1]))
            if (bushes.isEmpty()) { why = "no_bushes"; return }
            acc.joyReset()
            var tries = 0
            while (runId == my && !r.tick() && tries < 50) {
                tries++
                r.log("start xy=? " + r.failWhy)
                Thread.sleep(200)
            }
            if (runId != my) return
            if (!r.haveXy) { why = "no_xy_at_start"; return }
            var bd = 1e9
            var bi = 0
            for (i in bushes.indices) {
                val d = Math.hypot(bushes[i][0] - r.curX, bushes[i][1] - r.curY)
                if (d < bd) { bd = d; bi = i }
            }
            val tx = bushes[bi][0]
            val ty = bushes[bi][1]
            r.log("TARGET #" + (bi + 1) + " " + r.r1(tx) + "," + r.r1(ty) + " from=" + r.curX + "," + r.curY + " dist=" + r.r1(bd))
            host.toast("Иду к кусту #" + (bi + 1) + ", расстояние " + bd.toInt())
            r.scene("start")
            val limit = Math.min(120000L, (bd / 6.0 * 2000.0).toLong() + 20000L)
            val res = r.goTo(tx, ty, 1.2, limit, "walk")
            r.log("WALK_RESULT " + res + " " + acc.joyStats())
            if (res != "arrived") { why = "walk_" + res; return }
            Thread.sleep(500)
            r.tick()
            r.scene("arrive")
            r.dump("arrive")
            val cx = Math.round(tx).toInt()
            val cy = Math.round(ty).toInt()
            val st = r.stepOn(cx, cy, 8000L, "step")
            r.log("STEP_RESULT " + st + " cell=" + cx + "," + cy + " " + acc.joyStats())
            val tObs = SystemClock.elapsedRealtime()
            val marks = longArrayOf(300L, 1000L, 2000L, 4000L)
            var mi = 0
            var best: List<BerryScanFeature.SceneItem> = emptyList()
            var bestN = -1
            while (runId == my && SystemClock.elapsedRealtime() - tObs < 6000L) {
                if (!r.tick()) {
                    r.log("obs xy=? " + r.failWhy)
                    Thread.sleep(200)
                    continue
                }
                val items = r.scene("after")
                val drops = items.filter { it.kind == "DROP" && Math.hypot(it.wx - tx, it.wy - ty) < 8.0 }
                if (drops.size >= bestN) { best = drops; bestN = drops.size }
                if (mi < marks.size && SystemClock.elapsedRealtime() - tObs >= marks[mi]) {
                    r.dump("after_" + marks[mi])
                    mi++
                } else {
                    Thread.sleep(250)
                }
            }
            r.log("DROPS_FOUND n=" + best.size)
            val todo = ArrayList<BerryScanFeature.SceneItem>(best)
            var k = 0
            while (runId == my && todo.isNotEmpty() && k < 3) {
                r.tick()
                var bj = 0
                var bdd = 1e9
                for (j in todo.indices) {
                    val d = Math.hypot(todo[j].wx - r.curX, todo[j].wy - r.curY)
                    if (d < bdd) { bdd = d; bj = j }
                }
                val d0 = todo.removeAt(bj)
                k++
                r.log("PICK" + k + " target=" + r.r1(d0.wx) + "," + r.r1(d0.wy) + " dist=" + r.r1(bdd))
                val res2 = r.goTo(d0.wx, d0.wy, 1.2, 25000L, "drop" + k)
                r.log("PICK" + k + " GOTO " + res2)
                if (res2 == "arrived") {
                    val st2 = r.stepOn(Math.round(d0.wx).toInt(), Math.round(d0.wy).toInt(), 5000L, "pick" + k)
                    r.log("PICK" + k + " STEP " + st2)
                }
                acc.joyRelease()
                Thread.sleep(1200)
                r.tick()
                val items2 = r.scene("picked" + k)
                var still = false
                for (si in items2) {
                    if (si.kind == "DROP" && Math.hypot(si.wx - d0.wx, si.wy - d0.wy) < 1.5) still = true
                }
                r.log("PICK" + k + " still_there=" + still + " " + acc.joyStats())
                r.dump("picked" + k)
            }
            Thread.sleep(1000)
            r.tick()
            r.scene("final")
            r.dump("final")
            r.log("VISIT bush=#" + (bi + 1) + " world=" + r.r1(tx) + "," + r.r1(ty) + " ticks=" + r.ticks + " pngs=" + r.pngN + " ms=" + (SystemClock.elapsedRealtime() - r.t0))
            why = "done"
        } catch (e: Throwable) {
            why = "error"
            r.log("ERROR " + e)
        } finally {
            if (runId == my) acc.joyRelease()
            r.log("END why=" + why + " " + acc.joyStats())
            save(host, r.sb, r.stamp)
            if (runId == my) host.toast("Тест окончен: " + why)
        }
    }

    private fun save(host: FeatureHost, sb: StringBuilder, stamp: Long) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            val ctx = host.appContext()
            val cv = ContentValues()
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "fishbot_farm_" + stamp + ".txt")
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        } catch (_: Throwable) {}
    }
}
