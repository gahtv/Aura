package com.hans.aura.di

import android.content.Context
import com.hans.aura.data.AuthStore
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.JellyfinSource
import com.hans.aura.data.Lrclib
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSource
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.data.navidrome.NavidromeClient
import com.hans.aura.data.navidrome.NavidromeSource
import com.hans.aura.data.plex.PlexClient
import com.hans.aura.data.plex.PlexSource

/**
 * Runtime [MusicSource] and authentication factory for the backends compiled into this build.
 */
object BackendFactory {

    fun availableBackends(): List<ServerBackend> = listOf(
        ServerBackend.JELLYFIN,
        ServerBackend.NAVIDROME,
        ServerBackend.PLEX
    )

    fun isSupported(backend: ServerBackend): Boolean = backend in availableBackends()

    suspend fun signIn(
        backend: ServerBackend,
        jellyfin: JellyfinClient,
        serverUrl: String,
        username: String,
        password: String,
        token: String = "",
        auth: AuthStore = jellyfin.auth,
        deviceId: String = jellyfin.deviceId
    ): Session = when (backend) {
        ServerBackend.JELLYFIN -> jellyfin.signIn(serverUrl, username, password)
        ServerBackend.NAVIDROME -> NavidromeClient(auth, deviceId).signIn(serverUrl, username, password)
        ServerBackend.PLEX -> PlexClient(auth, deviceId).signIn(serverUrl, token)
    }

    fun create(
        backend: ServerBackend,
        context: Context,
        jellyfin: JellyfinClient,
        media: MediaRepository,
        lrclib: Lrclib,
        auth: AuthStore = jellyfin.auth,
        deviceId: String = jellyfin.deviceId
    ): MusicSource = when (backend) {
        ServerBackend.JELLYFIN -> JellyfinSource(jellyfin, media, lrclib = lrclib)
        ServerBackend.NAVIDROME -> NavidromeSource(
            client = NavidromeClient(auth, deviceId),
            media = media,
            lrclib = lrclib
        )
        ServerBackend.PLEX -> PlexSource(
            client = PlexClient(auth, deviceId),
            libraryCache = media.sessionScope.libraryCache,
            pagedLibrary = media.sessionScope.pagedLibrary,
            lrclib = lrclib,
            atmosFilter = media.sessionScope.atmosFilter
        )
    }

    fun create(jellyfin: JellyfinClient, media: MediaRepository, lrclib: Lrclib): MusicSource =
        JellyfinSource(jellyfin, media, lrclib = lrclib)
}
