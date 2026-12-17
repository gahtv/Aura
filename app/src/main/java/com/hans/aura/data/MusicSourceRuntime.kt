package com.hans.aura.data

/** Backend-agnostic snapshot of the active session; always read live from [MusicSource.sessionSnapshot]. */
data class SourceSessionSnapshot(
    val serverUrl: String,
    val userId: String,
    val accessToken: String,
    val deviceId: String,
    val userName: String = "",
    val backend: String = ServerBackend.JELLYFIN.id
)

/** A playable resource: where to fetch it, and what to send with the request. */
data class PlaybackTarget(
    val url: String,
    val headers: Map<String, String> = emptyMap()
)

enum class MotionArtworkType {
    /** Looping video stream decoded by Media3/ExoPlayer. */
    Video,

    /** Looping animated image (e.g. GIF) decoded by Coil. */
    AnimatedImage
}

/** A motion artwork loop: its URL, how to decode it, and any request headers. */
data class MotionArtworkTarget(
    val url: String,
    val type: MotionArtworkType = MotionArtworkType.Video,
    val headers: Map<String, String> = emptyMap()
)

/**
 * Process-wide handle on the source the container built.
 *
 * Media items are also assembled outside any container scope (the queue helper
 * is a top-level function, and the playback service is constructed by the
 * platform), so those call sites read the installed source from here instead of
 * assembling URLs themselves. [com.hans.aura.di.AppContainer] installs it once
 * during `Application.onCreate`, before any player or UI exists.
 */
object MusicSources {

    @Volatile
    private var installed: MusicSource? = null

    /** The source this process runs on; null only before startup / in JVM tests. */
    val current: MusicSource? get() = installed

    fun install(source: MusicSource) {
        installed = source
    }

    /** Test hook: forget the installed source (a Robolectric app start installs one). */
    fun reset() {
        installed = null
    }
}
