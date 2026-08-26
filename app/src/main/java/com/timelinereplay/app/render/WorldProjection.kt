package com.timelinereplay.app.render

import com.timelinereplay.app.timeline.TravelPoint
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Fits a set of lat/lng points into the video frame using a Web-Mercator style
 * projection with uniform scale and asymmetric padding (room for HUD text).
 */
class WorldProjection(
    points: List<TravelPoint>,
    width: Int,
    height: Int,
    padLeft: Float,
    padTop: Float,
    padRight: Float,
    padBottom: Float
) {
    val xs = FloatArray(points.size)
    val ys = FloatArray(points.size)

    val minLat: Double
    val maxLat: Double
    val minLng: Double
    val maxLng: Double

    private val scale: Float
    private val offX: Float
    private val offY: Float

    init {
        var mnX = Double.POSITIVE_INFINITY
        var mxX = Double.NEGATIVE_INFINITY
        var mnY = Double.POSITIVE_INFINITY
        var mxY = Double.NEGATIVE_INFINITY
        var mnLat = 90.0
        var mxLat = -90.0
        var mnLng = 180.0
        var mxLng = -180.0

        for (p in points) {
            val lng = p.lng.coerceIn(-179.99, 179.99)
            val mx = radians(lng)
            val my = mercatorY(p.lat)
            if (mx < mnX) mnX = mx
            if (mx > mxX) mxX = mx
            if (my < mnY) mnY = my
            if (my > mxY) mxY = my
            if (p.lat < mnLat) mnLat = p.lat
            if (p.lat > mxLat) mxLat = p.lat
            if (lng < mnLng) mnLng = lng
            if (lng > mxLng) mxLng = lng
        }

        minLat = mnLat; maxLat = mxLat
        minLng = mnLng; maxLng = mxLng

        val spanX = (mxX - mnX).coerceAtLeast(1e-6)
        val spanY = (mxY - mnY).coerceAtLeast(1e-6)
        val usableW = max(width - padLeft - padRight, 50f).toDouble()
        val usableH = max(height - padTop - padBottom, 50f).toDouble()

        scale = min(usableW / spanX, usableH / spanY).toFloat()
        offX = (padLeft + (usableW - spanX * scale) / 2.0 - mnX * scale).toFloat()
        offY = (padTop + (usableH - spanY * scale) / 2.0 - mnY * scale).toFloat()

        for ((i, p) in points.withIndex()) {
            xs[i] = radians(p.lng.coerceIn(-179.99, 179.99)).toFloat() * scale + offX
            ys[i] = mercatorY(p.lat).toFloat() * scale + offY
        }
    }

    fun xForLng(lngDeg: Double): Float =
        radians(lngDeg.coerceIn(-179.99, 179.99)).toFloat() * scale + offX

    fun yForLat(latDeg: Double): Float = mercatorY(latDeg).toFloat() * scale + offY

    /** Grid spacing in degrees so roughly ≤8 lines appear on screen. */
    fun lonStep(): Double {
        val span = (maxLng - minLng).coerceAtLeast(0.5)
        for (c in doubleArrayOf(60.0, 30.0, 20.0, 10.0, 5.0, 2.0, 1.0, 0.5, 0.25, 0.1)) {
            if (span / c <= 8.0) return c
        }
        return 0.05
    }

    fun latStep(): Double {
        val span = (maxLat - minLat).coerceAtLeast(0.5)
        for (c in doubleArrayOf(45.0, 30.0, 20.0, 10.0, 5.0, 2.0, 1.0, 0.5, 0.25, 0.1)) {
            if (span / c <= 8.0) return c
        }
        return 0.05
    }

    companion object {
        private fun radians(d: Double): Double = d * PI / 180.0

        private fun mercatorY(latDeg: Double): Double {
            val clamped = latDeg.coerceIn(-84.5, 84.5)
            return ln(tan(PI / 4 + radians(clamped) / 2))
        }
    }
}
