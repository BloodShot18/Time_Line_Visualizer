package com.timelinereplay.app.timeline

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Tolerant parser for every flavour of Google Timeline / Location History export:
 *
 *  - Records.json            → { "locations": [ {latitudeE7, longitudeE7, timestampMs|timestamp} ] }
 *  - Locations.json          → { "locations": [ {latLng: "48.13°, 11.58°", timestamp} ] }
 *  - Timeline.json           → [ {semanticSegments… timelinePath / visit / activity} ] or
 *                              { "semanticSegments": […] }
 *  - Location History.json   → legacy Android export with E7 coordinates & epoch-ms strings
 *  - Anything else           → recursive scan for objects carrying plausible coordinates.
 *
 * Truncated files (huge exports) are auto-repaired up to the last complete element.
 */
object TimelineParser {

    const val MAX_POINTS = 2_400
    private const val HARD_CAP = 300_000
    private const val MAX_BYTES = 96L * 1024 * 1024
    private const val MAX_DEPTH = 14

    class ParseException(message: String) : Exception(message)

    private class Sink {
        val points = ArrayList<TravelPoint>()
        var format = "JSON timeline"
    }

    fun parse(stream: InputStream, sourceName: String): Trip {
        val (text, truncated) = readText(stream)

        var root: Any?
        try {
            root = JSONTokener(text).nextValue()
        } catch (first: Exception) {
            val repaired = balancedSuffix(text)
                ?: throw ParseException(
                    "This file is not valid JSON. Make sure you unzipped the export " +
                        "and picked the .json file inside it."
                )
            try {
                root = JSONTokener(repaired).nextValue()
            } catch (second: Exception) {
                throw ParseException(
                    "This file is not valid JSON. Make sure you unzipped the export " +
                        "and picked the .json file inside it."
                )
            }
        }

        val sink = Sink()
        extract(root, sink, 0)

        if (sink.points.isEmpty()) {
            throw ParseException(
                "No locations were found in this file. Supported inputs are Records.json, " +
                    "Locations.json, Timeline.json and Location History.json from a Google " +
                    "Timeline / Takeout export."
            )
        }
        return finalize(sink.points, sourceName, sink.format, truncated)
    }

    // ------------------------------------------------------------------
    // Recursive extraction
    // ------------------------------------------------------------------

    private fun extract(node: Any?, sink: Sink, depth: Int) {
        if (node == null || depth > MAX_DEPTH || sink.points.size >= HARD_CAP) return

        if (node is JSONObject) {
            when {
                node.has("locations") -> {
                    if (sink.format == "JSON timeline") sink.format = "Google Records export"
                    forEach(node.optJSONArray("locations")) { addIfHasCoordinates(it, sink) }
                    return
                }
                node.has("semanticSegments") -> {
                    if (!sink.format.startsWith("Google Semantic")) sink.format = "Google Semantic Timeline"
                    forEach(node.optJSONArray("semanticSegments")) { addSemanticSegment(it, sink) }
                    return
                }
                node.has("timelineObjects") -> {
                    if (!sink.format.startsWith("Android Legacy")) sink.format = "Android Legacy Timeline"
                    forEach(node.optJSONArray("timelineObjects")) { addLegacyTimelineObject(it, sink) }
                    return
                }
            }
            addIfHasCoordinates(node, sink)
            val keys = node.keys()
            while (keys.hasNext()) {
                extract(node.opt(keys.next()), sink, depth + 1)
            }
        } else if (node is JSONArray) {
            for (i in 0 until node.length()) {
                extract(node.opt(i), sink, depth + 1)
            }
        }
    }

    private inline fun forEach(array: JSONArray?, block: (JSONObject) -> Unit) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            block(obj)
        }
    }

    /** Records any object that itself carries a usable coordinate pair. */
    private fun addIfHasCoordinates(o: JSONObject, sink: Sink) {
        val ll = extractLatLng(o) ?: return
        val t = extractTimeMs(o)
        if (sink.points.size < HARD_CAP) {
            sink.points.add(TravelPoint(ll.first, ll.second, t ?: 0L, t != null))
        }
    }

    // ------------------------------------------------------------------
    // New semantic segments (Timeline.json)
    // ------------------------------------------------------------------

    private fun addSemanticSegment(seg: JSONObject, sink: Sink) {
        val segStart = isoToMillis(seg.optString("startTime"))

        seg.optJSONArray("timelinePath")?.let { path ->
            for (i in 0 until path.length()) {
                val step = path.optJSONObject(i) ?: continue
                val ll = parseCoordPair(step.optString("point")) ?: continue
                val offRaw = step.opt("durationMinutesOffsetFromStartTime")
                val offMin = when (offRaw) {
                    is Number -> offRaw.toLong()
                    is String -> offRaw.toDoubleOrNull()?.toLong()
                    else -> null
                }
                val known = segStart != null && offMin != null
                val t = when {
                    segStart != null && offMin != null -> segStart + offMin * 60_000L
                    segStart != null -> segStart
                    else -> 0L
                }
                if (sink.points.size < HARD_CAP) {
                    sink.points.add(TravelPoint(ll.first, ll.second, t, known))
                }
            }
        }

        // Visited places (only when Google stored real coordinates).
        seg.optJSONObject("visit")?.let { visit ->
            val candidate = visit.optJSONObject("topCandidate")
            val place = parseCoordPair(candidate?.optString("placeLocation"))
            if (place != null) {
                val t = isoToMillis(visit.optString("startTime")) ?: segStart
                if (sink.points.size < HARD_CAP) {
                    sink.points.add(TravelPoint(place.first, place.second, t ?: 0L, t != null))
                }
            }
        }

        // Activities: start/end candidates may carry geo coordinates.
        seg.optJSONObject("activity")?.let { act ->
            listOf("start", "end").forEach { side ->
                val cand = act.optJSONObject(side)?.optJSONObject("topCandidate")
                val place = parseCoordPair(cand?.optString("placeLocation"))
                if (place != null && sink.points.size < HARD_CAP) {
                    sink.points.add(TravelPoint(place.first, place.second, segStart ?: 0L, segStart != null))
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Legacy Android timeline objects
    // ------------------------------------------------------------------

    private fun addLegacyTimelineObject(item: JSONObject, sink: Sink) {
        item.optJSONObject("placeVisit")?.let { pv ->
            val loc = pv.optJSONObject("location")
            val ll = legacyE7(loc)
            if (ll != null) {
                val dur = pv.optJSONObject("duration")
                val t = epochMs(dur?.optString("startTimestampMs"))
                    ?: epochMs(dur?.optString("endTimestampMs"))
                if (sink.points.size < HARD_CAP) {
                    sink.points.add(TravelPoint(ll.first, ll.second, t ?: 0L, t != null))
                }
            }
        }
        item.optJSONObject("activitySegment")?.let { asg ->
            val dur = asg.optJSONObject("duration")
            val t = epochMs(dur?.optString("startTimestampMs"))
            listOf("startLocation", "endLocation").forEach { key ->
                val ll = legacyE7(asg.optJSONObject(key)) ?: return@forEach
                if (sink.points.size < HARD_CAP) {
                    sink.points.add(TravelPoint(ll.first, ll.second, t ?: 0L, t != null))
                }
            }
        }
    }

    private fun legacyE7(loc: JSONObject?): Pair<Double, Double>? {
        loc ?: return null
        val la = loc.optDouble("latitudeE7", Double.NaN)
        val ln = loc.optDouble("longitudeE7", Double.NaN)
        if (!la.isNaN() && !ln.isNaN() && abs(la) <= 90_000_000 && abs(ln) <= 180_000_000) {
            return (la / 1e7) to (ln / 1e7)
        }
        val altLa = loc.optDouble("latitude", Double.NaN)
        val altLn = loc.optDouble("longitude", Double.NaN)
        if (!altLa.isNaN() && !altLn.isNaN()) return altLa to altLn
        return null
    }

    // ------------------------------------------------------------------
    // Field helpers
    // ------------------------------------------------------------------

    /** Extracts lat/lng from latitudeE7/longitudeE7, "latLng" strings, or plain lat/lng fields. */
    private fun extractLatLng(o: JSONObject): Pair<Double, Double>? {
        val e7La = o.optDouble("latitudeE7", Double.NaN)
        val e7Ln = o.optDouble("longitudeE7", Double.NaN)
        if (!e7La.isNaN() && !e7Ln.isNaN() && abs(e7La) <= 90_000_000 && abs(e7Ln) <= 180_000_000) {
            return (e7La / 1e7) to (e7Ln / 1e7)
        }
        parseCoordPair(o.optString("latLng"))?.let { return it }
        parseCoordPair(o.optString("placeLocation"))?.let { return it }

        val la = o.optDouble("latitude", Double.NaN)
        val ln = o.optDouble("longitude", Double.NaN)
        if (!la.isNaN() && !ln.isNaN() && abs(la) <= 90.0 && abs(ln) <= 180.0) return la to ln

        val la2 = o.optDouble("lat", Double.NaN)
        val ln2 = o.optDouble("lng", Double.NaN)
        if (!la2.isNaN() && !ln2.isNaN() && abs(la2) <= 90.0 && abs(ln2) <= 180.0) return la2 to ln2

        return null
    }

    /** Accepts "48.18363°, 11.54321°", "geo:-33.86,151.20?z=17", "48.1,11.5" … */
    private fun parseCoordPair(raw: String?): Pair<Double, Double>? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.replace("°", "")
            .replace("geo:", "")
            .substringBefore('?')
        val parts = cleaned.split(",", ";").mapNotNull { it.trim().toDoubleOrNull() }
        if (parts.size < 2) return null
        val a = parts[0]
        val b = parts[1]
        if (abs(a) > 90.0 || abs(b) > 180.0) return null
        return a to b
    }

    private fun extractTimeMs(o: JSONObject): Long? {
        epochMs(o.optString("timestampMs"))?.let { return it }
        for (key in arrayOf("timestamp", "startTime", "startTimestamp", "date")) {
            isoToMillis(o.optString(key))?.let { return it }
        }
        return null
    }

    private fun epochMs(raw: String?): Long? =
        raw?.trim()?.takeIf { it.isNotBlank() && it.all { c -> c.isDigit() } }?.toLongOrNull()

    private fun isoToMillis(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        runCatching { return Instant.parse(s).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        runCatching { return LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
        runCatching { return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli() }
        return null
    }

    // ------------------------------------------------------------------
    // Cleanup pipeline
    // ------------------------------------------------------------------

    private fun finalize(
        collected: List<TravelPoint>,
        sourceName: String,
        formatName: String,
        truncated: Boolean
    ): Trip {
        // Timed points first (sorted), then untimed ones in original order.
        val timed = collected.filter { it.timeKnown }.sortedBy { it.timeMs }
        var last = timed.lastOrNull()?.timeMs ?: 0L
        val merged = ArrayList<TravelPoint>(collected.size)
        merged.addAll(timed)
        for (p in collected) {
            if (!p.timeKnown) {
                last += 60_000L
                merged.add(p.copy(timeMs = last, timeKnown = false))
            }
        }
        if (merged.size < 2) {
            throw ParseException(
                "Only ${merged.size} location point(s) found — not enough to draw a journey. " +
                    "Try a fuller export."
            )
        }

        // De-noise: drop points that barely move (< ~25 m).
        val thinned = ArrayList<TravelPoint>(merged.size)
        var kept = merged[0]
        thinned.add(kept)
        for (i in 1 until merged.size) {
            val p = merged[i]
            if (GeoMath.haversineMeters(kept, p) > 25.0) {
                thinned.add(p)
                kept = p
            }
        }

        // Downsample for smooth real-time rendering.
        val pts = if (thinned.size <= MAX_POINTS) thinned else {
            val stride = ceil(thinned.size / MAX_POINTS.toDouble()).toInt()
            val out = ArrayList<TravelPoint>(thinned.size / stride + 2)
            var i = 0
            while (i < thinned.size) {
                out.add(thinned[i])
                i += stride
            }
            if (out[out.size - 1] != thinned[thinned.size - 1]) out.add(thinned[thinned.size - 1])
            out
        }

        return Trip(pts, sourceName, formatName, truncated)
    }

    // ------------------------------------------------------------------
    // I/O + truncation repair
    // ------------------------------------------------------------------

    private fun readText(stream: InputStream): Pair<String, Boolean> {
        val buffered = BufferedInputStream(stream, 1 shl 16)
        val baos = ByteArrayOutputStream(1 shl 20)
        val buf = ByteArray(1 shl 16)
        var total = 0L
        var truncated = false
        while (true) {
            val read = buffered.read(buf)
            if (read == -1) break
            total += read
            if (total > MAX_BYTES) {
                truncated = true
                break
            }
            baos.write(buf, 0, read)
        }
        runCatching { stream.close() }
        return String(baos.toByteArray(), StandardCharsets.UTF_8) to truncated
    }

    /** Closes unbalanced braces/brackets after cutting at the last complete object. */
    private fun balancedSuffix(text: String): String? {
        val cut = maxOf(text.lastIndexOf('}'), text.lastIndexOf(']'))
        if (cut < 1) return null
        val head = text.substring(0, cut + 1)
        var sq = 0
        var cu = 0
        var inStr = false
        var esc = false
        for (ch in head) {
            if (esc) {
                esc = false
                continue
            }
            when {
                ch == '\\' && inStr -> esc = true
                ch == '"' -> inStr = !inStr
                !inStr && ch == '[' -> sq++
                !inStr && ch == ']' -> sq--
                !inStr && ch == '{' -> cu++
                !inStr && ch == '}' -> cu--
            }
        }
        if (sq < 0 || cu < 0) return null
        val sb = StringBuilder(head)
        repeat(sq) { sb.append(']') }
        repeat(cu) { sb.append('}') }
        return sb.toString()
    }
}
