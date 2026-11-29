package cn.musicpilgrimage.app.data
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader

fun JSONArray.objects():List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun JSONArray.strings():List<String> = (0 until length()).map { getString(it) }
fun JSONObject.stringOrNull(key:String):String? = if(isNull(key)||!has(key)) null else optString(key).takeIf { it.isNotBlank() }
fun artistFromJson(o:JSONObject)=Artist(o.getString("id"),o.getString("name"),o.optJSONArray("aliases")?.strings() ?: emptyList(),o.optString("color","#C82444"))
fun releaseArtworkFromJson(o:JSONObject)=ReleaseArtwork(o.getString("id"),o.getString("releaseTitle"),o.nullableInt("releaseYear"),o.optString("releaseType","album"),
 o.stringOrNull("imageUrl"),o.stringOrNull("thumbnailUrl"),o.optString("imageStatus","missing"),o.nullableInt("imageWidth"),o.nullableInt("imageHeight"),o.optString("sourceUrl"),o.optString("imageCredit"),o.stringOrNull("browsingKey")?:o.optJSONObject("imageProvenance")?.stringOrNull("browsingKey"))
fun sceneFromJson(o:JSONObject)=Scene(o.getString("id"),o.getString("artistId"),o.optJSONObject("imageProvenance")?.optString("performerCredit").orEmpty().ifBlank{o.getString("artistName")},o.getString("work"),o.optString("kind","mv"),o.nullableInt("timestampSeconds"),o.optString("sourceUrl"),o.stringOrNull("imageUrl"),o.stringOrNull("imageCredit"),o.optString("imageStatus","missing"),o.optString("note"),
 o.optString("referenceKind",if(o.optString("kind")=="album")"album_photo" else "mv_frame"),o.nullableInt("releaseYear"),o.stringOrNull("releaseType"),o.optString("associationPrecision","unverified"),o.optString("arrivalAnchorNote"),o.optString("associationExcerpt"),o.optString("canonicalWorkUrl"),o.optString("verificationStatus","pending"),o.optBoolean("overlayEligible",false),o.nullableInt("imageWidth"),o.nullableInt("imageHeight"),o.stringOrNull("thumbnailUrl"),o.optJSONArray("aliases")?.strings() ?: emptyList(),o.optJSONObject("displayArtwork")?.let(::releaseArtworkFromJson),o.optJSONObject("imageProvenance")?.optString("versionTitle").orEmpty().ifBlank{o.optString("sourceVersionTitle")},o.optString("associationSourceUrl").ifBlank{o.optJSONObject("imageProvenance")?.optString("associationSourceUrl").orEmpty()},o.optJSONObject("imageProvenance")?.optString("editorialIntro").orEmpty())
private fun JSONObject.nullableInt(key:String):Int?=if(!has(key)||isNull(key))null else getInt(key)
fun placeFromJson(o:JSONObject)=Place(o.getString("id"),o.getString("name"),o.getString("city"),canonicalRegionName(o.getString("country")),o.getDouble("latitude"),o.getDouble("longitude"),o.optInt("radiusMeters",200),o.optString("precision","landmark"),o.optString("description"),o.optString("coordinateSource"),o.optBoolean("verified",true),o.optJSONArray("scenes")?.objects()?.map(::sceneFromJson) ?: emptyList(),o.optString("address"))
fun catalogFromJson(o:JSONObject)=Catalog(o.getJSONArray("places").objects().map(::placeFromJson),o.getJSONArray("artists").objects().map(::artistFromJson)).publicOnly()

/**
 * Streaming parser for catalog.json and cloud catalog payloads.
 * Avoids materializing a multi-megabyte UTF-16 String + org.json DOM tree on startup.
 */
fun catalogFromStream(input: InputStream, wrappedInData: Boolean = false): Catalog {
    JsonReader(InputStreamReader(BufferedInputStream(input, 32 * 1024), Charsets.UTF_8)).use { reader ->
        if (!wrappedInData) return readCatalogObject(reader).publicOnly()
        var parsed: Catalog? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "data" -> parsed = readCatalogObject(reader)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return requireNotNull(parsed) { "Catalog response missing data" }.publicOnly()
    }
}

private fun JsonReader.nextNullableString(): String? =
    if (peek() == JsonToken.NULL) { nextNull(); null } else nextString()

private fun JsonReader.nextNonBlankOrNull(): String? = nextNullableString()?.takeIf { it.isNotBlank() }

private fun JsonReader.nextOptString(default: String = ""): String =
    if (peek() == JsonToken.NULL) { nextNull(); default } else nextString()

private fun JsonReader.nextNullableInt(): Int? =
    if (peek() == JsonToken.NULL) { nextNull(); null } else nextInt()

private fun JsonReader.nextOptInt(default: Int): Int =
    if (peek() == JsonToken.NULL) { nextNull(); default } else nextInt()

private fun JsonReader.nextOptBoolean(default: Boolean): Boolean =
    if (peek() == JsonToken.NULL) { nextNull(); default } else nextBoolean()

private fun JsonReader.nextStringList(): List<String> {
    if (peek() == JsonToken.NULL) { nextNull(); return emptyList() }
    val out = ArrayList<String>()
    beginArray()
    while (hasNext()) out.add(nextString())
    endArray()
    return out
}

private fun readCatalogObject(r: JsonReader): Catalog {
    var places: List<Place> = emptyList()
    var artists: List<Artist> = emptyList()
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "places" -> {
                val list = ArrayList<Place>(256)
                r.beginArray()
                while (r.hasNext()) list.add(readPlace(r))
                r.endArray()
                places = list
            }
            "artists" -> {
                val list = ArrayList<Artist>(96)
                r.beginArray()
                while (r.hasNext()) list.add(readArtist(r))
                r.endArray()
                artists = list
            }
            else -> r.skipValue()
        }
    }
    r.endObject()
    return Catalog(places, artists)
}

private fun readArtist(r: JsonReader): Artist {
    var id = ""; var name = ""; var aliases: List<String> = emptyList(); var color = "#C82444"
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "id" -> id = r.nextString()
            "name" -> name = r.nextString()
            "aliases" -> aliases = r.nextStringList()
            "color" -> color = r.nextOptString("#C82444")
            else -> r.skipValue()
        }
    }
    r.endObject()
    return Artist(id, name, aliases, color)
}

private fun readReleaseArtwork(r: JsonReader): ReleaseArtwork {
    var id = ""; var releaseTitle = ""; var releaseYear: Int? = null; var releaseType = "album"
    var imageUrl: String? = null; var thumbnailUrl: String? = null; var imageStatus = "missing"
    var imageWidth: Int? = null; var imageHeight: Int? = null; var sourceUrl = ""; var imageCredit = ""
    var browsingKey: String? = null; var provenanceBrowsingKey: String? = null
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "id" -> id = r.nextString()
            "releaseTitle" -> releaseTitle = r.nextString()
            "releaseYear" -> releaseYear = r.nextNullableInt()
            "releaseType" -> releaseType = r.nextOptString("album")
            "imageUrl" -> imageUrl = r.nextNonBlankOrNull()
            "thumbnailUrl" -> thumbnailUrl = r.nextNonBlankOrNull()
            "imageStatus" -> imageStatus = r.nextOptString("missing")
            "imageWidth" -> imageWidth = r.nextNullableInt()
            "imageHeight" -> imageHeight = r.nextNullableInt()
            "sourceUrl" -> sourceUrl = r.nextOptString()
            "imageCredit" -> imageCredit = r.nextOptString()
            "browsingKey" -> browsingKey = r.nextNonBlankOrNull()
            "imageProvenance" -> {
                if (r.peek() == JsonToken.NULL) r.nextNull()
                else {
                    r.beginObject()
                    while (r.hasNext()) {
                        if (r.nextName() == "browsingKey") provenanceBrowsingKey = r.nextNonBlankOrNull()
                        else r.skipValue()
                    }
                    r.endObject()
                }
            }
            else -> r.skipValue()
        }
    }
    r.endObject()
    return ReleaseArtwork(id, releaseTitle, releaseYear, releaseType, imageUrl, thumbnailUrl, imageStatus, imageWidth, imageHeight, sourceUrl, imageCredit, browsingKey ?: provenanceBrowsingKey)
}

private fun readScene(r: JsonReader): Scene {
    var id = ""; var artistId = ""; var artistName = ""; var work = ""; var kind = "mv"
    var timestampSeconds: Int? = null; var sourceUrl = ""; var imageUrl: String? = null
    var imageCredit: String? = null; var imageStatus = "missing"; var note = ""
    var referenceKind: String? = null; var releaseYear: Int? = null; var releaseType: String? = null
    var associationPrecision = "unverified"; var arrivalAnchorNote = ""; var associationExcerpt = ""
    var canonicalWorkUrl = ""; var verificationStatus = "pending"; var overlayEligible = false
    var imageWidth: Int? = null; var imageHeight: Int? = null; var thumbnailUrl: String? = null
    var aliases: List<String> = emptyList(); var displayArtwork: ReleaseArtwork? = null
    var sourceVersionTitle = ""; var associationSourceUrl = ""
    var provPerformerCredit = ""; var provVersionTitle = ""; var provAssociationSourceUrl = ""; var provEditorialIntro = ""
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "id" -> id = r.nextString()
            "artistId" -> artistId = r.nextString()
            "artistName" -> artistName = r.nextString()
            "work" -> work = r.nextString()
            "kind" -> kind = r.nextOptString("mv")
            "timestampSeconds" -> timestampSeconds = r.nextNullableInt()
            "sourceUrl" -> sourceUrl = r.nextOptString()
            "imageUrl" -> imageUrl = r.nextNonBlankOrNull()
            "imageCredit" -> imageCredit = r.nextNonBlankOrNull()
            "imageStatus" -> imageStatus = r.nextOptString("missing")
            "note" -> note = r.nextOptString()
            "referenceKind" -> referenceKind = r.nextNullableString()
            "releaseYear" -> releaseYear = r.nextNullableInt()
            "releaseType" -> releaseType = r.nextNonBlankOrNull()
            "associationPrecision" -> associationPrecision = r.nextOptString("unverified")
            "arrivalAnchorNote" -> arrivalAnchorNote = r.nextOptString()
            "associationExcerpt" -> associationExcerpt = r.nextOptString()
            "canonicalWorkUrl" -> canonicalWorkUrl = r.nextOptString()
            "verificationStatus" -> verificationStatus = r.nextOptString("pending")
            "overlayEligible" -> overlayEligible = r.nextOptBoolean(false)
            "imageWidth" -> imageWidth = r.nextNullableInt()
            "imageHeight" -> imageHeight = r.nextNullableInt()
            "thumbnailUrl" -> thumbnailUrl = r.nextNonBlankOrNull()
            "aliases" -> aliases = r.nextStringList()
            "displayArtwork" -> displayArtwork = if (r.peek() == JsonToken.NULL) { r.nextNull(); null } else readReleaseArtwork(r)
            "sourceVersionTitle" -> sourceVersionTitle = r.nextOptString()
            "associationSourceUrl" -> associationSourceUrl = r.nextOptString()
            "imageProvenance" -> {
                if (r.peek() == JsonToken.NULL) r.nextNull()
                else {
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "performerCredit" -> provPerformerCredit = r.nextOptString()
                            "versionTitle" -> provVersionTitle = r.nextOptString()
                            "associationSourceUrl" -> provAssociationSourceUrl = r.nextOptString()
                            "editorialIntro" -> provEditorialIntro = r.nextOptString()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                }
            }
            else -> r.skipValue()
        }
    }
    r.endObject()
    val resolvedRefKind = referenceKind ?: if (kind == "album") "album_photo" else "mv_frame"
    return Scene(
        id, artistId, provPerformerCredit.ifBlank { artistName }, work, kind, timestampSeconds,
        sourceUrl, imageUrl, imageCredit, imageStatus, note, resolvedRefKind, releaseYear, releaseType,
        associationPrecision, arrivalAnchorNote, associationExcerpt, canonicalWorkUrl, verificationStatus,
        overlayEligible, imageWidth, imageHeight, thumbnailUrl, aliases, displayArtwork,
        provVersionTitle.ifBlank { sourceVersionTitle },
        associationSourceUrl.ifBlank { provAssociationSourceUrl },
        provEditorialIntro,
    )
}

private fun readPlace(r: JsonReader): Place {
    var id = ""; var name = ""; var city = ""; var country = ""
    var latitude = 0.0; var longitude = 0.0; var radiusMeters = 200
    var precision = "landmark"; var description = ""; var coordinateSource = ""
    var verified = true; var scenes: List<Scene> = emptyList(); var address = ""
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "id" -> id = r.nextString()
            "name" -> name = r.nextString()
            "city" -> city = r.nextString()
            "country" -> country = canonicalRegionName(r.nextString())
            "latitude" -> latitude = r.nextDouble()
            "longitude" -> longitude = r.nextDouble()
            "radiusMeters" -> radiusMeters = r.nextOptInt(200)
            "precision" -> precision = r.nextOptString("landmark")
            "description" -> description = r.nextOptString()
            "coordinateSource" -> coordinateSource = r.nextOptString()
            "verified" -> verified = r.nextOptBoolean(true)
            "scenes" -> {
                if (r.peek() == JsonToken.NULL) r.nextNull()
                else {
                    val list = ArrayList<Scene>(4)
                    r.beginArray()
                    while (r.hasNext()) list.add(readScene(r))
                    r.endArray()
                    scenes = list
                }
            }
            "address" -> address = r.nextOptString()
            else -> r.skipValue()
        }
    }
    r.endObject()
    return Place(id, name, city, country, latitude, longitude, radiusMeters, precision, description, coordinateSource, verified, scenes, address)
}

