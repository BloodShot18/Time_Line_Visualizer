package com.timelinereplay.app.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.timelinereplay.app.timeline.GeoMath
import com.timelinereplay.app.timeline.Trip
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Draws every frame of the travel film onto a Canvas.
 *
 * Scene layout:
 *   [ title card ] → [ animated route + comet head + HUD ] → [ outro card ]
 *
 * The class is allocation-light inside drawFrame(): all paints, shaders,
 * gradients and arrays are prepared up-front.
 */
class FilmRenderer(
    val fps: Int,
    val width: Int,
    val height: Int,
    trip: Trip
) {

    private val pts = trip.points
    private val n = pts.size
    private val proj = WorldProjection(pts, width, height, PAD_L, PAD_T, PAD_R, PAD_B)

    /* ---------- timing ---------- */
    private val titleFrames: Int
    private val outroFrames: Int
    private val mainFrames: Int
    val totalFrames: Int

    /* ---------- geometry & stats ---------- */
    private val cumKm = DoubleArray(n)
    val totalKm: Double
    private val segColor: IntArray
    private val markerIdx = ArrayList<Int>()

    /* ---------- copy for cards ---------- */
    private val rangeText: String
    private val statsLine: String
    private val dateFormat = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
    private val monthFormat = SimpleDateFormat("MMM yyyy", Locale.getDefault())

    /* ---------- palette ---------- */
    private val colCyan = 0xFF22D3EE.toInt()
    private val colViolet = 0xFF818CF8.toInt()
    private val colPink = 0xFFF472B6.toInt()
    private val colAmber = 0xFFFBBF24.toInt()

    /* ---------- paints ---------- */
    private val bgPaint = Paint()
    private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1f
        color = 0x2E26305C.toInt()
    }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = 0x5A3A4A8F.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 16f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val markerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }
    private val markerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rulePaint = Paint().apply { color = colAccent }
    private val barBgPaint = Paint().apply { color = 0x24FFFFFF.toInt() }
    private val barPaint = Paint()

    // Text paints (sizes tuned for a 720×1280 portrait frame).
    private val brandPaint = textPaint(26f, 0xFF97A3CE.toInt(), spacing = 0.30f)
    private val counterPaint = textPaint(44f, colCyan, bold = true)
    private val recPaint = textPaint(28f, 0xFFFF5470.toInt(), bold = true, spacing = 0.15f)
    private val subPaint = textPaint(30f, 0xFF97A3CE.toInt(), spacing = 0.04f)
    private val chipTextPaint = textPaint(30f, 0xFFEDF1FF.toInt(), bold = true)
    private val chipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE60B1030.toInt() }
    private val chipStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = 0x7822D3EE.toInt()
    }
    private val kickerPaint = textPaint(23f, 0xFF7C89BC.toInt(), spacing = 0.30f)
    private val titlePaint = textPaint(74f, 0xFFEDF1FF.toInt(), bold = true)
    private val cardSubPaint = textPaint(40f, 0xFFAAB4E8.toInt())
    private val cardStatPaint = textPaint(32f, 0xFF7C89BC.toInt())
    private val outroPaint = textPaint(44f, 0xFFEDF1FF.toInt(), bold = true)
    private val outroSubPaint = textPaint(32f, 0xFF97A3CE.toInt())
    private val footerPaint = textPaint(20f, 0xFF5B6799.toInt(), spacing = 0.10f)

    /* ---------- backdrop props ---------- */
    private companion object {
        const val PAD_L = 44f
        const val PAD_T = 176f
        const val PAD_R = 44f
        const val PAD_B = 200f
        const val GRID_TOP = 120f
        const val GRID_BOTTOM = 150f
        const val MARKER_SPACING_PX = 110f
        const val STARS = 150
        val colAccent = 0xFF22D3EE.toInt()

        const val BRAND_LABEL = "T I M E L I N E   R E P L A Y"
    }

    private val starData = FloatArray(STARS * 4) // x, y, radius, phase
    private val tmpRect = RectF()
    private val barY = height - 76f

    init {
        require(n >= 2) { "Need at least two points to render a film" }

        // Cumulative distance (km).
        var d = 0.0
        for (i in 1 until n) {
            d += GeoMath.haversineMeters(pts[i - 1], pts[i]) / 1000.0
            cumKm[i] = d
        }
        totalKm = d

        // Scene timing.
        titleFrames = (2.8f * fps).toInt()
        outroFrames = (2.6f * fps).toInt()
        val mainSeconds = (n / 40f).coerceIn(12f, 32f)
        mainFrames = (mainSeconds * fps).toInt()
        totalFrames = titleFrames + mainFrames + outroFrames

        // Colour each segment across the palette cyan → violet → pink → amber.
        val stops = intArrayOf(colCyan, colViolet, colPink, colAmber)
        segColor = IntArray(maxOf(1, n - 1))
        for (i in segColor.indices) {
            val t = if (segColor.size <= 1) 0f
            else i.toFloat() / (segColor.size - 1).toFloat() * (stops.size - 1)
            val i0 = min(t.toInt(), stops.size - 2)
            segColor[i] = lerpColor(stops[i0], stops[i0 + 1], t - i0)
        }

        // Markers roughly every MARKER_SPACING_PX of screen distance.
        var acc = 0f
        var lx = proj.xs[0]
        var ly = proj.ys[0]
        markerIdx.add(0)
        for (i in 1 until n) {
            acc += hypot(proj.xs[i] - lx, proj.ys[i] - ly)
            lx = proj.xs[i]
            ly = proj.ys[i]
            if (acc > MARKER_SPACING_PX) {
                markerIdx.add(i)
                acc = 0f
            }
        }
        if (markerIdx[markerIdx.size - 1] != n - 1) markerIdx.add(n - 1)

        // Card copy.
        val s = trip.stats
        rangeText = if (s.startTimeMs != null && s.endTimeMs != null && s.startTimeMs <= s.endTimeMs) {
            monthFormat.format(Date(s.startTimeMs)) + " – " + monthFormat.format(Date(s.endTimeMs))
        } else {
            "Your journey"
        }
        statsLine = "${s.pointCount} locations · ${GeoMath.formatDistance(totalKm)}"

        // Backdrop shaders.
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(0xFF131A3F.toInt(), 0xFF0B1030.toInt(), 0xFF06091C.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        vignettePaint.shader = RadialGradient(
            width / 2f, height * 0.42f, height * 0.75f,
            intArrayOf(0x00000000, 0x66000000.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
        barPaint.shader = LinearGradient(
            PAD_L, 0f, width - PAD_R, 0f,
            intArrayOf(colCyan, colViolet, colPink),
            null,
            Shader.TileMode.CLAMP
        )

        // Twinkling stars.
        val rnd = Random(1234)
        for (i in 0 until STARS) {
            starData[i * 4 + 0] = rnd.nextFloat() * width
            starData[i * 4 + 1] = rnd.nextFloat() * height
            starData[i * 4 + 2] = 0.8f + rnd.nextFloat() * 1.6f
            starData[i * 4 + 3] = rnd.nextFloat() * 6.28f
        }
    }

    // ------------------------------------------------------------------
    // Frame entry point
    // ------------------------------------------------------------------

    fun drawFrame(frame: Int, canvas: Canvas) {
        drawBackdrop(frame, canvas)

        when {
            frame < titleFrames -> {
                drawGhostRoute(canvas)
                drawTitleCard(cardAlpha(frame.toFloat(), titleFrames), canvas)
            }
            frame < titleFrames + mainFrames -> {
                val p = easeInOut((frame - titleFrames + 1f) / mainFrames)
                drawAnimatedRoute(canvas, p, frame)
            }
            else -> {
                drawAnimatedRoute(canvas, 1f, frame)
                val local = (frame - titleFrames - mainFrames).toFloat()
                drawOutro(cardAlpha(local, outroFrames), canvas)
            }
        }
    }

    // ------------------------------------------------------------------
    // Backdrop
    // ------------------------------------------------------------------

    private fun drawBackdrop(frame: Int, canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Graticule (meridians / parallels of the fitted map).
        val lonStep = proj.lonStep()
        var lng = kotlin.math.floor((proj.minLng - 1.0) / lonStep) * lonStep
        var guard = 0
        while (lng <= proj.maxLng + 1.0 + lonStep && guard < 400) {
            val x = proj.xForLng(lng)
            canvas.drawLine(x, GRID_TOP, x, height - GRID_BOTTOM, gridPaint)
            lng += lonStep
            guard++
        }
        val latStep = proj.latStep()
        var lat = kotlin.math.floor((proj.minLat - 4.0) / latStep) * latStep
        guard = 0
        while (lat <= proj.maxLat + 4.0 + latStep && guard < 400) {
            val y = proj.yForLat(lat)
            canvas.drawLine(PAD_L * 0.5f, y, width - PAD_R * 0.5f, y, gridPaint)
            lat += latStep
            guard++
        }

        // Twinkling stars.
        for (i in 0 until STARS) {
            val phase = starData[i * 4 + 3]
            val tw = 60 + 50 * sin(frame * 0.06f + phase)
            starPaint.alpha = tw.toInt().coerceIn(10, 130)
            canvas.drawCircle(starData[i * 4], starData[i * 4 + 1], starData[i * 4 + 2], starPaint)
        }

        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignettePaint)
    }

    private fun drawGhostRoute(canvas: Canvas) {
        ghostPaint.alpha = 46
        for (i in 0 until n - 1) {
            canvas.drawLine(proj.xs[i], proj.ys[i], proj.xs[i + 1], proj.ys[i + 1], ghostPaint)
        }
    }

    // ------------------------------------------------------------------
    // Main animation
    // ------------------------------------------------------------------

    private fun drawAnimatedRoute(canvas: Canvas, p: Float, frame: Int) {
        val fi = p * (n - 1)
        val full = fi.toInt().coerceIn(0, n - 1)

        // Head position (possibly mid-segment).
        var hx = proj.xs[full]
        var hy = proj.ys[full]
        if (full < n - 1) {
            val frac = fi - full
            hx = lerp(proj.xs[full], proj.xs[full + 1], frac)
            hy = lerp(proj.ys[full], proj.ys[full + 1], frac)
        }

        // Halo pass.
        haloPaint.alpha = 46
        for (i in 0 until full) {
            haloPaint.color = segColor[i]
            canvas.drawLine(proj.xs[i], proj.ys[i], proj.xs[i + 1], proj.ys[i + 1], haloPaint)
        }
        if (full < n - 1) {
            haloPaint.color = segColor[full]
            canvas.drawLine(proj.xs[full], proj.ys[full], hx, hy, haloPaint)
        }

        // Core pass.
        routePaint.alpha = 235
        for (i in 0 until full) {
            routePaint.color = segColor[i]
            canvas.drawLine(proj.xs[i], proj.ys[i], proj.xs[i + 1], proj.ys[i + 1], routePaint)
        }
        if (full < n - 1) {
            routePaint.color = segColor[full]
            canvas.drawLine(proj.xs[full], proj.ys[full], hx, hy, routePaint)
        }

        // Visited markers (pulse gently).
        for (k in markerIdx.indices) {
            val mi = markerIdx[k]
            if (mi > full) break
            val pulse = 0.75f + 0.25f * sin(frame * 0.12f + k)
            val r = 7f * pulse
            markerRing.color = segColor[(mi - 1).coerceIn(0, segColor.size - 1)]
            markerRing.alpha = 200
            markerFill.alpha = 235
            canvas.drawCircle(proj.xs[mi], proj.ys[mi], r * 0.42f, markerFill)
            canvas.drawCircle(proj.xs[mi], proj.ys[mi], r, markerRing)
        }

        // Comet trail + glowing head.
        for (k in 12 downTo 1) {
            val ti = fi - k * 1.4f
            if (ti < 0f) continue
            val idx = ti.toInt().coerceIn(0, n - 2)
            val frac = ti - idx
            val tx = lerp(proj.xs[idx], proj.xs[idx + 1], frac)
            val ty = lerp(proj.ys[idx], proj.ys[idx + 1], frac)
            val a = 1f - k / 12f
            glowPaint.color = segColor[idx]
            glowPaint.alpha = (95 * a).toInt()
            canvas.drawCircle(tx, ty, 3f + 6f * a, glowPaint)
        }
        glowPaint.color = segColor[(full - 1).coerceIn(0, segColor.size - 1)]
        glowPaint.alpha = 32
        canvas.drawCircle(hx, hy, 34f, glowPaint)
        glowPaint.color = 0xFFFFFFFF.toInt()
        glowPaint.alpha = 52
        canvas.drawCircle(hx, hy, 19f, glowPaint)
        glowPaint.alpha = 255
        canvas.drawCircle(hx, hy, 8.5f, glowPaint)

        drawDateChip(canvas, full, hx, hy)
        drawHud(canvas, p, full, frame)
    }

    private fun drawDateChip(canvas: Canvas, full: Int, hx: Float, hy: Float) {
        val cur = pts[min(full, n - 1)]
        if (!cur.timeKnown) return
        val label = dateFormat.format(Date(cur.timeMs))
        val tw = chipTextPaint.measureText(label)
        var cx = hx + 26f
        var cy = hy - 36f
        if (cx + tw + 34f > width - 16f) cx = (hx - 26f - tw - 34f).coerceAtLeast(8f)
        if (cy - 26f < GRID_TOP * 0.5f) cy = hy + 64f
        tmpRect.set(cx, cy - 25f, cx + tw + 28f, cy + 25f)
        canvas.drawRoundRect(tmpRect, 23f, 23f, chipBgPaint)
        canvas.drawRoundRect(tmpRect, 23f, 23f, chipStrokePaint)
        canvas.drawText(label, cx + 14f, cy.centeredBaseline(chipTextPaint), chipTextPaint)
    }

    private fun drawHud(canvas: Canvas, p: Float, full: Int, frame: Int) {
        // Brand, top-left (text paint is centre-aligned; anchor accordingly).
        brandPaint.alpha = 150
        val brandHalf = brandPaint.measureText(BRAND_LABEL) / 2f
        canvas.drawText(BRAND_LABEL, PAD_L + brandHalf, 58f, brandPaint)

        // Live distance, top-right.
        counterPaint.alpha = 255
        val kmLabel = GeoMath.formatDistance(cumKm[min(full, n - 1)])
        val kmHalf = counterPaint.measureText(kmLabel) / 2f
        canvas.drawText(kmLabel, width - PAD_R - kmHalf, 58f, counterPaint)

        // Blinking REC indicator, top-centre.
        if (frame % fps < fps / 2) {
            val recLabel = "REC"
            val recHalf = recPaint.measureText(recLabel) / 2f
            recPaint.alpha = 210
            canvas.drawText(recLabel, width / 2f, 58f, recPaint)
            canvas.drawCircle(width / 2f - recHalf - 22f, 48f, 7f, recPaint)
        }

        // Date range, bottom-centre.
        subPaint.alpha = 170
        canvas.drawText(rangeText, width / 2f, height - 122f, subPaint)

        // Progress bar.
        val barW = width - PAD_L - PAD_R
        tmpRect.set(PAD_L, barY, PAD_L + barW, barY + 5f)
        canvas.drawRoundRect(tmpRect, 3f, 3f, barBgPaint)
        val fw = (barW * p).coerceAtLeast(6f)
        tmpRect.set(PAD_L, barY, PAD_L + fw, barY + 5f)
        canvas.drawRoundRect(tmpRect, 3f, 3f, barPaint)
    }

    // ------------------------------------------------------------------
    // Title & outro cards
    // ------------------------------------------------------------------

    private fun drawTitleCard(a: Float, canvas: Canvas) {
        overlayPaint.color = fade(0xFF05081F.toInt(), a * 0.85f)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), overlayPaint)
        if (a <= 0.02f) return
        val cx = width / 2f
        val cy = height / 2f

        kickerPaint.alpha = (255 * a).toInt()
        canvas.drawText("GOOGLE TIMELINE VISUALIZED", cx, cy - 150f, kickerPaint)

        titlePaint.alpha = (255 * a).toInt()
        canvas.drawText("My Travel Story", cx, cy - 44f, titlePaint)

        rulePaint.alpha = (235 * a).toInt()
        canvas.drawRect(cx - 110f, cy + 4f, cx + 110f, cy + 7.5f, rulePaint)

        cardSubPaint.alpha = (235 * a).toInt()
        canvas.drawText(rangeText, cx, cy + 72f, cardSubPaint)

        cardStatPaint.alpha = (215 * a).toInt()
        canvas.drawText(statsLine, cx, cy + 128f, cardStatPaint)
    }

    private fun drawOutro(a: Float, canvas: Canvas) {
        overlayPaint.color = fade(0xFF05081F.toInt(), a * 0.74f)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), overlayPaint)
        if (a <= 0.02f) return
        val cx = width / 2f
        val cy = height / 2f

        outroPaint.alpha = (255 * a).toInt()
        canvas.drawText("Made with Timeline Replay ✦", cx, cy - 20f, outroPaint)

        outroSubPaint.alpha = (225 * a).toInt()
        canvas.drawText("See you on the next adventure ✈", cx, cy + 46f, outroSubPaint)

        footerPaint.alpha = (200 * a).toInt()
        canvas.drawText("RENDERED ON DEVICE · NOTHING UPLOADED", cx, cy + 122f, footerPaint)
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Fade-in / hold / fade-out envelope for intro-outro cards. */
    private fun cardAlpha(local: Float, total: Int): Float {
        if (total <= 0) return 0f
        val fin = total * 0.22f
        val fout = total * 0.25f
        return min(1f, min(local / fin, (total - local) / fout)).coerceIn(0f, 1f)
    }

    private fun easeInOut(tRaw: Float): Float {
        val t = tRaw.coerceIn(0f, 1f)
        return if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f
    }

    private fun lerp(a: Float, b: Float, f: Float): Float = a + (b - a) * f

    private fun lerpColor(c0: Int, c1: Int, f: Float): Int {
        val fr = f.coerceIn(0f, 1f)
        val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * fr).toInt()
        val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * fr).toInt()
        val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * fr).toInt()
        return Color.argb(255, r, g, b)
    }

    private fun fade(argb: Int, factor: Float): Int {
        val a = (((argb ushr 24) * factor).toInt()).coerceIn(0, 255)
        return (a shl 24) or (argb and 0x00FFFFFF)
    }

    private fun textPaint(
        sizePx: Float,
        color: Int,
        bold: Boolean = false,
        spacing: Float = 0f
    ): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = sizePx
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(
            if (bold) "sans-serif" else "sans-serif-medium",
            if (bold) Typeface.BOLD else Typeface.NORMAL
        )
        letterSpacing = spacing
    }

    /** Vertical centring helper: baseline that visually centres text at [cy]. */
    private fun Float.centeredBaseline(paint: Paint): Float =
        this - (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f
}
