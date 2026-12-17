package com.hans.aura.data.navidrome

import retrofit2.http.GET
import retrofit2.http.Query

/**
 * OpenSubsonic / Subsonic REST API (`rest/<endpoint>.view`).
 *
 * Authentication and protocol parameters (`u`, `t`, `s`, `v`, `c`, `f`) are
 * appended automatically by [NavidromeClient]'s OkHttp interceptor unless
 * explicitly provided on the request (e.g. during pre-session [ping]).
 */
interface NavidromeApi {

    @GET("rest/ping.view")
    suspend fun ping(
        @Query("u") username: String? = null,
        @Query("t") token: String? = null,
        @Query("s") salt: String? = null
    ): SubsonicEnvelope

    @GET("rest/getAlbumList2.view")
    suspend fun getAlbumList2(
        @Query("type") type: String,
        @Query("size") size: Int = 60,
        @Query("offset") offset: Int = 0,
        @Query("fromYear") fromYear: Int? = null,
        @Query("toYear") toYear: Int? = null,
        @Query("genre") genre: String? = null,
        @Query("musicFolderId") musicFolderId: String? = null
    ): SubsonicEnvelope

    @GET("rest/getAlbum.view")
    suspend fun getAlbum(
        @Query("id") id: String
    ): SubsonicEnvelope

    @GET("rest/getArtists.view")
    suspend fun getArtists(
        @Query("musicFolderId") musicFolderId: String? = null
    ): SubsonicEnvelope

    @GET("rest/getArtist.view")
    suspend fun getArtist(
        @Query("id") id: String
    ): SubsonicEnvelope

    @GET("rest/getArtistInfo2.view")
    suspend fun getArtistInfo2(
        @Query("id") id: String,
        @Query("count") count: Int = 20
    ): SubsonicEnvelope

    @GET("rest/getTopSongs.view")
    suspend fun getTopSongs(
        @Query("artist") artist: String,
        @Query("count") count: Int = 10
    ): SubsonicEnvelope

    @GET("rest/getSong.view")
    suspend fun getSong(
        @Query("id") id: String
    ): SubsonicEnvelope

    @GET("rest/search3.view")
    suspend fun search3(
        @Query("query") query: String,
        @Query("artistCount") artistCount: Int = 20,
        @Query("artistOffset") artistOffset: Int = 0,
        @Query("albumCount") albumCount: Int = 20,
        @Query("albumOffset") albumOffset: Int = 0,
        @Query("songCount") songCount: Int = 20,
        @Query("songOffset") songOffset: Int = 0,
        @Query("musicFolderId") musicFolderId: String? = null
    ): SubsonicEnvelope

    @GET("rest/getGenres.view")
    suspend fun getGenres(): SubsonicEnvelope

    @GET("rest/getStarred2.view")
    suspend fun getStarred2(
        @Query("musicFolderId") musicFolderId: String? = null
    ): SubsonicEnvelope

    @GET("rest/star.view")
    suspend fun star(
        @Query("id") id: String? = null,
        @Query("albumId") albumId: String? = null,
        @Query("artistId") artistId: String? = null
    ): SubsonicEnvelope

    @GET("rest/unstar.view")
    suspend fun unstar(
        @Query("id") id: String? = null,
        @Query("albumId") albumId: String? = null,
        @Query("artistId") artistId: String? = null
    ): SubsonicEnvelope

    @GET("rest/getPlaylists.view")
    suspend fun getPlaylists(): SubsonicEnvelope

    @GET("rest/getPlaylist.view")
    suspend fun getPlaylist(
        @Query("id") id: String
    ): SubsonicEnvelope

    @GET("rest/createPlaylist.view")
    suspend fun createPlaylist(
        @Query("playlistId") playlistId: String? = null,
        @Query("name") name: String? = null,
        @Query("songId") songIds: List<String> = emptyList()
    ): SubsonicEnvelope

    @GET("rest/updatePlaylist.view")
    suspend fun updatePlaylist(
        @Query("playlistId") playlistId: String,
        @Query("name") name: String? = null,
        @Query("songIdToAdd") songIdsToAdd: List<String>? = null,
        @Query("songIndexToRemove") songIndicesToRemove: List<Int>? = null
    ): SubsonicEnvelope

    @GET("rest/getSimilarSongs2.view")
    suspend fun getSimilarSongs2(
        @Query("id") id: String,
        @Query("count") count: Int = 25
    ): SubsonicEnvelope

    @GET("rest/getRandomSongs.view")
    suspend fun getRandomSongs(
        @Query("size") size: Int = 25,
        @Query("genre") genre: String? = null,
        @Query("musicFolderId") musicFolderId: String? = null
    ): SubsonicEnvelope

    @GET("rest/getLyricsBySongId.view")
    suspend fun getLyricsBySongId(
        @Query("id") id: String
    ): SubsonicEnvelope

    @GET("rest/getLyrics.view")
    suspend fun getLyrics(
        @Query("artist") artist: String? = null,
        @Query("title") title: String? = null
    ): SubsonicEnvelope

    @GET("rest/scrobble.view")
    suspend fun scrobble(
        @Query("id") id: String,
        @Query("submission") submission: Boolean = true
    ): SubsonicEnvelope

    @GET("rest/getMusicFolders.view")
    suspend fun getMusicFolders(): SubsonicEnvelope
}
