package com.hans.aura.data.navidrome

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class SubsonicEnvelope(
    @SerialName("subsonic-response") val response: SubsonicResponse = SubsonicResponse()
)

@Serializable
data class SubsonicResponse(
    val status: String = "",
    val version: String = "",
    val type: String? = null,
    val serverVersion: String? = null,
    val openSubsonic: Boolean? = null,
    val error: SubsonicError? = null,
    val albumList2: SubsonicAlbumList2? = null,
    val album: SubsonicAlbum? = null,
    val artists: SubsonicArtists? = null,
    val artist: SubsonicArtist? = null,
    val artistInfo2: SubsonicArtistInfo2? = null,
    val topSongs: SubsonicSongList? = null,
    val song: SubsonicSong? = null,
    val searchResult3: SubsonicSearchResult3? = null,
    val genres: SubsonicGenres? = null,
    val starred2: SubsonicStarred2? = null,
    val playlists: SubsonicPlaylists? = null,
    val playlist: SubsonicPlaylist? = null,
    val similarSongs2: SubsonicSongList? = null,
    val randomSongs: SubsonicSongList? = null,
    val lyricsList: SubsonicLyricsList? = null,
    val lyrics: SubsonicPlainLyrics? = null,
    val musicFolders: SubsonicMusicFolders? = null
) {
    val isOk: Boolean get() = status.equals("ok", ignoreCase = true)
}

@Serializable
data class SubsonicError(
    val code: Int = 0,
    val message: String? = null
)

@Serializable
data class SubsonicAlbumList2(
    val album: List<SubsonicAlbum> = emptyList()
)

@Serializable
data class SubsonicAlbum(
    val id: String = "",
    val name: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val songCount: Int? = null,
    val duration: Int? = null,
    val playCount: Int? = null,
    val created: String? = null,
    val starred: String? = null,
    val year: Int? = null,
    val genre: String? = null,
    val song: List<SubsonicSong> = emptyList()
) {
    val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: title.orEmpty()
}

@Serializable
data class SubsonicArtists(
    val index: List<SubsonicArtistIndex> = emptyList()
)

@Serializable
data class SubsonicArtistIndex(
    val name: String = "",
    val artist: List<SubsonicArtist> = emptyList()
)

@Serializable
data class SubsonicArtist(
    val id: String = "",
    val name: String = "",
    val coverArt: String? = null,
    val albumCount: Int? = null,
    val starred: String? = null,
    val artistImageUrl: String? = null,
    val album: List<SubsonicAlbum> = emptyList()
)

@Serializable
data class SubsonicArtistInfo2(
    val biography: String? = null,
    val musicBrainzId: String? = null,
    val lastFmUrl: String? = null,
    val smallImageUrl: String? = null,
    val mediumImageUrl: String? = null,
    val largeImageUrl: String? = null,
    val similarArtist: List<SubsonicArtist> = emptyList()
)

@Serializable
data class SubsonicSongList(
    val song: List<SubsonicSong> = emptyList()
)

@Serializable
data class SubsonicSong(
    val id: String = "",
    val parent: String? = null,
    val title: String = "",
    val album: String? = null,
    val artist: String? = null,
    val track: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val coverArt: String? = null,
    val size: Long? = null,
    val contentType: String? = null,
    val suffix: String? = null,
    val duration: Int? = null,
    val bitRate: Int? = null,
    val path: String? = null,
    val playCount: Int? = null,
    val discNumber: Int? = null,
    val created: String? = null,
    val albumId: String? = null,
    val artistId: String? = null,
    val type: String? = null,
    val starred: String? = null,
    val played: String? = null,
    val replayGain: SubsonicReplayGain? = null
)

@Serializable
data class SubsonicReplayGain(
    val trackGain: Float? = null,
    val albumGain: Float? = null
)

@Serializable
data class SubsonicSearchResult3(
    val artist: List<SubsonicArtist> = emptyList(),
    val album: List<SubsonicAlbum> = emptyList(),
    val song: List<SubsonicSong> = emptyList()
)

@Serializable
data class SubsonicGenres(
    val genre: List<SubsonicGenre> = emptyList()
)

@Serializable
data class SubsonicGenre(
    val value: String = "",
    val songCount: Int = 0,
    val albumCount: Int = 0
)

@Serializable
data class SubsonicStarred2(
    val artist: List<SubsonicArtist> = emptyList(),
    val album: List<SubsonicAlbum> = emptyList(),
    val song: List<SubsonicSong> = emptyList()
)

@Serializable
data class SubsonicPlaylists(
    val playlist: List<SubsonicPlaylist> = emptyList()
)

@Serializable
data class SubsonicPlaylist(
    val id: String = "",
    val name: String = "",
    val comment: String? = null,
    val owner: String? = null,
    val public: Boolean? = null,
    val songCount: Int? = null,
    val duration: Int? = null,
    val created: String? = null,
    val changed: String? = null,
    val coverArt: String? = null,
    val entry: List<SubsonicSong> = emptyList()
)

@Serializable
data class SubsonicLyricsList(
    val structuredLyrics: List<SubsonicStructuredLyrics> = emptyList()
)

@Serializable
data class SubsonicStructuredLyrics(
    val displayArtist: String? = null,
    val displayTitle: String? = null,
    val lang: String? = null,
    val offset: Long? = null,
    val synced: Boolean = false,
    val line: List<SubsonicLyricLine> = emptyList()
)

@Serializable
data class SubsonicLyricLine(
    val value: String = "",
    val start: Long? = null
)

@Serializable
data class SubsonicPlainLyrics(
    val artist: String? = null,
    val title: String? = null,
    val value: String? = null
)

@Serializable
data class SubsonicMusicFolders(
    val musicFolder: List<SubsonicMusicFolder> = emptyList()
)

@Serializable
data class SubsonicMusicFolder(
    val id: JsonPrimitive = JsonPrimitive(""),
    val name: String = ""
) {
    val idString: String get() = id.content
}
