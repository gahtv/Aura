package com.hans.aura.data

import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Paged library browse and revision feeds over the [MusicSource] seam. */
interface SourceBrowsePages {

    /** Paged library browse over the source's page store. */
    suspend fun libraryPage(
        key: String,
        kind: String,
        sortBy: String,
        desc: Boolean,
        likedOnly: Boolean,
        atmos: Boolean,
        letter: String?,
        startIndex: Int,
        limit: Int,
        replace: Boolean,
        valid: () -> Boolean = { true }
    ): MediaPage<MediaItem> = MediaPage(emptyList(), 0)

    /** Current library revision and its changes; sources without an index keep zero. */
    fun libraryRevision(): Long = 0L
    fun libraryRevisions(): Flow<Long> = flowOf(0L)

    /** Current playlist revision for [userId] and all users' changes. */
    fun playlistRevision(userId: String): Long = 0L
    fun playlistRevisions(): Flow<Map<String, Long>> = flowOf(emptyMap())
}
