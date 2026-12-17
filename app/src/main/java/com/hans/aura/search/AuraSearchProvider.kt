package com.hans.aura.search

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.Resources
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.AuthStore
import com.hans.aura.data.MusicSources
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import kotlinx.coroutines.runBlocking

/**
 * Android TV Global Search provider.
 * Queries the active Jellyfin session when the system launcher searches Aura.
 */
class AuraSearchProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val rawQuery = selectionArgs?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.takeIf { it != "search_suggest_query" && it.isNotBlank() }
            ?: return emptyCursor()

        val app = context?.applicationContext as? AuraApp ?: return emptyCursor()
        val session = app.jellyfin.auth.session ?: return emptyCursor()
        // Go through the same source seam as in-app search, with freshness
        // checks for process starts that never create an activity.
        // Best-effort TV launcher suggestion query: ContentProvider must return an empty cursor on server failure.
        val page = runCatching {
            runBlocking { SourceQueries.searchLibraryFresh(rawQuery.trim(), limit = 15) }
        }.getOrElse { MediaPage(emptyList(), 0) }

        return buildCursor(app.resources, page.items, session.serverUrl)
    }

    override fun getType(uri: Uri): String = SearchManager.SUGGEST_MIME_TYPE

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        val COLUMNS = arrayOf(
            BaseColumns._ID,
            SearchManager.SUGGEST_COLUMN_TEXT_1,
            SearchManager.SUGGEST_COLUMN_TEXT_2,
            SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE,
            SearchManager.SUGGEST_COLUMN_INTENT_ACTION,
            SearchManager.SUGGEST_COLUMN_INTENT_DATA
        )

        fun emptyCursor(): MatrixCursor = MatrixCursor(COLUMNS)

        fun buildCursor(resources: Resources, items: List<MediaItem>, serverUrl: String): MatrixCursor {
            val cursor = MatrixCursor(COLUMNS)
            items.forEachIndexed { index, item ->
                val type = when (item) {
                    is Album -> "MusicAlbum"
                    is Artist -> "MusicArtist"
                    is Track -> "Audio"
                    is Playlist -> "Playlist"
                    else -> return@forEachIndexed
                }
                val subtitle = when (item) {
                    is Album -> item.albumArtist ?: item.artistNames.ifBlank { resources.getString(R.string.kind_album) }
                    is Artist -> resources.getString(R.string.kind_artist)
                    is Track -> listOfNotNull(item.artistNames.takeIf { it.isNotBlank() }, item.album)
                        .joinToString(" \u00B7 ").ifBlank { resources.getString(R.string.kind_track) }
                    is Playlist -> resources.getString(R.string.kind_playlist)
                    else -> ""
                }
                val artwork = item.artwork
                val sourceServesArtwork = MusicSources.current?.servesArtwork == true
                val imageUrl = if (artwork != null &&
                    (sourceServesArtwork || (artwork.tag != null && serverUrl.isNotBlank()))
                ) {
                    AuthStore.imageUrl(serverUrl, artwork.itemId, artwork.tag, maxWidth = 300)
                } else null
                cursor.addRow(
                    arrayOf<Any?>(
                        index.toLong(),
                        item.name,
                        subtitle,
                        imageUrl,
                        "android.intent.action.VIEW",
                        Uri.Builder()
                            .scheme("content")
                            .authority("com.hans.aura.search")
                            .appendPath("item")
                            .appendPath(type)
                            .appendPath(item.id)
                            .build()
                            .toString()
                    )
                )
            }
            return cursor
        }
    }
}
