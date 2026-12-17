package com.hans.aura.data.plex

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Url

const val PLEX_LIBRARY_IDENTIFIER = "com.plexapp.plugins.library"
const val PLEX_TYPE_ARTIST = 8
const val PLEX_TYPE_ALBUM = 9
const val PLEX_TYPE_TRACK = 10

interface PlexApi {

    @GET("/")
    suspend fun serverInfo(): PlexEnvelope

    @GET("library/sections")
    suspend fun sections(): PlexEnvelope

    @GET("library/sections/{sectionId}/all")
    suspend fun sectionAll(
        @Path("sectionId") sectionId: String,
        @Query("type") type: Int,
        @Query("sort") sort: String? = null,
        @Query("genre") genre: String? = null,
        @Query("artist.id") artistId: String? = null,
        @Query("album.id") albumId: String? = null,
        @Query(value = "userRating>>", encoded = true) userRatingMin: Int? = null,
        @Query("title") title: String? = null,
        @Query("X-Plex-Container-Start") start: Int? = null,
        @Query("X-Plex-Container-Size") size: Int? = null
    ): PlexEnvelope

    @GET("library/sections/{sectionId}/genre")
    suspend fun sectionGenres(
        @Path("sectionId") sectionId: String
    ): PlexEnvelope

    @GET("library/metadata/{ratingKey}")
    suspend fun metadata(
        @Path("ratingKey") ratingKey: String,
        @Query("includeRelated") includeRelated: Int? = null,
        @Query("includePopularLeaves") includePopularLeaves: Int? = null
    ): PlexEnvelope

    @GET("library/metadata/{ratingKey}/children")
    suspend fun metadataChildren(
        @Path("ratingKey") ratingKey: String,
        @Query("X-Plex-Container-Start") start: Int? = null,
        @Query("X-Plex-Container-Size") size: Int? = null
    ): PlexEnvelope

    @GET("library/metadata/{ratingKey}/similar")
    suspend fun similar(
        @Path("ratingKey") ratingKey: String,
        @Query("X-Plex-Container-Size") size: Int? = null
    ): PlexEnvelope

    @GET("library/metadata/{ratingKey}/station")
    suspend fun station(
        @Path("ratingKey") ratingKey: String
    ): PlexEnvelope

    @GET("hubs/search")
    suspend fun hubsSearch(
        @Query("query") query: String,
        @Query("limit") limit: Int = 25
    ): PlexEnvelope

    @PUT(":/rate")
    suspend fun rate(
        @Query("key") ratingKey: String,
        @Query("rating") rating: Int,
        @Query("identifier") identifier: String = PLEX_LIBRARY_IDENTIFIER
    ): Response<Unit>

    @GET(":/scrobble")
    suspend fun scrobble(
        @Query("key") ratingKey: String,
        @Query("identifier") identifier: String = PLEX_LIBRARY_IDENTIFIER
    ): Response<Unit>

    @GET("playlists")
    suspend fun playlists(
        @Query("playlistType") playlistType: String = "audio",
        @Query("sort") sort: String? = null,
        @Query("X-Plex-Container-Start") start: Int? = null,
        @Query("X-Plex-Container-Size") size: Int? = null
    ): PlexEnvelope

    @GET("playlists/{playlistId}/items")
    suspend fun playlistItems(
        @Path("playlistId") playlistId: String
    ): PlexEnvelope

    @POST("playlists")
    suspend fun createPlaylist(
        @Query("title") title: String,
        @Query("type") type: String = "audio",
        @Query("smart") smart: Int = 0,
        @Query("uri") uri: String? = null
    ): PlexEnvelope

    @PUT("playlists/{playlistId}/items")
    suspend fun addToPlaylist(
        @Path("playlistId") playlistId: String,
        @Query("uri") uri: String
    ): Response<Unit>

    @DELETE("playlists/{playlistId}/items/{playlistItemId}")
    suspend fun removeFromPlaylist(
        @Path("playlistId") playlistId: String,
        @Path("playlistItemId") playlistItemId: String
    ): Response<Unit>

    @PUT("playlists/{playlistId}/items/{playlistItemId}/move")
    suspend fun movePlaylistItem(
        @Path("playlistId") playlistId: String,
        @Path("playlistItemId") playlistItemId: String,
        @Query("after") after: String? = null
    ): Response<Unit>

    @GET
    suspend fun fetchStreamText(@Url path: String): Response<ResponseBody>
}
