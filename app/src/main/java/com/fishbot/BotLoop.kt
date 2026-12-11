package com.fishbot

import android.os.SystemClock

/**
 * Цикл рыбалки: заброс -> ждём поклёвку (значок "!") -> подсечка -> мини-игра -> повтор.
 * Всё по картинке экрана (Vision), нажатия - через BotAccessibilityService.
 */
class BotLoop(
    private val grab: ScreenGrabber,
    private val prefs: Prefs,
    private val onState: (String) -> Unit,
    private val onStop: (String) -> Unit,
    private val onCatch: () -> Unit,
    private val onTap: (Int, Int) -> Unit = { _, _ -> }
) {
    @Volatile
    var active = false
        private set
    private var phantom: IntArray? = null   // p83: запомненный прямоугольник зоны-фантома {xl, xr, top, bottom}
    @Volatile private var phantomAbort = false
    @Volatile private var stopBy = ""   // p84: кто остановил бота: user | fail | service
    private var widthRejT = 0L   // p85: когда последний раз сообщали о зоне не той ширины
    @Volatile private var lastBad = "-"   // p89: итог последней мини-игры: "" хороший, "-" не считать, иначе причина
    private var badStreak = 0   // p89: плохих забросов подряд
    private var zoneAbs: IntArray? = null   // {xl, xr, top, bottom} в координатах экрана
    private val rod = RodSwap(grab, onState) { active }

    fun start() {
        if (active) return
        stopBy = ""
        active = true
        Thread {
            try {
                loop()
            } catch (e: InterruptedException) {
                // остановлено
            } catch (e: Throwable) {
                fail("Ошибка: ${e.message}")
            }
        }.also { it.isDaemon = true }.start()
    }

    fun stop(by: String = "user") {
        if (stopBy.isEmpty()) stopBy = by
        active = false
        BotAccessibilityService.instance?.setHold(false, 0f, 0f)
    }

    private fun fail(msg0: String) {
        if (!active) return
        val msg = if (msg0.contains("нет годной удочки")) "Запасных удочек не осталось" else msg0   // p89
        if (stopBy.isEmpty()) stopBy = "fail"
        active = false
        BotAccessibilityService.instance?.setHold(false, 0f, 0f)
        CycleLog.ev(now(), "STOP", "by=$stopBy msg=$msg")   // p89
        BotAccessibilityService.instance?.let { CycleLog.flush(it) }   // p89
        onStop(msg)
    }

    /** p89: сторож качества: бот встаёт на паузу, причина в fishbot_cycle.csv. */
    private fun guardPause(why: String) {
        CycleLog.ev(now(), "GUARD", why)
        stopBy = "guard"
        fail("Сторож качества: $why. Пауза")
    }

    private fun now() = SystemClock.elapsedRealtime()

    /** Тап с сообщением в панель (рисует кружок в точке нажатия). */
    private fun tapAt(acc: BotAccessibilityService, x: Int, y: Int) {
        onTap(x, y)
        acc.tap(x.toFloat(), y.toFloat())
    }

    private fun nap(ms: Long) {
        val end = now() + ms
        while (active && now() < end) Thread.sleep(minOf(20L, maxOf(1L, end - now())))
    }

    // ---------------------------------------------------------------- зрение

    /** Есть ли мини-игра на экране (ищем зелёную/коричневую зону в правой половине). */
    private fun peekBar(W: Int, sc: Double): Boolean {
        val img = grab.latest() ?: return false
        val x0 = (W * 0.5).toInt()
        val w = img.width - x0
        val px = grab.region(img, x0, 0, w, img.height)
        // p83: правые ~100 px кадра не ищем: там бывает зона-фантом (неподвижная, упирается в край экрана)
        val cutX = maxOf(0, minOf(w, img.width - (100 * sc).toInt() - x0))
        for (yy in 0 until img.height) { val b = yy * w; for (xx in cutX until w) { if (b + xx < px.size) px[b + xx] = 0 } }
        val ph = phantom
        if (ph != null) {   // p83: затираем найденный фантом, чтобы нашлась настоящая зона
            for (yy in maxOf(0, ph[2])..minOf(img.height - 1, ph[3])) {
                val b = yy * w
                for (xx in maxOf(0, ph[0] - x0)..minOf(w - 1, ph[1] - x0)) { if (b + xx < px.size) px[b + xx] = 0 }
            }
        }
        val z = Vision.findZone(px, w, img.height, sc) ?: return false
        if (z[2] < 430 * sc || z[3] > 1010 * sc) return false
        val zwid = (z[1] - z[0] + 1) / sc   // p85: настоящая зона 52-54 px, ложные 46, 60, 64, 66, 70
        if (zwid < 49.0 || zwid > 57.0) {
            if (now() - widthRejT > 3000) { widthRejT = now(); onState("зона нестандартной ширины: ${zwid.toInt()} px") }
            return false
        }
        zoneAbs = intArrayOf(z[0] + x0, z[1] + x0, z[2], z[3])
        return true
    }

    /** Есть ли значок "!" на кнопке рыбалки. Лёгкая проверка небольшой области. */
    private fun peekBite(W: Int, H: Int, sc: Double, bx: Int, by: Int): Boolean {
        val img = grab.latest() ?: return false
        val x0 = maxOf(0, bx - (0.07 * W).toInt())
        val y0 = maxOf(0, by - (0.13 * H).toInt())
        val x1 = minOf(img.width, bx + (0.07 * W).toInt())
        val y1 = minOf(img.height, by + (0.10 * H).toInt())
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return false
        val px = grab.region(img, x0, y0, w, h)
        Diag.badge(px, w, h, onState)
        return Vision.hasBite(px, w, h, sc)
    }

    // ------------------------------------------------------------------ цикл

    private fun loop() {
        var misses = 0
        var softFails = 0
        badStreak = 0   // p89
        val ctl = Pilot()
        while (active) {
            val acc = BotAccessibilityService.instance
            if (acc == null) { fail("Включите спецвозможности FishBot"); return }
            if (!prefs.hasButton) { fail("Сначала калибровка кнопки (⌖)"); return }
            grab.ensure()
            val W = grab.width
            val H = grab.height
            if (W < H) { onState("поверните экран"); nap(500); continue }
            val sc = H / 1220.0
            val bx = (prefs.btnX * W).toInt()
            val by = (prefs.btnY * H).toInt()

            var bar = peekBar(W, sc)
            var bite = !bar && peekBite(W, H, sc, bx, by)
            CycleLog.ev(now(), "LOOP", "bar=$bar bite=$bite misses=$misses")   // p87

            if (!bar && !bite) {
                onState("заброс")
                tapAt(acc, bx, by)
                CycleLog.ev(now(), "CAST_TAP", "")   // p87
                nap(900)
                CycleLog.ev(now(), "CAST_NAP_DONE", "")   // p87
                if (rod.brokenNow()) {
                    if (rod.swap(acc)) { softFails = 0; misses = 0; continue }
                    if (rod.soft && ++softFails < 3) { /* ложная тревога: ловим дальше */ }
                    else { fail("Удочку не удалось одеть: ${rod.lastWhy}"); return }
                }
                onState("ожидание")
                val t0 = now()
                CycleLog.ev(now(), "WAIT_START", "timeout=${prefs.biteTimeoutSec}")   // p87
                while (active && now() - t0 < prefs.biteTimeoutSec * 1000L) {
                    if (peekBite(W, H, sc, bx, by)) { bite = true; break }
                    nap(15)
                }
                if (!active) return
                CycleLog.ev(now(), if (bite) "BITE_SEEN" else "WAIT_TIMEOUT", "waited=${now() - t0}")   // p87
                if (!bite) {
                    if (rod.brokenNow()) {
                        if (rod.swap(acc)) { softFails = 0; misses = 0; continue }
                        if (rod.soft && ++softFails < 3) { /* ложная тревога: ловим дальше */ }
                        else { fail("Удочку не удалось одеть: ${rod.lastWhy}"); return }
                    }
                    misses++
                    if (misses >= prefs.maxMiss) { fail("Нет поклёвок $misses раз подряд"); return }
                    onState("нет поклёвки")
                    CycleLog.ev(now(), "NO_BITE", "misses=$misses"); CycleLog.flush(acc)   // p87
                    continue
                }
            }
            misses = 0
            softFails = 0

            if (bite) {
                onState("подсечка")
                tapAt(acc, bx, by)
                val t0 = now()
                CycleLog.ev(now(), "HOOK_TAP", "")   // p87
                var retried = false
                while (active && now() - t0 < 3500) {
                    nap(40)
                    if (peekBar(W, sc)) { bar = true; break }
                    if (!retried && now() - t0 > 1200 && peekBite(W, H, sc, bx, by)) {
                        tapAt(acc, bx, by); retried = true
                    }
                }
                CycleLog.ev(now(), if (bar) "BAR_SEEN" else "BAR_MISS", "after=${now() - t0}")   // p87
                if (!bar) { CycleLog.flush(acc); continue }
            }

            if (bar && active) {
                phantomAbort = false
                CycleLog.ev(now(), "PLAY_START", "")   // p87
                lastBad = "-"   // p89
                val rodHit = play(W, sc, bx, by, ctl)
                CycleLog.ev(now(), "PLAY_END", "rodHit=$rodHit phantom=$phantomAbort")   // p87
                if (lastBad.isEmpty()) badStreak = 0   // p89: сторож качества
                else if (lastBad != "-") {
                    badStreak++
                    CycleLog.ev(now(), "BAD_CAST", "reason=$lastBad streak=$badStreak")
                    if (badStreak >= 3) { badStreak = 0; guardPause("3 плохих заброса подряд (последний: $lastBad)"); return }
                }
                if (phantomAbort) { onState("фантом зоны, ищу настоящую"); continue }
                if (rodHit) {           // удочка сломалась во время мини-игры
                    if (rod.swap(acc)) { softFails = 0; misses = 0; continue }
                    if (rod.soft && ++softFails < 3) { continue }
                    fail("Удочку не удалось одеть: ${rod.lastWhy}"); return
                }
                onCatch()
                onState("пауза после улова")
                CycleLog.ev(now(), "PAUSE_START", ""); CycleLog.flush(acc)   // p87
                nap(2500)
                CycleLog.ev(now(), "PAUSE_END", "")   // p87
            }
        }
    }

    /** p90: уровень шкалы прогресса 0..100 по столбцу x; -1 = в этом столбце не шкала. */
    private fun readProgress(px: IntArray, w: Int, h: Int, x: Int, sc: Double): Int {
        val y0 = (462 * sc).toInt()
        val y1 = minOf(h - 1, (983 * sc).toInt())
        if (x < 0 || x >= w || y1 <= y0) return -1
        var ok = 0
        var top = -1
        var cand = -1
        for (y in y0..y1) {
            val c = px[y * w + x]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            val fill = (g >= 135 && g - r >= 50 && b < 120) || (r >= 160 && g in 105..215 && b < 90)
            val hi = maxOf(r, g, b)
            if (fill || hi < 80 || hi - minOf(r, g, b) < 20 || b < 20) ok++
            if (fill && top < 0) {
                if (cand >= 0 && y - cand <= 3) top = cand else cand = y
            }
        }
        if (ok * 100 < (y1 - y0 + 1) * 85) return -1
        if (top < 0) return 0
        return (((985 * sc - top) * 100) / (525 * sc)).toInt().coerceIn(0, 100)
    }

    // ------------------------------------------------------------ мини-игра

    private fun play(W: Int, sc: Double, bx: Int, by: Int, ctl: Pilot): Boolean {
        val acc = BotAccessibilityService.instance ?: return false
        val z0 = zoneAbs ?: return false
        onState("мини-игра")
        val zw = z0[1] - z0[0] + 1
        val sx0 = maxOf(0, z0[0] - zw)
        val sx1 = minOf(W - 1, z0[1] + zw)
        val sw = sx1 - sx0 + 1
        val tp = HoldPilot(); var fOff = 0.0
        val vOld = (HoldPilot.casts % 2 == 1)
        HoldPilot.casts += 1
        val vr = if (vOld) "OLD" else "NEW"
        tp.setLegacy(vOld)
        val trk = Tracker()
        FlightLog.start(vr)
        var last: IntArray? = null
        var lastZoneT = 0L
        var lastOk = now()
        val tStart = now()
        var prevT = tStart
        var endWhy = "stopped"
        var sT = -1L; var sTop = 0; var sBot = 0   // p83: детектор неподвижной зоны
        var rodBroken = false
        var sfAll = 0; var sfM = 0; var sfIn = 0; var sfBlind = 0; var sfPress = 0   // p84: счётчики для строки заброса
        var sfZMin = 99999; var sfZMax = -1
        var sfZPairs = 0; var sfZFast = 0; var zpT = 0L; var zpTop = 0   // p86: скорость зоны
        var pgLast = -1; var pgMax = -1   // p90: уровень шкалы прогресса, %
        var pgNow = -2   // p92: прогресс в текущем кадре для лога (-2 = зоны нет)
        val pgX = (z0[0] + z0[1]) / 2 + (63 * sc).toInt() - sx0
        var qHits = 0
        var lastQ = 0L
        try {
            while (active) {
                var img = grab.poll()
                if (img == null) {
                    Thread.sleep(3)
                    if (now() - lastOk > 800) { endWhy = "no_frames"; break }
                    continue
                }
                val tg = now()
                if (tg - lastQ >= 300) {
                    lastQ = tg
                    if (rod.brokenQuick()) {
                        if (++qHits >= 3) {
                            if (rod.confirmAlarm()) { rodBroken = true; endWhy = "rod_broken"; break }
                            qHits = 0
                        }
                    } else qHits = 0
                    // brokenQuick() мог взять новый кадр через latest() и закрыть прежний: берём актуальный
                    img = grab.latest() ?: continue
                }
        val h = img.height
                val px = grab.region(img, sx0, 0, sw, h)
                val t = now()
                val zRaw = Vision.findZone(px, sw, h, sc)
                val z = if (zRaw != null && (zRaw[2] < 430 * sc || zRaw[3] > 1010 * sc)) null else zRaw
                if (z != null) { last = z; lastZoneT = t }
                pgNow = -2   // p92
                if (z != null) {   // p90: только чтение, на управление не влияет
                    val pg = readProgress(px, sw, h, pgX, sc)
                    pgNow = pg   // p92
                    if (pg >= 0) { pgLast = pg; if (pg > pgMax) pgMax = pg }
                }
                if (z != null) {   // p86: считаем долю кадров с быстрой зоной (> 500 px/с)
                    val dz = t - zpT
                    if (zpT > 0L && dz >= 1L && dz <= 500L) { sfZPairs++; if (Math.abs(z[2] - zpTop) * 1000.0 > 500.0 * sc * dz) sfZFast++ }
                    zpT = t; zpTop = z[2]
                }
                if (z != null) {   // p83: настоящая зона двигается; неподвижна у края > 1 с (иначе > 5 с) = фантом
                    if (sT < 0 || Math.abs(z[2] - sTop) > 4 || Math.abs(z[3] - sBot) > 4) { sT = t; sTop = z[2]; sBot = z[3] }
                    else if (t - sT > (if (z0[1] >= W - 3) 1000L else 5000L)) { phantom = intArrayOf(z0[0] - 8, z0[1] + 8, z[2] - 12, z[3] + 12); phantomAbort = true; endWhy = "phantom"; break }
                }
                val lz = last
                if (lz != null && t - lastZoneT < 1000) {
                    val m = trk.find(px, sw, h, lz, sc, t, false)
                    val zk = if (lz.size > 4) lz[4] else -1
                    if (!m.isNaN()) {
                        lastOk = t
                        val fy = Vision.findFish(px, sw, h, lz, sc, m); if (!fy.isNaN()) fOff += 0.2 * ((fy - (lz[2] + lz[3]) / 2.0) - fOff); val aim = (lz[2] + lz[3]) / 2.0 + fOff; val hms = tp.decide(t / 1000.0, m, lz[2].toDouble(), lz[3].toDouble(), aim); val hold = hms > 0
                        val tDec = now() - tg
        val sent = hold && acc.pulse(bx.toFloat(), by.toFloat(), hms.toLong())
        val tSend = if (hold) now() - tStart else -1L
        if (sent) tp.pressed(t / 1000.0, hms)
        sfAll++; sfM++; if (sent) sfPress++
        val mi = m.toInt(); if (mi >= lz[2] && mi <= lz[3]) sfIn++
        if (lz[2] < sfZMin) sfZMin = lz[2]; if (lz[2] > sfZMax) sfZMax = lz[2]
                        FlightLog.row("${t - tStart},${m.toInt()},${lz[2]},${lz[3]},${tp.v.toInt()},${tp.p.toInt()},$hms,${t - prevT},${trk.state},${trk.bands},$zk,${tp.up.toInt()},${tp.streakNow()},$tDec,$tSend,$vr,${if (fy.isNaN()) -1 else fy.toInt()},${fOff.toInt()},${aim.toInt()},${tp.vm.toInt()},${lz[3] - lz[2]},${tp.needLast.toInt()},${tp.dRaw},${lz.size},$pgNow")
                    } else {
                        val hold = false
                        if (hold) acc.pulse(bx.toFloat(), by.toFloat())
                        sfAll++; sfBlind++; FlightLog.row("${t - tStart},NaN,${lz[2]},${lz[3]},0,0,${if (hold) 1 else 0},${t - prevT},${trk.state},${trk.bands},$zk,${tp.up.toInt()},${tp.streakNow()},-1,-1,$vr,-1,${fOff.toInt()},-1,${tp.vm.toInt()},${lz[3] - lz[2]},-1,0,${lz.size},$pgNow")
                    }
                } else {
                    acc.setHold(false, bx.toFloat(), by.toFloat())
                    sfAll++; sfBlind++; FlightLog.row("${t - tStart},NOZONE,0,0,0,0,0,${t - prevT},9,,0,${tp.up.toInt()},${tp.streakNow()},-1,-1,$vr,-1,${fOff.toInt()},-1,0,0,-1,0,0,$pgNow")
                }
                prevT = t
                if (t - lastOk > 800) { endWhy = "zone_lost"; break }
            if (t - tStart > 40000) { endWhy = "timeout"; break }
            }
        } finally {
            acc.setHold(false, bx.toFloat(), by.toFloat())
            val durMs = now() - tStart
            val sby = if (endWhy == "stopped") stopBy.ifEmpty { "?" } else ""
            val inzP = if (sfM > 0) sfIn * 100 / sfM else -1
            val blP = if (sfAll > 0) sfBlind * 100 / sfAll else -1
            val edge = if (z0[1] >= W - 3) 1 else 0
            val zfP = if (sfZPairs > 0) sfZFast * 100 / sfZPairs else -1
            lastBad = if (endWhy == "stopped" || endWhy == "rod_broken") "-" else if (endWhy == "phantom") "phantom" else if (endWhy == "timeout") "timeout" else if (inzP in 0..39) "zone_${inzP}pct" else if (zfP >= 30) "zfast_${zfP}pct" else ""   // p89
            FlightLog.save(acc, endWhy, "cast=${HoldPilot.casts},W=$W,sc=$sc,bx=$bx,by=$by,zw=$zw,sw=$sw,build=$FB_BUILD,patches=$FB_PATCHES,stopby=$sby,dur=$durMs,inz=$inzP,blind=$blP,edge=$edge,zfast=$zfP")
            SessionLog.add(acc, "${System.currentTimeMillis()},$FB_BUILD,${HoldPilot.casts},$vr,$endWhy,$sby,$durMs,$inzP,$blP,$sfPress,${if (sfZMax < 0) -1 else sfZMin},$sfZMax,$zw,$sw,$edge,${if (endWhy == "phantom") 1 else 0},${if (rodBroken) 1 else 0},$zfP,$pgLast,$pgMax,${if (pgLast >= 90) "yes" else if (pgLast in 0..10) "no" else "unclear"}")
        }
        return rodBroken
    }
}
