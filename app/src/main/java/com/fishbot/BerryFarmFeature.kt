package com.fishbot

import android.content.ContentValues
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore

/**
 * Ягоды, p105 (сбор кругом прямыми отрезками без микротолчков; p103: кувырок при ходьбе, ягоды под ником, короткий толчок после проскока, пустой куст на подходе не топчем; p102: без пауз на кадры, проверка с двух позиций; красное при приходе, все кучи, короткие толчки, подробные логи). Основа p100: обход до 3 ближайших кустов; на каждом: если куст пустой, пропустить; иначе наступить, найти упавшие ягоды (красные пятна рядом, без значка клана над головой), наступить на них, проверить, что они пропали.
 * Ходьба: при зависании быстрый kick (отпустить джойстик и нажать снова), при потере X/Y ближе 25 клеток идти вслепую по расчёту времени, кадры stall/stuck/noxy, лог жестов («  J …»).
 * Лог fishbot_farm_<stamp>.txt и кадры fishbot_scan_<stamp>_fN.png (+ _fN_xy.png) в «Загрузках».
 */
object BerryFarmFeature : Feature {
    override val id = "berryfarm"
    override val title = "Ягоды: куст и сбор (тест)"
    override val needs = setOf(Need.CAPTURE, Need.TAPS)
    override val defaultOn = false

    @Volatile private var runId = 0
    private val DETOUR = doubleArrayOf(45.0, -45.0, 90.0, -90.0, 135.0, -135.0)
    /** Красного в зоне ника заметно больше обычного (без ягод около 105, с ягодами 200–380). */
    private const val LABEL_RED_THR = 120
    /** Кувырок только когда до цели дальше этого (в клетках), перезарядка около 1,5 с. */
    private const val ROLL_MIN_DIST = 7.0
    private const val ROLL_GAP_MS = 1600L
    /** p104: кувырок в ходьбе выключен (рывки ходьбы), включать после отдельного теста кнопки. */
    private const val ROLL_ENABLED = false
    /** p105: круг сбора, полусторона квадрата в клетках (ягоды лежат в 0,7-2,3 клетки от куста). */
    private const val RING_HALF = 1.5
    /** p105: время одной клетки ходьбы в мс (около 5,5 клетки в секунду); подстраивать по логу RING. */
    private const val CELL_MS = 190.0
    private const val WALK_CPS = 5.1
    private const val LAG_MS = 300L
    private const val SKIP_CELLS = 0.12
    private const val REPRESS_MS = 450L
    private const val MAX_VISITS = 5
    private const val STILL_FRAC = 0.5
    private const val STILL_TICKS = 4
    private const val START_TRIES = 120
    private const val JOY_DEBUG = true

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
        try { BotAccessibilityService.instance?.joyStop() } catch (quiet: Throwable) { Quiet.note("BerryFarmFeature.kt:57", quiet) }
    }

    /** Красное пятно (упавшие ягоды): смещение от персонажа в клетках (ux вправо, uy вверх), число красных точек, размер рамки в px эталонного кадра. */
    class Pile(val ux: Double, val uy: Double, val red: Int, val bw: Int, val bh: Int)

    /** Зоны, которые не считаем: значок клана и уровень над головой, тело персонажа, куст под ногами (sx, sy: px эталонного кадра от центра персонажа, y вниз). */
    private fun inRect(sx: Double, sy: Double, exBush: Boolean): Boolean {
        if (sx >= -108.0 && sx <= -44.0 && sy >= -118.0 && sy <= -28.0) return true
        if (sx >= -16.0 && sx <= 24.0 && sy >= -55.0 && sy <= 45.0) return true
        if (exBush && sx >= -8.0 && sx <= 80.0 && sy >= -35.0 && sy <= 40.0) return true
        return false
    }

    /** Красные точки в зоне значка клана и ника над головой (ягоды могут лежать под ником). -1 если кадра нет. */
    private fun labelRed(f: ScanFrame): Int {
        val w = f.w
        val h = f.h
        val px = f.px
        if (px.size < w * h) return -1
        val s = w / 2712.0
        val cxp = (0.500 * w).toInt()
        val cyp = (0.501 * h).toInt()
        val xa = Math.max(0, cxp + (-108.0 * s).toInt())
        val xb = Math.min(w - 1, cxp + (-44.0 * s).toInt())
        val ya = Math.max(0, cyp + (-118.0 * s).toInt())
        val yb = Math.min(h - 1, cyp + (-28.0 * s).toInt())
        var n = 0
        for (y in ya..yb) {
            val row = y * w
            for (x in xa..xb) {
                val p = px[row + x]
                val r = (p shr 16) and 255
                if (r < 160) continue
                val g = (p shr 8) and 255
                val b = p and 255
                if (g * 100 > 62 * r || b * 100 > 62 * r) continue
                n++
            }
        }
        return n
    }

    /** Красные пятна в окне ±4.5 x ±5.0 клетки вокруг персонажа, по ближайшему к нему первым. */
    private fun findPiles(f: ScanFrame, exBush: Boolean): List<Pile> {
        val out = ArrayList<Pile>()
        val w = f.w
        val h = f.h
        val px = f.px
        if (px.size < w * h) return out
        val s = w / 2712.0
        val ppx = 57.0 * s
        val ppy = 37.0 * s
        val cxp = (0.500 * w).toInt()
        val cyp = (0.501 * h).toInt()
        val x0 = Math.max(0, cxp - (4.5 * ppx).toInt())
        val x1 = Math.min(w - 1, cxp + (4.5 * ppx).toInt())
        val y0 = Math.max(0, cyp - (5.0 * ppy).toInt())
        val y1 = Math.min(h - 1, cyp + (5.0 * ppy).toInt())
        val cs = Math.max(4, (6.0 * s).toInt())
        val gw = (x1 - x0) / cs + 1
        val gh = (y1 - y0) / cs + 1
        val cnt = IntArray(gw * gh)
        for (y in y0..y1) {
            val row = y * w
            val gy = (y - y0) / cs
            for (x in x0..x1) {
                val p = px[row + x]
                val r = (p shr 16) and 255
                if (r < 160) continue
                val g = (p shr 8) and 255
                val b = p and 255
                if (g * 100 > 62 * r || b * 100 > 62 * r) continue
                if (inRect((x - cxp) / s, (y - cyp) / s, exBush)) continue
                cnt[gy * gw + (x - x0) / cs]++
            }
        }
        val seen = BooleanArray(gw * gh)
        val stack = IntArray(gw * gh)
        for (start in 0 until gw * gh) {
            if (seen[start] || cnt[start] < 6) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var tot = 0
            var bx0 = start % gw
            var bx1 = bx0
            var by0 = start / gw
            var by1 = by0
            while (sp > 0) {
                val cur = stack[--sp]
                val ccx = cur % gw
                val ccy = cur / gw
                tot += cnt[cur]
                if (ccx < bx0) bx0 = ccx
                if (ccx > bx1) bx1 = ccx
                if (ccy < by0) by0 = ccy
                if (ccy > by1) by1 = ccy
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = ccx + dx
                        val ny = ccy + dy
                        if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                        val ni = ny * gw + nx
                        if (seen[ni] || cnt[ni] < 6) continue
                        seen[ni] = true
                        stack[sp++] = ni
                    }
                }
            }
            val bw = (bx1 - bx0 + 1) * cs / s
            val bh = (by1 - by0 + 1) * cs / s
            if (tot < 40 || bw < 8.0 || bw > 90.0 || bh < 8.0 || bh > 50.0) continue
            val pxc = x0 + (bx0 + bx1 + 1) * cs / 2.0
            val pyc = y0 + (by0 + by1 + 1) * cs / 2.0
            out.add(Pile((pxc - cxp) / ppx, (cyp - pyc) / ppy, tot, bw.toInt(), bh.toInt()))
        }
        out.sortBy { it.ux * it.ux + it.uy * it.uy }
        return out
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
        @Volatile var pngBusy = false
        @Volatile var pngThread: Thread? = null
        var ticks = 0
        var stallDumped = false
        var stuckDumped = false
        var noxyDumped = false
        var pushes = 0
        var picked = 0
        var stalls = 0
        var kickFixed = 0
        var detours = 0
        var xyLosses = 0
        var xyLostMs = 0L
        var lossT = 0L
        var lossDumps = 0
        var walkMs = 0L
        var stepMs = 0L
        var pickMs = 0L
        var logUri: android.net.Uri? = null
        var approach = ""
        var lastRollT = 0L
        var iconOn = false
        var iconT0 = 0L
        var pickups = 0
        var iconMax = 0
        var rolls = 0
        var overshoots = 0
        var labelHits = 0
        var represses = 0
        var hinted = 0
        var preDetours = 0
        @Volatile var saveThread: Thread? = null
        val obst = ArrayList<DoubleArray>()   // p113: места, где объезд помог: x, y, курс x, курс y, угол объезда
        var stillKicks = 0
        var kickN = 0
        @Volatile var lastGrab: ScanFrame? = null
        val rollX = 0.9587f * w
        val rollY = 0.6082f * h

        fun log(s: String) { synchronized(sb) { sb.append(SystemClock.elapsedRealtime() - t0).append(' ').append(s).append('\n') } }

        fun r1(v: Double): String = if (v.isNaN()) "?" else (Math.round(v * 10.0) / 10.0).toString()

        fun tick(): Boolean {
            ticks++
            val f = host.grabFrame()
            frame = f
            lastGrab = f
            var p: IntArray? = null
            var bad = "frame " + host.grabWhy()
            if (f != null) {
                p = BerryScanFeature.xyAt(f)
                if (p == null) bad = BerryScanFeature.xyWhy(f)
                if (p == null && lastT != 0L) {
                    val dtH = (SystemClock.elapsedRealtime() - lastT) / 1000.0
                    val radH = Math.min(30, (3.0 + 6.0 * dtH).toInt())
                    val hp = BerryScanFeature.xyHint(f, lastX, lastY, radH)
                    if (hp != null) {
                        hinted++
                        if (hinted <= 150) log("XY_HINT xy=" + hp[0] + "," + hp[1] + " was=" + bad + " last=" + lastX + "," + lastY + " rad=" + radH)
                        p = hp
                    }
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (p != null && lastT != 0L) {
                val mx = 8.0 * (now - lastT) / 1000.0 + 4.0 + (if (now - lastRollT < 1500L) 8.0 else 0.0)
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
                if (lossT == 0L) {
                    lossT = now
                    xyLosses++
                    log("XY_LOST #" + xyLosses + " why=" + bad + " last=" + lastX + "," + lastY)
                }
                return false
            }
            if (lossT != 0L) {
                xyLostMs += now - lossT
                log("XY_BACK #" + xyLosses + " ms=" + (now - lossT) + " xy=" + p[0] + "," + p[1])
                lossT = 0L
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
            val bad = tag == "stall" || tag == "stuck" || tag == "noxy" || tag == "xylost" || tag == "pile_left"
            if (pngN >= (if (bad) 30 else 22)) { log("PNG skipped (limit) tag=" + tag); return }
            if (pngBusy) { log("PNG skipped (busy) tag=" + tag); frame = null; return }
            val n = pngN++
            log("PNG fi=" + n + " tag=" + tag + " file=fishbot_scan_" + stamp + "_f" + n + ".png (+_f" + n + "_xy.png)")
            frame = null
            val fc = ScanFrame(f.w, f.h, f.px.clone())
            pngBusy = true
            val th = Thread {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    val t1 = SystemClock.elapsedRealtime()
                    BerryScanFeature.dumpFrame(host, fc, n, stamp) { s -> log(s) }
                    log("PNG saved fi=" + n + " ms=" + (SystemClock.elapsedRealtime() - t1))
                } catch (e: Throwable) {
                    log("png_thread_error " + e)
                } finally {
                    pngBusy = false
                }
            }
            th.isDaemon = true
            pngThread = th
            th.start()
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

        fun saveObst() {
            try {
                val sbo = StringBuilder()
                for (o in obst) sbo.append(o[0]).append(',').append(o[1]).append(',').append(o[2]).append(',').append(o[3]).append(',').append(o[4]).append('\n')
                java.io.File(host.appContext().filesDir, "fishbot_obstacles.txt").writeText(sbo.toString())
            } catch (quiet: Throwable) { Quiet.note("BerryFarmFeature.kt:358", quiet) }
        }

        fun loadObst() {
            try {
                val fo = java.io.File(host.appContext().filesDir, "fishbot_obstacles.txt")
                if (fo.isFile) {
                    for (line in fo.readLines()) {
                        val pp = line.split(',')
                        if (pp.size == 5) obst.add(doubleArrayOf(pp[0].toDouble(), pp[1].toDouble(), pp[2].toDouble(), pp[3].toDouble(), pp[4].toDouble()))
                    }
                }
            } catch (quiet: Throwable) { Quiet.note("BerryFarmFeature.kt:370", quiet) }
            log("OBST loaded n=" + obst.size)
        }

        fun addObstacle(x: Int, y: Int, hx: Double, hy: Double, ang: Double) {
            val len = Math.hypot(hx, hy)
            if (len < 1e-6) return
            val ux = hx / len
            val uy = hy / len
            for (o in obst) {
                if (Math.hypot(o[0] - x, o[1] - y) < 3.0 && o[2] * ux + o[3] * uy > 0.8) {
                    o[4] = ang
                    saveObst()
                    log("OBST update xy=" + x + "," + y + " ang=" + ang.toInt() + " n=" + obst.size)
                    return
                }
            }
            if (obst.size >= 40) obst.removeAt(0)
            obst.add(doubleArrayOf(x.toDouble(), y.toDouble(), ux, uy, ang))
            saveObst()
            log("OBST add xy=" + x + "," + y + " ang=" + ang.toInt() + " n=" + obst.size)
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
            var kicked = false
            var miss = 0
            var first = true
            var n = 0
            lastEx = ax
            lastEy = ay
            var mvX = 0
            var mvY = 0
            var moveT = 0L
            var repressed = false
            var stillN = 0
            var prevG: ScanFrame? = null
            var stallX = 0
            var stallY = 0
            var stallHx = 0.0
            var stallHy = 0.0
            var fixAng = 0.0
            var preT = 0L
            joyLogOn(JOY_DEBUG)
            while (alive()) {
                val ok = tick()
                val now = SystemClock.elapsedRealtime()
                if (!ok) {
                    moveT = 0L
                    miss++
                    val blindMs = if (lastDist > 25.0) 9000L else Math.max(0L, ((lastDist - 2.0) / 4.5 * 1000.0).toLong())
                    val blind = !first && now - seenT < blindMs
                    log(tag + " xy=? " + miss + " " + failWhy + (if (blind) " blind" else ""))
                    val cg = lastGrab
                    val pg = prevG
                    if (blind && cg != null && pg != null && pg !== cg) {
                        val sf = BerryScanFeature.stillFrac(pg, cg)
                        if (sf >= STILL_FRAC) stillN++ else if (sf >= 0.0) stillN = 0
                        if (miss % 4 == 1) log(tag + " BLIND_MOVE still=" + r1(sf) + " n=" + stillN)
                    }
                    prevG = cg
                    if (miss == 3 && lossDumps < 5 && (!blind || lastDist > 25.0)) { lossDumps++; dump("xylost") }
                    if (miss == 12 && !noxyDumped) { noxyDumped = true; dump("noxy") }
                    if (blind) {
                        if (miss == 20 || miss == 40 || stillN >= STILL_TICKS) {
                            // долго вслепую без возврата X/Y: возможно, упёрлись; один шаг вбок (второй раз в другую сторону)
                            val bx = (lastEx - ax).toDouble()
                            val by = (ay - lastEy).toDouble()
                            val sg = if ((kickN++ % 2) == 0) 1.0 else -1.0
                            val keepX = lastEx
                            val keepY = lastEy
                            if (stillN >= STILL_TICKS) stillKicks++
                            log(tag + " BLIND_KICK miss=" + miss + " still=" + stillN)
                            stillN = 0
                            sendDir(-by * sg, bx * sg, 900L)
                            Thread.sleep(900L)
                            lastEx = keepX
                            lastEy = keepY
                        }
                        acc.joyMove(ax, ay, lastEx, lastEy, 2, 1200L)
                    } else if (!released) {
                        acc.joyRelease()
                        released = true
                    }
                    if (now - seenT > 13000L) return "no_xy"
                    if (now - tStart > maxMs) return "timeout"
                    Thread.sleep(200)
                    continue
                }
                if (miss >= 2) { winT = now; winBest = lastDist }
                miss = 0
                stillN = 0
                prevG = null
                released = false
                val dx = tx - curX
                val dy = ty - curY
                val dist = Math.hypot(dx, dy)
                lastDist = dist
                if (first) { first = false; winBest = dist; bestP = dist; winT = now }
                if (dist <= stopDist) {
                    log(tag + " xy=" + curX + "," + curY + " dist=" + r1(dist) + " ARRIVED")
                    
                    return "arrived"
                }
                // координаты целые и на бегу меняются каждые ~0,3 с: замерли, значит джойстик не действует
                if (moveT == 0L || curX != mvX || curY != mvY) {
                    moveT = if (moveT == 0L) now + 400L else now
                    mvX = curX
                    mvY = curY
                    repressed = false
                } else if (!repressed && now - moveT > REPRESS_MS) {
                    repressed = true
                    represses++
                    log("REPRESS xy=" + curX + "," + curY + " still_ms=" + (now - moveT))
                    acc.joyRelease()
                    Thread.sleep(150L)
                    continue
                } else if (repressed && !kicked && now >= detourUntil && detourN < DETOUR.size && now - moveT > 2 * REPRESS_MS + 150L) {
                    // p113: после перенажатия всё равно стоим: сразу объезд, не ждём «kick»
                    kicked = true
                    stalls++
                    stallX = curX
                    stallY = curY
                    stallHx = dx
                    stallHy = dy
                    log("STALL_AT xy=" + curX + "," + curY + " dir=" + r1(dx) + "," + r1(dy) + " early")
                    detourAng = DETOUR[detourN]
                    fixAng = detourAng
                    detourN++
                    detours++
                    detourUntil = now + 1200L
                    winT = now
                    winBest = dist
                    log(tag + " DETOUR " + detourN + " ang=" + detourAng.toInt())
                }
                if (dist < bestP - 3.0) { bestP = dist; detourN = 0 }
                if (obst.isNotEmpty() && now >= detourUntil && now - preT > 6000L) {
                    val hl = Math.hypot(dx, dy)
                    if (hl > 1e-6) {
                        for (o in obst) {
                            val ox = o[0] - curX
                            val oy = o[1] - curY
                            val od = Math.hypot(ox, oy)
                            if (od < 0.5 || od > 4.5) continue
                            if ((ox * o[2] + oy * o[3]) / od < 0.7) continue
                            if ((dx * o[2] + dy * o[3]) / hl < 0.8) continue
                            detourAng = o[4]
                            detourUntil = now + 1500L
                            preT = now
                            preDetours++
                            log(tag + " PREDETOUR xy=" + curX + "," + curY + " obst=" + r1(o[0]) + "," + r1(o[1]) + " ang=" + o[4].toInt())
                            break
                        }
                    }
                }
                var inDetour = now < detourUntil
                if (!inDetour) {
                    if (detourAng != 0.0) { detourAng = 0.0; winT = now; winBest = dist }
                    if (dist < winBest - 0.9) {
                        winBest = dist
                        winT = now
                        if (kicked) {
                            kicked = false
                            kickFixed++
                            joyLogOn(JOY_DEBUG)
                            log("STALL_FIXED xy=" + curX + "," + curY + " after=" + (if (detourN == 0) "kick" else "detour " + DETOUR[detourN - 1].toInt()))
                            log(tag + " progress resumed dist=" + r1(dist))
                            if (fixAng != 0.0) { addObstacle(stallX, stallY, stallHx, stallHy, fixAng); fixAng = 0.0 }
                        }
                    } else if (now - winT > (if (!kicked && now - tStart > 2500L) 900L else 800L)) {
                        if (!kicked) {
                            kicked = true
                            stalls++
                            stallX = curX
                            stallY = curY
                            stallHx = dx
                            stallHy = dy
                            log("STALL_AT xy=" + curX + "," + curY + " dir=" + r1(dx) + "," + r1(dy))
                            log(tag + " xy=" + curX + "," + curY + " dist=" + r1(dist) + " STALL kick")
                            joyLogOn(true)
                            acc.joyRelease()
                            if (!stallDumped) { stallDumped = true; dump("stall") }
                            Thread.sleep(150L)
                            moveT = 0L
                            winT = SystemClock.elapsedRealtime()
                            winBest = dist
                            continue
                        }
                        if (detourN >= DETOUR.size) {
                            log(tag + " xy=" + curX + "," + curY + " dist=" + r1(dist) + " STUCK")
                            acc.joyRelease()
                            if (!stuckDumped) { stuckDumped = true; dump("stuck") }
                            joyLogOn(JOY_DEBUG)
                            return "no_progress"
                        }
                        detourAng = DETOUR[detourN]
                        fixAng = detourAng
                        detourN++
                        detours++
                        detourUntil = now + 1200L
                        inDetour = true
                        log(tag + " DETOUR " + detourN + " ang=" + detourAng.toInt())
                    }
                }
                log(tag + " xy=" + curX + "," + curY + " dist=" + r1(dist) + " dir=" + r1(dx) + "," + r1(dy) + (if (inDetour) " det=" + detourAng.toInt() else ""))
                n++
                if (n % 4 == 1) {
                    val its = scene(tag)
                    var eD = 1e9
                    var fD = 1e9
                    for (si in its) {
                        val dd = Math.hypot(si.wx - tx, si.wy - ty)
                        if (si.kind == "EMPTY" && dd < eD) eD = dd
                        if (si.kind == "BUSH" && dd < fD) fD = dd
                    }
                    val oldAp = approach
                    if (fD < 2.5) approach = "full" else if (eD < 2.2) approach = "empty"
                    if (approach != oldAp) log(tag + " APPROACH " + approach + " empty_d=" + (if (eD < 1e8) r1(eD) else "none") + " bush_d=" + (if (fD < 1e8) r1(fD) else "none"))
                }
                if (now - tStart > maxMs) { acc.joyRelease(); return "timeout" }
                val a = Math.toRadians(if (inDetour) detourAng else 0.0)
                val rx = dx * Math.cos(a) - dy * Math.sin(a)
                val ry = dx * Math.sin(a) + dy * Math.cos(a)
                if (dist > 4.0) {
                    sendDir(rx, ry, 1200L)
                    if (ROLL_ENABLED && dist > ROLL_MIN_DIST && !inDetour && !kicked && now - lastRollT >= ROLL_GAP_MS) {
                        lastRollT = now
                        rolls++
                        log(tag + " ROLL #" + rolls + " xy=" + curX + "," + curY + " dist=" + r1(dist))
                        acc.joyRoll(rollX, rollY)
                    }
                    Thread.sleep(250)
                } else {
                    sendDir(rx, ry, 700L)
                    Thread.sleep(60)
                }
            }
            acc.joyRelease()
            return "disabled"
        }

        /** Красного в зоне ника заметно больше обычного: ягоды могут лежать под ником. Берёт последний кадр без нового снимка. */
        fun labelHot(tag: String): Boolean {
            val fr = frame ?: return false
            val n = labelRed(fr)
            val hot = n > LABEL_RED_THR
            log(tag + " label_red=" + n + " thr=" + LABEL_RED_THR + (if (hot) " HOT" else ""))
            if (hot) labelHits++
            return hot
        }

        /** Значок рюкзака «<<<» справа сверху: что-то подобрали. Считает включения значка по кадрам. */
        fun iconTick(f: ScanFrame) {
            val fw = f.w
            val fh = f.h
            val fp = f.px
            if (fp.size < fw * fh) return
            val xa = (0.865 * fw).toInt()
            val xb = Math.min(fw - 1, (0.900 * fw).toInt())
            val ya = (0.200 * fh).toInt()
            val yb = Math.min(fh - 1, (0.230 * fh).toInt())
            var n = 0
            for (y in ya..yb) {
                val row = y * fw
                for (x in xa..xb) {
                    val p = fp[row + x]
                    val pr = (p shr 16) and 255
                    val pg = (p shr 8) and 255
                    val pb = p and 255
                    if (pg > 170 && pg > pr + 40 && pg > pb + 60) n++
                }
            }
            if (n > iconMax) iconMax = n
            val on = n >= 40
            if (on && !iconOn) {
                pickups++
                iconT0 = SystemClock.elapsedRealtime()
                log("PICKUP_ICON #" + pickups + " on px=" + n)
            }
            if (!on && iconOn) log("PICKUP_ICON off after_ms=" + (SystemClock.elapsedRealtime() - iconT0))
            iconOn = on
        }

        /** Круг вокруг места, где стоим: прямые отрезки подряд без остановок (квадрат ±half клеток). Значок подбора смотрим каждые ~60 мс. */
        fun ringWalk(half: Double) {
            val pts = arrayOf(doubleArrayOf(-half, half), doubleArrayOf(half, half), doubleArrayOf(half, -half), doubleArrayOf(-half, -half), doubleArrayOf(-half, half))
            var cx = 0.0
            var cy = 0.0
            val t1 = SystemClock.elapsedRealtime()
            for (q in pts) {
                if (!alive()) break
                val dx = q[0] - cx
                val dy = q[1] - cy
                val len = Math.hypot(dx, dy)
                val ms = (len * CELL_MS).toLong()
                sendDir(dx, dy, ms + 150L)
                val tEnd = SystemClock.elapsedRealtime() + ms
                while (alive() && SystemClock.elapsedRealtime() < tEnd) {
                    val fr = host.grabFrame()
                    if (fr != null) iconTick(fr)
                    val rest = tEnd - SystemClock.elapsedRealtime()
                    if (rest > 0L) Thread.sleep(Math.min(60L, rest))
                }
                cx = q[0]
                cy = q[1]
            }
            acc.joyRelease()
            log("RING half=" + half + " ms=" + (SystemClock.elapsedRealtime() - t1))
        }

        fun joyLogOn(on: Boolean) {
            if (on) {
                acc.joyLog = { s: String -> log("  J " + s) }
            } else {
                acc.joyLog = null
            }
        }

        /** Красные пятна не дальше 4 клеток от куста (без X/Y: от персонажа). */
        fun nearPiles(f: ScanFrame, exBush: Boolean, bx: Double, by: Double): List<Pile> {
            iconTick(f)
            return findPiles(f, exBush).filter { !haveXy || Math.hypot(curX + it.ux - bx, curY + it.uy - by) <= 4.5 }
        }

        fun logSpots(tag: String, ps: List<Pile>, bx: Double, by: Double) {
            log(tag + " red_spots=" + ps.size + " xy=" + (if (haveXy) curX.toString() + "," + curY else "?"))
            for (p in ps) log("  RED ux=" + r1(p.ux) + " uy=" + r1(p.uy) + " d=" + r1(Math.hypot(p.ux, p.uy)) + " red=" + p.red + " box=" + p.bw + "x" + p.bh +
                " to_bush=" + (if (haveXy) r1(Math.hypot(curX + p.ux - bx, curY + p.uy - by)) else "?"))
        }

        /** Идти к красному пятну по смещению на кадре. Ближе 1,2 клетки короткими толчками. */
        fun pickPile(tag: String, maxMs: Long, bx: Double, by: Double): String {
            val tS = SystemClock.elapsedRealtime()
            var res = "timeout"
            var lost = 0
            var weak = 0
            var last: Pile? = null
            var prev: Pile? = null
            var prevHold = 0L
            var px0 = 0
            var py0 = 0
            var had = false
            var cap = 100000L
            while (alive()) {
                if (SystemClock.elapsedRealtime() - tS > maxMs) break
                tick()
                val f = frame
                if (f == null) { Thread.sleep(150); continue }
                val ps = nearPiles(f, false, bx, by)
                if (ps.isEmpty()) {
                    val l = last
                    if (l != null) log(tag + " VANISH last_ux=" + r1(l.ux) + " last_uy=" + r1(l.uy) + " after_push=" + pushes)
                    if (l != null && Math.hypot(l.ux, l.uy) < 1.3) { res = "reached"; break }
                    lost++
                    log(tag + " pile=none " + lost)
                    if (lost >= 3) { res = "gone"; break }
                    Thread.sleep(150)
                    continue
                }
                lost = 0
                val p = ps[0]
                last = p
                val d = Math.hypot(p.ux, p.uy)
                val q = prev
                if (q != null) {
                    val mv = Math.hypot(p.ux - q.ux, p.uy - q.uy)
                    log(tag + " PUSH_EFFECT hold=" + prevHold + " dux=" + r1(p.ux - q.ux) + " duy=" + r1(p.uy - q.uy) +
                        " dxy=" + (if (had && haveXy) (curX - px0).toString() + "," + (curY - py0) else "?"))
                    if (prevHold == 80L && mv < 0.15) weak++
                    // проскок: куча теперь с другой стороны, следующий толчок вдвое короче
                    if (prevHold > 0L && Math.hypot(q.ux, q.uy) > 0.3 && d > 0.3 && p.ux * q.ux + p.uy * q.uy < 0.0) {
                        cap = Math.max(60L, prevHold / 2)
                        overshoots++
                        log(tag + " OVERSHOOT prev_hold=" + prevHold + " cap=" + cap)
                    }
                    prev = null
                }
                log(tag + " pile ux=" + r1(p.ux) + " uy=" + r1(p.uy) + " d=" + r1(d) + " red=" + p.red + " box=" + p.bw + "x" + p.bh + " n=" + ps.size)
                if (d < 0.2) { res = "on_pile"; break }
                // если 80 мс дважды не сдвинули персонажа, дальше 150 мс
                val hold0 = if (d < 1.2) (if (weak >= 2) 150L else 80L) else if (d < 1.6) 150L else 300L
                val hold = if (hold0 > cap) cap else hold0
                prev = p
                prevHold = hold
                px0 = curX
                py0 = curY
                had = haveXy
                pushes++
                log(tag + " PUSH #" + pushes + " hold=" + hold)
                sendDir(p.ux, p.uy, hold)
                Thread.sleep(hold + 250L)
            }
            acc.joyRelease()
            return res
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

    /** p107: пробег через куст и сбор на ходу: джойстик не отпускаем, направление поправляем по каждому кадру. */
    private fun collect(r: Run, tx: Double, ty: Double): String {
        val acc = r.acc
        val pk0 = r.pickups
        val s0 = SystemClock.elapsedRealtime()
        var fallen = false
        var pass = 0
        // команды, которые отправлены, но на кадре ещё не видны: их пробег вычитаем из цели
        val cmdT = ArrayList<Long>()
        val cmdX = ArrayList<Double>()
        val cmdY = ArrayList<Double>()
        val cmdH = ArrayList<Long>()   // p114: сколько мс команда удерживается
        fun send(dx: Double, dy: Double, hold: Long) {
            val len = Math.hypot(dx, dy)
            if (len < 1e-6) return
            cmdT.add(SystemClock.elapsedRealtime())
            cmdX.add(dx / len)
            cmdY.add(dy / len)
            cmdH.add(hold)
            r.sendDir(dx, dy, hold)
        }
        // пробег в клетках по командам, действовавшим с from по to
        fun moved(from: Long, to: Long): DoubleArray {
            var x = 0.0
            var y = 0.0
            for (i in cmdT.indices) {
                val a = Math.max(cmdT[i], from)
                var b = if (i + 1 < cmdT.size) Math.min(cmdT[i + 1], to) else to
                b = Math.min(b, cmdT[i] + cmdH[i])   // p114: после окончания удержания команда уже не двигает
                if (b > a) {
                    val cells = WALK_CPS * (b - a) / 1000.0
                    x += cmdX[i] * cells
                    y += cmdY[i] * cells
                }
            }
            return doubleArrayOf(x, y)
        }
        while (r.alive() && !fallen && pass < 3) {
            pass++
            r.tick()
            var bush: BerryScanFeature.SceneItem? = null
            var bd = 2.5
            var emptyHere = false
            for (si in r.scene("aim")) {
                val d = Math.hypot(si.wx - tx, si.wy - ty)
                if (si.kind == "BUSH" && d < bd) { bd = d; bush = si }
                if (si.kind == "EMPTY" && d < 2.2) emptyHere = true
            }
            if (pass == 1 && bush == null && (emptyHere || r.approach == "empty")) {
                val f = r.frame
                val red = if (f != null) r.nearPiles(f, false, tx, ty) else emptyList<Pile>()
                if (red.isEmpty()) {
                    acc.joyRelease()
                    r.log("DECIDE skip_empty approach=" + r.approach)
                    return "empty"
                }
                fallen = true
                break
            }
            // целимся в куст так, как он виден на экране; если он под персонажем, бежим дальше прежним курсом
            val b = bush
            var dx = if (b != null && r.haveXy) b.wx - r.curX else if (r.haveXy) tx - r.curX else (r.lastEx - r.ax).toDouble()
            var dy = if (b != null && r.haveXy) b.wy - r.curY else if (r.haveXy) ty - r.curY else (r.ay - r.lastEy).toDouble()
            var d = if (b != null && r.haveXy) Math.hypot(dx, dy) else if (r.haveXy) Math.hypot(dx, dy).coerceIn(0.3, 2.0) else 0.3
            if (Math.hypot(dx, dy) < 0.2) { dx = 0.0; dy = 1.0; d = 0.3 }
            val ms = ((d + 0.8) * CELL_MS).toLong()
            r.log("PASS " + pass + " xy=" + r.curX + "," + r.curY + " aim=" + r.r1(dx) + "," + r.r1(dy) + " ms=" + ms)
            send(dx, dy, ms + 400L)
            Thread.sleep(ms)
            r.tick()
            var still = false
            for (si in r.scene("pass")) {
                if (si.kind == "BUSH" && Math.hypot(si.wx - tx, si.wy - ty) < 1.3) still = true
            }
            fallen = !still && r.frame != null
            r.log("PASS_RESULT " + pass + " still_full=" + still)
        }
        r.stepMs += SystemClock.elapsedRealtime() - s0
        if (!fallen) {
            acc.joyRelease()
            r.log("COLLECT_END not_triggered passes=" + pass)
            r.dump("pile_left")
            return "not_triggered"
        }
        val p0 = SystemClock.elapsedRealtime()
        var seenRed = false
        fun look(): List<Pile>? {
            r.tick()
            val f = r.frame ?: return null
            // ягоды дальше 2,6 клетки от куста не берём: это чужие
            val ps = r.nearPiles(f, false, tx, ty).filter { Math.hypot(r.curX + it.ux - tx, r.curY + it.uy - ty) <= (if (r.haveXy) 2.6 else 3.4) }
            if (ps.isNotEmpty()) seenRed = true
            return ps
        }
        var left = -1
        var waits = 0
        var steps = 0
        var tgU = 0.0
        var tgV = 0.0
        var tgT = 0L
        var haveTg = false
        var nearT = 0L
        var stuckU = 0.0
        var stuckV = 0.0
        // p113: запоминаем, где (в мировых координатах) лежали упавшие ягоды; если ягода пропала из вида, а мы на неё не наступали, идём к этому месту
        val memX = ArrayList<Double>()
        val memY = ArrayList<Double>()
        val memC = ArrayList<Int>()
        var memTrips = 0
        var phaseLimit = 4000L
        while (r.alive() && SystemClock.elapsedRealtime() - p0 < phaseLimit) {
            val ps = look()
            if (ps == null) { Thread.sleep(40L); continue }
            left = ps.size
            if (r.haveXy) {
                // ягоду, на которую уже наступили (мы в пределах 1,2 клетки), из памяти убираем
                var k = memX.size - 1
                while (k >= 0) {
                    if (Math.hypot(memX[k] - r.curX, memY[k] - r.curY) <= 1.2) { memX.removeAt(k); memY.removeAt(k); memC.removeAt(k) }
                    k--
                }
                for (c in ps) {
                    val wx = r.curX + c.ux
                    val wy = r.curY + c.uy
                    var found = -1
                    for (j in memX.indices) {
                        if (Math.hypot(memX[j] - wx, memY[j] - wy) < 1.0) { found = j; break }
                    }
                    if (found >= 0) {
                        memX[found] = wx
                        memY[found] = wy
                        memC[found] = memC[found] + 1
                    } else {
                        memX.add(wx)
                        memY.add(wy)
                        memC.add(1)
                    }
                }
            }
            if (ps.isEmpty()) {
                waits++
                if (waits >= 2) {
                    var bj = -1
                    var bdist = 1e9
                    if (memTrips < 3 && r.haveXy) {
                        for (j in memX.indices) {
                            if (memC[j] < 2) continue
                            val dj = Math.hypot(memX[j] - r.curX, memY[j] - r.curY)
                            if (dj < bdist) { bdist = dj; bj = j }
                        }
                    }
                    if (bj >= 0) {
                        val mx = memX[bj]
                        val my = memY[bj]
                        memX.removeAt(bj)
                        memY.removeAt(bj)
                        memC.removeAt(bj)
                        memTrips++
                        phaseLimit += 2500L
                        r.log("MEMO go=" + r.r1(mx) + "," + r.r1(my) + " from=" + r.curX + "," + r.curY + " d=" + r.r1(bdist) + " trip=" + memTrips)
                        val gr = r.goTo(mx, my, 0.8, 2500L, "memo")
                        r.joyLogOn(false)
                        r.log("MEMO_RESULT " + gr + " xy=" + r.curX + "," + r.curY)
                        waits = 0
                        continue
                    }
                    break
                }
                Thread.sleep(60L)
                continue
            }
            waits = 0
            val nowS = SystemClock.elapsedRealtime()
            // где окажемся, когда новая команда начнёт действовать
            val m = moved(nowS - LAG_MS, nowS)
            // где на этом кадре должна быть прошлая цель
            var eu = 1e9
            var ev = 1e9
            if (haveTg) {
                val done = moved(tgT - LAG_MS, nowS - LAG_MS)
                eu = tgU - done[0]
                ev = tgV - done[1]
            }
            // p115: держимся одной ягоды, пока она видна; другую берём только когда эта пропала
            var p: Pile? = null
            var best = 1.2
            if (haveTg) {
                for (c in ps) {
                    val dd = Math.min(Math.hypot(c.ux - eu, c.uy - ev), Math.hypot(c.ux - tgU, c.uy - tgV))
                    if (dd < best) { best = dd; p = c }
                }
            }
            if (p == null) {
                best = 1e9
                for (c in ps) {
                    val dd = Math.hypot(c.ux - m[0], c.uy - m[1])
                    if (dd < best) { best = dd; p = c }
                }
                nearT = 0L
            }
            steps++
            if (p == null) {
                // все видимые кучи накроются текущим курсом: курс не меняем
                r.log("STEER " + steps + " keep n=" + ps.size)
                acc.joyRelease()   // p114: накроемся текущим курсом: стоп, а не бег дальше
            } else {
                tgU = p.ux
                tgV = p.uy
                tgT = nowS
                haveTg = true
                r.log("STEER " + steps + " ux=" + r.r1(p.ux) + " uy=" + r.r1(p.uy) + " d=" + r.r1(Math.hypot(p.ux, p.uy)) + " n=" + ps.size + " aim=" + r.r1(p.ux - m[0]) + "," + r.r1(p.uy - m[1]))
                val aimX = p.ux - m[0]
                val aimY = p.uy - m[1]
                val alen = Math.hypot(aimX, aimY)
                // p115: ягода 400 мс не приближается и не отдаляется: длинный толчок прямо на неё
                if (nearT == 0L || Math.hypot(p.ux - stuckU, p.uy - stuckV) > 0.25) {
                    nearT = nowS
                    stuckU = p.ux
                    stuckV = p.uy
                } else if (nowS - nearT > 400L) {
                    r.log("NUDGE ux=" + r.r1(p.ux) + " uy=" + r.r1(p.uy))
                    send(p.ux, p.uy, 450L)
                    nearT = 0L
                    Thread.sleep(300L)
                    continue
                }
                if (alen < 0.12) {
                    acc.joyRelease()
                } else {
                    // p115: пробегаем чуть дальше ягоды и не шлём толчки короче 180 мс
                    send(aimX, aimY, Math.max(180L, Math.min(350L, ((alen + 0.4) / WALK_CPS * 1000.0).toLong())))
                }
            }
            Thread.sleep(40L)
        }
        if (left != 0) acc.joyRelease()
        val g = r.pickups - pk0
        r.pickMs += SystemClock.elapsedRealtime() - p0
        r.log("COLLECT_END red_left=" + left + " icons=" + g + " seen_red=" + seenRed + " passes=" + pass + " steps=" + steps)
        if (left == 0) {
            if (seenRed || g >= 1) { r.picked++; return "collected" }
            r.dump("no_pile")
            return "no_pile"
        }
        r.dump("pile_left")
        return if (left < 0) "picked_unknown" else "pile_left"
    }

    private fun session(host: FeatureHost, acc: BotAccessibilityService, my: Int, w: Int, h: Int) {
        val r = Run(host, acc, w, h) { runId == my }
        acc.rollLog = { s: String -> r.log("  R " + s) }
        r.loadObst()
        var why = "disabled"
        val results = ArrayList<String>()
        try {
            val rt = Runtime.getRuntime()
            r.log("START p116 stamp=" + r.stamp + " model=" + Build.MODEL + " mfr=" + Build.MANUFACTURER + " sdk=" + Build.VERSION.SDK_INT + " screen=" + w + "x" + h +
                " mem_free_mb=" + rt.freeMemory() / 1048576L + " mem_total_mb=" + rt.totalMemory() / 1048576L + " mem_max_mb=" + rt.maxMemory() / 1048576L)
            while (runId == my && SystemClock.elapsedRealtime() - r.t0 < 2000L) Thread.sleep(50)
            val bushes = BerryScanFeature.bushPoints(host)
            r.log("BUSHES n=" + bushes.size)
            for (i in bushes.indices) r.log("  #" + (i + 1) + " " + r.r1(bushes[i][0]) + "," + r.r1(bushes[i][1]))
            if (bushes.isEmpty()) { why = "no_bushes"; return }
            acc.joyReset()
            val visited = BooleanArray(bushes.size)
            var visits = 0
            r.log("HELPER p115 loaded n=" + BerryHelper.load(host.appContext()))
            while (runId == my && visits < MAX_VISITS) {
                var tries = 0
                while (runId == my && !r.tick() && tries < START_TRIES) {
                    tries++
                    r.log("start xy=? " + r.failWhy)
                    if (tries == 10 || tries == 50) r.dump("startxy")
                    if (tries >= 8 && r.failWhy.contains("MediaProjection")) {
                        why = "no_capture"
                        host.toast("Захват экрана не работает: перезапустите захват и запустите тест заново")
                        return
                    }
                    Thread.sleep(200)
                }
                if (runId != my) return
                if (!r.haveXy) { why = if (visits == 0) "no_xy_at_start" else "no_xy_between"; return }
                var bd = 1e9
                var bi = -1
                var bcost = 1e9
                for (i in bushes.indices) {
                    if (visited[i]) continue
                    val d = Math.hypot(bushes[i][0] - r.curX, bushes[i][1] - r.curY)
                    val cost = d + BerryHelper.penalty(bushes[i][0], bushes[i][1])
                    if (cost < bcost) { bcost = cost; bd = d; bi = i }
                }
                if (bi < 0) { r.log("NO_MORE_BUSHES"); break }
                visited[bi] = true
                val tx = bushes[bi][0]
                val ty = bushes[bi][1]
                r.log("TARGET #" + (bi + 1) + " " + r.r1(tx) + "," + r.r1(ty) + " from=" + r.curX + "," + r.curY + " dist=" + r.r1(bd) + " visit=" + (visits + 1))
                r.scene("start")
                val limit = Math.min(120000L, (bd / 6.0 * 2000.0).toLong() + 20000L)
                r.approach = ""
                val w0 = SystemClock.elapsedRealtime()
                val res = r.goTo(tx, ty, 1.2, limit, "walk")
                val walk = SystemClock.elapsedRealtime() - w0
                r.walkMs += walk
                r.joyLogOn(false)
                r.log("WALK_RESULT " + res + " " + acc.joyStats())
                if (res != "arrived") { why = "walk_" + res; r.log("WALK_FAIL bush=#" + (bi + 1) + " ms=" + walk); return }
                val s0 = r.stepMs
                val p0 = r.pickMs
                val pkv = r.pickups
                val cr = collect(r, tx, ty)
                r.log("ICONS bush=#" + (bi + 1) + " n=" + (r.pickups - pkv) + " max_px=" + r.iconMax + " result=" + cr)
                r.iconMax = 0
                visits++
                r.log("HELPER bush=#" + (bi + 1) + " " + BerryHelper.record(host.appContext(), tx, ty, cr, walk))
                results.add("#" + (bi + 1) + "=" + cr)
                r.log("TIME bush=#" + (bi + 1) + " walk_ms=" + walk + " step_ms=" + (r.stepMs - s0) + " pick_ms=" + (r.pickMs - p0) + " done_at=" + System.currentTimeMillis())
                r.log("VISIT n=" + visits + " bush=#" + (bi + 1) + " world=" + r.r1(tx) + "," + r.r1(ty) + " result=" + cr + " ticks=" + r.ticks + " pngs=" + r.pngN + " ms=" + (SystemClock.elapsedRealtime() - r.t0))
                val st = r.saveThread
                if (st == null || !st.isAlive) {
                    val th = Thread { save(host, r) }
                    th.isDaemon = true
                    r.saveThread = th
                    th.start()
                }
            }
            if (runId == my) why = "done"
        } catch (e: Throwable) {
            why = "error"
            r.log("ERROR " + e)
        } finally {
            if (runId == my) {
                r.joyLogOn(true)
                acc.joyStop()
                SystemClock.sleep(600L)
            }
            r.joyLogOn(false)
            try { r.pngThread?.join(4000L) } catch (quiet: Throwable) { Quiet.note("BerryFarmFeature.kt:1126", quiet) }
            r.log("SUMMARY bushes=" + results.joinToString(",") + " picked=" + r.picked + " pushes=" + r.pushes + " stalls=" + r.stalls +
                " kick_fixed=" + r.kickFixed + " repress=" + r.represses + " hinted=" + r.hinted + " obst=" + r.obst.size + " pre=" + r.preDetours + " still_kicks=" + r.stillKicks + " icons=" + r.pickups + " rolls=" + r.rolls + " overshoots=" + r.overshoots + " label_hits=" + r.labelHits + " detours=" + r.detours + " xy_losses=" + r.xyLosses + " xy_lost_ms=" + r.xyLostMs +
                " walk_ms=" + r.walkMs + " step_ms=" + r.stepMs + " pick_ms=" + r.pickMs + " pngs=" + r.pngN)
            r.log("END why=" + why + " " + acc.joyStats())
            try { r.saveThread?.join(3000L) } catch (quiet: Throwable) { Quiet.note("BerryFarmFeature.kt:1131", quiet) }
            save(host, r)
            if (runId == my) host.toast("Тест окончен: " + why)
        }
    }

    /** Пишет лог в один и тот же файл: после каждого куста и в конце. */
    private fun save(host: FeatureHost, r: Run) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            val ctx = host.appContext()
            var uri = r.logUri
            if (uri == null) {
                val cv = ContentValues()
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "fishbot_farm_" + r.stamp + ".txt")
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
                uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return
                r.logUri = uri
            }
            val text = synchronized(r.sb) { r.sb.toString() }
            ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        } catch (quiet: Throwable) { Quiet.note("BerryFarmFeature.kt:1153", quiet) }
    }
}
