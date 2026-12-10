package com.game777.member.ui

import com.game777.member.i18n.*
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import com.game777.member.data.model.RaceRound
import java.time.Instant
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

// ======================================================================
// 競速賽車：車輛外觀、比賽模擬（依伺服器名次與完賽時間決定動畫）、2.5D 畫面繪製
// ======================================================================

const val RACE_CARS = 8

private val carPalette = listOf(
    Color(0xFFE53935), Color(0xFF1E88E5), Color(0xFFFDD835), Color(0xFF43A047),
    Color(0xFFFB8C00), Color(0xFF8E24AA), Color(0xFF00ACC1), Color(0xFFD81B60)
)

fun raceCarColor(car: Int): Color = carPalette[(car - 1).mod(RACE_CARS)]
fun raceCarName(car: Int) = "Racer %02d".format(car)

/** 車型：0=跑車 1=轎跑 2=方程式 */
private fun carType(car: Int) = (car - 1) % 3

fun raceTrackName(track: Int) = when (track) { 1 -> tr("城市賽道"); 2 -> tr("沙漠賽道"); 3 -> tr("夜間賽道"); else -> tr("賽道") }

fun isoMs(s: String): Long = runCatching { Instant.parse(s).toEpochMilli() }.getOrDefault(0L)

/** 比賽階段 */
enum class RacePhase { Waiting, Betting, Prep, Racing, Result }

/** 依伺服器時間判斷場次目前階段（超過一個週期視為過期，需重新取得資料） */
fun racePhase(r: RaceRound?, now: Long, cycleMs: Long): RacePhase {
    if (r == null) return RacePhase.Waiting
    return when {
        now >= isoMs(r.startAt) + cycleMs -> RacePhase.Waiting
        now < isoMs(r.closeAt) -> RacePhase.Betting
        now < isoMs(r.raceAt) -> RacePhase.Prep
        now < isoMs(r.finishAt) -> RacePhase.Racing
        else -> RacePhase.Result
    }
}

/**
 * 比賽模擬：每台車的完賽時間由伺服器的名次決定，中途以種子產生的起伏造成超車，
 * 但最後一定依伺服器名次通過終點（進度函數單調遞增，終點時刻固定）。
 */
class RaceSim(round: RaceRound, raceSec: Int) {
    val order: List<Int> = round.result
    private val finishReal = DoubleArray(RACE_CARS + 1)
    private val amp1 = DoubleArray(RACE_CARS + 1)
    private val amp2 = DoubleArray(RACE_CARS + 1)
    private val freq1 = DoubleArray(RACE_CARS + 1)
    private val freq2 = DoubleArray(RACE_CARS + 1)
    private val ph1 = DoubleArray(RACE_CARS + 1)
    private val ph2 = DoubleArray(RACE_CARS + 1)
    val ready = round.result.size == RACE_CARS && round.finishMs.size == RACE_CARS
    /** 冠軍通過終點的動畫時間（毫秒） */
    val winnerFinish: Double

    init {
        val anim = raceSec * 1000.0 - 1500.0 // 最後一名在比賽結束前約 1.5 秒過終點
        if (ready) {
            val maxT = round.finishMs.max().toDouble()
            round.result.forEachIndexed { i, car -> finishReal[car] = round.finishMs[i] / maxT * anim }
        }
        val rnd = java.util.Random(round.seed)
        for (c in 1..RACE_CARS) {
            if (!ready) finishReal[c] = anim
            freq1[c] = 1.0 + rnd.nextDouble() * 1.2
            freq2[c] = 2.2 + rnd.nextDouble() * 1.5
            ph1[c] = rnd.nextDouble() * 2 * PI
            ph2[c] = rnd.nextDouble() * 2 * PI
            // 起伏幅度需讓進度保持遞增：A x (π + 2πf) < 0.9
            amp1[c] = (0.25 + rnd.nextDouble() * 0.75) * 0.45 / (PI + 2 * PI * freq1[c])
            amp2[c] = (0.25 + rnd.nextDouble() * 0.75) * 0.40 / (PI + 2 * PI * freq2[c])
        }
        winnerFinish = if (ready) finishReal[order[0]] else anim
    }

    /** 起步加速：前 12% 時間二次加速，之後等速（C1 連續，ease(1)=1） */
    private fun ease(u: Double): Double {
        val b = 0.12
        val k = 1.0 / (1.0 - b / 2)
        return if (u < b) k * u * u / (2 * b) else k * (u - b / 2)
    }

    /** 車輛在動畫時間 t（毫秒，起跑為 0）的進度：0=起跑線 1=終點 */
    fun progress(car: Int, t: Double): Double {
        if (t <= 0) return 0.0
        val f = finishReal[car]
        if (t >= f) return 1.0 + 0.07 * (1 - exp(-(t - f) / 700.0)) // 過終點後減速滑行
        val u = t / f
        val w = sin(PI * u) * (amp1[car] * sin(2 * PI * freq1[car] * u + ph1[car]) + amp2[car] * sin(2 * PI * freq2[car] * u + ph2[car]))
        return ease(u) + w
    }

    /** 目前名次（依進度排序；已過終點者依伺服器名次） */
    fun liveOrder(t: Double): List<Int> = (1..RACE_CARS).sortedWith(
        compareByDescending<Int> { if (progress(it, t) >= 1.0) 10.0 - order.indexOf(it) else progress(it, t) }
    )
}

/** 畫面模式 */
enum class RaceView { Grid, Live, PhotoFinish }

/**
 * 賽車畫面。clock 為每幀更新的伺服器時間（只在繪製階段讀取，不會造成整頁重組）。
 * prepFrom/prepTo：起跑燈時間；raceStart：起跑時間。
 */
@Composable
fun RaceCanvas(
    modifier: Modifier,
    track: Int,
    sim: RaceSim?,
    clock: State<Long>,
    view: RaceView,
    raceStart: Long,
    prepFrom: Long,
    prepTo: Long,
) {
    val numPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    }
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textAlign = Paint.Align.LEFT; typeface = Typeface.DEFAULT_BOLD }
    }
    Canvas(modifier) {
        // 以寬 400 的邏輯座標繪製，再依實際寬度等比例縮放（各種解析度看起來一致）
        val u = size.width / 400f
        scale(u, u, Offset.Zero) { drawRace(u, track, sim, clock.value, view, raceStart, prepFrom, prepTo, numPaint, labelPaint) }
    }
}

private fun DrawScope.drawRace(
    u: Float, track: Int, sim: RaceSim?, now: Long, view: RaceView,
    raceStart: Long, prepFrom: Long, prepTo: Long, numPaint: Paint, labelPaint: Paint,
) {
    run {
        val t = (now - raceStart).toDouble()
        val night = track == 3

        // ---- 鏡頭 ----
        val span: Double
        val camLeft: Double
        val simT: Double
        when {
            view == RaceView.PhotoFinish && sim != null && sim.ready -> {
                simT = sim.winnerFinish
                span = 0.07
                camLeft = 1.0 - span * 0.72
            }
            view == RaceView.Live && sim != null -> {
                simT = t
                span = 0.24
                val lead = (1..RACE_CARS).maxOf { sim.progress(it, t) }
                camLeft = (lead - span * 0.72).coerceIn(-0.05, 1.10 - span)
            }
            else -> {
                simT = 0.0
                span = 0.24
                camLeft = -0.05
            }
        }
        val w = 400f
        val h = size.height / u
        fun xOf(p: Double) = ((p - camLeft) / span * w).toFloat()

        drawBackground(track, camLeft / span * w, w, h)

        // ---- 賽道（2.5D：越下方的車道越寬、車越大） ----
        val trackTop = h * 0.36f
        val trackBottom = h * 0.97f
        drawRect(
            Brush.verticalGradient(
                when (track) {
                    2 -> listOf(Color(0xFF8D7B68), Color(0xFF6D5D4B))
                    3 -> listOf(Color(0xFF2A2D35), Color(0xFF15171C))
                    else -> listOf(Color(0xFF5A5F66), Color(0xFF3E4248))
                }, trackTop, trackBottom
            ),
            Offset(0f, trackTop), Size(w, trackBottom - trackTop)
        )
        // 路肩（紅白）
        val curbW = 14f
        val curbShift = (camLeft / span * w).mod(curbW * 2.0).toFloat()
        var cx = -curbShift
        var red = true
        while (cx < w) {
            drawRect(if (red) Color(0xFFD32F2F) else Color.White, Offset(cx, trackTop - 4f), Size(curbW, 4f))
            drawRect(if (red) Color(0xFFD32F2F) else Color.White, Offset(cx, trackBottom), Size(curbW, h - trackBottom))
            cx += curbW; red = !red
        }
        // 車道位置
        val weights = FloatArray(RACE_CARS) { 0.78f + 0.22f * it / (RACE_CARS - 1) }
        val sumW = weights.sum()
        val laneTop = FloatArray(RACE_CARS)
        val laneH = FloatArray(RACE_CARS)
        var y = trackTop
        for (i in 0 until RACE_CARS) {
            laneH[i] = (trackBottom - trackTop) * weights[i] / sumW
            laneTop[i] = y
            y += laneH[i]
        }
        // 車道線
        val dash = 16f
        val dashShift = (camLeft / span * w).mod(dash * 2.0).toFloat()
        for (i in 1 until RACE_CARS) {
            var dx = -dashShift
            while (dx < w) {
                drawLine(
                    if (night) Color(0xAA80DEEA) else Color(0x99FFFFFF),
                    Offset(dx, laneTop[i]), Offset(dx + dash, laneTop[i]), strokeWidth = if (night) 1.4f else 1.1f
                )
                dx += dash * 2
            }
        }
        // 距離標示（每 10%）
        labelPaint.textSize = 11f
        labelPaint.color = android.graphics.Color.argb(160, 255, 255, 255)
        for (k in 1..9) {
            val mx = xOf(k / 10.0)
            if (mx in -40f..w + 40f) {
                drawLine(Color(0x66FFFFFF), Offset(mx, trackTop), Offset(mx, trackBottom), strokeWidth = 1f)
                drawContext.canvas.nativeCanvas.drawText("${k * 10}%", mx + 3f, trackTop + 12f, labelPaint)
            }
        }
        // 起跑線、終點線（棋盤格）
        val sx = xOf(0.0)
        if (sx in -20f..w + 20f) drawRect(Color.White, Offset(sx - 1.5f, trackTop), Size(3f, trackBottom - trackTop))
        val fx = xOf(1.0)
        if (fx in -40f..w + 40f) {
            val cell = (trackBottom - trackTop) / 16f
            for (r in 0 until 16) for (c in 0 until 2) {
                drawRect(if ((r + c) % 2 == 0) Color.White else Color.Black, Offset(fx + c * cell, trackTop + r * cell), Size(cell, cell))
            }
        }

        // ---- 車輛（由上而下繪製，下方較近的車蓋在上面） ----
        val carBase = min(w * 0.15f, (trackBottom - trackTop) / RACE_CARS * 2.7f)
        for (i in 0 until RACE_CARS) {
            val car = i + 1
            val p = sim?.progress(car, simT) ?: 0.0
            val scale = weights[i]
            val len = carBase * scale
            val nose = xOf(p)
            val idleBob = if (view == RaceView.Grid) (sin(now / 180.0 + car) * 1.2).toFloat() else 0f
            val cy = laneTop[i] + laneH[i] * 0.55f + idleBob
            if (nose < -len * 1.2f || nose - len > w + 10f) continue
            drawCar(car, nose, cy, len, wheelAngle = (p * 900).toFloat(), night = night, numPaint = numPaint)
            if (view == RaceView.PhotoFinish && sim != null && sim.ready) {
                val rank = sim.order.indexOf(car) + 1
                drawRankBadge(rank, nose - len * 0.5f, cy - len * 0.33f, numPaint)
            }
        }

        // ---- 即時名次（比賽中） ----
        if (view == RaceView.Live && sim != null) {
            val live = sim.liveOrder(t)
            val bw = 22f
            drawRoundRect(Color(0x99000000), Offset(6f, 6f), Size(bw * 4 + 10f, 28f), CornerRadius(8f))
            live.take(4).forEachIndexed { idx, car ->
                val ox = 11f + idx * bw
                drawCircle(raceCarColor(car), 9f, Offset(ox + 9f, 20f))
                numPaint.textSize = 11f
                numPaint.color = if (car == 3) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                drawContext.canvas.nativeCanvas.drawText("$car", ox + 9f, 24f, numPaint)
            }
        }

        // ---- 起跑燈 ----
        if (prepTo > prepFrom && now in prepFrom until raceStart + 900) {
            val total = (prepTo - prepFrom).toFloat()
            val el = (now - prepFrom).toFloat()
            val go = now >= prepTo
            val lit = if (go) 5 else ((el / (total - 1000f).coerceAtLeast(1f)) * 5).toInt().coerceIn(0, 5)
            val r = min(w, h) * 0.055f
            val pw = r * 2.6f * 5 + r
            val px = (w - pw) / 2
            val py = h * 0.08f
            drawRoundRect(Color(0xEE111111), Offset(px, py), Size(pw, r * 3f), CornerRadius(r))
            for (k in 0 until 5) {
                val c = when {
                    go -> Color(0xFF00E676)
                    k < lit -> Color(0xFFFF1744)
                    else -> Color(0xFF3A3A3A)
                }
                drawCircle(c, r, Offset(px + r * 1.8f + k * r * 2.6f, py + r * 1.5f))
            }
        }

        // ---- 終點放大圖標示 ----
        if (view == RaceView.PhotoFinish) {
            drawRect(Color(0x33000000), Offset.Zero, Size(w, h), style = Stroke(5f))
            labelPaint.textSize = 14f
            labelPaint.color = android.graphics.Color.WHITE
            drawRoundRect(Color(0xCCB71C1C), Offset(8f, 8f), Size(112f, 24f), CornerRadius(5f))
            drawContext.canvas.nativeCanvas.drawText("PHOTO FINISH", 14f, 25f, labelPaint)
        }
    }
}

// ---------- 背景（多層視差） ----------

private fun hash(i: Int): Int {
    var x = i * 374761393 + 668265263
    x = (x xor (x ushr 13)) * 1274126177
    return x xor (x ushr 16)
}

private fun DrawScope.drawBackground(track: Int, worldX: Double, w: Float, h: Float) {
    val horizon = h * 0.36f
    when (track) {
        2 -> { // 沙漠：暖色天空、太陽、沙丘、仙人掌
            drawRect(Brush.verticalGradient(listOf(Color(0xFFFFB74D), Color(0xFFFFE0B2)), 0f, horizon), Offset.Zero, Size(w, horizon))
            drawCircle(Color(0xFFFFF59D), h * 0.09f, Offset(w * 0.78f, h * 0.13f))
            drawDunes(worldX * 0.12, w, horizon, h * 0.10f, Color(0xFFE6B566))
            drawDunes(worldX * 0.30 + 300, w, horizon, h * 0.06f, Color(0xFFD4A04E))
            val gap = 140.0
            val off = worldX * 0.5
            var i = (off / gap).toInt() - 1
            while (true) {
                val x = (i * gap - off).toFloat()
                if (x > w + 40) break
                if (hash(i) % 3 != 0) drawCactus(x + (hash(i) % 40), horizon, h * 0.10f)
                i++
            }
        }
        3 -> { // 夜間：星空、月亮、天際線亮窗、路燈
            drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1026), Color(0xFF1C2541)), 0f, horizon), Offset.Zero, Size(w, horizon))
            for (k in 0 until 40) {
                val sx = ((hash(k) and 0xffff) / 65535f) * w
                val sy = ((hash(k * 7) and 0xffff) / 65535f) * horizon * 0.7f
                drawCircle(Color(0xCCFFFFFF), 0.6f + (hash(k) and 1) * 0.5f, Offset(sx, sy))
            }
            drawCircle(Color(0xFFFFF8E1), h * 0.06f, Offset(w * 0.15f, h * 0.12f))
            drawSkyline(worldX * 0.15, w, horizon, h * 0.20f, Color(0xFF1A1F3A), litWindows = true)
            drawSkyline(worldX * 0.32 + 500, w, horizon, h * 0.12f, Color(0xFF262C4D), litWindows = true)
            val gap = 120.0
            val off = worldX * 1.0
            var i = (off / gap).toInt() - 1
            while (true) {
                val x = (i * gap - off).toFloat()
                if (x > w + 40) break
                drawLine(Color(0xFF555B6E), Offset(x, horizon), Offset(x, horizon - h * 0.16f), strokeWidth = 1.5f)
                drawCircle(Color(0x55FFE082), h * 0.05f, Offset(x, horizon - h * 0.16f))
                drawCircle(Color(0xFFFFE082), 2.5f, Offset(x, horizon - h * 0.16f))
                i++
            }
        }
        else -> { // 城市：藍天、雲、大樓
            drawRect(Brush.verticalGradient(listOf(Color(0xFF64B5F6), Color(0xFFBBDEFB)), 0f, horizon), Offset.Zero, Size(w, horizon))
            for (k in 0 until 4) {
                val cxx = (((k * 150 - worldX * 0.05) % (w + 100)) + w + 100) % (w + 100) - 50
                drawOval(Color(0xDDFFFFFF), Offset(cxx.toFloat(), h * (0.05f + 0.05f * (k % 2))), Size(52f, 15f))
            }
            drawSkyline(worldX * 0.15, w, horizon, h * 0.22f, Color(0xFF90A4AE), litWindows = false)
            drawSkyline(worldX * 0.32 + 500, w, horizon, h * 0.15f, Color(0xFF607D8B), litWindows = false)
        }
    }
}

private fun DrawScope.drawSkyline(off: Double, w: Float, base: Float, maxH: Float, color: Color, litWindows: Boolean) {
    val bw = 36.0
    var i = (off / bw).toInt() - 1
    while (true) {
        val x = (i * bw - off).toFloat()
        if (x > w) break
        val hh = maxH * (0.45f + (hash(i) and 0xff) / 255f * 0.55f)
        val ww = (bw * (0.75 + (hash(i * 3) and 0x3f) / 255.0)).toFloat()
        drawRect(color, Offset(x, base - hh), Size(ww, hh))
        val winColor = if (litWindows) Color(0xFFFFE082) else Color(0x66FFFFFF)
        var wy = base - hh + 4f
        var row = 0
        while (wy < base - 5f) {
            var wx = x + 4f
            var col = 0
            while (wx < x + ww - 5f) {
                if (!litWindows || hash(i * 31 + row * 7 + col) % 3 == 0) drawRect(winColor, Offset(wx, wy), Size(3.5f, 3.5f))
                wx += 7f; col++
            }
            wy += 8f; row++
        }
        i++
    }
}

private fun DrawScope.drawDunes(off: Double, w: Float, base: Float, amp: Float, color: Color) {
    val path = Path().apply {
        moveTo(0f, base)
        var x = 0f
        while (x <= w + 10f) {
            lineTo(x, base - amp * (0.55f + 0.45f * sin((x + off) / 140.0).toFloat()))
            x += 10f
        }
        lineTo(w, base); close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawCactus(x: Float, base: Float, hh: Float) {
    val c = Color(0xFF558B2F)
    drawRoundRect(c, Offset(x, base - hh), Size(hh * 0.18f, hh), CornerRadius(hh * 0.09f))
    drawRoundRect(c, Offset(x - hh * 0.22f, base - hh * 0.7f), Size(hh * 0.14f, hh * 0.35f), CornerRadius(hh * 0.07f))
    drawRoundRect(c, Offset(x + hh * 0.26f, base - hh * 0.8f), Size(hh * 0.14f, hh * 0.4f), CornerRadius(hh * 0.07f))
}

// ---------- 車輛 ----------

/** 車頭位於 nose，車身往左延伸 len */
private fun DrawScope.drawCar(car: Int, nose: Float, cy: Float, len: Float, wheelAngle: Float, night: Boolean, numPaint: Paint) {
    val color = raceCarColor(car)
    val dark = Color(0xFF212121)
    val left = nose - len
    val bodyH = len * 0.24f
    val wheelR = len * 0.10f
    val wheelY = cy + bodyH * 0.45f

    if (night) { // 車頭燈
        val beam = Path().apply {
            moveTo(nose - 2f, cy); lineTo(nose + len * 0.9f, cy - len * 0.16f); lineTo(nose + len * 0.9f, cy + len * 0.18f); close()
        }
        drawPath(beam, Brush.horizontalGradient(listOf(Color(0x88FFF59D), Color(0x00FFF59D)), nose, nose + len * 0.9f))
    }
    // 陰影
    drawOval(Color(0x55000000), Offset(left + len * 0.05f, wheelY + wheelR * 0.6f), Size(len * 0.9f, wheelR * 0.9f))

    when (carType(car)) {
        0 -> { // 跑車：楔形車身＋尾翼
            val body = Path().apply {
                moveTo(left, cy + bodyH * 0.5f)
                lineTo(left, cy - bodyH * 0.25f)
                lineTo(left + len * 0.30f, cy - bodyH * 0.45f)
                lineTo(left + len * 0.48f, cy - bodyH * 1.05f)
                lineTo(left + len * 0.70f, cy - bodyH * 0.95f)
                lineTo(nose, cy - bodyH * 0.05f)
                lineTo(nose, cy + bodyH * 0.5f)
                close()
            }
            drawPath(body, color)
            drawPath(Path().apply {
                moveTo(left + len * 0.47f, cy - bodyH * 0.88f); lineTo(left + len * 0.68f, cy - bodyH * 0.80f)
                lineTo(left + len * 0.78f, cy - bodyH * 0.35f); lineTo(left + len * 0.42f, cy - bodyH * 0.40f); close()
            }, Color(0xFF263238))
            drawRect(dark, Offset(left - len * 0.02f, cy - bodyH * 0.95f), Size(len * 0.16f, bodyH * 0.16f))
            drawRect(dark, Offset(left + len * 0.04f, cy - bodyH * 0.8f), Size(len * 0.03f, bodyH * 0.55f))
        }
        1 -> { // 轎跑：圓弧車頂
            drawRoundRect(color, Offset(left, cy - bodyH * 0.35f), Size(len, bodyH * 0.85f), CornerRadius(bodyH * 0.35f))
            drawRoundRect(color, Offset(left + len * 0.22f, cy - bodyH * 1.05f), Size(len * 0.52f, bodyH * 0.9f), CornerRadius(bodyH * 0.5f))
            drawRoundRect(Color(0xFF263238), Offset(left + len * 0.28f, cy - bodyH * 0.92f), Size(len * 0.40f, bodyH * 0.55f), CornerRadius(bodyH * 0.3f))
            drawLine(color, Offset(left + len * 0.48f, cy - bodyH * 0.95f), Offset(left + len * 0.48f, cy - bodyH * 0.35f), strokeWidth = len * 0.025f)
        }
        else -> { // 方程式：細長車身、前後翼、駕駛艙
            drawRoundRect(color, Offset(left + len * 0.05f, cy - bodyH * 0.25f), Size(len * 0.92f, bodyH * 0.55f), CornerRadius(bodyH * 0.25f))
            drawPath(Path().apply {
                moveTo(nose - len * 0.20f, cy - bodyH * 0.25f); lineTo(nose + len * 0.02f, cy); lineTo(nose - len * 0.20f, cy + bodyH * 0.30f); close()
            }, color)
            drawRect(dark, Offset(left, cy - bodyH * 0.95f), Size(len * 0.14f, bodyH * 0.22f))
            drawRect(dark, Offset(left + len * 0.06f, cy - bodyH * 0.75f), Size(len * 0.03f, bodyH * 0.55f))
            drawRect(dark, Offset(nose - len * 0.06f, cy + bodyH * 0.2f), Size(len * 0.08f, bodyH * 0.18f))
            drawCircle(Color.White, bodyH * 0.32f, Offset(left + len * 0.50f, cy - bodyH * 0.45f))
            drawCircle(Color(0xFF263238), bodyH * 0.18f, Offset(left + len * 0.54f, cy - bodyH * 0.47f))
        }
    }
    // 車輪
    for (wx in listOf(left + len * 0.20f, nose - len * 0.20f)) {
        drawCircle(dark, wheelR, Offset(wx, wheelY))
        drawCircle(Color(0xFFB0BEC5), wheelR * 0.45f, Offset(wx, wheelY))
        rotate(wheelAngle, Offset(wx, wheelY)) {
            drawLine(Color(0xFF455A64), Offset(wx - wheelR * 0.8f, wheelY), Offset(wx + wheelR * 0.8f, wheelY), strokeWidth = wheelR * 0.2f)
        }
    }
    // 車號
    val nx = left + len * (if (carType(car) == 2) 0.30f else 0.36f)
    drawCircle(Color.White, bodyH * 0.38f, Offset(nx, cy + bodyH * 0.05f))
    numPaint.textSize = bodyH * 0.55f
    numPaint.color = android.graphics.Color.BLACK
    drawContext.canvas.nativeCanvas.drawText("$car", nx, cy + bodyH * 0.25f, numPaint)
}

private fun DrawScope.drawRankBadge(rank: Int, x: Float, y: Float, paint: Paint) {
    val bg = when (rank) { 1 -> Color(0xFFFFC107); 2 -> Color(0xFFB0BEC5); 3 -> Color(0xFFBF8A5A); else -> Color(0xCC37474F) }
    drawRoundRect(bg, Offset(x - 15f, y - 13f), Size(30f, 15f), CornerRadius(7.5f))
    paint.textSize = 10f
    paint.color = if (rank <= 3) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    drawContext.canvas.nativeCanvas.drawText(trf("第{0}", rank), x, y - 2f, paint)
}

/** 完賽時間顯示：63229 → 1:03.229 */
fun raceTimeText(ms: Long): String = "%d:%02d.%03d".format(ms / 60000, (ms / 1000) % 60, ms % 1000)

/** 平均時速（km/h） */
fun raceSpeedText(lengthM: Int, ms: Long): String = if (ms <= 0) "-" else "%.1f km/h".format(lengthM / (ms / 1000.0) * 3.6)
