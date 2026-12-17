package com.hans.aura.di

import android.content.Context
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.JellyfinSource
import com.hans.aura.data.Lrclib
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSource
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.data.navidrome.NavidromeClient
import com.hans.aura.data.navidrome.NavidromeSource

/**
 * Runtime [MusicSource] and authentication factory for the backends compiled into this build.
 * Each backend PR registers its [ServerBackend] entry in [availableBackends],
 * wires its sign-in flow in [signIn], and constructs its [MusicSource] in [create].
 */
object BackendFactory {

    fun availableBackends(): List<ServerBackend> = listOf(
        ServerBackend.JELLYFIN,
        ServerBackend.NAVIDROME
    )

    fun isSupported(backend: ServerBackend): Boolean = backend in availableBackends()

    suspend fun signIn(
        backend: ServerBackend,
        jellyfin: JellyfinClient,
        serverUrl: String,
        username: String,
        password: String,
        token: String = ""
    ): Session = when (backend) {
        ServerBackend.JELLYFIN -> jellyfin.signIn(serverUrl, username, password)
        ServerBackend.NAVIDROME -> NavidromeClient(jellyfin.auth, jellyfin.deviceId).signIn(serverUrl, username, password)
        else -> throw UnsupportedOperationException("${backend.displayName} backend is not enabled in this build")
    }

    fun create(
        backend: ServerBackend,
        context: Context,
        jellyfin: JellyfinClient,
        media: MediaRepository,
        lrclib: Lrclib
    ): MusicSource = when (backend) {
        ServerBackend.JELLYFIN -> JellyfinSource(jellyfin, media, lrclib = lrclib)
        ServerBackend.NAVIDROME -> NavidromeSource(
            client = NavidromeClient(jellyfin.auth, jellyfin.deviceId),
            media = media,
            lrclib = lrclib
        )
        else -> JellyfinSource(jellyfin, media, lrclib = lrclib)
    }

    fun create(jellyfin: JellyfinClient, media: MediaRepository, lrclib: Lrclib): MusicSource =
        JellyfinSource(jellyfin, media, lrclib = lrclib)
}
