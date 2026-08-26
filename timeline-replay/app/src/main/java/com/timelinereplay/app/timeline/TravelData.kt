package com.timelinereplay.app.timeline

import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One sampled location along the user's history. */
data class TravelPoint(
    val lat: Double,
    val lng: Double,
    val timeMs: Long,
    val timeKnown: Boolean
)

/** Aggregate numbers shown on the title card and HUD. */
data class TripStats(
    val pointCount: Int,
    val totalKm: Double,
    val startTimeMs: Long?,
    val endTimeMs: Long?
)

object GeoMath {

    private const val EARTH_RADIUS_M = 6_371_000.0

    /** Great-circle distance between two points, in metres. */
    fun haversineMeters(a: TravelPoint, b: TravelPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val la1 = Math.toRadians(a.lat)
        val la2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(la1) * cos(la2) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Human-friendly distance: "1,240 km" or "850 m". */
    fun formatDistance(km: Double, locale: Locale = Locale.getDefault()): String =
        if (km >= 1.0) String.format(locale, "%,.0f km", km)
        else String.format(locale, "%.0f m", km * 1000.0)
}

/**
 * A parsed, cleaned timeline ready to be turned into a film.
 */
class Trip(
    val points: List<TravelPoint>,
    val sourceName: String,
    val formatName: String,
    val wasTruncated: Boolean
) {
    val stats: TripStats by lazy {
        var km = 0.0
        var start: Long? = null
        var end: Long? = null
        for (i in points.indices) {
            val p = points[i]
            if (p.timeKnown) {
                if (start == null || p.timeMs < start) start = p.timeMs
                if (end == null || p.timeMs > end) end = p.timeMs
            }
            if (i > 0) km += GeoMath.haversineMeters(points[i - 1], p) / 1000.0
        }
        TripStats(points.size, km, start, end)
    }
}
