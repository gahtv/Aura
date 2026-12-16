package com.hans.aura.data.ha

import android.util.Log
import com.hans.aura.data.Prefs
import java.io.Closeable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Snapshot of the Home Assistant volume settings, injected so the controller is JVM-testable. */
data class HaVolumeConfig(
    val enabled: Boolean = false,
    val serverUrl: String = "",
    val accessToken: String = "",
    val entityId: String = "",
    val entityName: String = "",
    val volumeStepPercent: Int = 5,
    val bridgeJellyfinVolume: Boolean = true,
    val captureVolumeKeys: Boolean = false,
    val showNowPlayingVolume: Boolean = false
)

/**
 * Capability-aware Home Assistant volume controller.
 *
 * Talks only to HA (REST + WebSocket); it never touches Media3
 * `player.volume`. Rapid [setVolume] / step calls are coalesced with a short
 * latest-wins debounce before POSTing `volume_set`, or fall back to
 * `volume_up`/`volume_down` when the entity only advertises step support.
 */
class HomeAssistantVolumeController(
    private val client: HomeAssistantClient,
    private val configProvider: () -> HaVolumeConfig = { defaultConfig() },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val debounceMs: Long = VOLUME_DEBOUNCE_MS,
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()

    private val _state = MutableStateFlow(HaVolumeState())
    val state: StateFlow<HaVolumeState> = _state.asStateFlow()

    @Volatile
    private var config: HaVolumeConfig = configProvider()

    private var stream: Closeable? = null
    private var pendingVolumeJob: Job? = null
    private var generation = 0L

    /** Read current settings, tear down any old stream, and reconnect if fully configured. */
    fun refreshConfig() {
        val cfg = configProvider()
        config = cfg
        val gen = synchronized(lock) {
            generation++
            pendingVolumeJob?.cancel()
            pendingVolumeJob = null
            stream?.close()
            stream = null
            generation
        }
        val configured = isConfigured(cfg)
        val active = cfg.enabled && configured
        log(
            "refreshConfig enabled=${cfg.enabled} configured=$configured " +
                "entity=${cfg.entityId} step=${cfg.volumeStepPercent}"
        )
        if (!active) {
            _state.value = HaVolumeState(
                configured = configured,
                enabled = cfg.enabled,
                entityId = cfg.entityId,
                entityName = cfg.entityName
            )
            return
        }
        _state.value = HaVolumeState(
            configured = true,
            enabled = true,
            entityId = cfg.entityId,
            entityName = cfg.entityName
        )

        scope.launch {
            client.getEntityState(cfg.serverUrl, cfg.accessToken, cfg.entityId)
                .onSuccess { info ->
                    if (isCurrent(gen)) {
                        applyInfo(info)
                    }
                }
                .onFailure { error ->
                    if (isCurrent(gen)) {
                        recordError("Initial state failed: ${error.message ?: error.javaClass.simpleName}")
                    }
                }
        }

        val handle = client.openStateStream(
            baseUrl = cfg.serverUrl,
            token = cfg.accessToken,
            entityId = cfg.entityId,
            onConnected = { connected ->
                if (isCurrent(gen)) {
                    _state.update {
                        it.copy(
                            connected = connected,
                            lastError = if (connected) null else it.lastError
                        )
                    }
                    log("stream connected=$connected entity=${cfg.entityId}")
                }
            },
            onUpdate = { info ->
                if (isCurrent(gen)) applyInfo(info)
            },
            onError = { message ->
                if (isCurrent(gen)) recordError("Stream error: $message")
            }
        )
        val shouldClose = synchronized(lock) {
            if (generation == gen && cfg.enabled && configured) {
                stream?.close()
                stream = handle
                false
            } else {
                true
            }
        }
        if (shouldClose) handle.close()
    }

    fun isActive(): Boolean {
        val cfg = config
        return cfg.enabled && isConfigured(cfg)
    }

    fun isKeyCaptureActive(): Boolean = isActive() && config.captureVolumeKeys

    fun isJellyfinBridgeActive(): Boolean = isActive() && config.bridgeJellyfinVolume

    fun isNowPlayingControlActive(): Boolean = isActive() && config.showNowPlayingVolume

    fun volumeUp() = step(+1)

    fun volumeDown() = step(-1)

    /** Set an absolute level (0..1). Coalesces rapid calls with a latest-wins debounce. */
    fun setVolume(level: Float) {
        if (!isActive()) return
        val snapshot = _state.value
        if (!snapshot.supportsSet) {
            log("setVolume ignored: entity ${config.entityId} lacks VOLUME_SET")
            return
        }
        val clamped = level.coerceIn(0f, 1f)
        touchInteraction()
        _state.update { it.copy(level = clamped) }
        scheduleVolumeSet(clamped)
    }

    /** Toggle mute optimistically; requires VOLUME_MUTE. */
    fun toggleMute() {
        val current = _state.value.muted ?: false
        setMute(!current)
    }

    fun setMute(muted: Boolean) {
        if (!isActive()) return
        val snapshot = _state.value
        if (!snapshot.supportsMute) {
            log("setMute ignored: entity ${config.entityId} lacks VOLUME_MUTE")
            return
        }
        touchInteraction()
        _state.update { it.copy(muted = muted) }
        val cfg = config
        log("volume_mute entity=${cfg.entityId} muted=$muted")
        scope.launch {
            client.setMute(cfg.serverUrl, cfg.accessToken, cfg.entityId, muted)
                .onFailure { error ->
                    recordError("volume_mute failed: ${error.message ?: error.javaClass.simpleName}")
                }
        }
    }

    suspend fun testConnection(url: String, token: String): Result<String> =
        client.testConnection(url, token)

    suspend fun discoverDevices(url: String, token: String): Result<List<HaMediaPlayerInfo>> =
        client.listVolumeMediaPlayers(url, token)

    /** Cancel streams/retries and release the controller scope. */
    fun close() {
        synchronized(lock) {
            generation++
            pendingVolumeJob?.cancel()
            pendingVolumeJob = null
            stream?.close()
            stream = null
        }
        scope.cancel()
        _state.value = HaVolumeState()
    }

    private fun step(direction: Int) {
        if (!isActive()) return
        val snapshot = _state.value
        val stepFraction = config.volumeStepPercent.coerceIn(1, 100) / 100f
        touchInteraction()
        if (snapshot.supportsSet && snapshot.level != null) {
            val next = (snapshot.level + direction * stepFraction).coerceIn(0f, 1f)
            _state.update { it.copy(level = next, lastStepDirection = direction) }
            log("step dir=$direction optimistic=${"%.2f".format(next)} entity=${config.entityId}")
            scheduleVolumeSet(next)
        } else if (snapshot.supportsStep) {
            _state.update { it.copy(lastStepDirection = direction) }
            val cfg = config
            log("step dir=$direction via volume_${if (direction > 0) "up" else "down"} entity=${cfg.entityId}")
            scope.launch {
                client.volumeStep(cfg.serverUrl, cfg.accessToken, cfg.entityId, direction > 0)
                    .onFailure { error ->
                        recordError("volume step failed: ${error.message ?: error.javaClass.simpleName}")
                    }
            }
        } else if (snapshot.supportsSet) {
            val cfg = config
            val gen = synchronized(lock) { generation }
            _state.update { it.copy(lastStepDirection = direction) }
            log("step dir=$direction refreshing unknown volume_level for entity=${cfg.entityId}")
            scope.launch {
                client.getEntityState(cfg.serverUrl, cfg.accessToken, cfg.entityId)
                    .onSuccess { fresh ->
                        if (!isCurrent(gen)) return@onSuccess
                        applyInfo(fresh)
                        val base = fresh.volumeLevel
                        if (base != null) {
                            val next = (base + direction * stepFraction).coerceIn(0f, 1f)
                            _state.update { it.copy(level = next, lastStepDirection = direction) }
                            scheduleVolumeSet(next)
                        } else {
                            log("step ignored: entity ${cfg.entityId} reports no volume_level")
                        }
                    }
                    .onFailure { error ->
                        if (!isCurrent(gen)) return@onFailure
                        recordError("volume refresh failed: ${error.message ?: error.javaClass.simpleName}")
                    }
            }
        } else {
            log("step ignored: entity ${config.entityId} supports no volume control")
        }
    }

    private fun scheduleVolumeSet(level: Float) {
        val cfg = config
        synchronized(lock) {
            pendingVolumeJob?.cancel()
            pendingVolumeJob = scope.launch {
                delay(debounceMs)
                log("volume_set entity=${cfg.entityId} level=${"%.2f".format(level)}")
                client.setVolume(cfg.serverUrl, cfg.accessToken, cfg.entityId, level)
                    .onFailure { error ->
                        recordError("volume_set failed: ${error.message ?: error.javaClass.simpleName}")
                    }
            }
        }
    }

    private fun touchInteraction() {
        val now = clockMs()
        _state.update { it.copy(lastInteractionMs = now) }
    }

    private fun applyInfo(info: HaMediaPlayerInfo) {
        _state.update { current ->
            current.copy(
                connected = current.connected,
                available = info.isAvailable,
                entityId = info.entityId,
                entityName = info.friendlyName.ifBlank { current.entityName },
                level = info.volumeLevel,
                muted = info.isVolumeMuted,
                supportsSet = info.supportsSet,
                supportsStep = info.supportsStep,
                supportsMute = info.supportsMute,
                lastError = null
            )
        }
    }

    private fun recordError(message: String) {
        log(message)
        _state.update { it.copy(lastError = message) }
    }

    private fun isCurrent(gen: Long): Boolean = synchronized(lock) { generation == gen }

    companion object {
        const val VOLUME_DEBOUNCE_MS = 80L

        private fun isConfigured(cfg: HaVolumeConfig): Boolean =
            cfg.serverUrl.isNotBlank() && cfg.accessToken.isNotBlank() && cfg.entityId.isNotBlank()

        private fun defaultConfig(): HaVolumeConfig = HaVolumeConfig(
            enabled = Prefs.haVolumeEnabled,
            serverUrl = Prefs.effectiveHaServerUrl(),
            accessToken = Prefs.effectiveHaAccessToken(),
            entityId = Prefs.haEntityId,
            entityName = Prefs.haEntityName,
            volumeStepPercent = Prefs.haVolumeStepPercent,
            bridgeJellyfinVolume = Prefs.haBridgeJellyfinVolume,
            captureVolumeKeys = Prefs.haCaptureVolumeKeys,
            showNowPlayingVolume = Prefs.haShowNowPlayingVolume
        )

        private fun log(message: String) {
            runCatching { Log.i("AURA_HA_VOL", message) }
        }
    }
}
