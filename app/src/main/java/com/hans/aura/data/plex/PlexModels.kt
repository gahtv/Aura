package com.hans.aura.data.plex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class PlexEnvelope(
    @SerialName("MediaContainer") val mediaContainer: PlexMediaContainer = PlexMediaContainer()
)

@Serializable
data class PlexMediaContainer(
    val size: Int = 0,
    val totalSize: Int? = null,
    val offset: Int = 0,
    val machineIdentifier: String? = null,
    val friendlyName: String? = null,
    val myPlexUsername: String? = null,
    @SerialName("Directory") val directory: List<PlexDirectory> = emptyList(),
    @SerialName("Metadata") val metadata: List<PlexMetadata> = emptyList(),
    @SerialName("Hub") val hub: List<PlexHub> = emptyList()
)

@Serializable
data class PlexDirectory(
    val key: String = "",
    val title: String = "",
    val type: String? = null,
    val fastKey: String? = null,
    val uuid: String? = null,
    val thumb: String? = null
)

@Serializable
data class PlexHub(
    val type: String? = null,
    val title: String? = null,
    val size: Int = 0,
    @SerialName("Metadata") val metadata: List<PlexMetadata> = emptyList()
)

@Serializable
data class PlexMetadata(
    val ratingKey: String = "",
    val key: String = "",
    val parentRatingKey: String? = null,
    val grandparentRatingKey: String? = null,
    val type: String = "",
    val title: String = "",
    val titleSort: String? = null,
    val parentTitle: String? = null,
    val grandparentTitle: String? = null,
    val originalTitle: String? = null,
    val summary: String? = null,
    val index: Int? = null,
    val parentIndex: Int? = null,
    val year: Int? = null,
    val duration: Long? = null,
    val viewCount: Int? = null,
    val lastViewedAt: Long? = null,
    val addedAt: Long? = null,
    val userRating: Float? = null,
    val thumb: String? = null,
    val parentThumb: String? = null,
    val grandparentThumb: String? = null,
    val composite: String? = null,
    val art: String? = null,
    val leafCount: Int? = null,
    val playlistType: String? = null,
    val playlistItemID: JsonPrimitive? = null,
    @SerialName("Media") val media: List<PlexMedia> = emptyList(),
    @SerialName("Genre") val genre: List<PlexTag> = emptyList(),
    @SerialName("Similar") val similar: List<PlexTag> = emptyList()
)

@Serializable
data class PlexMedia(
    val id: Long? = null,
    val duration: Long? = null,
    val bitrate: Int? = null,
    val audioChannels: Int? = null,
    val audioCodec: String? = null,
    val container: String? = null,
    @SerialName("Part") val part: List<PlexPart> = emptyList()
)

@Serializable
data class PlexPart(
    val id: Long? = null,
    val key: String = "",
    val duration: Long? = null,
    val file: String? = null,
    val container: String? = null,
    @SerialName("Stream") val stream: List<PlexStream> = emptyList()
)

@Serializable
data class PlexStream(
    val id: Long? = null,
    val streamType: Int? = null,
    val codec: String? = null,
    val profile: String? = null,
    val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null,
    val channels: Int? = null,
    val bitrate: Int? = null,
    val gain: String? = null,
    val albumGain: String? = null,
    val key: String? = null,
    val format: String? = null,
    val timed: String? = null
)

@Serializable
data class PlexTag(
    val id: Long? = null,
    val tag: String = ""
)
