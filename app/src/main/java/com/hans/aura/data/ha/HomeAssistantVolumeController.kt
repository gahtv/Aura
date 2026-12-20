package com.hans.aura.data.ha

import android.util.Log
import com.hans.aura.data.Prefs
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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
 * Outbound HA mutations are serialized through one actor channel so rapid
 * mute/step/set calls reach HA in order.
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
    private val mutationChannel = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val _state = MutableStateFlow(HaVolumeState())
    val state: StateFlow<HaVolumeState> = _state.asStateFlow()

    @Volatile
    private var config: HaVolumeConfig = configProvider()

    private var stream: Closeable? = null
    private var pendingVolumeJob: Job? = null
    private var generation = 0L
    private var streamEventSeq = 0L
    private var needsResync = false

    init {
        scope.launch {
            for (task in mutationChannel) {
                try {
                    task()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    log("volume mutation failed: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    /** Read current settings, tear down any old stream, and reconnect if fully configured. */
    fun refreshConfig() {
        val cfg = configProvider()
        val configured = isConfigured(cfg)
        val active = cfg.enabled && configured
        val gen = synchronized(lock) {
            val localOnly = active &&
                config.enabled &&
                config.serverUrl == cfg.serverUrl &&
                config.accessToken == cfg.accessToken &&
                config.entityId == cfg.entityId &&
                stream != null
            if (localOnly) {
                config = cfg
                _state.update {
                    it.copy(
                        entityName = cfg.entityName,
                        bridgeJellyfinVolume = cfg.bridgeJellyfinVolume
                    )
                }
                null
            } else {
                config = cfg
                generation++
                pendingVolumeJob?.cancel()
                pendingVolumeJob = null
                stream?.close()
                stream = null
                streamEventSeq = 0L
                needsResync = false
                generation
            }
        }
        if (gen == null) {
            log(
                "refreshConfig local-only enabled=${cfg.enabled} configured=$configured " +
                    "entity=${cfg.entityId} step=${cfg.volumeStepPercent} " +
                    "bridge=${cfg.bridgeJellyfinVolume}"
            )
            return
        }
        log(
            "refreshConfig enabled=${cfg.enabled} configured=$configured " +
                "entity=${cfg.entityId} step=${cfg.volumeStepPercent}"
        )
        if (!active) {
            _state.value = HaVolumeState(
                configured = configured,
                enabled = cfg.enabled,
                entityId = cfg.entityId,
                entityName = cfg.entityName,
                bridgeJellyfinVolume = cfg.bridgeJellyfinVolume
            )
            return
        }
        _state.value = HaVolumeState(
            configured = true,
            enabled = true,
            entityId = cfg.entityId,
            entityName = cfg.entityName,
            bridgeJellyfinVolume = cfg.bridgeJellyfinVolume
        )

        refreshSnapshot(cfg, gen)

        val handle = client.openStateStream(
            baseUrl = cfg.serverUrl,
            token = cfg.accessToken,
            entityId = cfg.entityId,
            onConnected = { connected ->
                var current = false
                var shouldRefresh = false
                synchronized(lock) {
                    if (generation == gen) {
                        current = true
                        if (!connected) needsResync = true
                        _state.update {
                            it.copy(
                                connected = connected,
                                lastError = if (connected) null else it.lastError
                            )
                        }
                        if (connected && (needsResync || !_state.value.available)) {
                            shouldRefresh = true
                        }
                    }
                }
                if (current) {
                    log("stream connected=$connected entity=${cfg.entityId}")
                }
                if (shouldRefresh) refreshSnapshot(cfg, gen)
            },
            onUpdate = { info ->
                synchronized(lock) {
                    if (generation == gen) {
                        streamEventSeq++
                        needsResync = false
                        applyInfo(info)
                    }
                }
            },
            onError = { message ->
                recordErrorForGeneration(gen, "Stream error: $message")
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

    fun canHandleVolumeStep(): Boolean =
        isKeyCaptureActive() && (_state.value.supportsSet || _state.value.supportsStep)

    fun canHandleMute(): Boolean =
        isKeyCaptureActive() && _state.value.supportsMute

    fun isJellyfinBridgeActive(): Boolean = isActive() && config.bridgeJellyfinVolume

    fun isNowPlayingControlActive(): Boolean = isActive() && config.showNowPlayingVolume

    fun volumeUp() = step(+1)

    fun volumeDown() = step(-1)

    /** Set an absolute level (0..1). Coalesces rapid calls with a latest-wins debounce. */
    fun setVolume(level: Float) {
        var ignoredEntity: String? = null
        synchronized(lock) {
            val activeCfg = config
            if (!activeCfg.enabled || !isConfigured(activeCfg)) return
            val snapshot = _state.value
            if (!snapshot.supportsSet) {
                ignoredEntity = activeCfg.entityId
            } else {
                val clamped = level.coerceIn(0f, 1f)
                streamEventSeq++
                _state.update {
                    it.copy(level = clamped, lastInteractionMs = clockMs())
                }
                scheduleVolumeSet(activeCfg, generation, clamped)
            }
        }
        ignoredEntity?.let { log("setVolume ignored: entity $it lacks VOLUME_SET") }
    }

    /** Toggle mute optimistically; requires VOLUME_MUTE. Atomic under concurrent callers. */
    fun toggleMute() {
        var ignoredEntity: String? = null
        synchronized(lock) {
            val activeCfg = config
            if (!activeCfg.enabled || !isConfigured(activeCfg)) return
            val snapshot = _state.value
            if (!snapshot.supportsMute) {
                ignoredEntity = activeCfg.entityId
            } else {
                val target = !(snapshot.muted ?: false)
                streamEventSeq++
                _state.update {
                    it.copy(muted = target, lastInteractionMs = clockMs())
                }
                enqueueMute(activeCfg, generation, target)
            }
        }
        ignoredEntity?.let { log("setMute ignored: entity $it lacks VOLUME_MUTE") }
    }

    fun setMute(muted: Boolean) {
        var ignoredEntity: String? = null
        synchronized(lock) {
            val activeCfg = config
            if (!activeCfg.enabled || !isConfigured(activeCfg)) return
            val snapshot = _state.value
            if (!snapshot.supportsMute) {
                ignoredEntity = activeCfg.entityId
            } else {
                streamEventSeq++
                _state.update {
                    it.copy(muted = muted, lastInteractionMs = clockMs())
                }
                enqueueMute(activeCfg, generation, muted)
            }
        }
        ignoredEntity?.let { log("setMute ignored: entity $it lacks VOLUME_MUTE") }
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
        mutationChannel.close()
        scope.cancel()
        _state.value = HaVolumeState()
    }

    private fun step(direction: Int) {
        var cfg: HaVolumeConfig? = null
        var gen = 0L
        var logMessage: String? = null
        var stepOnlyRefresh = false
        var refreshFromSet = false
        var seqAtStart = 0L
        synchronized(lock) {
            val activeCfg = config
            if (!activeCfg.enabled || !isConfigured(activeCfg)) return
            val snapshot = _state.value
            val stepFraction = activeCfg.volumeStepPercent.coerceIn(1, 100) / 100f
            val freshNeeded = needsResync || (!snapshot.connected && snapshot.level != null)
            val now = clockMs()
            if (snapshot.supportsSet && snapshot.level != null && !freshNeeded) {
                val next = (snapshot.level + direction * stepFraction).coerceIn(0f, 1f)
                streamEventSeq++
                _state.update {
                    it.copy(
                        level = next,
                        lastStepDirection = direction,
                        lastInteractionMs = now
                    )
                }
                scheduleVolumeSet(activeCfg, generation, next)
                logMessage =
                    "step dir=$direction optimistic=${"%.2f".format(next)} " +
                        "entity=${activeCfg.entityId}"
            } else if (snapshot.supportsStep) {
                _state.update {
                    it.copy(lastStepDirection = direction, lastInteractionMs = now)
                }
                enqueueVolumeStep(activeCfg, generation, up = direction > 0)
                if (freshNeeded) {
                    cfg = activeCfg
                    gen = generation
                    stepOnlyRefresh = true
                }
                logMessage =
                    "step dir=$direction via volume_${if (direction > 0) "up" else "down"} " +
                        "entity=${activeCfg.entityId}"
            } else if (snapshot.supportsSet) {
                seqAtStart = streamEventSeq
                _state.update {
                    it.copy(lastStepDirection = direction, lastInteractionMs = now)
                }
                cfg = activeCfg
                gen = generation
                refreshFromSet = true
                logMessage =
                    "step dir=$direction refreshing " +
                        "${if (freshNeeded) "stale" else "unknown"} volume_level " +
                        "for entity=${activeCfg.entityId}"
            } else {
                logMessage = "step ignored: entity ${activeCfg.entityId} supports no volume control"
            }
        }
        logMessage?.let(::log)
        if (stepOnlyRefresh) {
            refreshSnapshot(cfg ?: return, gen)
        } else if (refreshFromSet) {
            val activeCfg = cfg ?: return
            val seq = seqAtStart
            val stepFraction = activeCfg.volumeStepPercent.coerceIn(1, 100) / 100f
            scope.launch {
                if (!isCurrent(gen)) return@launch
                client.getEntityState(activeCfg.serverUrl, activeCfg.accessToken, activeCfg.entityId)
                    .onSuccess { fresh ->
                        var computedNext: Float? = null
                        synchronized(lock) {
                            if (generation != gen) return@onSuccess
                            needsResync = false
                            val hasNewerEvent = streamEventSeq != seq
                            if (!hasNewerEvent) applyInfo(fresh)
                            val base = if (hasNewerEvent) _state.value.level else fresh.volumeLevel
                            if (base != null) {
                                val computed = (base + direction * stepFraction).coerceIn(0f, 1f)
                                computedNext = computed
                                streamEventSeq++
                                _state.update {
                                    it.copy(level = computed, lastStepDirection = direction)
                                }
                                scheduleVolumeSet(activeCfg, gen, computed)
                            }
                        }
                        if (computedNext == null) {
                            log(
                                "step ignored: entity ${activeCfg.entityId} " +
                                    "reports no volume_level"
                            )
                        }
                    }
                    .onFailure { error ->
                        recordErrorForGeneration(
                            gen,
                            "volume refresh failed: ${error.message ?: error.javaClass.simpleName}"
                        )
                    }
            }
        }
    }

    private fun enqueueMute(cfg: HaVolumeConfig, gen: Long, muted: Boolean) {
        enqueueMutation {
            if (!isCurrent(gen)) return@enqueueMutation
            log("volume_mute entity=${cfg.entityId} muted=$muted")
            client.setMute(cfg.serverUrl, cfg.accessToken, cfg.entityId, muted)
                .onFailure { error ->
                    recordErrorForGeneration(
                        gen,
                        "volume_mute failed: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
        }
    }

    private fun enqueueVolumeStep(cfg: HaVolumeConfig, gen: Long, up: Boolean) {
        enqueueMutation {
            if (!isCurrent(gen)) return@enqueueMutation
            client.volumeStep(cfg.serverUrl, cfg.accessToken, cfg.entityId, up)
                .onFailure { error ->
                    recordErrorForGeneration(
                        gen,
                        "volume step failed: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
        }
    }

    private fun enqueueMutation(task: suspend () -> Unit) {
        val result = mutationChannel.trySend(task)
        if (result.isFailure) {
            log("volume mutation dropped: ${result.exceptionOrNull()?.message ?: "closed"}")
        }
    }

    private fun refreshSnapshot(cfg: HaVolumeConfig, gen: Long) {
        val seqAtStart = synchronized(lock) {
            if (generation != gen) return
            streamEventSeq
        }
        scope.launch {
            if (!isCurrent(gen)) return@launch
            client.getEntityState(cfg.serverUrl, cfg.accessToken, cfg.entityId)
                .onSuccess { info ->
                    synchronized(lock) {
                        if (generation != gen) return@onSuccess
                        needsResync = false
                        if (streamEventSeq == seqAtStart) applyInfo(info)
                    }
                }
                .onFailure { error ->
                    recordErrorForGeneration(
                        gen,
                        "Initial state failed: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
        }
    }

    private fun scheduleVolumeSet(cfg: HaVolumeConfig, gen: Long, level: Float) {
        synchronized(lock) {
            if (generation != gen) return
            pendingVolumeJob?.cancel()
            pendingVolumeJob = scope.launch {
                delay(debounceMs)
                enqueueMutation {
                    if (!isCurrent(gen)) return@enqueueMutation
                    log("volume_set entity=${cfg.entityId} level=${"%.2f".format(level)}")
                    client.setVolume(cfg.serverUrl, cfg.accessToken, cfg.entityId, level)
                        .onFailure { error ->
                            recordErrorForGeneration(
                                gen,
                                "volume_set failed: ${error.message ?: error.javaClass.simpleName}"
                            )
                        }
                }
            }
        }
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

    private fun recordErrorForGeneration(gen: Long, message: String) {
        synchronized(lock) {
            if (generation != gen) return
            _state.update { it.copy(lastError = message) }
        }
        log(message)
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
            // Best-effort log: JVM unit tests may run without android.util.Log mocked.
            runCatching { Log.i("AURA_HA_VOL", message) }
        }
    }
}
