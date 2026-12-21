package com.hans.aura.data.ha

import com.hans.aura.data.Prefs
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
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

    private var stream: HaStateStreamHandle? = null
    private var pendingVolumeJob: Job? = null
    private var generation = 0L
    private var streamEventRevision = 0L
    private var levelRevision = 0L
    private var muteRevision = 0L
    private var confirmedLevel: Float? = null
    private var confirmedMuted: Boolean? = null
    private var needsResync = false
    private var pendingStepDelta = 0
    private var stepDrainInFlight = false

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
                stream?.isAlive == true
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
                streamEventRevision = 0L
                levelRevision = 0L
                muteRevision = 0L
                confirmedLevel = null
                confirmedMuted = null
                pendingStepDelta = 0
                stepDrainInFlight = false
                needsResync = false
                _state.value = HaVolumeState(
                    configured = configured,
                    enabled = cfg.enabled,
                    entityId = cfg.entityId,
                    entityName = cfg.entityName,
                    bridgeJellyfinVolume = cfg.bridgeJellyfinVolume
                )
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
            return
        }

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
                                available = if (connected) it.available else false,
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
                        streamEventRevision++
                        levelRevision++
                        muteRevision++
                        needsResync = false
                        applyInfo(info)
                    }
                }
            },
            onEntityRemoved = {
                var removed = false
                synchronized(lock) {
                    if (generation == gen) {
                        streamEventRevision++
                        levelRevision++
                        muteRevision++
                        confirmedLevel = null
                        confirmedMuted = null
                        needsResync = false
                        _state.update {
                            it.copy(
                                available = false,
                                level = null,
                                muted = null,
                                supportsSet = false,
                                supportsStep = false,
                                supportsMute = false
                            )
                        }
                        removed = true
                    }
                }
                if (removed) log("entity removed=${cfg.entityId}")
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

    fun canHandleVolumeStep(): Boolean {
        val snapshot = _state.value
        return isKeyCaptureActive() && snapshot.connected && snapshot.available &&
            (snapshot.supportsSet || snapshot.supportsStep)
    }

    fun canHandleMute(): Boolean {
        val snapshot = _state.value
        return isKeyCaptureActive() && snapshot.connected && snapshot.available &&
            snapshot.supportsMute
    }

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
                levelRevision++
                val revision = levelRevision
                _state.update {
                    it.copy(level = clamped, lastInteractionMs = clockMs())
                }
                scheduleVolumeSet(activeCfg, generation, clamped, revision)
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
                muteRevision++
                val revision = muteRevision
                _state.update {
                    it.copy(muted = target, lastInteractionMs = clockMs())
                }
                enqueueMute(activeCfg, generation, target, revision)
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
                muteRevision++
                val revision = muteRevision
                _state.update {
                    it.copy(muted = muted, lastInteractionMs = clockMs())
                }
                enqueueMute(activeCfg, generation, muted, revision)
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
            pendingStepDelta = 0
            stepDrainInFlight = false
            _state.value = HaVolumeState()
        }
        mutationChannel.close()
        scope.cancel()
    }

    private fun step(direction: Int) {
        var cfg: HaVolumeConfig? = null
        var gen = 0L
        var logMessage: String? = null
        var stepOnlyRefresh = false
        var refreshFromSet = false
        var stepLevelRevision = 0L
        var stepMuteRevision = 0L
        synchronized(lock) {
            val activeCfg = config
            if (!activeCfg.enabled || !isConfigured(activeCfg)) return
            val snapshot = _state.value
            val stepFraction = activeCfg.volumeStepPercent.coerceIn(1, 100) / 100f
            val freshNeeded = needsResync || (!snapshot.connected && snapshot.level != null)
            val now = clockMs()
            if (snapshot.supportsSet && snapshot.level != null && !freshNeeded) {
                val next = (snapshot.level + direction * stepFraction).coerceIn(0f, 1f)
                levelRevision++
                val revision = levelRevision
                _state.update {
                    it.copy(
                        level = next,
                        lastStepDirection = direction,
                        lastInteractionMs = now
                    )
                }
                scheduleVolumeSet(activeCfg, generation, next, revision)
                logMessage =
                    "step dir=$direction optimistic=${"%.2f".format(next)} " +
                        "entity=${activeCfg.entityId}"
            } else if (snapshot.supportsStep) {
                _state.update {
                    it.copy(lastStepDirection = direction, lastInteractionMs = now)
                }
                enqueueVolumeStep(activeCfg, generation, direction)
                if (freshNeeded) {
                    cfg = activeCfg
                    gen = generation
                    stepOnlyRefresh = true
                }
                logMessage =
                    "step dir=$direction via volume_${if (direction > 0) "up" else "down"} " +
                        "entity=${activeCfg.entityId}"
            } else if (snapshot.supportsSet) {
                stepLevelRevision = levelRevision
                stepMuteRevision = muteRevision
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
            val levelSeq = stepLevelRevision
            val muteSeq = stepMuteRevision
            val stepFraction = activeCfg.volumeStepPercent.coerceIn(1, 100) / 100f
            scope.launch {
                if (!isCurrent(gen)) return@launch
                client.getEntityState(activeCfg.serverUrl, activeCfg.accessToken, activeCfg.entityId)
                    .onSuccess { fresh ->
                        var computedNext: Float? = null
                        synchronized(lock) {
                            if (generation != gen) return@onSuccess
                            val hasNewerLevelEvent = levelRevision != levelSeq
                            if (!hasNewerLevelEvent) {
                                applyInfo(fresh, applyMute = muteRevision == muteSeq)
                                needsResync = false
                            }
                            val base = if (hasNewerLevelEvent) _state.value.level else fresh.volumeLevel
                            if (base != null) {
                                val computed = (base + direction * stepFraction).coerceIn(0f, 1f)
                                computedNext = computed
                                levelRevision++
                                val revision = levelRevision
                                _state.update {
                                    it.copy(level = computed, lastStepDirection = direction)
                                }
                                scheduleVolumeSet(activeCfg, gen, computed, revision)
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

    private fun enqueueMute(
        cfg: HaVolumeConfig,
        gen: Long,
        muted: Boolean,
        optimisticRevision: Long
    ) {
        enqueueMutation {
            if (!isCurrent(gen)) return@enqueueMutation
            log("volume_mute entity=${cfg.entityId} muted=$muted")
            var failed = false
            client.setMute(cfg.serverUrl, cfg.accessToken, cfg.entityId, muted)
                .onSuccess {
                    synchronized(lock) {
                        if (generation == gen && muteRevision == optimisticRevision) {
                            confirmedMuted = muted
                        }
                    }
                }
                .onFailure { error ->
                    failed = true
                    recordErrorForGeneration(
                        gen,
                        "volume_mute failed: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
            if (failed) {
                var shouldRefresh = false
                synchronized(lock) {
                    if (generation == gen && muteRevision == optimisticRevision) {
                        _state.update { it.copy(muted = confirmedMuted) }
                        needsResync = true
                        shouldRefresh = true
                    }
                }
                if (shouldRefresh) refreshSnapshot(cfg, gen)
            }
        }
    }

    /**
     * Queue/coalesce step-only volume requests: at most one drain task is
     * queued/running, each task sends one `volume_up`/`volume_down` and then
     * schedules the next only if steps are still pending, bounded by
     * [MAX_PENDING_STEP_CALLS]. Holding Vol+ can no longer grow an unbounded
     * backlog in [mutationChannel].
     */
    private fun enqueueVolumeStep(cfg: HaVolumeConfig, gen: Long, direction: Int) {
        synchronized(lock) {
            if (generation != gen) return
            pendingStepDelta = (pendingStepDelta + direction)
                .coerceIn(-MAX_PENDING_STEP_CALLS, MAX_PENDING_STEP_CALLS)
            if (!stepDrainInFlight) {
                stepDrainInFlight = true
                enqueueStepDrain(cfg, gen)
            }
        }
    }

    private fun enqueueStepDrain(cfg: HaVolumeConfig, gen: Long) {
        enqueueMutation {
            var up = true
            var proceed = false
            synchronized(lock) {
                if (generation != gen) return@enqueueMutation
                if (pendingStepDelta == 0) {
                    stepDrainInFlight = false
                    return@enqueueMutation
                }
                val stepDirection = if (pendingStepDelta > 0) 1 else -1
                pendingStepDelta -= stepDirection
                up = stepDirection > 0
                proceed = true
            }
            if (!proceed) return@enqueueMutation
            var failed = false
            client.volumeStep(cfg.serverUrl, cfg.accessToken, cfg.entityId, up)
                .onFailure { error ->
                    failed = true
                    recordErrorForGeneration(
                        gen,
                        "volume step failed: ${error.message ?: error.javaClass.simpleName}"
                    )
                }
            if (failed) {
                var shouldRefresh = false
                synchronized(lock) {
                    if (generation == gen) {
                        needsResync = true
                        shouldRefresh = true
                    }
                }
                if (shouldRefresh) refreshSnapshot(cfg, gen)
            }
            var scheduleNext = false
            synchronized(lock) {
                if (generation != gen) return@enqueueMutation
                if (pendingStepDelta != 0) {
                    scheduleNext = true
                } else {
                    stepDrainInFlight = false
                }
            }
            if (scheduleNext) enqueueStepDrain(cfg, gen)
        }
    }

    private fun enqueueMutation(task: suspend () -> Unit) {
        val result = mutationChannel.trySend(task)
        if (result.isFailure) {
            log("volume mutation dropped: ${result.exceptionOrNull()?.message ?: "closed"}")
        }
    }

    private fun refreshSnapshot(cfg: HaVolumeConfig, gen: Long) {
        val streamSeqAtStart: Long
        val levelSeqAtStart: Long
        val muteSeqAtStart: Long
        synchronized(lock) {
            if (generation != gen) return
            streamSeqAtStart = streamEventRevision
            levelSeqAtStart = levelRevision
            muteSeqAtStart = muteRevision
        }
        scope.launch {
            if (!isCurrent(gen)) return@launch
            client.getEntityState(cfg.serverUrl, cfg.accessToken, cfg.entityId)
                .onSuccess { info ->
                    synchronized(lock) {
                        if (generation != gen) return@onSuccess
                        if (streamEventRevision == streamSeqAtStart) {
                            applyInfo(
                                info,
                                applyLevel = levelRevision == levelSeqAtStart,
                                applyMute = muteRevision == muteSeqAtStart
                            )
                            needsResync = false
                        }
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

    private fun scheduleVolumeSet(
        cfg: HaVolumeConfig,
        gen: Long,
        level: Float,
        optimisticRevision: Long
    ) {
        synchronized(lock) {
            if (generation != gen) return
            pendingVolumeJob?.cancel()
            pendingVolumeJob = scope.launch {
                delay(debounceMs)
                enqueueMutation {
                    if (!isCurrent(gen)) return@enqueueMutation
                    log("volume_set entity=${cfg.entityId} level=${"%.2f".format(level)}")
                    var failed = false
                    client.setVolume(cfg.serverUrl, cfg.accessToken, cfg.entityId, level)
                        .onSuccess {
                            synchronized(lock) {
                                if (generation == gen && levelRevision == optimisticRevision) {
                                    confirmedLevel = level
                                }
                            }
                        }
                        .onFailure { error ->
                            failed = true
                            recordErrorForGeneration(
                                gen,
                                "volume_set failed: ${error.message ?: error.javaClass.simpleName}"
                            )
                        }
                    if (failed) {
                        var shouldRefresh = false
                        synchronized(lock) {
                            if (generation == gen && levelRevision == optimisticRevision) {
                                _state.update { it.copy(level = confirmedLevel) }
                                needsResync = true
                                shouldRefresh = true
                            }
                        }
                        if (shouldRefresh) refreshSnapshot(cfg, gen)
                    }
                }
            }
        }
    }

    private fun applyInfo(
        info: HaMediaPlayerInfo,
        applyLevel: Boolean = true,
        applyMute: Boolean = true
    ) {
        if (applyLevel) confirmedLevel = info.volumeLevel
        if (applyMute) confirmedMuted = info.isVolumeMuted
        _state.update { current ->
            current.copy(
                connected = current.connected,
                available = info.isAvailable,
                entityId = info.entityId,
                entityName = info.friendlyName.ifBlank { current.entityName },
                level = if (applyLevel) info.volumeLevel else current.level,
                muted = if (applyMute) info.isVolumeMuted else current.muted,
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
        internal const val MAX_PENDING_STEP_CALLS = 16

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
            runCatching { AuraLog.i(AuraTag.HA, message) }
        }
    }
}
