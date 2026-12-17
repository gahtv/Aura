package com.hans.aura.data

import java.text.Normalizer
import java.time.Instant
import kotlinx.serialization.encodeToString

/** Marks a list read from the index: caching it for a day would only let it grow old. */
internal class IndexAnswer(items: List<JellyfinItem>) : ArrayList<JellyfinItem>(items)

internal object LibraryIndexText {
    private val MARKS = Regex("\\p{Mn}+")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val DIGITS = Regex("\\d+")
    private val REMOVED = Regex("[,&\\-{}']")
    private val SPACED = Regex("[.+%]")

    /** Letters Unicode does not decompose but the server's diacritics table maps. */
    private val PLAIN_LETTERS = mapOf(
        'ø' to "o", 'ł' to "l", 'đ' to "d", 'ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ı' to "i"
    )

    private fun plain(value: String): String {
        val stripped = MARKS.replace(
            Normalizer.normalize(value.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFD),
            ""
        )
        return buildString { stripped.forEach { c -> PLAIN_LETTERS[c]?.let(::append) ?: append(c) } }
            .let { Normalizer.normalize(it, Normalizer.Form.NFC) }
    }

    /** The server's GetCleanValue: no accents, no case, punctuation as spaces. */
    fun cleanValue(value: String): String = NOT_WORD.replace(plain(value), " ").trim()

    /** The server's GetSortName with its default settings; only for terms and new playlists. */
    fun sortShape(value: String): String {
        var sortable = plain(value).trim()
        for (word in listOf("the", "a", "an")) {
            sortable = sortable.removePrefix("$word ").replace(" $word ", " ").removeSuffix(" $word")
        }
        sortable = SPACED.replace(REMOVED.replace(sortable, ""), " ")
        return DIGITS.replace(sortable) { it.value.padStart(10, '0') }.trim()
    }
}

/** Streams are kept only as far as the ATMOS badge and container label need them. */
private fun JellyfinItem.payload(): JellyfinItem = copy(
    userData = null, sortName = null, dateCreated = null, genres = null, overview = null, playlistItemId = null,
    backdropImageTags = null,
    mediaSources = mediaSources?.map { source ->
        MediaSource(
            container = source.container,
            mediaStreams = source.mediaStreams?.filter { it.codec.equals("eac3", ignoreCase = true) }
        )
    }
)

internal fun JellyfinItem.toRecord(scopeId: Long, kind: String): IndexRecord = IndexRecord(
    item = IndexItem(
        scopeId = scopeId,
        kind = kind,
        id = id,
        name = name,
        sortName = sortName ?: LibraryIndex.sortShape(name),
        cleanName = LibraryIndex.cleanValue(name),
        album = album,
        albumId = albumId,
        albumArtist = albumArtists.orEmpty().map { LibraryIndex.cleanValue(it.name) }
            .ifEmpty { listOfNotNull(albumArtist?.let(LibraryIndex::cleanValue)) }.minOrNull(),
        year = year,
        dateCreatedMs = parseServerDateMs(dateCreated),
        runTimeTicks = runTimeTicks,
        favorite = userData?.isFavorite == true,
        playCount = userData?.playCount ?: 0,
        lastPlayedMs = parseServerDateMs(userData?.lastPlayedDate),
        positionTicks = userData?.playbackPositionTicks,
        atmos = hasAtmosStream()
    ),
    json = jellyfinJson.encodeToString(payload()),
    genres = genres.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        .map { IndexGenre(0, it, LibraryIndex.cleanValue(it)) },
    artists = artistItems.orEmpty().map { it.toIndexArtist(albumArtist = false) } +
        albumArtists.orEmpty().map { it.toIndexArtist(albumArtist = true) }
)

private fun NameId.toIndexArtist(albumArtist: Boolean) =
    IndexArtist(0, id, name, LibraryIndex.cleanValue(name), albumArtist)

internal fun IndexedItem.toWire(): JellyfinItem = jellyfinJson.decodeFromString<JellyfinItem>(json).copy(
    userData = UserData(
        playbackPositionTicks = item.positionTicks,
        playCount = item.playCount,
        lastPlayedDate = item.lastPlayedMs?.let { Instant.ofEpochMilli(it).toString() },
        isFavorite = item.favorite
    )
)
