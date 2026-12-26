package cn.musicpilgrimage.app.ui.room

import android.graphics.Bitmap
import com.mapbox.bindgen.Value
import com.mapbox.geojson.Feature
import com.mapbox.geojson.Point
import com.mapbox.maps.GeoJSONSourceData
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.image.addImage
import com.mapbox.maps.extension.style.image.image
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

internal object WorldMapboxPins {
    const val PLACES = "world-places-source"
    const val SELECTION = "world-selection-source"
    const val PLACES_LAYER = "world-place-pins"
    const val SELECTION_LAYER = "world-selected-pin"
    const val SELECTION_RING_LAYER = "world-selected-pin-ring"
    private const val SELECTED_PIN = "selected-pin"
    private const val SELECTED_VISITED = "selected-visited"
    private const val SELECTED_RING = "selected-pin-ring"
    private const val SELECTED_RING_VISITED = "selected-pin-ring-visited"
    val layers = listOf(SELECTION_LAYER, PLACES_LAYER)

    @Volatile
    private var cachedRankEntries: List<WorldPlaceEntry>? = null

    @Volatile
    private var cachedRanks: Map<String, Int> = emptyMap()

    fun appendSources(sources: JSONObject) {
        val empty = JSONObject().put("type", "FeatureCollection").put("features", JSONArray())
        sources.put(
            PLACES,
            JSONObject()
                .put("type", "geojson")
                .put("data", empty)
                .put("maxzoom", 15)
                .put("buffer", 32)
                .put("tolerance", 0.375),
        )
        sources.put(
            SELECTION,
            JSONObject()
                .put("type", "geojson")
                .put("data", empty)
                .put("maxzoom", 15)
                .put("buffer", 16),
        )
    }

    fun appendLayers(target: JSONArray) {
        val visited = JSONArray(listOf("get", "visited"))
        fun pinImage(prefix: String) = JSONArray(listOf("case", visited, "$prefix-visited", "$prefix-pin"))
        fun zoomChoice(threshold: Double, near: Any, far: Any) =
            JSONArray(listOf("step", JSONArray(listOf("zoom")), near, threshold, far))

        val selectionHalo = JSONObject()
            .put("id", SELECTION_RING_LAYER)
            .put("type", "symbol")
            .put("source", SELECTION)
            .put(
                "layout",
                JSONObject()
                    .put("icon-image", JSONArray(listOf("case", visited, SELECTED_RING_VISITED, SELECTED_RING)))
                    .put("icon-anchor", "center")
                    .put("icon-pitch-alignment", "map")
                    .put("icon-rotation-alignment", "map")
                    .put("icon-allow-overlap", true)
                    .put("icon-ignore-placement", true),
            )
            .put(
                "paint",
                JSONObject()
                    .put("icon-opacity", 0.0)
                    .put("icon-opacity-transition", JSONObject().put("duration", 160)),
            )
        target.put(selectionHalo)

        // Progressive non-overlapping reveal: at globe zoom, only spatially well-spaced pins appear;
        // zooming in reduces screen overlap and reveals additional places smoothly without cluster bubbles.
        val places = JSONObject()
            .put("id", PLACES_LAYER)
            .put("type", "symbol")
            .put("source", PLACES)
            .put(
                "layout",
                JSONObject()
                    .put("icon-image", zoomChoice(5.0, pinImage("globe"), pinImage("street")))
                    .put("icon-anchor", "bottom")
                    .put("icon-offset", JSONArray(listOf(0, WorldPinTipBottomInsetDp.toDouble())))
                    .put("icon-pitch-alignment", "viewport")
                    .put("icon-rotation-alignment", "viewport")
                    .put("icon-allow-overlap", false)
                    .put("icon-ignore-placement", false)
                    .put(
                        "icon-padding",
                        JSONArray(
                            listOf(
                                "step",
                                JSONArray(listOf("zoom")),
                                10.0,
                                4.5, 5.0,
                                9.0, 1.5,
                            ),
                        ),
                    )
                    .put("symbol-z-order", "source")
                    .put("symbol-sort-key", JSONArray(listOf("get", "rank"))),
            )
        target.put(places)

        val selected = JSONObject()
            .put("id", SELECTION_LAYER)
            .put("type", "symbol")
            .put("source", SELECTION)
            .put(
                "layout",
                JSONObject()
                    .put("icon-image", JSONArray(listOf("case", visited, SELECTED_VISITED, SELECTED_PIN)))
                    .put("icon-anchor", "bottom")
                    .put("icon-offset", JSONArray(listOf(0, WorldSelectedTipBottomInsetDp.toDouble())))
                    .put("icon-pitch-alignment", "viewport")
                    .put("icon-rotation-alignment", "viewport")
                    .put("icon-allow-overlap", true)
                    .put("icon-ignore-placement", false),
            )
        target.put(selected)
    }

    fun createArtwork(density: Float): Map<String, Bitmap> = buildMap {
        for ((prefix, street) in listOf("globe" to false, "street" to true)) {
            put("$prefix-pin", renderWorldPinArtwork(density, street))
            put("$prefix-visited", renderWorldPinArtwork(density, street, visited = true))
        }
        put(SELECTED_PIN, renderWorldPinArtwork(density, snapToStreet = true, selected = true))
        put(SELECTED_VISITED, renderWorldPinArtwork(density, snapToStreet = true, visited = true, selected = true))
        put(SELECTED_RING, renderWorldSelectionRing(density, visited = false))
        put(SELECTED_RING_VISITED, renderWorldSelectionRing(density, visited = true))
    }

    fun installArtwork(style: Style, artwork: Map<String, Bitmap>, density: Float) {
        for ((name, bitmap) in artwork) style.addImage(image(name, bitmap) { scale(density) })
    }

    fun setSelectionRingVisible(style: Style, visible: Boolean) {
        style.setStyleLayerProperty(SELECTION_RING_LAYER, "icon-opacity", Value.valueOf(if (visible) 1.0 else 0.0))
    }

    /**
     * Deterministic greedy farthest-point ordering on the unit sphere so that low-zoom collision
     * thinning naturally showcases geographically balanced landmarks across continents.
     */
    private fun resolveSpatialRanks(entries: List<WorldPlaceEntry>): Map<String, Int> {
        if (cachedRankEntries === entries) return cachedRanks
        if (entries.isEmpty()) return emptyMap()
        synchronized(this) {
            if (cachedRankEntries === entries) return cachedRanks
            val n = entries.size
            val vx = DoubleArray(n)
            val vy = DoubleArray(n)
            val vz = DoubleArray(n)
            val prominence = DoubleArray(n)
            for (i in 0 until n) {
                val place = entries[i].place
                val latRad = Math.toRadians(place.latitude)
                val lonRad = Math.toRadians(place.longitude)
                val cosLat = cos(latRad)
                vx[i] = cosLat * cos(lonRad)
                vy[i] = cosLat * sin(lonRad)
                vz[i] = sin(latRad)
                prominence[i] = place.scenes.size.coerceAtLeast(1).toDouble()
            }

            val used = BooleanArray(n)
            val maxDot = DoubleArray(n) { -2.0 }
            val ranks = HashMap<String, Int>(n * 2)

            // Seed with the highest-prominence landmark near the initial hemisphere.
            var first = 0
            var bestSeedScore = Double.NEGATIVE_INFINITY
            for (i in 0 until n) {
                val score = prominence[i] * 2.0 - kotlin.math.abs(entries[i].place.longitude - InitialWorldLongitude) / 180.0
                if (score > bestSeedScore) {
                    bestSeedScore = score
                    first = i
                }
            }
            var picked = first
            for (step in 0 until n) {
                used[picked] = true
                ranks[entries[picked].place.id] = step
                val px = vx[picked]
                val py = vy[picked]
                val pz = vz[picked]
                var next = -1
                var bestScore = Double.NEGATIVE_INFINITY
                for (i in 0 until n) {
                    if (used[i]) continue
                    val dot = px * vx[i] + py * vy[i] + pz * vz[i]
                    if (dot > maxDot[i]) maxDot[i] = dot
                    // Smaller maxDot => farther angular distance from every already-selected landmark.
                    val angularClearance = 1.0 - maxDot[i]
                    val score = angularClearance + prominence[i] * 0.015
                    if (score > bestScore) {
                        bestScore = score
                        next = i
                    }
                }
                if (next < 0) break
                picked = next
            }

            cachedRankEntries = entries
            cachedRanks = ranks
            return ranks
        }
    }

    private fun feature(entry: WorldPlaceEntry, visits: Set<String>, baseRank: Int): Feature {
        val place = entry.place
        val isVisited = place.id in visits
        // Slightly prioritize visited landmarks while preserving balanced global spread.
        val rank = if (isVisited) baseRank - 12 else baseRank
        return Feature.fromGeometry(Point.fromLngLat(place.longitude, place.latitude), null, place.id).apply {
            addStringProperty("id", place.id)
            addStringProperty("name", entry.name)
            addBooleanProperty("visited", isVisited)
            addNumberProperty("rank", rank)
        }
    }

    fun updateData(style: Style, entries: List<WorldPlaceEntry>, selectedId: String, visits: Set<String>) {
        val ranks = resolveSpatialRanks(entries)
        val places = ArrayList<Feature>(entries.size)
        var selected: Feature? = null
        for (entry in entries) {
            val point = feature(entry, visits, ranks[entry.place.id] ?: entries.size)
            if (entry.place.id == selectedId) selected = point else places.add(point)
        }
        style.setStyleGeoJSONSourceData(PLACES, "", GeoJSONSourceData(places))
        style.setStyleGeoJSONSourceData(SELECTION, "", GeoJSONSourceData(listOfNotNull(selected)))
    }

    /** Keep the selected feature isolated on its own elevated layer. */
    fun updateChanges(
        style: Style, byId: Map<String, WorldPlaceEntry>,
        before: String, after: String, previousVisits: Set<String>, visits: Set<String>,
    ): Boolean {
        val ranks = cachedRanks
        val fallbackRank = byId.size
        if (before != after) {
            if (after in byId && style.removeGeoJSONSourceFeatures(PLACES, "", listOf(after)).isError) return false
            byId[before]?.let {
                val f = feature(it, visits, ranks[before] ?: fallbackRank)
                if (style.addGeoJSONSourceFeatures(PLACES, "", listOf(f)).isError) return false
            }
        }
        if (previousVisits != visits) {
            val changed = (previousVisits - visits) + (visits - previousVisits)
            val points = changed.filter { it != after && it != before }
                .mapNotNull { id -> byId[id]?.let { feature(it, visits, ranks[id] ?: fallbackRank) } }
            if (points.isNotEmpty() && style.updateGeoJSONSourceFeatures(PLACES, "", points).isError) return false
        }
        if (before != after || (after in previousVisits) != (after in visits)) {
            val selected = byId[after]?.let { feature(it, visits, ranks[after] ?: fallbackRank) }
            return !style.setStyleGeoJSONSourceData(SELECTION, "", GeoJSONSourceData(listOfNotNull(selected))).isError
        }
        return true
    }
}
