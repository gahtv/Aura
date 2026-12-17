package com.hans.aura.data

import kotlinx.serialization.Serializable

/** Supported music server backends Aura can connect to at runtime. */
@Serializable
enum class ServerBackend(
    val id: String,
    val displayName: String,
    val defaultUrlPlaceholder: String,
    val usesTokenAuth: Boolean = false,
    val supportsQuickConnect: Boolean = false
) {
    JELLYFIN(
        id = "jellyfin",
        displayName = "Jellyfin",
        defaultUrlPlaceholder = "http://server:8096",
        usesTokenAuth = false,
        supportsQuickConnect = true
    ),
    NAVIDROME(
        id = "navidrome",
        displayName = "Navidrome",
        defaultUrlPlaceholder = "http://server:4533",
        usesTokenAuth = false,
        supportsQuickConnect = false
    ),
    PLEX(
        id = "plex",
        displayName = "Plex",
        defaultUrlPlaceholder = "http://server:32400",
        usesTokenAuth = true,
        supportsQuickConnect = false
    );

    companion object {
        fun fromId(id: String?): ServerBackend =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: JELLYFIN
    }
}
