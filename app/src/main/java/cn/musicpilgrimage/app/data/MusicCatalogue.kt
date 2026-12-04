package cn.musicpilgrimage.app.data

import androidx.compose.runtime.Immutable
import java.text.Normalizer
import java.util.Locale

/** A work is independent from both its release cover and its individual place evidence. */
@Immutable data class MusicPlaceLink(val place: Place, val scenes: List<Scene>)
@Immutable data class MusicWork(
    val id: String, val title: String, val artistId: String, val artist: String,
    val releaseId: String, val artwork: ReleaseArtwork?, val places: List<MusicPlaceLink>,
    val aliases: List<String>
)
@Immutable data class MusicRelease(
    val id: String, val title: String, val artist: String, val artwork: ReleaseArtwork?,
    val works: List<MusicWork>, val places: List<MusicPlaceLink>, val searchAliases: List<String> = emptyList()
) {
    val directWork: MusicWork? get() = works.singleOrNull()?.takeIf { artwork?.releaseType == "single" }
}

private val albumReleaseTypes = setOf("album", "compilation", "ep")

internal data class MusicSearchResults(val songs: List<MusicWork>, val albums: List<MusicRelease>)

@Immutable data class MusicCatalogue(val releases: List<MusicRelease>, val works: List<MusicWork>) {
    private val indexedWorks: List<Pair<MusicWork, List<String>>> by lazy {
        val releaseNames = releases.associate { it.id to it.title }
        works.map { work ->
            val terms = (listOf(work.title, work.artist, releaseNames[work.releaseId].orEmpty()) + work.aliases).map(::musicTerm)
            work to terms
        }
    }

    private val indexedAlbums: List<Pair<MusicRelease, List<String>>> by lazy {
        releases.filter { it.artwork?.releaseType in albumReleaseTypes }.map { release ->
            release to (listOf(release.title, release.artist) + release.searchAliases).map(::musicTerm)
        }
    }

    fun search(query: String): List<MusicWork> = searchWorks(musicQueryWords(query))

    private fun searchWorks(words: List<String>): List<MusicWork> {
        if (words.isEmpty()) return emptyList()
        return indexedWorks.mapNotNull { (work, terms) -> if (matchesMusicQuery(words, terms)) work else null }
    }

    fun searchAlbums(query: String): List<MusicRelease> {
        val title = musicTerm(query)
        return searchAlbums(title, normalizedWords(title))
    }

    private fun searchAlbums(title: String, words: List<String>): List<MusicRelease> {
        if (words.isEmpty()) return emptyList()
        return indexedAlbums.filter { (_, terms) -> matchesMusicQuery(words, terms) }
            .sortedBy { (_, terms) -> terms[0] != title }
            .map { (release, _) -> release }
    }

    internal fun searchAll(query: String): MusicSearchResults {
        val title = musicTerm(query)
        val words = normalizedWords(title)
        return MusicSearchResults(searchWorks(words), searchAlbums(title, words))
    }

    companion object {
        fun from(catalog: Catalog): MusicCatalogue {
            val visible = catalog.publicOnly()
            val artistsById = visible.artists.associateBy { it.id }
            val entries = ArrayList<Pair<Place, Scene>>(visible.places.size * 2)
            for (place in visible.places) {
                for (scene in place.scenes) entries.add(place to scene)
            }
            val workGroups = entries.groupBy { (_, scene) -> "${scene.artistId}|${musicTerm(scene.work)}" }
            val works = workGroups.mapNotNull { (id, group) ->
                val scene = group.first().second
                val art = group.firstNotNullOfOrNull { it.second.displayCover?.takeIf(ReleaseArtwork::approved) }
                // An album cover association alone does not invent a song with the album's name.
                if (art?.releaseType in albumReleaseTypes && group.all { it.second.kind == "album" && it.second.referenceKind == "release_cover" }) return@mapNotNull null
                val releaseId = "${scene.artistId}|${art?.let { it.browsingKey ?: it.id } ?: "work:${musicTerm(scene.work)}"}"
                MusicWork(id, scene.work, scene.artistId, scene.artistName, releaseId, art,
                    group.groupBy { it.first.id }.values.map { rows -> MusicPlaceLink(rows.first().first, rows.map { it.second }.distinctBy(Scene::id)) },
                    (group.flatMap { it.second.aliases } + artistsById[scene.artistId]?.aliases.orEmpty()).distinct())
            }
            val worksByReleaseId = works.groupBy { it.releaseId }
            val releaseGroups = entries.groupBy { (_, scene) -> "${scene.artistId}|${scene.displayCover?.takeIf(ReleaseArtwork::approved)?.let { it.browsingKey ?: it.id } ?: "work:${musicTerm(scene.work)}"}" }
            val releases = releaseGroups.map { (id, group) ->
                val scene = group.first().second
                val art = group.firstNotNullOfOrNull { it.second.displayCover?.takeIf(ReleaseArtwork::approved) }
                MusicRelease(id, art?.releaseTitle ?: scene.work, scene.artistName, art,
                    worksByReleaseId[id].orEmpty(),
                    group.groupBy { it.first.id }.values.map { rows -> MusicPlaceLink(rows.first().first, rows.map { it.second }.distinctBy(Scene::id)) },
                    artistsById[scene.artistId]?.aliases.orEmpty())
            }
            return MusicCatalogue(releases, works)
        }
    }
}

internal fun musicTerm(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace("《", "").replace("》", "").trim()

private val queryWhitespace = Regex("\\s+")

private fun normalizedWords(term: String) = term.split(queryWhitespace).filter(String::isNotBlank)

internal fun musicQueryWords(query: String): List<String> = normalizedWords(musicTerm(query))

internal fun matchesMusicQuery(words: List<String>, normalizedTerms: List<String>): Boolean =
    words.all { word -> normalizedTerms.any { word in it } }
