package com.hans.aura.data.ha

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Home Assistant `MediaPlayerEntityFeature` bit flags used for volume control. */
const val FEATURE_VOLUME_SET = 4
const val FEATURE_VOLUME_MUTE = 8
const val FEATURE_VOLUME_STEP = 1024

/** A `media_player` entity's state and volume capabilities distilled from HA's state payload. */
data class HaMediaPlayerInfo(
    val entityId: String,
    val friendlyName: String,
    val state: String,
    val volumeLevel: Float?,
    val isVolumeMuted: Boolean?,
    val supportedFeatures: Int
) {
    val supportsSet: Boolean get() = supportedFeatures and FEATURE_VOLUME_SET != 0
    val supportsMute: Boolean get() = supportedFeatures and FEATURE_VOLUME_MUTE != 0
    val supportsStep: Boolean get() = supportedFeatures and FEATURE_VOLUME_STEP != 0
    val supportsAnyVolume: Boolean get() = supportsSet || supportsStep || supportsMute
    val isAvailable: Boolean get() = state != "unavailable" && state != "unknown"
}

/** UI-facing snapshot of the bridged Home Assistant media player. */
data class HaVolumeState(
    val configured: Boolean = false,
    val enabled: Boolean = false,
    val connected: Boolean = false,
    val available: Boolean = false,
    val entityId: String = "",
    val entityName: String = "",
    val level: Float? = null,
    val muted: Boolean? = null,
    val supportsSet: Boolean = false,
    val supportsStep: Boolean = false,
    val supportsMute: Boolean = false,
    val lastStepDirection: Int = 0,
    val lastError: String? = null,
    val lastInteractionMs: Long = 0L,
    val bridgeJellyfinVolume: Boolean = true
)

/** One HA state object, used by `/api/states`, `/api/states/{entity}` and WS `new_state`. */
@Serializable
internal data class HaStateDto(
    @SerialName("entity_id") val entityId: String = "",
    val state: String = "",
    val attributes: HaAttributesDto = HaAttributesDto()
)

@Serializable
internal data class HaAttributesDto(
    @SerialName("friendly_name") val friendlyName: String? = null,
    @SerialName("volume_level") val volumeLevel: Float? = null,
    @SerialName("is_volume_muted") val isVolumeMuted: Boolean? = null,
    @SerialName("supported_features") val supportedFeatures: Int = 0
)

@Serializable
internal data class HaVolumeSetRequest(
    @SerialName("entity_id") val entityId: String,
    @SerialName("volume_level") val volumeLevel: Float
)

@Serializable
internal data class HaEntityRequest(
    @SerialName("entity_id") val entityId: String
)

@Serializable
internal data class HaMuteRequest(
    @SerialName("entity_id") val entityId: String,
    @SerialName("is_volume_muted") val isVolumeMuted: Boolean
)

@Serializable
internal data class HaWsAuthRequest(
    val type: String = "auth",
    @SerialName("access_token") val accessToken: String
)

const val HA_WS_SUBSCRIBE_ID = 1

@Serializable
internal data class HaWsSubscribeRequest(
    val id: Int = HA_WS_SUBSCRIBE_ID,
    val type: String = "subscribe_events",
    @SerialName("event_type") val eventType: String = "state_changed"
)

@Serializable
internal data class HaWsErrorDto(
    val code: String? = null,
    val message: String? = null
)

@Serializable
internal data class HaWsMessageDto(
    val type: String = "",
    val id: Int? = null,
    val success: Boolean? = null,
    val message: String? = null,
    val error: HaWsErrorDto? = null,
    val event: HaWsEventDto? = null
)

@Serializable
internal data class HaWsEventDto(
    @SerialName("event_type") val eventType: String? = null,
    val data: HaWsStateChangedDataDto? = null
)

@Serializable
internal data class HaWsStateChangedDataDto(
    @SerialName("entity_id") val entityId: String? = null,
    @SerialName("new_state") val newState: HaStateDto? = null
)

internal fun HaStateDto.toMediaPlayerInfo(): HaMediaPlayerInfo = HaMediaPlayerInfo(
    entityId = entityId,
    friendlyName = attributes.friendlyName?.takeIf { it.isNotBlank() } ?: entityId,
    state = state,
    volumeLevel = attributes.volumeLevel,
    isVolumeMuted = attributes.isVolumeMuted,
    supportedFeatures = attributes.supportedFeatures
)
