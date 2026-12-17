package com.hans.aura.data.navidrome

import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.toDomainItem
import com.hans.aura.model.Playlist

/** Playlist CRUD operations for [NavidromeSource]. */
internal class NavidromePlaylists(
    private val client: NavidromeClient,
    private val rememberSong: (JellyfinItem) -> JellyfinItem,
    private val rememberPlaylist: (JellyfinItem) -> JellyfinItem
) {
    @Volatile
    private var cached: List<JellyfinItem>? = null

    fun clear() {
        cached = null
    }

    suspend fun list(): List<JellyfinItem> =
        cached ?: NavidromeClient.requireOk(client.api.getPlaylists())
            .playlists?.playlist.orEmpty()
            .map { rememberPlaylist(it.toJellyfinItem()) }
            .also { cached = it }

    suspend fun items(playlistId: String): List<JellyfinItem> {
        val resp = NavidromeClient.requireOk(client.api.getPlaylist(playlistId))
        val playlist = resp.playlist ?: return emptyList()
        rememberPlaylist(playlist.toJellyfinItem())
        return playlist.entry.mapIndexed { index, song ->
            rememberSong(song.toJellyfinItem(playlistItemId = "$playlistId:$index"))
        }
    }

    suspend fun create(name: String, trackIds: List<String>): Playlist {
        val resp = NavidromeClient.requireOk(client.api.createPlaylist(name = name, songIds = trackIds))
        cached = null
        val created = resp.playlist?.toJellyfinItem()?.also { rememberPlaylist(it) }
        return created?.toDomainItem() as? Playlist ?: Playlist(id = created?.id.orEmpty(), name = name)
    }

    suspend fun add(playlistId: String, trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        NavidromeClient.requireOk(client.api.updatePlaylist(playlistId = playlistId, songIdsToAdd = trackIds))
        cached = null
    }

    suspend fun remove(playlistId: String, itemId: String, occurrence: Int) {
        val entries = NavidromeClient.requireOk(client.api.getPlaylist(playlistId)).playlist?.entry.orEmpty()
        var seen = 0
        val indexToRemove = entries.indexOfFirst { song ->
            if (song.id == itemId) {
                val match = seen == occurrence
                seen++
                match
            } else {
                false
            }
        }
        check(indexToRemove >= 0) { "Track occurrence not found in playlist" }
        NavidromeClient.requireOk(
            client.api.updatePlaylist(playlistId = playlistId, songIndicesToRemove = listOf(indexToRemove))
        )
        cached = null
    }

    suspend fun move(playlistId: String, itemId: String, visibleIndex: Int) {
        val playlist = NavidromeClient.requireOk(client.api.getPlaylist(playlistId)).playlist
            ?: throw IllegalStateException("Playlist not found")
        val entries = playlist.entry.toMutableList()
        val fromIndex = entries.indexOfFirst { song -> song.id == itemId }.let { found ->
            if (found >= 0) found
            else itemId.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in entries.indices } ?: -1
        }
        check(fromIndex in entries.indices) { "Playlist item not found" }
        val target = visibleIndex.coerceIn(0, entries.lastIndex)
        if (fromIndex == target) return
        val moved = entries.removeAt(fromIndex)
        entries.add(target, moved)
        NavidromeClient.requireOk(
            client.api.createPlaylist(playlistId = playlistId, songIds = entries.map { it.id })
        )
        cached = null
    }
}
