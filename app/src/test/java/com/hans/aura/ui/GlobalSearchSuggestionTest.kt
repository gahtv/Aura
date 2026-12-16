package com.hans.aura.ui

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Artwork
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.search.AuraSearchProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GlobalSearchSuggestionTest {
    @Before
    fun setUp() {
        // A previous test may leave another source installed; URL shape is under test.
        MusicSources.reset()
    }

    @Test
    fun selectingSuggestionsOpensTheirItems() {
        val items = listOf(
            Album(id = "result-MusicAlbum", name = "Hit"),
            Artist(id = "result-MusicArtist", name = "Hit"),
            Track(id = "result-Audio", name = "Hit"),
            Playlist(id = "result-Playlist", name = "Hit")
        )
        val types = listOf("MusicAlbum", "MusicArtist", "Audio", "Playlist")
        val resources = ApplicationProvider.getApplicationContext<AuraApp>().resources
        AuraSearchProvider.buildCursor(resources, items, "").use { cursor ->
            items.forEachIndexed { index, item ->
                check(cursor.moveToNext())
                val action = cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_INTENT_ACTION))
                val dataColumn = cursor.getColumnIndex(SearchManager.SUGGEST_COLUMN_INTENT_DATA)
                val idColumn = cursor.getColumnIndex(SearchManager.SUGGEST_COLUMN_INTENT_DATA_ID)
                val base = if (dataColumn >= 0) cursor.getString(dataColumn) else "content://com.hans.aura.search/item"
                val data = if (idColumn >= 0) "$base/${Uri.encode(cursor.getString(idColumn))}" else base
                val intent = Intent(action, Uri.parse(data))

                assertEquals(AppIntentRequest.OpenItem(types[index], item.id), AppIntents.parseIntent(intent))
            }
        }
    }

    @Test
    fun suggestionCarriesArtworkUrlWhenTheItemHasOne() {
        val album = Album(id = "a1", name = "Art album", artwork = Artwork("a1", "tag-1"))
        val resources = ApplicationProvider.getApplicationContext<AuraApp>().resources
        AuraSearchProvider.buildCursor(resources, listOf(album), "http://server:8096").use { cursor ->
            check(cursor.moveToNext())
            val image = cursor.getString(
                cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE)
            )
            assertEquals("http://server:8096/Items/a1/Images/Primary?maxWidth=300&tag=tag-1", image)
        }
    }

    @Test
    fun artworkFromACustomSourceIsUsedWithoutServerUrlOrTag() {
        val base = ApplicationProvider.getApplicationContext<AuraApp>().container.source
        MusicSources.install(object : MusicSource by base {
            override val id = "custom-art"
            override val servesArtwork = true
            override fun artworkUrl(itemId: String, tag: String?, maxWidth: Int) = "custom://art/$itemId/$maxWidth"
        })
        try {
            val album = Album(id = "a2", name = "Art album", artwork = Artwork("a2", tag = null))
            val resources = ApplicationProvider.getApplicationContext<AuraApp>().resources
            AuraSearchProvider.buildCursor(resources, listOf(album), "").use { cursor ->
                check(cursor.moveToNext())
                val image = cursor.getString(
                    cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE)
                )
                assertEquals("custom://art/a2/300", image)
            }
        } finally {
            MusicSources.reset()
        }
    }
}
