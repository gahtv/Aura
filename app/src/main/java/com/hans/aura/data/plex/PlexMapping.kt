package com.hans.aura.data.plex

import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.MediaSource
import com.hans.aura.data.MediaStream
import com.hans.aura.data.NameId
import com.hans.aura.data.UserData
import java.time.Instant

internal fun PlexDirectory.toMusicLibraryRef(): LibraryRef? {
    if (!type.equals("artist", ignoreCase = true) || key.isBlank()) return null
    return LibraryRef(
        id = key,
        name = title.ifBlank { "Music" },
        collectionType = "music"
    )
}

internal fun PlexDirectory.toGenreItem(): JellyfinItem = JellyfinItem(
    id = key.ifBlank { title },
    name = title,
    type = "MusicGenre",
    sortName = title
)

internal fun PlexMetadata.toJellyfinItem(): JellyfinItem? {
    val mappedType = when (type.lowercase()) {
        "track" -> "Audio"
        "album" -> "MusicAlbum"
        "artist" -> "MusicArtist"
        "playlist" -> "Playlist"
        else -> return null
    }
    if (ratingKey.isBlank()) return null

    val primaryThumb = when (mappedType) {
        "Playlist" -> composite?.takeIf { it.isNotBlank() } ?: thumb?.takeIf { it.isNotBlank() }
        else -> thumb?.takeIf { it.isNotBlank() }
            ?: parentThumb?.takeIf { it.isNotBlank() }
            ?: grandparentThumb?.takeIf { it.isNotBlank() }
    }
    val albumThumb = when (mappedType) {
        "Audio" -> parentThumb?.takeIf { it.isNotBlank() } ?: thumb?.takeIf { it.isNotBlank() }
        "MusicAlbum" -> thumb?.takeIf { it.isNotBlank() }
        else -> null
    }

    val trackArtist = originalTitle?.takeIf { it.isNotBlank() } ?: grandparentTitle?.takeIf { it.isNotBlank() }
    val artistName = when (mappedType) {
        "Audio" -> grandparentTitle?.takeIf { it.isNotBlank() }
        "MusicAlbum" -> parentTitle?.takeIf { it.isNotBlank() }
        else -> null
    }
    val artistId = when (mappedType) {
        "Audio" -> grandparentRatingKey?.takeIf { it.isNotBlank() }
        "MusicAlbum" -> parentRatingKey?.takeIf { it.isNotBlank() }
        else -> null
    }
    val artistRefs = if (artistId != null && artistName != null) {
        listOf(NameId(id = artistId, name = artistName))
    } else {
        null
    }

    val mappedMediaSources = media.mapNotNull { plexMedia ->
        val part = plexMedia.part.firstOrNull()
        val container = part?.container?.takeIf { it.isNotBlank() }
            ?: plexMedia.container?.takeIf { it.isNotBlank() }
        val streams = part?.stream
            ?.filter { it.streamType == null || it.streamType == STREAM_TYPE_AUDIO }
            ?.map { s ->
                val profile = s.profile?.takeIf { it.isNotBlank() }
                    ?: s.extendedDisplayTitle?.takeIf { it.contains("Atmos", ignoreCase = true) || it.contains("JOC", ignoreCase = true) }
                    ?: s.displayTitle?.takeIf { it.contains("Atmos", ignoreCase = true) || it.contains("JOC", ignoreCase = true) }
                MediaStream(
                    codec = s.codec.orEmpty(),
                    profile = profile,
                    channels = s.channels ?: plexMedia.audioChannels,
                    bitRate = s.bitrate ?: plexMedia.bitrate
                )
            }
            ?.takeIf { it.isNotEmpty() }
            ?: plexMedia.audioCodec?.takeIf { it.isNotBlank() }?.let { codec ->
                listOf(
                    MediaStream(
                        codec = codec,
                        channels = plexMedia.audioChannels,
                        bitRate = plexMedia.bitrate
                    )
                )
            }
        MediaSource(
            id = (part?.id ?: plexMedia.id)?.toString(),
            container = container,
            path = part?.key?.takeIf { it.isNotBlank() },
            mediaStreams = streams
        )
    }.takeIf { it.isNotEmpty() }

    val audioStream = media.firstOrNull()?.part?.firstOrNull()?.stream
        ?.firstOrNull { it.streamType == STREAM_TYPE_AUDIO }

    val itemGenres = genre.mapNotNull { it.tag.takeIf { tag -> tag.isNotBlank() } }
        .takeIf { it.isNotEmpty() }

    return JellyfinItem(
        id = ratingKey,
        name = title,
        type = mappedType,
        album = if (mappedType == "Audio") parentTitle else if (mappedType == "MusicAlbum") title else null,
        albumId = if (mappedType == "Audio") parentRatingKey else null,
        albumArtist = artistName,
        artists = when (mappedType) {
            "Audio" -> listOfNotNull(trackArtist)
            "MusicAlbum" -> listOfNotNull(artistName)
            else -> null
        },
        albumArtists = artistRefs,
        artistItems = artistRefs,
        year = year,
        trackNumber = index,
        discNumber = parentIndex,
        runTimeTicks = duration?.let { it * TICKS_PER_MS },
        container = mappedMediaSources?.firstOrNull()?.container,
        imageTags = primaryThumb?.let { mapOf("Primary" to it) },
        childCount = leafCount,
        userData = UserData(
            playCount = viewCount,
            lastPlayedDate = lastViewedAt?.let { Instant.ofEpochSecond(it).toString() },
            isFavorite = (userRating ?: 0f) >= FAVORITE_RATING_THRESHOLD
        ),
        mediaSources = mappedMediaSources,
        overview = summary?.takeIf { it.isNotBlank() },
        sortName = titleSort?.takeIf { it.isNotBlank() } ?: title,
        dateCreated = addedAt?.let { Instant.ofEpochSecond(it).toString() },
        genres = itemGenres,
        playlistItemId = playlistItemID?.content?.takeIf { it.isNotBlank() },
        albumPrimaryImageTag = albumThumb,
        normalizationGain = audioStream?.gain?.toFloatOrNull(),
        albumNormalizationGain = audioStream?.albumGain?.toFloatOrNull()
    )
}

internal fun PlexMetadata.firstPartKey(): String? =
    media.firstOrNull()?.part?.firstOrNull()?.key?.takeIf { it.isNotBlank() }

internal fun PlexMetadata.sidecarLyricsStream(): PlexStream? =
    media.asSequence()
        .flatMap { it.part.asSequence() }
        .flatMap { it.stream.asSequence() }
        .firstOrNull { stream ->
            stream.streamType == STREAM_TYPE_LYRICS ||
                stream.codec.equals("lrc", ignoreCase = true) ||
                stream.codec.equals("txt", ignoreCase = true) ||
                stream.format.equals("lrc", ignoreCase = true) ||
                stream.format.equals("txt", ignoreCase = true)
        }

internal const val STREAM_TYPE_AUDIO = 2
internal const val STREAM_TYPE_LYRICS = 4
private const val TICKS_PER_MS = 10_000L
private const val FAVORITE_RATING_THRESHOLD = 8f
