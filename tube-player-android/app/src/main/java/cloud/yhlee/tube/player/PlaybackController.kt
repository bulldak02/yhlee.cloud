package cloud.yhlee.tube.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.data.NewPipeDownloader
import cloud.yhlee.tube.data.YouTubeRepository
import cloud.yhlee.tube.model.AudioStreamOption
import cloud.yhlee.tube.model.PlayerUiState
import cloud.yhlee.tube.model.RepeatMode
import cloud.yhlee.tube.model.SleepTimerMode
import cloud.yhlee.tube.model.SponsorSkipEvent
import cloud.yhlee.tube.model.SubtitleOption
import cloud.yhlee.tube.model.VideoDetails
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.model.VideoStreamOption
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
object PlaybackController {

    private enum class PlaybackTransport {
        DASH,
        HLS,
        PROGRESSIVE_ALT
    }

    private const val STREAM_URL_MAX_AGE_MS = 20 * 60 * 1000L // 20 min before refreshing signed URLs
    private const val MAX_RECOVERY_ATTEMPTS = 4
    private const val HEALTHY_PLAYBACK_RESET_MS = 10_000L

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _playerInstance = MutableStateFlow<ExoPlayer?>(null)
    val playerInstance: StateFlow<ExoPlayer?> = _playerInstance.asStateFlow()

    private val ytDashDataSourceFactory by lazy {
        YoutubeChunkedDataSource.Factory(
            client = NewPipeDownloader.getPlaybackHttpClient(),
            rangeParameterEnabled = true,
            rnParameterEnabled = true
        )
    }

    private val ytProgressiveDataSourceFactory by lazy {
        YoutubeChunkedDataSource.Factory(
            client = NewPipeDownloader.getPlaybackHttpClient(),
            rangeParameterEnabled = false,
            rnParameterEnabled = true
        )
    }

    private val ytHlsDataSourceFactory by lazy {
        YoutubeChunkedDataSource.Factory(
            client = NewPipeDownloader.getPlaybackHttpClient(),
            rangeParameterEnabled = false,
            rnParameterEnabled = false
        )
    }

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var serviceRef: TubePlaybackService? = null

    private var loadJob: Job? = null
    private var recoveryJob: Job? = null
    private var sponsorJob: Job? = null
    private var tickerJob: Job? = null

    private val skippedSegmentUuids = mutableSetOf<String>()
    private var lastSavedHistoryTick = 0L
    private var sleepTimerDeadlineMs = 0L
    private var pendingServiceAction: (() -> Unit)? = null
    private var detailsLoadedAtMs = 0L
    private var recoveryAttempt = 0
    private var currentTransport = PlaybackTransport.DASH
    private var healthyPlaybackSinceMs = 0L
    private var networkCallbackRegistered = false
    private var waitingForNetworkRecovery = false
    private var pendingNetworkRecoveryVideo: VideoItem? = null
    private var pendingNetworkRecoveryPosMs = 0L
    private var lastNetworkAutoRetryAtMs = 0L
    private var networkRecoveryArmedAtMs = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
        registerNetworkCallbackIfNeeded()
        ensureServiceConnected()
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (networkCallbackRegistered) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scope.launch {
                        onNetworkBecameAvailable()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    ) {
                        scope.launch {
                            onNetworkBecameAvailable()
                        }
                    }
                }
            })
            networkCallbackRegistered = true
        }
    }

    private fun isNetworkCurrentlyAvailable(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun onNetworkBecameAvailable() {
        if (!waitingForNetworkRecovery) return
        val video = pendingNetworkRecoveryVideo ?: _uiState.value.currentVideo ?: return
        val now = System.currentTimeMillis()
        if (now - lastNetworkAutoRetryAtMs < 2_500L) return
        lastNetworkAutoRetryAtMs = now
        waitingForNetworkRecovery = false
        val resumePos = pendingNetworkRecoveryPosMs.coerceAtLeast(_uiState.value.positionMs).coerceAtLeast(0L)
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            // Brief settle delay so Android/VPN DNS finishes switching cleanly
            delay(700L)
            NewPipeDownloader.evictIdleConnections()
            recoveryAttempt = 0
            _uiState.update { it.copy(isLoading = true, errorMessage = null, positionMs = resumePos) }
            runWithServiceReady {
                loadAndPrepare(
                    item = video,
                    explicitStartPositionMs = resumePos,
                    forceRefresh = true,
                    transport = currentTransport
                )
            }
        }
    }

    private fun armNetworkRecovery(video: VideoItem, resumePosMs: Long) {
        waitingForNetworkRecovery = true
        pendingNetworkRecoveryVideo = video
        pendingNetworkRecoveryPosMs = resumePosMs.coerceAtLeast(0L)
        val now = System.currentTimeMillis()
        lastNetworkAutoRetryAtMs = now
        if (networkRecoveryArmedAtMs == 0L) {
            networkRecoveryArmedAtMs = now
        }
    }

    private fun clearNetworkRecovery() {
        waitingForNetworkRecovery = false
        pendingNetworkRecoveryVideo = null
        pendingNetworkRecoveryPosMs = 0L
        networkRecoveryArmedAtMs = 0L
    }

    fun ensureServiceConnected() {
        val existingController = mediaController
        if (serviceRef != null && _playerInstance.value != null && existingController?.isConnected == true) {
            return
        }

        // Release any stale/disconnected MediaController before reconnecting
        controllerFuture?.let { future ->
            if (future.isDone) {
                runCatching { MediaController.releaseFuture(future) }
            }
        }
        controllerFuture = null
        mediaController = null

        val sessionToken = SessionToken(
            appContext,
            ComponentName(appContext, TubePlaybackService::class.java)
        )
        val future = MediaController.Builder(appContext, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching {
                    mediaController = future.get()
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    private fun runWithServiceReady(action: () -> Unit) {
        if (_playerInstance.value != null && serviceRef != null) {
            action()
            return
        }
        pendingServiceAction = action
        ensureServiceConnected()
        val intent = Intent(appContext, TubePlaybackService::class.java)
        runCatching { appContext.startService(intent) }
    }

    internal fun attachService(service: TubePlaybackService, player: ExoPlayer) {
        serviceRef = service
        _playerInstance.value = player
        player.addListener(exoListener)
        startTicker()
        val pending = pendingServiceAction
        pendingServiceAction = null
        pending?.invoke()
    }

    internal fun detachService(service: TubePlaybackService) {
        if (serviceRef == service) {
            _playerInstance.value?.removeListener(exoListener)
            serviceRef = null
            _playerInstance.value = null
            tickerJob?.cancel()
            tickerJob = null
            controllerFuture?.let { future ->
                runCatching { MediaController.releaseFuture(future) }
            }
            controllerFuture = null
            mediaController = null
            _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
        }
    }

    private val exoListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (!isPlaying) {
                persistCurrentPosition()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = _playerInstance.value
            val dur = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: _uiState.value.durationMs
            _uiState.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = dur
                )
            }
            if (playbackState == Player.STATE_ENDED) {
                handlePlaybackEnded()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val state = _uiState.value
            val currentVideo = state.currentVideo
            val httpCode = extractHttpStatusCode(error)
            val isRecoverable = httpCode != null || error.errorCode in RECOVERABLE_ERROR_CODES

            if (currentVideo != null && isRecoverable && recoveryAttempt < MAX_RECOVERY_ATTEMPTS) {
                val attempt = ++recoveryAttempt
                healthyPlaybackSinceMs = 0L
                val resumePos = (_playerInstance.value?.currentPosition ?: state.positionMs).coerceAtLeast(0L)
                val cachedDetails = state.details
                val hasHls = !cachedDetails?.hlsUrl.isNullOrBlank()
                val sessionAgeMs = if (detailsLoadedAtMs > 0L) {
                    System.currentTimeMillis() - detailsLoadedAtMs
                } else {
                    Long.MAX_VALUE
                }

                _uiState.update {
                    it.copy(
                        isLoading = true,
                        isBuffering = true,
                        isPlaying = false,
                        errorMessage = null,
                        positionMs = resumePos
                    )
                }

                recoveryJob?.cancel()
                recoveryJob = scope.launch {
                    NewPipeDownloader.evictIdleConnections()
                    when (attempt) {
                        1 -> {
                            // If stream failed immediately right after loading and VisionOS HLS is
                            // already available, switch straight to HLS (~0.2s). Otherwise refresh
                            // the YouTube visitorData session cleanly at the exact playback position.
                            if (currentTransport == PlaybackTransport.DASH &&
                                cachedDetails != null &&
                                hasHls &&
                                sessionAgeMs < 25_000L
                            ) {
                                currentTransport = PlaybackTransport.HLS
                                delay(150L)
                                _uiState.update { it.copy(isLoading = false, errorMessage = null) }
                                prepareExoPlayer(
                                    details = cachedDetails,
                                    quality = state.selectedQuality,
                                    audio = state.selectedAudio,
                                    subtitle = state.selectedSubtitle,
                                    audioOnly = state.audioOnly,
                                    startPositionMs = resumePos,
                                    playWhenReady = true,
                                    transport = PlaybackTransport.HLS
                                )
                            } else {
                                delay(250L)
                                loadAndPrepare(
                                    item = currentVideo,
                                    explicitStartPositionMs = resumePos,
                                    forceRefresh = true,
                                    transport = currentTransport
                                )
                            }
                        }
                        2 -> {
                            if (currentTransport != PlaybackTransport.HLS &&
                                cachedDetails != null &&
                                hasHls &&
                                sessionAgeMs < 25_000L
                            ) {
                                currentTransport = PlaybackTransport.HLS
                                delay(200L)
                                _uiState.update { it.copy(isLoading = false, errorMessage = null) }
                                prepareExoPlayer(
                                    details = cachedDetails,
                                    quality = state.selectedQuality,
                                    audio = state.selectedAudio,
                                    subtitle = state.selectedSubtitle,
                                    audioOnly = state.audioOnly,
                                    startPositionMs = resumePos,
                                    playWhenReady = true,
                                    transport = PlaybackTransport.HLS
                                )
                            } else {
                                delay(450L)
                                val nextTransport = if (hasHls) {
                                    PlaybackTransport.HLS
                                } else {
                                    PlaybackTransport.PROGRESSIVE_ALT
                                }
                                loadAndPrepare(
                                    item = currentVideo,
                                    explicitStartPositionMs = resumePos,
                                    forceRefresh = true,
                                    transport = nextTransport
                                )
                            }
                        }
                        3 -> {
                            delay(800L)
                            val nextTransport = if (currentTransport == PlaybackTransport.HLS) {
                                PlaybackTransport.DASH
                            } else if (hasHls) {
                                PlaybackTransport.HLS
                            } else {
                                PlaybackTransport.DASH
                            }
                            loadAndPrepare(
                                item = currentVideo,
                                explicitStartPositionMs = resumePos,
                                forceRefresh = true,
                                transport = nextTransport
                            )
                        }
                        else -> {
                            delay(1_200L)
                            loadAndPrepare(
                                item = currentVideo,
                                explicitStartPositionMs = resumePos,
                                forceRefresh = true,
                                transport = PlaybackTransport.PROGRESSIVE_ALT
                            )
                        }
                    }
                }
                return
            }

            val isNetworkDrop = httpCode == null && isTransientNetworkError(error)
            if (isNetworkDrop && currentVideo != null) {
                val resumePos = (_playerInstance.value?.currentPosition ?: state.positionMs).coerceAtLeast(0L)
                armNetworkRecovery(currentVideo, resumePos)
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    isBuffering = false,
                    isPlaying = false,
                    errorMessage = if (isNetworkDrop) {
                        "네트워크 연결이 일시 끊어졌습니다. 연결이 복구되면 자동으로 이어서 재생합니다."
                    } else {
                        formatPlaybackErrorMessage(error, httpCode)
                    }
                )
            }
        }
    }

    fun playVideo(
        item: VideoItem,
        queue: List<VideoItem>? = null,
        expandPlayer: Boolean = true
    ) {
        val currentQueue = queue?.takeIf { it.isNotEmpty() } ?: buildList {
            val existing = _uiState.value.queue
            if (existing.any { it.videoId == item.videoId }) {
                addAll(existing)
            } else {
                add(item)
                addAll(existing.filterNot { it.videoId == item.videoId })
            }
        }
        val index = currentQueue.indexOfFirst { it.videoId == item.videoId }.coerceAtLeast(0)
        val defaultAudioOnly = TubeApplication.instance.settingsStore.current.defaultAudioOnly

        recoveryJob?.cancel()
        recoveryAttempt = 0
        currentTransport = PlaybackTransport.DASH
        healthyPlaybackSinceMs = 0L
        clearNetworkRecovery()

        _uiState.update {
            it.copy(
                currentVideo = item,
                isLoading = true,
                errorMessage = null,
                isExpanded = if (expandPlayer) true else it.isExpanded,
                audioOnly = if (it.currentVideo == null) defaultAudioOnly else it.audioOnly,
                queue = currentQueue,
                currentQueueIndex = index,
                sponsorSegments = emptyList(),
                lastSkipEvent = null,
                positionMs = 0L,
                durationMs = (item.durationSec.coerceAtLeast(0L)) * 1000L
            )
        }

        runWithServiceReady {
            loadAndPrepare(item)
        }
    }

    fun playUrl(urlOrId: String, expandPlayer: Boolean = true) {
        val vid = YouTubeRepository.extractVideoId(urlOrId) ?: urlOrId
        val placeholder = VideoItem(
            videoId = vid,
            url = if (urlOrId.startsWith("http")) urlOrId else "https://www.youtube.com/watch?v=$vid",
            title = "불러오는 중...",
            uploaderName = ""
        )
        playVideo(placeholder, queue = listOf(placeholder), expandPlayer = expandPlayer)
    }

    fun addToQueue(item: VideoItem) {
        _uiState.update { state ->
            if (state.queue.any { it.videoId == item.videoId }) {
                state
            } else {
                state.copy(queue = state.queue + item)
            }
        }
    }

    fun removeFromQueue(videoId: String) {
        _uiState.update { state ->
            val updated = state.queue.filterNot { it.videoId == videoId }
            val currentId = state.currentVideo?.videoId
            val newIdx = updated.indexOfFirst { it.videoId == currentId }
            state.copy(queue = updated, currentQueueIndex = newIdx)
        }
    }

    private fun loadAndPrepare(
        item: VideoItem,
        explicitStartPositionMs: Long? = null,
        forceRefresh: Boolean = false,
        transport: PlaybackTransport = PlaybackTransport.DASH
    ) {
        loadJob?.cancel()
        sponsorJob?.cancel()
        skippedSegmentUuids.clear()
        currentTransport = transport

        loadJob = scope.launch {
            val app = TubeApplication.instance
            val retryDelaysMs = longArrayOf(1_200L, 2_500L, 4_500L)
            var result: Result<VideoDetails>? = null

            for (attemptIdx in 0..retryDelaysMs.size) {
                val attemptResult = runCatching {
                    app.repository.getVideoDetails(
                        urlOrId = item.url.ifBlank { item.videoId },
                        forceRefresh = forceRefresh || attemptIdx > 0
                    )
                }
                result = attemptResult
                if (attemptResult.isSuccess) break

                val err = attemptResult.exceptionOrNull()
                val isNetErr = isTransientNetworkError(err)
                if (!isNetErr || attemptIdx >= retryDelaysMs.size) break

                NewPipeDownloader.evictIdleConnections()
                delay(retryDelaysMs[attemptIdx])
            }

            val finalResult = result ?: return@launch
            finalResult.onFailure { err ->
                val isNetErr = isTransientNetworkError(err)
                if (isNetErr) {
                    val resumePos = (explicitStartPositionMs ?: _uiState.value.positionMs).coerceAtLeast(0L)
                    armNetworkRecovery(item, resumePos)
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isBuffering = false,
                        isPlaying = false,
                        errorMessage = if (isNetErr) {
                            "네트워크 연결이 일시 끊어졌습니다. 연결이 복구되면 자동으로 이어서 재생합니다."
                        } else {
                            "영상을 불러오지 못했습니다: ${err.localizedMessage ?: err.javaClass.simpleName}"
                        }
                    )
                }
                return@launch
            }

            clearNetworkRecovery()
            val details = finalResult.getOrThrow()
            detailsLoadedAtMs = System.currentTimeMillis()
            val updatedItem = details.toVideoItem()
            val settings = app.settingsStore.current

            val prevQualityHeight = _uiState.value.selectedQuality?.height?.takeIf { it > 0 }
            val selectedQuality = pickPreferredQuality(
                details.videoStreams,
                prevQualityHeight ?: settings.defaultMaxHeight
            )
            val prevAudioTrackId = _uiState.value.selectedAudio
                ?.takeIf { _uiState.value.details?.videoId == details.videoId }
                ?.trackId
                ?.takeIf { it.isNotBlank() }
            val selectedAudio = prevAudioTrackId?.let { tid ->
                details.audioStreams.firstOrNull { it.trackId == tid }
            } ?: pickPreferredAudio(details.audioStreams, settings.preferKoreanAudioDub)
            val resumeMs = when {
                details.isLive -> 0L
                explicitStartPositionMs != null -> explicitStartPositionMs.coerceAtLeast(0L)
                settings.resumePlayback -> app.database.getSavedPositionMs(details.videoId)
                else -> 0L
            }

            // Record in watch history
            app.database.recordWatch(updatedItem, resumeMs)

            // Sync queue item metadata with resolved details
            _uiState.update { state ->
                val newQueue = state.queue.map { q ->
                    if (q.videoId == updatedItem.videoId || q.url == item.url) updatedItem else q
                }
                state.copy(
                    currentVideo = updatedItem,
                    details = details,
                    isLoading = false,
                    errorMessage = null,
                    selectedQuality = selectedQuality,
                    selectedAudio = selectedAudio,
                    selectedSubtitle = if (state.details?.videoId == details.videoId) state.selectedSubtitle else null,
                    positionMs = resumeMs,
                    durationMs = (details.durationSec.coerceAtLeast(0L)) * 1000L,
                    queue = newQueue
                )
            }

            prepareExoPlayer(
                details = details,
                quality = selectedQuality,
                audio = selectedAudio,
                subtitle = _uiState.value.selectedSubtitle,
                audioOnly = _uiState.value.audioOnly,
                startPositionMs = resumeMs,
                playWhenReady = true,
                transport = transport
            )

            // Fetch SponsorBlock segments asynchronously
            val categories = settings.enabledSponsorCategories()
            if (categories.isNotEmpty() && !details.isLive) {
                sponsorJob = scope.launch {
                    val segments = app.sponsorBlockClient.fetchSegments(details.videoId, categories)
                    if (_uiState.value.details?.videoId == details.videoId) {
                        _uiState.update { it.copy(sponsorSegments = segments) }
                    }
                }
            }
        }
    }

    private fun prepareExoPlayer(
        details: VideoDetails,
        quality: VideoStreamOption?,
        audio: AudioStreamOption?,
        subtitle: SubtitleOption?,
        audioOnly: Boolean,
        startPositionMs: Long,
        playWhenReady: Boolean,
        transport: PlaybackTransport = currentTransport
    ) {
        val player = _playerInstance.value
        if (player == null) {
            runWithServiceReady {
                prepareExoPlayer(details, quality, audio, subtitle, audioOnly, startPositionMs, playWhenReady, transport)
            }
            return
        }

        val effectiveTransport = if (transport == PlaybackTransport.HLS && details.hlsUrl.isNullOrBlank()) {
            PlaybackTransport.DASH
        } else {
            transport
        }
        currentTransport = effectiveTransport

        val metadata = MediaMetadata.Builder()
            .setTitle(details.title)
            .setArtist(details.uploaderName)
            .apply {
                if (details.thumbnailUrl.isNotBlank()) {
                    setArtworkUri(Uri.parse(details.thumbnailUrl))
                }
            }
            .build()

        val mediaSource = buildMediaSource(
            details = details,
            quality = quality,
            audio = audio,
            subtitle = subtitle,
            audioOnly = audioOnly,
            metadata = metadata,
            transport = effectiveTransport
        )
        if (mediaSource == null) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "재생 가능한 스트림을 찾지 못했습니다."
                )
            }
            return
        }

        val useHlsTrackRules = effectiveTransport == PlaybackTransport.HLS ||
            (details.isLive && !details.hlsUrl.isNullOrBlank()) ||
            (details.videoStreams.isEmpty() && details.audioStreams.isEmpty() && !details.hlsUrl.isNullOrBlank())
        val trackParamsBuilder = player.trackSelectionParameters.buildUpon()
        if (useHlsTrackRules) {
            trackParamsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
            if (!audioOnly && quality != null && quality.height > 0) {
                trackParamsBuilder.setMaxVideoSize(Int.MAX_VALUE, quality.height)
            } else {
                trackParamsBuilder.clearVideoSizeConstraints()
            }
            val preferredLang = audio?.locale?.takeIf { it.isNotBlank() }
                ?: if (TubeApplication.instance.settingsStore.current.preferKoreanAudioDub) "ko" else null
            trackParamsBuilder.setPreferredAudioLanguage(preferredLang)
        } else {
            trackParamsBuilder
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                .clearVideoSizeConstraints()
                .setPreferredAudioLanguage(null)
        }
        player.trackSelectionParameters = trackParamsBuilder.build()

        player.stop()
        player.setMediaSource(mediaSource)
        player.playbackParameters = PlaybackParameters(_uiState.value.playbackSpeed)
        if (startPositionMs > 0L && !details.isLive) {
            player.seekTo(startPositionMs)
        }
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    private fun buildMediaSource(
        details: VideoDetails,
        quality: VideoStreamOption?,
        audio: AudioStreamOption?,
        subtitle: SubtitleOption?,
        audioOnly: Boolean,
        metadata: MediaMetadata,
        transport: PlaybackTransport = PlaybackTransport.DASH
    ): MediaSource? {
        val primaryAudio: AudioStreamOption? = audio ?: details.audioStreams.firstOrNull()
        val bestAudio: AudioStreamOption? = if (transport == PlaybackTransport.PROGRESSIVE_ALT) {
            pickAlternateAudio(details, primaryAudio) ?: primaryAudio
        } else {
            primaryAudio
        }

        // Live HLS stream or explicit VisionOS HLS fallback (immune to /videoplayback 403)
        if ((details.isLive || transport == PlaybackTransport.HLS) && !details.hlsUrl.isNullOrBlank()) {
            val hlsItem = MediaItem.Builder()
                .setUri(details.hlsUrl)
                .setMediaMetadata(metadata)
                .build()
            val hlsSource = HlsMediaSource.Factory(ytHlsDataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(hlsItem)

            if (subtitle != null && !audioOnly && !details.isLive) {
                val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
                    .setMimeType(subtitle.mimeType)
                    .setLanguage(subtitle.languageTag)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
                val subSource = SingleSampleMediaSource.Factory(ytHlsDataSourceFactory)
                    .createMediaSource(subConfig, C.TIME_UNSET)
                return MergingMediaSource(hlsSource, subSource)
            }
            return hlsSource
        }

        val allowDash = transport != PlaybackTransport.PROGRESSIVE_ALT
        val sources = mutableListOf<MediaSource>()

        if (audioOnly && bestAudio != null) {
            sources += buildAdaptiveMediaSource(
                url = bestAudio.url,
                deliveryMethod = bestAudio.deliveryMethod,
                itagItem = bestAudio.itagItem,
                durationSec = details.durationSec,
                useDashCreator = allowDash,
                metadata = metadata
            )
        } else {
            val chosenVideo = quality ?: details.videoStreams.firstOrNull()
            if (chosenVideo != null) {
                sources += buildAdaptiveMediaSource(
                    url = chosenVideo.url,
                    deliveryMethod = chosenVideo.deliveryMethod,
                    itagItem = chosenVideo.itagItem,
                    durationSec = details.durationSec,
                    useDashCreator = allowDash && chosenVideo.isVideoOnly,
                    metadata = metadata
                )

                if (chosenVideo.isVideoOnly && bestAudio != null) {
                    sources += buildAdaptiveMediaSource(
                        url = bestAudio.url,
                        deliveryMethod = bestAudio.deliveryMethod,
                        itagItem = bestAudio.itagItem,
                        durationSec = details.durationSec,
                        useDashCreator = allowDash,
                        metadata = null
                    )
                }
            } else if (bestAudio != null) {
                sources += buildAdaptiveMediaSource(
                    url = bestAudio.url,
                    deliveryMethod = bestAudio.deliveryMethod,
                    itagItem = bestAudio.itagItem,
                    durationSec = details.durationSec,
                    useDashCreator = allowDash,
                    metadata = metadata
                )
            } else if (!details.hlsUrl.isNullOrBlank()) {
                val hlsItem = MediaItem.Builder()
                    .setUri(details.hlsUrl)
                    .setMediaMetadata(metadata)
                    .build()
                return HlsMediaSource.Factory(ytHlsDataSourceFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(hlsItem)
            }
        }

        if (sources.isEmpty()) return null

        if (subtitle != null && !audioOnly) {
            val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
                .setMimeType(subtitle.mimeType)
                .setLanguage(subtitle.languageTag)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            sources += SingleSampleMediaSource.Factory(ytHlsDataSourceFactory)
                .createMediaSource(subConfig, C.TIME_UNSET)
        }

        return if (sources.size == 1) {
            sources.first()
        } else {
            MergingMediaSource(*sources.toTypedArray())
        }
    }

    /**
     * Converts YouTube adaptive streams into in-memory DASH MPDs using NewPipeExtractor's
     * manifest creators so ExoPlayer fetches tiny chunked `&range=` segments instead of
     * opening throttled full-file HTTP streams.
     */
    private fun buildAdaptiveMediaSource(
        url: String,
        deliveryMethod: DeliveryMethod,
        itagItem: ItagItem?,
        durationSec: Long,
        useDashCreator: Boolean,
        metadata: MediaMetadata?
    ): MediaSource {
        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .apply { if (metadata != null) setMediaMetadata(metadata) }
            .build()

        when (deliveryMethod) {
            DeliveryMethod.HLS -> {
                return HlsMediaSource.Factory(ytHlsDataSourceFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem)
            }
            DeliveryMethod.DASH -> {
                if (useDashCreator && itagItem != null) {
                    val dashSource = runCatching {
                        val mpd = YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(
                            url,
                            itagItem,
                            durationSec.coerceAtLeast(0L)
                        )
                        val manifest = DashManifestParser().parse(
                            Uri.parse(url),
                            mpd.byteInputStream(Charsets.UTF_8)
                        )
                        DashMediaSource.Factory(ytDashDataSourceFactory)
                            .createMediaSource(manifest, mediaItem)
                    }.getOrNull()
                    if (dashSource != null) return dashSource
                }
            }
            DeliveryMethod.PROGRESSIVE_HTTP -> {
                if (useDashCreator && itagItem != null) {
                    val dashSource = runCatching {
                        val mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(
                            url,
                            itagItem,
                            durationSec.coerceAtLeast(0L)
                        )
                        val manifest = DashManifestParser().parse(
                            Uri.parse(url),
                            mpd.byteInputStream(Charsets.UTF_8)
                        )
                        DashMediaSource.Factory(ytDashDataSourceFactory)
                            .createMediaSource(manifest, mediaItem)
                    }.getOrNull()
                    if (dashSource != null) return dashSource
                }
            }
            else -> Unit
        }

        // Progressive fallback MUST use rangeParameterEnabled = false (Range: header) per NewPipe
        return ProgressiveMediaSource.Factory(ytProgressiveDataSourceFactory)
            .setContinueLoadingCheckIntervalBytes(512 * 1024)
            .createMediaSource(mediaItem)
    }

    private fun pickAlternateAudio(
        details: VideoDetails,
        primary: AudioStreamOption?
    ): AudioStreamOption? {
        if (primary == null || details.fallbackAudioStreams.isEmpty()) return primary
        val sameTrackCandidates = details.fallbackAudioStreams.filter { opt ->
            opt.url != primary.url && (
                (primary.trackId.isNotBlank() && opt.trackId == primary.trackId) ||
                    (primary.trackId.isBlank() && opt.locale.equals(primary.locale, ignoreCase = true) && opt.isOriginal == primary.isOriginal)
                )
        }
        return sameTrackCandidates.firstOrNull { it.mimeType != primary.mimeType }
            ?: sameTrackCandidates.firstOrNull()
            ?: details.fallbackAudioStreams.firstOrNull { it.url != primary.url && it.mimeType != primary.mimeType }
            ?: primary
    }

    private fun isTransientNetworkError(error: Throwable?): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is UnknownHostException ||
                cur is SocketTimeoutException ||
                cur is ConnectException ||
                cur is NoRouteToHostException ||
                cur is SocketException
            ) {
                return true
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("No address associated", ignoreCase = true) ||
                msg.contains("Failed to connect", ignoreCase = true) ||
                msg.contains("Network is unreachable", ignoreCase = true) ||
                msg.contains("Software caused connection abort", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun extractHttpStatusCode(error: Throwable?): Int? {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
            depth++
        }
        return null
    }

    private fun formatPlaybackErrorMessage(error: PlaybackException, httpCode: Int?): String = when (httpCode) {
        403 -> "재생 오류 (HTTP 403): YouTube 서버가 스트림 요청을 거부했습니다. VPN 사용 중이면 잠시 끄거나 '다시 시도'를 눌러 보세요."
        429 -> "재생 오류 (HTTP 429): 요청이 많아 일시 제한되었습니다. 잠시 후 '다시 시도'를 눌러 보세요."
        404, 410 -> "재생 오류 (HTTP $httpCode): 스트림 주소가 만료되었습니다. '다시 시도'를 눌러 새로 불러오세요."
        in 400..599 -> "재생 오류 (HTTP $httpCode): 네트워크 상태를 확인하고 다시 시도해 보세요."
        else -> "재생 오류 (${error.errorCodeName}): 다시 시도하거나 화질을 변경해 보세요."
    }

    private val RECOVERABLE_ERROR_CODES = setOf(
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
    )

    private fun pickPreferredQuality(
        streams: List<VideoStreamOption>,
        maxHeight: Int
    ): VideoStreamOption? {
        if (streams.isEmpty()) return null
        val fitting = streams.filter { it.height in 1..maxHeight }
        return fitting.firstOrNull() ?: streams.lastOrNull()
    }

    private fun pickPreferredAudio(
        streams: List<AudioStreamOption>,
        preferKoreanDub: Boolean
    ): AudioStreamOption? {
        if (streams.isEmpty()) return null
        if (preferKoreanDub) {
            val korean = streams.firstOrNull { opt ->
                opt.trackType != "DESCRIPTIVE" && (
                    opt.locale.startsWith("ko", ignoreCase = true) ||
                        opt.trackName.contains("한국어") ||
                        opt.trackName.contains("korean", ignoreCase = true)
                    )
            }
            if (korean != null) return korean
        }
        return streams.firstOrNull()
    }

    // ---- Playback Controls ----

    fun togglePlayPause() {
        val player = _playerInstance.value
        val state = _uiState.value

        // If Android reclaimed the background service while paused, restart and resume seamlessly!
        if (player == null) {
            val current = state.currentVideo ?: return
            val resumePos = state.positionMs.coerceAtLeast(0L)
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            runWithServiceReady {
                resumeAfterServiceRestart(current, state, resumePos)
            }
            return
        }

        if (player.isPlaying) {
            player.pause()
            return
        }

        // If player is in error state, force a fresh stream reload rather than reusing broken URLs
        if (player.playerError != null) {
            retryCurrent()
            return
        }

        // Player exists but is IDLE or empty -> reload & resume at saved position
        if (player.playbackState == Player.STATE_IDLE ||
            player.mediaItemCount == 0
        ) {
            val current = state.currentVideo ?: return
            val resumePos = state.positionMs.coerceAtLeast(0L)
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            resumeAfterServiceRestart(current, state, resumePos)
            return
        }

        // If paused for a long time (>20 min), refresh YouTube signed stream URL proactively
        val current = state.currentVideo
        if (current != null &&
            detailsLoadedAtMs > 0L &&
            System.currentTimeMillis() - detailsLoadedAtMs > STREAM_URL_MAX_AGE_MS
        ) {
            val resumePos = player.currentPosition.takeIf { it > 0L } ?: state.positionMs
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            loadAndPrepare(current, explicitStartPositionMs = resumePos, forceRefresh = true)
            return
        }

        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0L)
        }
        player.playWhenReady = true
        player.play()
    }

    private fun resumeAfterServiceRestart(
        current: VideoItem,
        state: PlayerUiState,
        resumePos: Long
    ) {
        val cachedDetails = state.details
        val isCacheFresh = cachedDetails != null &&
            detailsLoadedAtMs > 0L &&
            (System.currentTimeMillis() - detailsLoadedAtMs) < STREAM_URL_MAX_AGE_MS

        if (isCacheFresh && cachedDetails != null) {
            _uiState.update { it.copy(isLoading = false, errorMessage = null) }
            prepareExoPlayer(
                details = cachedDetails,
                quality = state.selectedQuality,
                audio = state.selectedAudio,
                subtitle = state.selectedSubtitle,
                audioOnly = state.audioOnly,
                startPositionMs = resumePos,
                playWhenReady = true
            )
        } else {
            loadAndPrepare(current, explicitStartPositionMs = resumePos)
        }
    }

    fun pause() {
        _playerInstance.value?.pause()
    }

    fun play() {
        val player = _playerInstance.value
        if (player == null || player.playbackState == Player.STATE_IDLE || player.mediaItemCount == 0) {
            togglePlayPause()
        } else {
            player.playWhenReady = true
            player.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val state = _uiState.value
        val player = _playerInstance.value
        val maxDur = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }
            ?: state.durationMs.takeIf { it > 0L }
            ?: Long.MAX_VALUE
        val clamped = positionMs.coerceIn(0L, maxDur)
        _uiState.update { it.copy(positionMs = clamped) }
        if (player != null && player.mediaItemCount > 0) {
            player.seekTo(clamped)
        }
    }

    fun seekBy(deltaMs: Long) {
        val base = _playerInstance.value?.currentPosition?.takeIf { it >= 0L } ?: _uiState.value.positionMs
        seekTo(base + deltaMs)
    }

    fun selectQuality(option: VideoStreamOption) {
        val details = _uiState.value.details ?: return
        val pos = _playerInstance.value?.currentPosition ?: _uiState.value.positionMs
        val wasPlaying = _playerInstance.value?.playWhenReady ?: true
        recoveryJob?.cancel()
        recoveryAttempt = 0
        _uiState.update { it.copy(selectedQuality = option, audioOnly = false, errorMessage = null) }
        prepareExoPlayer(details, option, _uiState.value.selectedAudio, _uiState.value.selectedSubtitle, false, pos, wasPlaying)
    }

    fun selectAudioTrack(option: AudioStreamOption) {
        val details = _uiState.value.details ?: return
        val pos = _playerInstance.value?.currentPosition ?: _uiState.value.positionMs
        val wasPlaying = _playerInstance.value?.playWhenReady ?: true
        recoveryJob?.cancel()
        recoveryAttempt = 0
        _uiState.update { it.copy(selectedAudio = option, errorMessage = null) }
        prepareExoPlayer(details, _uiState.value.selectedQuality, option, _uiState.value.selectedSubtitle, _uiState.value.audioOnly, pos, wasPlaying)
    }

    fun selectSubtitle(option: SubtitleOption?) {
        val details = _uiState.value.details ?: return
        val pos = _playerInstance.value?.currentPosition ?: _uiState.value.positionMs
        val wasPlaying = _playerInstance.value?.playWhenReady ?: true
        _uiState.update { it.copy(selectedSubtitle = option) }
        prepareExoPlayer(details, _uiState.value.selectedQuality, _uiState.value.selectedAudio, option, _uiState.value.audioOnly, pos, wasPlaying)
    }

    fun setAudioOnly(enabled: Boolean) {
        val details = _uiState.value.details
        recoveryJob?.cancel()
        recoveryAttempt = 0
        _uiState.update { it.copy(audioOnly = enabled, errorMessage = null) }
        if (details != null) {
            val pos = _playerInstance.value?.currentPosition ?: _uiState.value.positionMs
            val wasPlaying = _playerInstance.value?.playWhenReady ?: true
            prepareExoPlayer(details, _uiState.value.selectedQuality, _uiState.value.selectedAudio, _uiState.value.selectedSubtitle, enabled, pos, wasPlaying)
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 3.0f)
        _uiState.update { it.copy(playbackSpeed = clamped) }
        _playerInstance.value?.playbackParameters = PlaybackParameters(clamped)
    }

    fun cycleRepeatMode() {
        val next = when (_uiState.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.OFF
        }
        _uiState.update { it.copy(repeatMode = next) }
    }

    fun undoLastSponsorSkip() {
        val event = _uiState.value.lastSkipEvent ?: return
        skippedSegmentUuids.add(event.segment.uuid)
        seekTo(event.previousPositionMs)
        _uiState.update { it.copy(lastSkipEvent = null) }
    }

    fun dismissSkipBanner() {
        _uiState.update { it.copy(lastSkipEvent = null) }
    }

    fun retryCurrent() {
        val cur = _uiState.value.currentVideo ?: return
        val pos = _uiState.value.positionMs.coerceAtLeast(0L)
        recoveryJob?.cancel()
        recoveryAttempt = 0
        currentTransport = PlaybackTransport.DASH
        healthyPlaybackSinceMs = 0L
        clearNetworkRecovery()
        NewPipeDownloader.evictIdleConnections()
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        runWithServiceReady {
            loadAndPrepare(cur, explicitStartPositionMs = pos, forceRefresh = true, transport = PlaybackTransport.DASH)
        }
    }

    fun hasNext(): Boolean {
        val state = _uiState.value
        return (state.currentQueueIndex in 0 until state.queue.lastIndex) ||
            (state.details?.relatedVideos?.isNotEmpty() == true) ||
            (state.repeatMode == RepeatMode.ALL && state.queue.isNotEmpty())
    }

    fun hasPrevious(): Boolean {
        val state = _uiState.value
        return state.currentQueueIndex > 0 || state.positionMs > 4_000L
    }

    fun playNext(): Boolean {
        val state = _uiState.value
        val nextIdx = state.currentQueueIndex + 1
        if (nextIdx in state.queue.indices) {
            playVideo(state.queue[nextIdx], queue = state.queue, expandPlayer = state.isExpanded)
            return true
        }
        if (state.repeatMode == RepeatMode.ALL && state.queue.isNotEmpty()) {
            playVideo(state.queue.first(), queue = state.queue, expandPlayer = state.isExpanded)
            return true
        }
        val related = state.details?.relatedVideos?.firstOrNull { rel ->
            rel.videoId != state.currentVideo?.videoId
        }
        if (related != null) {
            playVideo(related, queue = state.queue + related, expandPlayer = state.isExpanded)
            return true
        }
        return false
    }

    fun playPrevious(): Boolean {
        val player = _playerInstance.value
        val curPos = player?.currentPosition ?: _uiState.value.positionMs
        if (curPos > 4_000L) {
            seekTo(0L)
            return true
        }
        val state = _uiState.value
        val prevIdx = state.currentQueueIndex - 1
        if (prevIdx in state.queue.indices) {
            playVideo(state.queue[prevIdx], queue = state.queue, expandPlayer = state.isExpanded)
            return true
        }
        return false
    }

    private fun handlePlaybackEnded() {
        val state = _uiState.value
        persistCurrentPosition()

        if (state.sleepTimerMode == SleepTimerMode.END_OF_VIDEO) {
            cancelSleepTimer()
            _playerInstance.value?.pause()
            return
        }

        if (state.repeatMode == RepeatMode.ONE) {
            seekTo(0L)
            play()
            return
        }

        if (TubeApplication.instance.settingsStore.current.autoPlayNext) {
            playNext()
        }
    }

    // ---- Sleep Timer ----

    fun setSleepTimerMinutes(minutes: Int) {
        if (minutes <= 0) {
            cancelSleepTimer()
            return
        }
        val durationMs = minutes * 60_000L
        sleepTimerDeadlineMs = System.currentTimeMillis() + durationMs
        _uiState.update {
            it.copy(
                sleepTimerMode = SleepTimerMode.DURATION,
                sleepTimerRemainingMs = durationMs
            )
        }
    }

    fun setSleepTimerEndOfVideo() {
        sleepTimerDeadlineMs = 0L
        _uiState.update {
            it.copy(
                sleepTimerMode = SleepTimerMode.END_OF_VIDEO,
                sleepTimerRemainingMs = 0L
            )
        }
    }

    fun cancelSleepTimer() {
        sleepTimerDeadlineMs = 0L
        _uiState.update {
            it.copy(
                sleepTimerMode = SleepTimerMode.OFF,
                sleepTimerRemainingMs = 0L
            )
        }
    }

    // ---- UI State Helpers ----

    fun setExpanded(expanded: Boolean) {
        _uiState.update { it.copy(isExpanded = expanded) }
    }

    fun setFullscreen(fullscreen: Boolean) {
        _uiState.update { it.copy(isFullscreen = fullscreen) }
    }

    fun stopAndClearPlayer() {
        persistCurrentPosition()
        stopFloatingPopup()
        loadJob?.cancel()
        recoveryJob?.cancel()
        sponsorJob?.cancel()
        _playerInstance.value?.stop()
        _playerInstance.value?.clearMediaItems()
        cancelSleepTimer()
        detailsLoadedAtMs = 0L
        recoveryAttempt = 0
        currentTransport = PlaybackTransport.DASH
        healthyPlaybackSinceMs = 0L
        clearNetworkRecovery()
        _uiState.value = PlayerUiState()
    }

    // ---- Floating Popup Overlay ----

    fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appContext)

    fun startFloatingPopup(): Boolean {
        if (!canDrawOverlays()) return false
        if (_uiState.value.currentVideo == null) return false
        _uiState.update { it.copy(isFloatingPopupActive = true, isExpanded = false, isFullscreen = false) }
        val intent = Intent(appContext, FloatingOverlayService::class.java)
        appContext.startService(intent)
        return true
    }

    fun stopFloatingPopup(pausePlayback: Boolean = false) {
        if (pausePlayback) {
            pause()
        }
        _uiState.update { it.copy(isFloatingPopupActive = false) }
        appContext.stopService(Intent(appContext, FloatingOverlayService::class.java))
    }

    internal fun onFloatingPopupStopped() {
        _uiState.update { it.copy(isFloatingPopupActive = false) }
    }

    // ---- Periodic Ticker (Progress, History, SponsorBlock, Sleep Timer) ----

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                val player = _playerInstance.value
                if (player != null) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                        ?: _uiState.value.durationMs
                    val buffered = player.bufferedPosition.coerceAtLeast(0L)
                    val now = System.currentTimeMillis()

                    // Update sleep timer
                    var sleepMode = _uiState.value.sleepTimerMode
                    var sleepRem = _uiState.value.sleepTimerRemainingMs
                    if (sleepMode == SleepTimerMode.DURATION && sleepTimerDeadlineMs > 0L) {
                        sleepRem = (sleepTimerDeadlineMs - now).coerceAtLeast(0L)
                        if (sleepRem == 0L) {
                            player.pause()
                            sleepMode = SleepTimerMode.OFF
                            sleepTimerDeadlineMs = 0L
                        }
                    }

                    // Auto-clear SponsorBlock skip toast after 6s
                    val existingSkip = _uiState.value.lastSkipEvent?.takeIf {
                        now - it.timestampMs < 6_000L
                    }

                    _uiState.update {
                        it.copy(
                            positionMs = pos,
                            durationMs = dur,
                            bufferedPositionMs = buffered,
                            isPlaying = player.isPlaying,
                            sleepTimerMode = sleepMode,
                            sleepTimerRemainingMs = sleepRem,
                            lastSkipEvent = existingSkip
                        )
                    }

                    // SponsorBlock auto-skip check & recovery budget reset on healthy playback
                    if (player.isPlaying && player.playbackState == Player.STATE_READY) {
                        clearNetworkRecovery()
                        if (healthyPlaybackSinceMs == 0L) {
                            healthyPlaybackSinceMs = now
                        } else if (recoveryAttempt > 0 && now - healthyPlaybackSinceMs >= HEALTHY_PLAYBACK_RESET_MS) {
                            recoveryAttempt = 0
                        }
                    } else if (!player.isPlaying) {
                        healthyPlaybackSinceMs = 0L
                        // Periodic auto-resume fallback when VPN/LTE DNS recovers silently without firing onAvailable
                        if (waitingForNetworkRecovery &&
                            now - lastNetworkAutoRetryAtMs >= 6_000L &&
                            (networkRecoveryArmedAtMs == 0L || now - networkRecoveryArmedAtMs <= 10 * 60_000L) &&
                            isNetworkCurrentlyAvailable()
                        ) {
                            onNetworkBecameAvailable()
                        }
                    }

                    if (player.isPlaying) {
                        val segments = _uiState.value.sponsorSegments
                        val hit = segments.firstOrNull { seg ->
                            seg.uuid !in skippedSegmentUuids &&
                                pos >= seg.startMs &&
                                pos < seg.endMs - 400L
                        }
                        if (hit != null) {
                            skippedSegmentUuids.add(hit.uuid)
                            player.seekTo(hit.endMs)
                            _uiState.update {
                                it.copy(
                                    positionMs = hit.endMs,
                                    lastSkipEvent = SponsorSkipEvent(
                                        segment = hit,
                                        previousPositionMs = pos
                                    )
                                )
                            }
                        }

                        // Save watch position every 5s
                        if (now - lastSavedHistoryTick >= 5_000L) {
                            lastSavedHistoryTick = now
                            persistCurrentPosition()
                        }
                    }
                }
                delay(400L)
            }
        }
    }

    fun persistCurrentPosition() {
        val vid = _uiState.value.currentVideo?.videoId ?: return
        val pos = _playerInstance.value?.currentPosition?.takeIf { it > 0L } ?: _uiState.value.positionMs
        if (pos > 0L && _uiState.value.details?.isLive != true) {
            runCatching {
                TubeApplication.instance.database.updateWatchPosition(vid, pos)
            }
        }
    }
}
