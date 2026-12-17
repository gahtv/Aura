package com.hans.aura.data.navidrome

import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.MediaSource
import com.hans.aura.data.NameId
import com.hans.aura.data.UserData

private const val TICKS_PER_SECOND = 10_000_000L

internal fun SubsonicSong.toJellyfinItem(playlistItemId: String? = null): JellyfinItem {
    val artistName = artist?.takeIf { it.isNotBlank() }
    val artistRef = artistName?.let { NameId(id = artistId.orEmpty(), name = it) }
    val cover = coverArt?.takeIf { it.isNotBlank() }
    val ext = suffix?.takeIf { it.isNotBlank() }
    return JellyfinItem(
        id = id,
        name = title,
        type = "Audio",
        album = album,
        albumId = albumId,
        albumArtist = artistName,
        artists = artistName?.let(::listOf),
        albumArtists = artistRef?.let(::listOf),
        artistItems = artistRef?.let(::listOf),
        year = year,
        trackNumber = track,
        discNumber = discNumber,
        runTimeTicks = duration?.toLong()?.times(TICKS_PER_SECOND),
        container = ext,
        imageTags = cover?.let { mapOf("Primary" to it) },
        albumPrimaryImageTag = cover,
        userData = UserData(
            playCount = playCount,
            lastPlayedDate = played,
            isFavorite = !starred.isNullOrBlank()
        ),
        mediaSources = listOf(MediaSource(id = id, container = ext, path = path)),
        sortName = title,
        dateCreated = created,
        genres = genre?.takeIf { it.isNotBlank() }?.let(::listOf),
        playlistItemId = playlistItemId,
        normalizationGain = replayGain?.trackGain,
        albumNormalizationGain = replayGain?.albumGain
    )
}

internal fun SubsonicAlbum.toJellyfinItem(): JellyfinItem {
    val titleText = displayName
    val artistName = artist?.takeIf { it.isNotBlank() }
    val artistRef = artistName?.let { NameId(id = artistId.orEmpty(), name = it) }
    val cover = coverArt?.takeIf { it.isNotBlank() }
    return JellyfinItem(
        id = id,
        name = titleText,
        type = "MusicAlbum",
        albumArtist = artistName,
        artists = artistName?.let(::listOf),
        albumArtists = artistRef?.let(::listOf),
        artistItems = artistRef?.let(::listOf),
        year = year,
        childCount = songCount,
        runTimeTicks = duration?.toLong()?.times(TICKS_PER_SECOND),
        imageTags = cover?.let { mapOf("Primary" to it) },
        userData = UserData(
            playCount = playCount,
            isFavorite = !starred.isNullOrBlank()
        ),
        sortName = titleText,
        dateCreated = created,
        genres = genre?.takeIf { it.isNotBlank() }?.let(::listOf)
    )
}

internal fun SubsonicArtist.toJellyfinItem(): JellyfinItem {
    val cover = coverArt?.takeIf { it.isNotBlank() }
    return JellyfinItem(
        id = id,
        name = name,
        type = "MusicArtist",
        childCount = albumCount,
        imageTags = cover?.let { mapOf("Primary" to it) },
        userData = UserData(
            isFavorite = !starred.isNullOrBlank()
        ),
        sortName = name
    )
}

internal fun SubsonicPlaylist.toJellyfinItem(): JellyfinItem {
    val cover = coverArt?.takeIf { it.isNotBlank() }
    return JellyfinItem(
        id = id,
        name = name,
        type = "Playlist",
        overview = comment?.takeIf { it.isNotBlank() },
        childCount = songCount,
        runTimeTicks = duration?.toLong()?.times(TICKS_PER_SECOND),
        imageTags = cover?.let { mapOf("Primary" to it) },
        sortName = name,
        dateCreated = created
    )
}

internal fun SubsonicGenre.toJellyfinItem(): JellyfinItem = JellyfinItem(
    id = value,
    name = value,
    type = "MusicGenre",
    childCount = songCount,
    sortName = value
)
