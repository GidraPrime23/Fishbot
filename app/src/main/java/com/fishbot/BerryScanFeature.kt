package com.fishbot

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore

/**
 * Ягоды, ШАГ 2 (эксперимент): поиск куста с красными ягодами на кадре. Бот НЕ двигается.
 * Галочка в меню: через 6 с, потом раз в секунду 30 секунд берётся кадр экрана; на нём ищутся красно-оранжевые
 * кластеры на зелёном фоне (HUD, джойстик, верх и низ экрана исключены). Для каждого найденного куста в лог
 * пишутся центр, рамка, число красных точек, доля зелёного рядом и смещение от персонажа (пиксели и единицы X/Y).
 * Найденные кусты запоминаются (список KNOWN в конце лога). В «Загрузки» кладутся fishbot_scan_*.txt (лог),
 * fishbot_scan_*_fN.png (кадр с рамками) и fishbot_scan_*_fN_xy.png (вырез со счётчиком X/Y).
 * Повторить: снять галочку и поставить снова. Ловля при включении останавливается.
 */
object BerryScanFeature : Feature {
    override val id = "berryscan"
    override val title = "Ягоды: поиск куста (тест)"
    override val needs = setOf(Need.CAPTURE)
    override val defaultOn = false

    private const val START_DELAY_MS = 6000L
    private const val PERIOD_MS = 1000L
    private const val FRAMES = 30
    private const val MAX_PNG = 6

    // Калибровка шага 1 (кадр 2712x1220): 1 единица X = 57 px, 1 единица Y = 37 px, персонаж в центре кадра.
    private const val REF_W = 2712.0
    private const val PX_PER_X = 57.0
    private const val PX_PER_Y = 37.0
    private const val CHAR_X = 0.500
    private const val CHAR_Y = 0.501

    // Пороги отбора кластера (подбираются по логу и картинкам).
    private const val HOT_CELL = 3        // красных пикселей в клетке, чтобы клетка считалась «горячей»
    private const val MIN_RED = 30        // меньше: «small»
    private const val MAX_RED = 900       // больше: «big»
    private const val MIN_GREEN_PCT = 10  // зелёного вокруг, %; меньше: «nogreen»
    private const val MAX_YELLOW = 30     // жёлтых/оранжевых точек вокруг (на кадре 2712 px); больше: «label» (текст клана, значок, искры)
    private const val MAX_WHITE = 250     // белых точек вокруг (на кадре 2712 px); больше: «label» (значок клана, цифра уровня); кости и волки рядом (до ~175) допустимы
    private const val MERGE_R2 = 1.44    // слияние кустов в мире: расстояние меньше 1,2 клетки (разброс одного куста в тесте не больше 0,7)
    private const val MAX_JUMP = 25      // счётчик X/Y: больше столько клеток за кадр считается ошибкой чтения (пока не подтвердит следующий кадр)
    private const val GRID_W = 6         // образец цифры: сетка 6 x 10
    private const val GRID_H = 10
    private const val BEST_MAX = 58.0    // цифра принимается, если расстояние до образца не больше
    private const val MARGIN_MIN = 22.0  // и до второго по близости образца дальше хотя бы на столько
    private const val HINT_BEST_MAX = 200.0  // p111: чтение с подсказкой: цифра принимается, если расстояние до образца не больше
    private const val HINT_MARGIN = 20.0     // и до второго образца дальше хотя бы на столько (иначе цифра считается закрытой)
    private const val FOLIAGE_PAD = 6    // рамка красного расширяется на столько px (на кадре 2712 px) при подсчёте листвы
    private const val MIN_FOLIAGE_PCT = 30  // листвы в рамке меньше, %: «drop» (упавшие ягоды), а не куст
    private const val MIN_ICON_WHITE = 40   // зона плашки: значок «!» только если белых точек вокруг не меньше стольких (на кадре 2712 px); у упавших ягод их 0
    private const val MIN_DROP_W = 24      // упавшие ягоды: рамка красного не уже стольких px (на кадре 2712 px); уже: «item» (предмет с убитого: ящик, пузырёк)
    private const val MAX_DROP_H_PCT = 120  // упавшие ягоды: высота рамки не больше стольких % её ширины; выше: «item» (кучи ягод лежат шире, чем высоки: 12-20 px при ширине 29-33)
    private const val DROP_BIND_R2 = 5.29   // привязка кучи упавших ягод к кусту списка: расстояние меньше 2,3 клетки (в тестах 0,6-2,2), квадрат
    private const val EMPTY_MIN_W = 55      // пустой куст: ширина рамки листвы от стольких px (на кадре 2712 px; пустой ~61)
    private const val EMPTY_MAX_W = 72      // ... до стольких px
    private const val EMPTY_MIN_H = 44      // высота от (пустой ~52)
    private const val EMPTY_MAX_H = 60      // высота до
    private const val EMPTY_MAX_RED = 15    // красных точек вокруг не больше (у кустов с ягодами 47-122)
    private const val EMPTY_MIN_RIM = 70    // рыжих точек ободка под кустом не меньше (сетка через 2 px; у малых пустых 78-111)
    private const val BUSH_FILE = "fishbot_bushes.txt"  // список кустов в «Загрузках» (удалить файл = очистить список)
    private const val MIN_SEEN_SAVE = 3    // куст из запуска попадает в список, если виден не меньше стольких кадров
    private const val BUSH_CHECK_PCT = 15  // самопроверка: листвы в окне 90 x 70 px на месте записанного куста не меньше, %
    private const val MISS_MAX = 3         // столько запусков подряд без листвы на месте куста: куст удаляется из списка
    private const val MIN_SEEN = 5        // кусты, увиденные в меньшем числе кадров, в списке KNOWN помечаются «weak»

    @Volatile private var runId = 0
    @Volatile private var active = false
    @Volatile private var xyLay: IntArray? = null  // p111: раскладка цифр X/Y последнего удачного чтения: nx, ny, строка верха, строка низа, пары x0,x1

    private class Cand(
        val cx: Int, val cy: Int, val x0: Int, val y0: Int, val w: Int, val h: Int,
        val red: Int, val greenPct: Int, val why: String, val yellow: Int, val white: Int, val fol: Int
    )

    private class Known(var ux: Double, var uy: Double, var seen: Int, val first: Int)

    private class Empt(val cx: Int, val cy: Int, val x0: Int, val y0: Int, val w: Int, val h: Int, val cells: Int, val rim: Int, val red: Int)

    private class XyRead(val ok: Boolean, val x: Int, val y: Int, val why: String)

    // запись списка кустов: мировые координаты, сколько раз виден, промахи самопроверки подряд, время (мс); chk и fol считаются за запуск
    private class Saved(var x: Double, var y: Double, var seen: Int, var miss: Int, var last: Long) {
        var chk = 0
        var fol = 0
    }

    // образцы цифр 0-9: сетка 6 x 10, доля белых точек 0..9 (по строкам сверху вниз)
    private val DIGIT_TPL = arrayOf(
        "079991899998990069990068990068990068990069990069899999079991",
        "999930899930007930006930006930006930007930007930899999999999",
        "999992899898000068000069079998899991890000991000999997999998",
        "999992888997000068000068069991069992000068000068899998999991",
        "870089870089870089880089899999899999000089000089000089000089",
        "999999999998990000990000999990999999000089000089999999999990",
        "099990999980990000990000999991999999990099990089999999099990",
        "999999999999990089990089000089000089000089000089000089000089",
        "079991899898890078890078079991079991890078891078899998079991",
        "079992899999990068991068899998079998000068000069069999069991"
    )

    override fun onEnable(host: FeatureHost) {
        host.stopWork()
        val myRun = ++runId
        val size = host.screenSize()
        val w0 = size.first
        val h0 = size.second
        if (w0 < h0) {
            host.toast("Поверните телефон в ландшафт (как в игре)")
            return
        }
        active = true
        val sb = StringBuilder()
        val t0 = SystemClock.elapsedRealtime()
        val th = Thread { scanRun(host, myRun, sb, t0, w0, h0) }
        th.isDaemon = true
        th.start()
        host.toast("Поиск куста через 6 с: закройте меню, встаньте так, чтобы кусты с ягодами были в кадре. Идёт 30 с")
    }

    override fun onDisable(host: FeatureHost) {
        runId++
        active = false
    }

    // p111: чтение X/Y с подсказкой от прошлой позиции (когда обычное чтение не удалось: череп, ветка, полоса опыта поверх цифр)
    private fun isTextLoose(c: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        return r >= 150 && g >= 150 && b >= 135
    }

    // цифра в ячейке по раскладке удачного чтения: 0-9, или -1, если закрыта (расстояние большое или второй образец рядом)
    private fun hintDigit(f: ScanFrame, xa: Int, xb: Int, ya: Int, yb: Int): Int {
        val W = f.w
        val w = xb - xa + 1
        val h = yb - ya + 1
        if (w < GRID_W || h < GRID_H || xa < 0 || xb >= W || yb * W + xb >= f.px.size) return -1
        val out = DoubleArray(10)
        for (d in 0 until 10) out[d] = 1e9
        for (variant in 0 until 2) {
            val g = DoubleArray(GRID_W * GRID_H)
            for (gy in 0 until GRID_H) {
                val y0 = gy * h / GRID_H
                val y1 = maxOf(y0 + 1, (gy + 1) * h / GRID_H)
                for (gx in 0 until GRID_W) {
                    val x0 = gx * w / GRID_W
                    val x1 = maxOf(x0 + 1, (gx + 1) * w / GRID_W)
                    var n = 0
                    for (yy in y0 until y1) {
                        for (xx in x0 until x1) {
                            val c = f.px[(ya + yy) * W + xa + xx]
                            if (if (variant == 0) isText(c) else isTextLoose(c)) n++
                        }
                    }
                    g[gy * GRID_W + gx] = n * 9.0 / ((y1 - y0) * (x1 - x0))
                }
            }
            for (d in 0 until 10) {
                val t = DIGIT_TPL[d]
                var dist = 0.0
                for (i in 0 until GRID_W * GRID_H) {
                    dist += Math.abs((t[i] - '0') - g[i])
                }
                if (dist < out[d]) out[d] = dist
            }
        }
        var best = 1e9
        var second = 1e9
        var bestD = -1
        for (d in 0 until 10) {
            if (out[d] < best) {
                second = best
                best = out[d]
                bestD = d
            } else if (out[d] < second) {
                second = out[d]
            }
        }
        if (best > HINT_BEST_MAX || second - best < HINT_MARGIN) return -1
        return bestD
    }

    // значение координаты в окне center +- rad, совпадающее с читаемыми цифрами; не больше одной закрытой цифры; ближайшее к center
    private fun hintCoord(dg: IntArray, from: Int, n: Int, center: Int, rad: Int): Int {
        var unread = 0
        for (k in 0 until n) if (dg[from + k] < 0) unread++
        if (unread > 1) return -1
        var best = -1
        var bestGap = Int.MAX_VALUE
        var lo = center - rad
        if (lo < 0) lo = 0
        for (v in lo..center + rad) {
            val sv = v.toString()
            if (sv.length != n) continue
            var match = true
            for (k in 0 until n) {
                if (dg[from + k] >= 0 && (sv[k] - '0') != dg[from + k]) { match = false; break }
            }
            if (!match) continue
            val gap = Math.abs(v - center)
            if (gap < bestGap) {
                bestGap = gap
                best = v
            }
        }
        return best
    }

    fun xyHint(f: ScanFrame, hx: Int, hy: Int, rad: Int): IntArray? {
        val lay = xyLay ?: return null
        val nx = lay[0]
        val ny = lay[1]
        val n = nx + ny
        if (lay.size != 4 + 2 * n) return null
        val dg = IntArray(n)
        for (k in 0 until n) dg[k] = hintDigit(f, lay[4 + 2 * k], lay[5 + 2 * k], lay[2], lay[3])
        val x = hintCoord(dg, 0, nx, hx, rad)
        val y = hintCoord(dg, nx, ny, hy, rad)
        if (x < 0 || y < 0) return null
        return intArrayOf(x, y)
    }

    // p111: доля неизменных «предметных» (не земля) точек между двумя кадрами: стоим на месте: ближе к 1, идём: заметно меньше; -1, если мало деталей
    fun stillFrac(a: ScanFrame, b: ScanFrame): Double {
        if (a.w != b.w || a.h != b.h || a.px.size < a.w * a.h || b.px.size < b.w * b.h) return -1.0
        val W = a.w
        val H = a.h
        val y0 = (0.20 * H).toInt()
        val y1 = (0.82 * H).toInt()
        val x0 = (0.25 * W).toInt()
        val x1 = (0.84 * W).toInt()
        val nr = ((y1 - y0) / 24 + 1) * ((x1 - x0) / 24 + 1)
        val rs = IntArray(nr)
        val gs = IntArray(nr)
        val bs = IntArray(nr)
        var m = 0
        var yy = y0
        while (yy < y1) {
            var xx = x0
            while (xx < x1) {
                val c = a.px[yy * W + xx]
                rs[m] = (c shr 16) and 255
                gs[m] = (c shr 8) and 255
                bs[m] = c and 255
                m++
                xx += 24
            }
            yy += 24
        }
        if (m < 20) return -1.0
        java.util.Arrays.sort(rs, 0, m)
        java.util.Arrays.sort(gs, 0, m)
        java.util.Arrays.sort(bs, 0, m)
        val gr = rs[m / 2]
        val gg = gs[m / 2]
        val gb = bs[m / 2]
        var n = 0
        var same = 0
        yy = y0
        while (yy < y1) {
            var xx = x0
            while (xx < x1) {
                if (Math.abs(xx - W / 2) < 90 && Math.abs(yy - H / 2) < 110) { xx += 6; continue }
                val c = a.px[yy * W + xx]
                val r1 = (c shr 16) and 255
                val g1 = (c shr 8) and 255
                val b1 = c and 255
                if (Math.abs(r1 - gr) + Math.abs(g1 - gg) + Math.abs(b1 - gb) > 45) {
                    n++
                    val c2 = b.px[yy * W + xx]
                    val d = Math.abs(r1 - ((c2 shr 16) and 255)) + Math.abs(g1 - ((c2 shr 8) and 255)) + Math.abs(b1 - (c2 and 255))
                    if (d <= 45) same++
                }
                xx += 6
            }
            yy += 6
        }
        if (n < 150) return -1.0
        return same.toDouble() / n
    }

    // p96: доступ для BerryFarmFeature
    fun xyAt(f: ScanFrame): IntArray? { val r = readXy(f); return if (r.ok) intArrayOf(r.x, r.y) else null }
    fun xyWhy(f: ScanFrame): String = readXy(f).why
    fun bushPoints(host: FeatureHost): List<DoubleArray> = loadBushList(host).map { doubleArrayOf(it.x, it.y) }

    // p98: сцена кадра (все найденные объекты с мировыми координатами) и сохранение кадра для BerryFarmFeature
    class SceneItem(val kind: String, val wx: Double, val wy: Double, val info: String)

    fun scene(f: ScanFrame, curX: Int, curY: Int, haveXy: Boolean): List<SceneItem> {
        val out = ArrayList<SceneItem>()
        val s = f.w / REF_W
        for (c in findBushes(f)) {
            val ux = (c.cx - CHAR_X * f.w) / (PX_PER_X * s)
            val uy = -(c.cy - CHAR_Y * f.h) / (PX_PER_Y * s)
            val kind = if (c.why == "ok") "BUSH" else if (c.why == "drop") "DROP" else "NO(" + c.why + ")"
            val wx = if (haveXy) curX + ux else Double.NaN
            val wy = if (haveXy) curY + uy else Double.NaN
            out.add(SceneItem(kind, wx, wy, "c=" + c.cx + "," + c.cy + " box=" + c.x0 + "," + c.y0 + "," + c.w + "," + c.h +
                " red=" + c.red + " green=" + c.greenPct + "% yel=" + c.yellow + " wht=" + c.white + " fol=" + c.fol + "% off_units=" + r1(ux) + "," + r1(uy)))
        }
        try {
            for (e in findEmptyBushes(f)) {
                val ux = (e.cx - CHAR_X * f.w) / (PX_PER_X * s)
                val uy = -(e.cy - CHAR_Y * f.h) / (PX_PER_Y * s)
                val wx = if (haveXy) curX + ux else Double.NaN
                val wy = if (haveXy) curY + uy else Double.NaN
                out.add(SceneItem("EMPTY", wx, wy, "c=" + e.cx + "," + e.cy + " box=" + e.x0 + "," + e.y0 + "," + e.w + "," + e.h +
                    " cells=" + e.cells + " rim=" + e.rim + " red=" + e.red + " off_units=" + r1(ux) + "," + r1(uy)))
            }
        } catch (quiet: Throwable) { Quiet.note("BerryScanFeature.kt:318", quiet) }
        return out
    }

    fun dumpFrame(host: FeatureHost, f: ScanFrame, fi: Int, stamp: Long, log: (String) -> Unit) {
        saveFrame(host, f, findBushes(f), fi, stamp, log)
    }

    private fun r1(v: Double): String = (Math.round(v * 10.0) / 10.0).toString()

    private fun waitMs(ms: Long, myRun: Int): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (runId != myRun) return false
            try { Thread.sleep(50) } catch (_: InterruptedException) { return false }
        }
        return runId == myRun
    }

    private fun scanRun(host: FeatureHost, myRun: Int, sb: StringBuilder, t0: Long, w0: Int, h0: Int) {
        fun log(s: String) { sb.append(SystemClock.elapsedRealtime() - t0).append(' ').append(s).append('\n') }
        var why = "done"
        var frames = 0
        var withBush = 0
        var saved = 0
        val known = ArrayList<Known>()
        val knownDrop = ArrayList<Known>()
        val knownEmpty = ArrayList<Known>()
        val bl = loadBushList(host)
        val blLoaded = bl.size
        var sheetPx: IntArray? = null
        var sheetW = 0
        var sheetH = 0
        var lastX = 0
        var lastY = 0
        var lastFi = -1
        var pendX = 0
        var pendY = 0
        var pendFi = -1
        var xyOk = 0
        var xyBad = 0
        val stamp = System.currentTimeMillis()
        try {
            log("START p79 model=" + Build.MODEL + " sdk=" + Build.VERSION.SDK_INT + " screen=" + w0 + "x" + h0 +
                " scale=" + PX_PER_X + "x" + PX_PER_Y + " px/unit at W=" + REF_W.toInt() + " frames=" + FRAMES)
            if (!waitMs(START_DELAY_MS, myRun)) { why = "disabled"; return }
            var lastPng = -99
            for (fi in 0 until FRAMES) {
                if (runId != myRun) { why = "disabled"; break }
                val tick = SystemClock.elapsedRealtime()
                val f = host.grabFrame()
                if (f == null) {
                    log("F" + fi + " no_frame " + host.grabWhy())
                } else {
                    frames++
                    val t1 = SystemClock.elapsedRealtime()
                    val cands = findBushes(f)
                    val ms = SystemClock.elapsedRealtime() - t1
                    val kept = cands.filter { it.why == "ok" }
                    log("F" + fi + " " + f.w + "x" + f.h + " ms=" + ms + " clusters=" + cands.size + " ok=" + kept.size + " drop=" + cands.count { it.why == "drop" })
                    if (kept.isNotEmpty()) withBush++
                    val rd = readXy(f)
                    var curX = 0
                    var curY = 0
                    var haveXy = false
                    if (rd.ok) {
                        val gap = maxOf(1, fi - lastFi)
                        val okJump = lastFi < 0 || (Math.abs(rd.x - lastX) <= MAX_JUMP * gap && Math.abs(rd.y - lastY) <= MAX_JUMP * gap)
                        val okPend = pendFi >= 0 && Math.abs(rd.x - pendX) <= 3 && Math.abs(rd.y - pendY) <= 3
                        if (okJump || okPend) {
                            haveXy = true
                            curX = rd.x
                            curY = rd.y
                            lastX = rd.x
                            lastY = rd.y
                            lastFi = fi
                            pendFi = -1
                        } else {
                            pendX = rd.x
                            pendY = rd.y
                            pendFi = fi
                        }
                    }
                    if (haveXy) {
                        xyOk++
                        log("  xy=" + curX + "," + curY)
                    } else {
                        xyBad++
                        log("  xy=? " + (if (rd.ok) "jump " + rd.x + "," + rd.y + " last=" + lastX + "," + lastY else rd.why))
                    }
                    if (haveXy && bl.isNotEmpty()) {
                        val sc = f.w / REF_W
                        val jx0c = 0.160 * f.w - 0.16 * f.h
                        val jx1c = 0.160 * f.w + 0.16 * f.h
                        val jy0c = 0.730 * f.h - 0.16 * f.h
                        for (sv in bl) {
                            val ex = CHAR_X * f.w + (sv.x - curX) * PX_PER_X * sc
                            val ey = CHAR_Y * f.h - (sv.y - curY) * PX_PER_Y * sc
                            val hw = 45.0 * sc
                            val hh = 35.0 * sc
                            if (ex - hw < 0.10 * f.w || ex + hw > 0.82 * f.w || ey - hh < 0.12 * f.h || ey + hh > 0.84 * f.h) continue
                            if (ex + hw > jx0c && ex - hw < jx1c && ey + hh > jy0c) continue
                            if (ex - hw < 0.25 * f.w && ey - hh < 0.30 * f.h) continue
                            sv.chk++
                            if (foliageShare(f, ex.toInt(), ey.toInt(), hw.toInt(), hh.toInt()) >= BUSH_CHECK_PCT) sv.fol++
                        }
                    }
                    val s = f.w / REF_W
                    var shown = 0
                    for (c in kept) {
                        val ux = (c.cx - CHAR_X * f.w) / (PX_PER_X * s)
                        val uy = -(c.cy - CHAR_Y * f.h) / (PX_PER_Y * s)
                        val wx = curX + ux
                        val wy = curY + uy
                        if (haveXy) {
                            var kn: Known? = null
                            for (k in known) {
                                val ddx = k.ux - wx
                                val ddy = k.uy - wy
                                if (ddx * ddx + ddy * ddy < MERGE_R2) { kn = k; break }
                            }
                            if (kn == null) {
                                known.add(Known(wx, wy, 1, fi))
                            } else {
                                kn.ux = (kn.ux * kn.seen + wx) / (kn.seen + 1)
                                kn.uy = (kn.uy * kn.seen + wy) / (kn.seen + 1)
                                kn.seen++
                            }
                        }
                        if (shown++ < 8) {
                            log("  OK c=" + c.cx + "," + c.cy + " box=" + c.x0 + "," + c.y0 + "," + c.w + "," + c.h +
                                " red=" + c.red + " green=" + c.greenPct + "% yel=" + c.yellow + " wht=" + c.white + " off_px=" + (c.cx - (CHAR_X * f.w).toInt()) + "," +
                                (c.cy - (CHAR_Y * f.h).toInt()) + " off_units=" + r1(ux) + "," + r1(uy) +
                                " world=" + (if (haveXy) r1(wx) + "," + r1(wy) else "?") + " fol=" + c.fol + "%")
                        }
                    }
                    var shownD = 0
                    for (c in cands) {
                        if (c.why != "drop") continue
                        val dux = (c.cx - CHAR_X * f.w) / (PX_PER_X * s)
                        val duy = -(c.cy - CHAR_Y * f.h) / (PX_PER_Y * s)
                        val dwx = curX + dux
                        val dwy = curY + duy
                        if (haveXy) {
                            var dk: Known? = null
                            for (k in knownDrop) {
                                val ddx = k.ux - dwx
                                val ddy = k.uy - dwy
                                if (ddx * ddx + ddy * ddy < MERGE_R2) { dk = k; break }
                            }
                            if (dk == null) {
                                knownDrop.add(Known(dwx, dwy, 1, fi))
                            } else {
                                dk.ux = (dk.ux * dk.seen + dwx) / (dk.seen + 1)
                                dk.uy = (dk.uy * dk.seen + dwy) / (dk.seen + 1)
                                dk.seen++
                            }
                        }
                        if (shownD++ < 8) {
                            log("  DROP c=" + c.cx + "," + c.cy + " box=" + c.x0 + "," + c.y0 + "," + c.w + "," + c.h +
                                " red=" + c.red + " fol=" + c.fol + "% world=" + (if (haveXy) r1(dwx) + "," + r1(dwy) else "?"))
                        }
                    }
                    try {
                        val emp = findEmptyBushes(f)
                        var shownE = 0
                        for (e in emp) {
                            val eux = (e.cx - CHAR_X * f.w) / (PX_PER_X * s)
                            val euy = -(e.cy - CHAR_Y * f.h) / (PX_PER_Y * s)
                            val ewx = curX + eux
                            val ewy = curY + euy
                            if (haveXy) {
                                var ek: Known? = null
                                for (k in knownEmpty) {
                                    val ddx = k.ux - ewx
                                    val ddy = k.uy - ewy
                                    if (ddx * ddx + ddy * ddy < MERGE_R2) { ek = k; break }
                                }
                                if (ek == null) {
                                    knownEmpty.add(Known(ewx, ewy, 1, fi))
                                } else {
                                    ek.ux = (ek.ux * ek.seen + ewx) / (ek.seen + 1)
                                    ek.uy = (ek.uy * ek.seen + ewy) / (ek.seen + 1)
                                    ek.seen++
                                }
                            }
                            if (shownE++ < 6) {
                                log("  EMPTY c=" + e.cx + "," + e.cy + " box=" + e.x0 + "," + e.y0 + "," + e.w + "," + e.h +
                                    " cells=" + e.cells + " rim=" + e.rim + " red=" + e.red + " world=" + (if (haveXy) r1(ewx) + "," + r1(ewy) else "?"))
                            }
                        }
                    } catch (quiet: Throwable) { Quiet.note("BerryScanFeature.kt:509", quiet) }
                    var shownR = 0
                    for (c in cands) {
                        if (c.why == "ok" || c.why == "drop" || c.red < 10) continue
                        if (shownR++ < 8) {
                            log("  no(" + c.why + ") c=" + c.cx + "," + c.cy + " box=" + c.x0 + "," + c.y0 + "," + c.w + "," + c.h +
                                " red=" + c.red + " green=" + c.greenPct + "% yel=" + c.yellow + " wht=" + c.white)
                        }
                    }
                    try {
                        val cx0 = (0.06 * f.w).toInt()
                        val cy0 = (0.94 * f.h).toInt()
                        val cw = (0.16 * f.w).toInt()
                        val ch = minOf((0.055 * f.h).toInt(), f.h - cy0)
                        if (sheetPx == null) {
                            sheetW = cw
                            sheetH = ch
                            sheetPx = IntArray(cw * ch * FRAMES)
                        }
                        val sp = sheetPx
                        if (sp != null && cw == sheetW && ch == sheetH && fi < FRAMES) {
                            for (yy in 0 until ch) {
                                System.arraycopy(f.px, (cy0 + yy) * f.w + cx0, sp, (fi * ch + yy) * cw, cw)
                            }
                        }
                    } catch (quiet: Throwable) { Quiet.note("BerryScanFeature.kt:534", quiet) }
                    if (saved < MAX_PNG && (fi == 0 || (kept.isNotEmpty() && fi - lastPng >= 3))) {
                        saved++
                        lastPng = fi
                        saveFrame(host, f, cands, fi, stamp) { msg -> log(msg) }
                    }
                }
                val rest = PERIOD_MS - (SystemClock.elapsedRealtime() - tick)
                if (rest > 0 && !waitMs(rest, myRun)) { why = "disabled"; break }
            }
        } catch (e: Throwable) {
            why = "error"
            log("ERROR " + e)
        } finally {
            val strong = known.count { it.seen >= MIN_SEEN }
            log("SUMMARY why=" + why + " frames=" + frames + " with_bush=" + withBush + " png=" + saved + " known=" + strong + " weak=" + (known.size - strong) + " xy_ok=" + xyOk + " xy_fail=" + xyBad + " drops=" + knownDrop.size)
            var num = 0
            for (k in known) {
                if (k.seen >= MIN_SEEN) {
                    num++
                    log("KNOWN #" + num + " seen=" + k.seen + " first_frame=" + k.first + " world=" + r1(k.ux) + "," + r1(k.uy))
                } else {
                    log("weak seen=" + k.seen + " first_frame=" + k.first + " world=" + r1(k.ux) + "," + r1(k.uy))
                }
            }
            var dn = 0
            for (d in knownDrop) {
                dn++
                log("DROP #" + dn + " seen=" + d.seen + " first_frame=" + d.first + " world=" + r1(d.ux) + "," + r1(d.uy))
            }
            try {
                val now = System.currentTimeMillis()
                var merged = 0
                var added = 0
                for (k in known) {
                    if (k.seen < MIN_SEEN_SAVE) continue
                    var hit: Saved? = null
                    for (sv in bl) {
                        val ddx = sv.x - k.ux
                        val ddy = sv.y - k.uy
                        if (ddx * ddx + ddy * ddy < MERGE_R2) { hit = sv; break }
                    }
                    if (hit == null) {
                        bl.add(Saved(k.ux, k.uy, k.seen, 0, now))
                        added++
                    } else {
                        val w1 = minOf(hit.seen, 50)
                        hit.x = (hit.x * w1 + k.ux * k.seen) / (w1 + k.seen)
                        hit.y = (hit.y * w1 + k.uy * k.seen) / (w1 + k.seen)
                        hit.seen += k.seen
                        hit.miss = 0
                        hit.last = now
                        merged++
                    }
                }
                var removed = 0
                val iter = bl.iterator()
                while (iter.hasNext()) {
                    val sv = iter.next()
                    if (sv.last != now && sv.chk >= 3) {
                        if (sv.fol == 0) sv.miss++ else sv.miss = 0
                    }
                    if (sv.miss >= MISS_MAX) {
                        iter.remove()
                        removed++
                    }
                }
                var li = 0
                for (sv in bl) {
                    li++
                    log("LIST #" + li + " world=" + r1(sv.x) + "," + r1(sv.y) + " seen=" + sv.seen + " miss=" + sv.miss + " chk=" + sv.chk + " fol=" + sv.fol)
                }
                var dbi = 0
                var dbBound = 0
                for (d in knownDrop) {
                    dbi++
                    var best = 0
                    var bestD2 = DROP_BIND_R2
                    var bi = 0
                    for (sv in bl) {
                        bi++
                        val ddx = sv.x - d.ux
                        val ddy = sv.y - d.uy
                        val d2 = ddx * ddx + ddy * ddy
                        if (d2 < bestD2) { bestD2 = d2; best = bi }
                    }
                    if (best > 0) dbBound++
                    log("DROPBIND #" + dbi + " world=" + r1(d.ux) + "," + r1(d.uy) + " seen=" + d.seen + " bush=" + (if (best > 0) "#" + best + " dist=" + r1(Math.sqrt(bestD2)) else "none"))
                }
                log("DROPBIND total=" + knownDrop.size + " bound=" + dbBound + " free=" + (knownDrop.size - dbBound))
                var ebi = 0
                var ebBound = 0
                for (d in knownEmpty) {
                    ebi++
                    var best = 0
                    var bestD2 = DROP_BIND_R2
                    var bi = 0
                    for (sv in bl) {
                        bi++
                        val ddx = sv.x - d.ux
                        val ddy = sv.y - d.uy
                        val d2 = ddx * ddx + ddy * ddy
                        if (d2 < bestD2) { bestD2 = d2; best = bi }
                    }
                    if (best > 0) ebBound++
                    log("EMPTYBUSH #" + ebi + " world=" + r1(d.ux) + "," + r1(d.uy) + " seen=" + d.seen + " first_frame=" + d.first + " bush=" + (if (best > 0) "#" + best + " dist=" + r1(Math.sqrt(bestD2)) else "none"))
                }
                log("EMPTYBUSH total=" + knownEmpty.size + " inlist=" + ebBound + " free=" + (knownEmpty.size - ebBound))
                log("BUSHLIST loaded=" + blLoaded + " merged=" + merged + " added=" + added + " removed=" + removed + " total=" + bl.size)
                saveBushList(host, bl) { m -> log(m) }
            } catch (e: Throwable) {
                log("bushlist_error " + e)
            }
            try {
                val sp = sheetPx
                if (sp != null && Build.VERSION.SDK_INT >= 29) {
                    for (i in sp.indices) sp[i] = sp[i] or (0xFF shl 24)
                    putPng(host, Bitmap.createBitmap(sp, sheetW, sheetH * FRAMES, Bitmap.Config.ARGB_8888), "fishbot_scan_" + stamp + "_xysheet.png")
                    log("xysheet rows=" + FRAMES + " row_h=" + sheetH + " w=" + sheetW)
                }
            } catch (e: Throwable) { log("xysheet_error " + e) }
            saveLog(host, sb, stamp)
            if (runId == myRun) active = false
            if (why == "done") host.toast("Поиск куста закончен. Лог и картинки в «Загрузки»: fishbot_scan_*")
        }
    }


    // ---- чтение счётчика «X: nnn Y: nnn» (внизу слева) ----

    // белый текст счётчика
    private fun isText(c: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        return r >= 170 && g >= 170 && b >= 160
    }

    private fun xyFail(why: String): XyRead = XyRead(false, 0, 0, why)

    private fun readXy(f: ScanFrame): XyRead {
        val W = f.w
        val H = f.h
        val px = f.px
        val cx0 = (0.06 * W).toInt()
        val cy0 = (0.94 * H).toInt()
        val cw = (0.16 * W).toInt()
        val ch = minOf((0.055 * H).toInt(), H - cy0)
        if (cw < 120 || ch < 24 || px.size < W * H) return xyFail("small")
        val xs = cx0 + (0.20 * cw).toInt()
        val xe = cx0 + (0.70 * cw).toInt()
        // полоса строк с текстом
        val rowCnt = IntArray(ch)
        var maxRow = 0
        for (yy in 0 until ch) {
            val base = (cy0 + yy) * W
            var n = 0
            for (x in xs until xe) {
                if (isText(px[base + x])) n++
            }
            rowCnt[yy] = n
            if (n > maxRow) maxRow = n
        }
        if (maxRow < 8) return xyFail("notext")
        val thr = maxRow / 4
        var b0 = -1
        var b1 = -1
        for (yy in 0 until ch) {
            if (rowCnt[yy] >= thr) {
                if (b0 < 0) b0 = yy
                b1 = yy
            }
        }
        val bh = b1 - b0 + 1
        if (bh.toDouble() < 0.35 * ch || bh.toDouble() > 0.60 * ch) return xyFail("band" + bh)
        // столбцы с текстом -> отдельные знаки
        val nCols = xe - xs
        val runS = IntArray(16)
        val runE = IntArray(16)
        var nRuns = 0
        var start = -1
        for (i in 0..nCols) {
            var has = false
            if (i < nCols) {
                val x = xs + i
                for (yy in b0..b1) {
                    if (isText(px[(cy0 + yy) * W + x])) { has = true; break }
                }
            }
            if (has) {
                if (start < 0) start = i
            } else if (start >= 0) {
                if (nRuns >= 16) return xyFail("runs")
                runS[nRuns] = start
                runE[nRuns] = i - 1
                nRuns++
                start = -1
            }
        }
        if (nRuns < 4 || nRuns > 12) return xyFail("runs" + nRuns)
        // разбор: цифры X, буква Y, двоеточие (узкий знак), цифры Y
        val dw = bh * 0.6
        var ci = -1
        for (i in 0 until nRuns) {
            val w = runE[i] - runS[i] + 1
            if (w <= dw * 0.4) {
                if (ci >= 0) return xyFail("colon2")
                ci = i
            } else if (w < dw * 0.7 || w > dw * 1.4) {
                return xyFail("width" + w)
            }
        }
        if (ci < 2) return xyFail("nocolon")
        val nx = ci - 1
        val ny = nRuns - ci - 1
        if (nx < 1 || nx > 4 || ny < 1 || ny > 4) return xyFail("count")
        var xv = 0
        var yv = 0
        for (i in 0 until nRuns) {
            if (i == ci || i == ci - 1) continue
            val d = classifyDigit(f, xs + runS[i], xs + runE[i], cy0 + b0, cy0 + b1)
            if (d < 0) return xyFail(if (i < ci) "digX" else "digY")
            if (i < ci) xv = xv * 10 + d else yv = yv * 10 + d
        }
        val lay = IntArray(4 + 2 * (nx + ny))
        lay[0] = nx
        lay[1] = ny
        lay[2] = cy0 + b0
        lay[3] = cy0 + b1
        var lk = 0
        for (i in 0 until nRuns) {
            if (i == ci || i == ci - 1) continue
            lay[4 + 2 * lk] = xs + runS[i]
            lay[5 + 2 * lk] = xs + runE[i]
            lk++
        }
        xyLay = lay
        return XyRead(true, xv, yv, "ok")
    }

    // цифра: -1, если не похожа ни на один образец
    private fun classifyDigit(f: ScanFrame, xa: Int, xb: Int, ya: Int, yb: Int): Int {
        val W = f.w
        val w = xb - xa + 1
        val h = yb - ya + 1
        if (w < GRID_W || h < GRID_H) return -1
        val g = DoubleArray(GRID_W * GRID_H)
        for (gy in 0 until GRID_H) {
            val y0 = gy * h / GRID_H
            val y1 = maxOf(y0 + 1, (gy + 1) * h / GRID_H)
            for (gx in 0 until GRID_W) {
                val x0 = gx * w / GRID_W
                val x1 = maxOf(x0 + 1, (gx + 1) * w / GRID_W)
                var n = 0
                for (yy in y0 until y1) {
                    for (xx in x0 until x1) {
                        if (isText(f.px[(ya + yy) * W + xa + xx])) n++
                    }
                }
                g[gy * GRID_W + gx] = n * 9.0 / ((y1 - y0) * (x1 - x0))
            }
        }
        var best = 1e9
        var second = 1e9
        var bestD = -1
        for (d in 0 until 10) {
            val t = DIGIT_TPL[d]
            var dist = 0.0
            for (i in 0 until GRID_W * GRID_H) {
                dist += Math.abs((t[i] - '0') - g[i])
            }
            if (dist < best) {
                second = best
                best = dist
                bestD = d
            } else if (dist < second) {
                second = dist
            }
        }
        if (best > BEST_MAX || second - best < MARGIN_MIN) return -1
        return bestD
    }

    // ---- список кустов в файле (папка «Загрузки», Android 10+) ----

    private fun findBushFileUri(ctx: android.content.Context): android.net.Uri? {
        val base = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val c = ctx.contentResolver.query(base, arrayOf(MediaStore.MediaColumns._ID),
            MediaStore.MediaColumns.DISPLAY_NAME + "=?", arrayOf(BUSH_FILE), null)
        c?.use {
            if (it.moveToFirst()) return android.content.ContentUris.withAppendedId(base, it.getLong(0))
        }
        return null
    }

    // p121: после обновления игры кусты переставлены; старый список заменяется этим один раз (по скриншотам 30.12)
    private val NEW_BUSHES = doubleArrayOf(420.2, 389.0, 430.6, 384.9, 436.2, 438.1, 436.2, 490.0, 439.6, 437.8, 441.9, 436.9, 446.9, 393.4, 449.6, 454.1, 451.5, 408.8, 459.1, 484.9, 463.8, 415.7, 469.2, 425.1, 474.5, 430.4, 475.6, 436.8, 478.9, 435.6, 490.1, 416.2, 505.8, 487.3, 512.0, 471.8, 525.8, 383.0, 529.3, 499.5, 530.3, 427.5, 533.7, 367.7, 535.5, 474.7, 536.3, 368.2, 536.7, 379.8, 542.9, 467.3, 544.0, 406.8, 545.1, 433.4, 547.4, 476.7, 557.4, 375.7)

    private fun newBushes(): ArrayList<Saved> {
        val out = ArrayList<Saved>()
        for (i in NEW_BUSHES.indices step 2) out.add(Saved(NEW_BUSHES[i], NEW_BUSHES[i + 1], 3, 0, 0L))
        return out
    }

    private fun loadBushList(host: FeatureHost): ArrayList<Saved> {
        try {
            val dir = host.appContext().filesDir
            val mark = java.io.File(dir, "bushes_p121")
            if (!mark.exists()) {
                val list = newBushes()
                saveBushList(host, list) { _ -> }
                java.io.File(dir, "fishbot_helper.txt").delete()
                mark.writeText("1")
                return list
            }
        } catch (quiet: Throwable) { Quiet.note("BerryScanFeature.p121", quiet) }
        val read = readBushList(host)
        return if (read.isEmpty()) newBushes() else read
    }

    private fun readBushList(host: FeatureHost): ArrayList<Saved> {
        val out = ArrayList<Saved>()
        try {
            if (Build.VERSION.SDK_INT < 29) return out
            val ctx = host.appContext()
            val u = findBushFileUri(ctx) ?: return out
            val text = ctx.contentResolver.openInputStream(u)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return out
            for (line in text.split("\n")) {
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#")) continue
                val p = t.split(" ")
                if (p.size < 5) continue
                out.add(Saved(p[0].toDouble(), p[1].toDouble(), p[2].toInt(), p[3].toInt(), p[4].toLong()))
            }
        } catch (quiet: Throwable) { Quiet.note("BerryScanFeature.kt:843", quiet) }
        return out
    }

    private fun saveBushList(host: FeatureHost, list: List<Saved>, log: (String) -> Unit) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            val ctx = host.appContext()
            val text = StringBuilder()
            text.append("# fishbot_bushes: x y seen miss last_ms (удалите этот файл, чтобы очистить список кустов)\n")
            for (s in list) {
                text.append(Math.round(s.x * 100.0) / 100.0).append(' ')
                text.append(Math.round(s.y * 100.0) / 100.0).append(' ')
                text.append(s.seen).append(' ').append(s.miss).append(' ').append(s.last).append('\n')
            }
            var u = findBushFileUri(ctx)
            if (u == null) {
                val cv = ContentValues()
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, BUSH_FILE)
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
                u = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            }
            if (u == null) {
                log("bushlist_save_error no_uri")
                return
            }
            ctx.contentResolver.openOutputStream(u, "wt")?.use { it.write(text.toString().toByteArray(Charsets.UTF_8)) }
        } catch (e: Throwable) {
            log("bushlist_save_error " + e)
        }
    }

    // пустые кусты: связные пятна листвы (сетка 6 x 6 px, клетка «листва», если не меньше 3 из 9 точек), размер как у куста,
    // почти без красного вокруг и с рыжим ободком снизу. Пятна, касающиеся края зоны поиска, пропускаются (обрезаны).
    private fun findEmptyBushes(f: ScanFrame): List<Empt> {
        val W = f.w
        val H = f.h
        val px = f.px
        if (px.size < W * H) return emptyList()
        val sc = W / REF_W
        val sx0 = (0.10 * W).toInt()
        val sx1 = (0.82 * W).toInt()
        val sy0 = (0.12 * H).toInt()
        val sy1 = (0.84 * H).toInt()
        val jx0 = (0.160 * W - 0.16 * H).toInt()
        val jx1 = (0.160 * W + 0.16 * H).toInt()
        val jy0 = (0.730 * H - 0.16 * H).toInt()
        val cs = 6
        val gw = W / cs + 1
        val gh = H / cs + 1
        val cnt = IntArray(gw * gh)
        var y = sy0
        while (y < sy1) {
            val row = y * W
            val gy = (y / cs) * gw
            var x = sx0
            while (x < sx1) {
                if (!(y >= jy0 && x >= jx0 && x <= jx1) && isFoliage(px[row + x])) cnt[gy + x / cs]++
                x += 2
            }
            y += 2
        }
        val label = IntArray(gw * gh)
        val stack = IntArray(gw * gh)
        var nLab = 0
        val out = ArrayList<Empt>()
        for (start in cnt.indices) {
            if (cnt[start] < 3 || label[start] != 0) continue
            nLab++
            var sp = 0
            stack[sp++] = start
            label[start] = nLab
            var minX = gw
            var maxX = 0
            var minY = gh
            var maxY = 0
            var cells = 0
            while (sp > 0) {
                val cur = stack[--sp]
                cells++
                val cy = cur / gw
                val cx = cur % gw
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val ny = cy + dy
                        val nx = cx + dx
                        if (ny < 0 || ny >= gh || nx < 0 || nx >= gw) continue
                        val ni = ny * gw + nx
                        if (cnt[ni] >= 3 && label[ni] == 0) {
                            label[ni] = nLab
                            stack[sp++] = ni
                        }
                    }
                }
            }
            val x0 = minX * cs
            val x1 = (maxX + 1) * cs
            val y0 = minY * cs
            val y1 = (maxY + 1) * cs
            val w = x1 - x0
            val h = y1 - y0
            if (w < EMPTY_MIN_W * sc || w > EMPTY_MAX_W * sc || h < EMPTY_MIN_H * sc || h > EMPTY_MAX_H * sc) continue
            if (x0 <= sx0 + cs || x1 >= sx1 - cs || y0 <= sy0 + cs || y1 >= sy1 - cs) continue
            var red = 0
            var yy = maxOf(0, y0 - 6)
            while (yy < minOf(H, y1 + 6)) {
                var xx = maxOf(0, x0 - 6)
                while (xx < minOf(W, x1 + 6)) {
                    if (isRed(px[yy * W + xx])) red++
                    xx += 2
                }
                yy += 2
            }
            if (red > EMPTY_MAX_RED) continue
            var rim = 0
            yy = maxOf(0, y1 - 12)
            while (yy < minOf(H, y1 + 12)) {
                var xx = x0
                while (xx < x1) {
                    val c = px[yy * W + xx]
                    val r = (c shr 16) and 255
                    val g = (c shr 8) and 255
                    val b = c and 255
                    if (r in 150..190 && g in 115..150 && b in 80..115) rim++
                    xx += 2
                }
                yy += 2
            }
            if (rim < EMPTY_MIN_RIM) continue
            out.add(Empt((x0 + x1) / 2, (y0 + y1) / 2, x0, y0, w, h, cells, rim, red))
        }
        return out
    }

    // доля листвы в окне (центр cx, cy; полуразмеры hw, hh), каждая вторая точка
    private fun foliageShare(f: ScanFrame, cx: Int, cy: Int, hw: Int, hh: Int): Int {
        val x0 = maxOf(0, cx - hw)
        val x1 = minOf(f.w - 1, cx + hw)
        val y0 = maxOf(0, cy - hh)
        val y1 = minOf(f.h - 1, cy + hh)
        var n = 0
        var t = 0
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                t++
                if (isFoliage(f.px[y * f.w + x])) n++
                x += 2
            }
            y += 2
        }
        return if (t > 0) n * 100 / t else 0
    }

    // листва куста: у травы синий канал высокий (~114), у листвы низкий (~60-80)
    private fun isFoliage(c: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        return b <= 95 && g >= r && g >= b + 40
    }

    // красно-оранжевая точка ягоды: яркий красный, зелёного не больше 55% красного, синего не больше 50%
    private fun isRed(c: Int): Boolean {
        val r = (c shr 16) and 255
        if (r < 170) return false
        val g = (c shr 8) and 255
        val b = c and 255
        return g * 100 <= r * 55 && b * 100 <= r * 50
    }

    // зелёный куст/трава
    private fun isGreen(c: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        return g >= 70 && g > r + 8 && g > b + 25
    }

    private fun findBushes(f: ScanFrame): List<Cand> {
        val W = f.w
        val H = f.h
        val px = f.px
        if (px.size < W * H) return emptyList()
        // зона поиска: без верхней полосы (кнопки, меню), правых кнопок, низа (панель предметов, счётчик X/Y)
        val sx0 = (0.10 * W).toInt()
        val sx1 = (0.82 * W).toInt()
        val sy0 = (0.12 * H).toInt()
        val sy1 = (0.84 * H).toInt()
        // джойстик (центр 0.160 W / 0.730 H) с запасом
        val jx0 = (0.160 * W - 0.16 * H).toInt()
        val jx1 = (0.160 * W + 0.16 * H).toInt()
        val jy0 = (0.730 * H - 0.16 * H).toInt()
        val cs = maxOf(6, W / 226)
        val gw = W / cs + 1
        val gh = H / cs + 1
        val cnt = IntArray(gw * gh)
        for (y in sy0 until sy1) {
            val row = y * W
            val gy = (y / cs) * gw
            for (x in sx0 until sx1) {
                if (y >= jy0 && x >= jx0 && x <= jx1) continue
                if (isRed(px[row + x])) cnt[gy + x / cs]++
            }
        }
        val label = IntArray(gw * gh)
        val stack = IntArray(gw * gh)
        var nLab = 0
        val out = ArrayList<Cand>()
        val maxW = (0.035 * W).toInt()
        val maxH = (0.08 * H).toInt()
        for (start in cnt.indices) {
            if (cnt[start] < HOT_CELL || label[start] != 0) continue
            nLab++
            var sp = 0
            stack[sp++] = start
            label[start] = nLab
            val cells = ArrayList<Int>()
            while (sp > 0) {
                val cur = stack[--sp]
                cells.add(cur)
                val ccx = cur % gw
                val ccy = cur / gw
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val nx = ccx + dx
                        val ny = ccy + dy
                        if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                        val ni = ny * gw + nx
                        if (cnt[ni] >= HOT_CELL && label[ni] == 0) {
                            label[ni] = nLab
                            stack[sp++] = ni
                        }
                    }
                }
            }
            var n = 0
            var minX = Int.MAX_VALUE
            var maxX = -1
            var minY = Int.MAX_VALUE
            var maxY = -1
            var sumX = 0L
            var sumY = 0L
            for (ci in cells) {
                val cx0 = (ci % gw) * cs
                val cy0 = (ci / gw) * cs
                val cx1 = minOf(cx0 + cs, W)
                val cy1 = minOf(cy0 + cs, H)
                for (y in cy0 until cy1) {
                    for (x in cx0 until cx1) {
                        if (isRed(px[y * W + x])) {
                            n++
                            sumX += x
                            sumY += y
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                            if (y < minY) minY = y
                            if (y > maxY) maxY = y
                        }
                    }
                }
            }
            if (n == 0) continue
            val w = maxX - minX + 1
            val h = maxY - minY + 1
            val pad = maxOf(w, h) / 2 + 20
            val gx0 = maxOf(0, minX - pad)
            val gx1 = minOf(W - 1, maxX + pad)
            val gy0 = maxOf(0, minY - pad)
            val gy1 = minOf(H - 1, maxY + pad)
            var green = 0
            var total = 0
            var yy = gy0
            while (yy <= gy1) {
                var xx = gx0
                while (xx <= gx1) {
                    total++
                    if (isGreen(px[yy * W + xx])) green++
                    xx += 2
                }
                yy += 2
            }
            val gpct = if (total > 0) green * 100 / total else 0
            // жёлтые и белые точки вокруг: название клана, ник, цифра уровня, искры у ног; у куста их нет
            var yel = 0
            var wht = 0
            for (y2 in gy0..gy1) {
                val r2 = y2 * W
                for (x2 in gx0..gx1) {
                    val c2 = px[r2 + x2]
                    val rr = (c2 shr 16) and 255
                    val gg = (c2 shr 8) and 255
                    val bb = c2 and 255
                    if (rr >= 200 && gg >= 150 && bb <= 110 && gg * 10 >= rr * 6) yel++
                    else if (rr >= 215 && gg >= 215 && bb >= 215) wht++
                }
            }
            val kf = W / REF_W
            val fp = maxOf(2, (FOLIAGE_PAD * kf).toInt())
            val fx0 = maxOf(0, minX - fp)
            val fx1 = minOf(W - 1, maxX + fp)
            val fy0 = maxOf(0, minY - fp)
            val fy1 = minOf(H - 1, maxY + fp)
            var folN = 0
            var folT = 0
            for (y3 in fy0..fy1) {
                val r3 = y3 * W
                for (x3 in fx0..fx1) {
                    folT++
                    if (isFoliage(px[r3 + x3])) folN++
                }
            }
            val folPct = if (folT > 0) folN * 100 / folT else 0
            val kk = W / REF_W
            val maxYel = maxOf(5, (MAX_YELLOW * kk * kk).toInt())
            val maxWht = maxOf(5, (MAX_WHITE * kk * kk).toInt())
            val bcx = (sumX / n).toInt()
            val bcy = (sumY / n).toInt()
            val inBanner = bcx >= (0.33 * W).toInt() && bcx <= (0.67 * W).toInt() && bcy >= (0.12 * H).toInt() && bcy <= (0.25 * H).toInt()
            val why = when {
                n < MIN_RED -> "small"
                n > MAX_RED -> "big"
                w > maxW || h > maxH -> "wide"
                gpct < MIN_GREEN_PCT -> "nogreen"
                yel > maxYel || wht > maxWht -> "label"
                folPct < MIN_FOLIAGE_PCT && inBanner && wht >= maxOf(5, (MIN_ICON_WHITE * kk * kk).toInt()) -> "item"
                folPct < MIN_FOLIAGE_PCT -> if (w >= maxOf(8, (MIN_DROP_W * kk).toInt()) && h * 100 <= w * MAX_DROP_H_PCT) "drop" else "item"
                else -> "ok"
            }
            out.add(Cand((sumX / n).toInt(), (sumY / n).toInt(), minX, minY, w, h, n, gpct, why, yel, wht, folPct))
        }
        out.sortByDescending { it.red }
        return out
    }

    private fun saveFrame(host: FeatureHost, f: ScanFrame, cands: List<Cand>, fi: Int, stamp: Long, log: (String) -> Unit) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            val W = f.w
            val H = f.h
            val px = f.px
            for (i in px.indices) px[i] = px[i] or (0xFF shl 24)
            val bmp = Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888)
            val xy = Bitmap.createBitmap(bmp, (0.06 * W).toInt(), (0.94 * H).toInt(), (0.16 * W).toInt(), (0.055 * H).toInt())
            putPng(host, xy, "fishbot_scan_" + stamp + "_f" + fi + "_xy.png")
            val m = bmp.copy(Bitmap.Config.ARGB_8888, true)
            val cv = Canvas(m)
            val p = Paint()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 3f
            p.color = Color.YELLOW
            cv.drawRect(0.10f * W, 0.12f * H, 0.82f * W, 0.84f * H, p)
            p.color = Color.CYAN
            val chx = (CHAR_X * W).toFloat()
            val chy = (CHAR_Y * H).toFloat()
            cv.drawLine(chx - 30f, chy, chx + 30f, chy, p)
            cv.drawLine(chx, chy - 30f, chx, chy + 30f, p)
            p.textSize = 30f
            for (c in cands) {
                if (c.why != "ok" && c.red < 10) continue
                val ok = c.why == "ok"
                val dr = c.why == "drop"
                p.style = Paint.Style.STROKE
                p.strokeWidth = if (ok || dr) 5f else 2f
                p.color = if (ok) Color.GREEN else if (dr) Color.MAGENTA else Color.RED
                val pad = 14f
                cv.drawRect(c.x0 - pad, c.y0 - pad, (c.x0 + c.w) + pad, (c.y0 + c.h) + pad, p)
                p.style = Paint.Style.FILL
                cv.drawText((if (ok) "bush " else c.why + " ") + c.red, c.x0.toFloat(), c.y0 - pad - 6f, p)
            }
            putPng(host, m, "fishbot_scan_" + stamp + "_f" + fi + ".png")
        } catch (e: Throwable) {
            log("png_error " + e)
        }
    }

    private fun putPng(host: FeatureHost, bmp: Bitmap, name: String) {
        val cv = ContentValues()
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
        val ctx = host.appContext()
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return
        ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun saveLog(host: FeatureHost, sb: StringBuilder, stamp: Long) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            val ctx = host.appContext()
            val cv = ContentValues()
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "fishbot_scan_" + stamp + ".txt")
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        } catch (quiet: Throwable) { Quiet.note("BerryScanFeature.kt:1245", quiet) }
    }
}
