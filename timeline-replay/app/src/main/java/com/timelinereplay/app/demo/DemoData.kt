package com.timelinereplay.app.demo

import com.timelinereplay.app.timeline.TravelPoint
import com.timelinereplay.app.timeline.Trip
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A sample round-the-world trip so users can preview the movie before exporting data.
 */
object DemoData {

    private data class City(
        val name: String,
        val lat: Double,
        val lng: Double,
        val year: Int,
        val month: Int, // 1-12
        val day: Int
    )

    private val itinerary = listOf(
        City("San Francisco", 37.7749, -122.4194, 2019, 6, 14),
        City("Tokyo", 35.6762, 139.6503, 2019, 10, 2),
        City("Seoul", 37.5665, 126.9780, 2020, 1, 18),
        City("Singapore", 1.3521, 103.8198, 2021, 3, 9),
        City("Sydney", -33.8688, 151.2093, 2021, 12, 25),
        City("Dubai", 25.2048, 55.2708, 2022, 4, 6),
        City("Istanbul", 41.0082, 28.9784, 2022, 9, 12),
        City("Paris", 48.8566, 2.3522, 2023, 5, 20),
        City("London", 51.5072, -0.1276, 2023, 7, 4),
        City("New York", 40.7128, -74.0060, 2023, 12, 30),
        City("San Francisco", 37.7749, -122.4194, 2024, 7, 15)
    )

    fun buildTrip(): Trip {
        val pts = ArrayList<TravelPoint>(700)

        for (c in 0 until itinerary.size - 1) {
            val a = itinerary[c]
            val b = itinerary[c + 1]
            val tA = timeOf(a)
            val tB = timeOf(b)

            // Great-circle arc between the two cities.
            val steps = 42
            for (s in 0 until steps) {
                val f = s.toDouble() / (steps - 1)
                val (la, lo) = greatCircle(a.lat, a.lng, b.lat, b.lng, f)
                val wobble = sin(f * PI * 3.0) * 0.35 * sin(c * 2.7)
                val t = tA + ((tB - tA).toDouble() * f).toLong()
                pts.add(
                    TravelPoint(
                        (la + wobble).coerceIn(-85.0, 85.0),
                        lo + wobble * 0.4,
                        t,
                        true
                    )
                )
            }

            // Linger at the destination with a few nearby points.
            for (s in 0 until 6) {
                val ang = s * PI / 3
                pts.add(
                    TravelPoint(
                        (b.lat + 0.03 * cos(ang)).coerceIn(-85.0, 85.0),
                        b.lng + 0.04 * sin(ang),
                        tB + (s + 1) * 43_200_000L,
                        true
                    )
                )
            }
        }

        return Trip(pts, "Demo journey", "Built-in demo", false)
    }

    private fun timeOf(city: City): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(city.year, city.month - 1, city.day, 12, 0, 0)
        return cal.timeInMillis
    }

    /** Spherical interpolation between two lat/lng points. */
    private fun greatCircle(lat1: Double, lng1: Double, lat2: Double, lng2: Double, f: Double): Pair<Double, Double> {
        val phi1 = Math.toRadians(lat1)
        val lam1 = Math.toRadians(lng1)
        val phi2 = Math.toRadians(lat2)
        val lam2 = Math.toRadians(lng2)

        val d = 2 * asin(
            sqrt(
                sin((phi2 - phi1) / 2).let { it * it } +
                    cos(phi1) * cos(phi2) * sin((lam2 - lam1) / 2).let { it * it }
            )
        )
        if (d < 1e-9) return lat2 to lng2

        val a = sin((1 - f) * d) / sin(d)
        val b = sin(f * d) / sin(d)

        val x = a * cos(phi1) * cos(lam1) + b * cos(phi2) * cos(lam2)
        val y = a * cos(phi1) * sin(lam1) + b * cos(phi2) * sin(lam2)
        val z = a * sin(phi1) + b * sin(phi2)

        val lat = Math.toDegrees(atan2(z, sqrt(x * x + y * y)))
        val lng = Math.toDegrees(atan2(y, x))
        return lat to lng
    }
}
