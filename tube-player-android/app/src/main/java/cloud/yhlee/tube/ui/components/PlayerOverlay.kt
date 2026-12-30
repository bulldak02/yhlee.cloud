package cloud.yhlee.tube.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionOff
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.model.PlayerUiState
import cloud.yhlee.tube.model.RepeatMode
import cloud.yhlee.tube.model.SleepTimerMode
import cloud.yhlee.tube.model.SponsorSegment
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.theme.DarkBg
import cloud.yhlee.tube.ui.theme.DarkCard
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import cloud.yhlee.tube.ui.theme.LiveRed
import cloud.yhlee.tube.ui.theme.TextPrimary
import cloud.yhlee.tube.ui.theme.TextSecondary
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

private enum class PlayerSheetType {
    QUALITY, AUDIO_TRACK, SPEED, SUBTITLES, SLEEP_TIMER, QUEUE
}

@OptIn(UnstableApi::class)
@Composable
fun ExpandedPlayerScreen(
    state: PlayerUiState,
    isInPipMode: Boolean,
    onCollapse: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onEnterPip: () -> Unit,
    onStartFloatingPopup: () -> Unit,
    onOpenChannel: (String) -> Unit,
    onRequestAddToPlaylist: (VideoItem) -> Unit
) {
    val context = LocalContext.current
    val db = TubeApplication.instance.database
    val subscriptions by db.subscriptions.collectAsState()
    val favorites by db.favorites.collectAsState()

    var activeSheet by remember { mutableStateOf<PlayerSheetType?>(null) }
    var descriptionExpanded by remember { mutableStateOf(false) }

    val video = state.currentVideo ?: return
    val details = state.details
    val isSubscribed = remember(subscriptions, details?.uploaderUrl, video.uploaderUrl) {
        val url = details?.uploaderUrl?.ifBlank { video.uploaderUrl }.orEmpty()
        url.isNotBlank() && subscriptions.any { it.channelUrl == url }
    }
    val isFavorite = remember(favorites, video.videoId) {
        favorites.any { it.videoId == video.videoId }
    }

    if (isInPipMode) {
        // Pure full-bleed video surface inside PiP window
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            VideoSurfacePlayerView(
                attachPlayer = !state.isFloatingPopupActive,
                modifier = Modifier.fillMaxSize()
            )
        }
        return
    }

    Surface(
        color = DarkBg,
        contentColor = TextPrimary,
        modifier = Modifier.fillMaxSize()
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (state.isFullscreen) Modifier
                else Modifier.statusBarsPadding().navigationBarsPadding()
            )
    ) {
        // Video Player Container (fullscreen or 16:9 portrait)
        val playerBoxModifier = if (state.isFullscreen) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        }

        PlayerVideoContainer(
            state = state,
            modifier = playerBoxModifier,
            onCollapse = onCollapse,
            onToggleFullscreen = onToggleFullscreen,
            onEnterPip = onEnterPip,
            onStartFloatingPopup = onStartFloatingPopup,
            onOpenSheet = { activeSheet = it }
        )

        // Portrait details, actions & related videos
        if (!state.isFullscreen) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                // Video title & metadata
                item(key = "header") {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(
                            text = details?.title ?: video.title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                lineHeight = 22.sp
                            )
                        )
                        Spacer(Modifier.height(6.dp))
                        val meta = buildList {
                            val views = details?.viewCount ?: video.viewCount
                            if (views >= 0L) add("조회수 ${formatKoreanCount(views)}회")
                            val date = details?.uploadDateText?.ifBlank { video.uploadDateText }.orEmpty()
                            if (date.isNotBlank()) add(date)
                            if (state.sponsorSegments.isNotEmpty()) {
                                add("SponsorBlock ${state.sponsorSegments.size}개 구간")
                            }
                        }.joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }

                // Channel bar + Subscribe
                item(key = "channel") {
                    val channelUrl = details?.uploaderUrl?.ifBlank { video.uploaderUrl }.orEmpty()
                    val channelName = details?.uploaderName?.ifBlank { video.uploaderName }.orEmpty()
                    val avatarUrl = details?.uploaderAvatar?.ifBlank { video.uploaderAvatar }.orEmpty()
                    val subCount = details?.subscriberCount ?: -1L

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = channelUrl.isNotBlank()) { onOpenChannel(channelUrl) }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = avatarUrl,
                            contentDescription = channelName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(DarkCard)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = channelName.ifBlank { "채널" },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (subCount >= 0L) {
                                Text(
                                    text = "구독자 ${formatKoreanCount(subCount)}명",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }
                        if (channelUrl.isNotBlank()) {
                            if (isSubscribed) {
                                OutlinedButton(
                                    onClick = {
                                        db.toggleSubscription(channelUrl, channelName, avatarUrl, subCount)
                                    }
                                ) { Text("구독중", fontSize = 12.sp) }
                            } else {
                                Button(
                                    onClick = {
                                        db.toggleSubscription(channelUrl, channelName, avatarUrl, subCount)
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                                ) { Text("구독", fontSize = 12.sp) }
                            }
                        }
                    }
                }

                // Quick action chips row
                item(key = "actions") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AssistChip(
                            onClick = { db.toggleFavorite(details?.toVideoItem() ?: video) },
                            label = { Text(if (isFavorite) "즐겨찾기됨" else "즐겨찾기") },
                            leadingIcon = {
                                Icon(
                                    if (isFavorite) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                    null,
                                    tint = if (isFavorite) EmeraldPrimary else TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                        AssistChip(
                            onClick = { onRequestAddToPlaylist(details?.toVideoItem() ?: video) },
                            label = { Text("재생목록") },
                            leadingIcon = { Icon(Icons.Default.PlaylistAdd, null, modifier = Modifier.size(18.dp)) }
                        )
                        AssistChip(
                            onClick = { PlaybackController.setAudioOnly(!state.audioOnly) },
                            label = { Text(if (state.audioOnly) "오디오 ON" else "오디오만") },
                            colors = if (state.audioOnly) {
                                AssistChipDefaults.assistChipColors(
                                    containerColor = EmeraldPrimary.copy(alpha = 0.2f),
                                    labelColor = EmeraldPrimary
                                )
                            } else AssistChipDefaults.assistChipColors(),
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Headphones,
                                    null,
                                    tint = if (state.audioOnly) EmeraldPrimary else TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                        AssistChip(
                            onClick = onStartFloatingPopup,
                            label = { Text("팝업 창") },
                            leadingIcon = { Icon(Icons.Default.Layers, null, modifier = Modifier.size(18.dp)) }
                        )
                        AssistChip(
                            onClick = onEnterPip,
                            label = { Text("PiP") },
                            leadingIcon = { Icon(Icons.Default.PictureInPictureAlt, null, modifier = Modifier.size(18.dp)) }
                        )
                        AssistChip(
                            onClick = { activeSheet = PlayerSheetType.QUALITY },
                            label = { Text(state.selectedQuality?.label ?: "화질") },
                            leadingIcon = { Icon(Icons.Default.Tune, null, modifier = Modifier.size(18.dp)) }
                        )
                        if ((details?.audioStreams?.size ?: 0) > 1) {
                            AssistChip(
                                onClick = { activeSheet = PlayerSheetType.AUDIO_TRACK },
                                label = { Text(state.selectedAudio?.label ?: "음성 언어") },
                                leadingIcon = { Icon(Icons.Default.RecordVoiceOver, null, modifier = Modifier.size(18.dp)) }
                            )
                        }
                        AssistChip(
                            onClick = { activeSheet = PlayerSheetType.SPEED },
                            label = { Text("${state.playbackSpeed}x") },
                            leadingIcon = { Icon(Icons.Default.Speed, null, modifier = Modifier.size(18.dp)) }
                        )
                        AssistChip(
                            onClick = { activeSheet = PlayerSheetType.SUBTITLES },
                            label = { Text(state.selectedSubtitle?.displayName ?: "자막") },
                            leadingIcon = { Icon(Icons.Default.ClosedCaption, null, modifier = Modifier.size(18.dp)) }
                        )
                        AssistChip(
                            onClick = { activeSheet = PlayerSheetType.SLEEP_TIMER },
                            label = {
                                Text(
                                    when (state.sleepTimerMode) {
                                        SleepTimerMode.OFF -> "수면 타이머"
                                        SleepTimerMode.END_OF_VIDEO -> "영상 종료후"
                                        SleepTimerMode.DURATION -> formatDurationMs(state.sleepTimerRemainingMs)
                                    }
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Bedtime,
                                    null,
                                    tint = if (state.sleepTimerMode != SleepTimerMode.OFF) EmeraldPrimary else TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                        AssistChip(
                            onClick = { activeSheet = PlayerSheetType.QUEUE },
                            label = { Text("대기열 (${state.queue.size})") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null, modifier = Modifier.size(18.dp)) }
                        )
                        AssistChip(
                            onClick = {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, video.title)
                                    putExtra(Intent.EXTRA_TEXT, video.url)
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "영상 공유"))
                            },
                            label = { Text("공유") },
                            leadingIcon = { Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp)) }
                        )
                    }
                }

                // Expandable description
                if (!details?.description.isNullOrBlank()) {
                    item(key = "desc") {
                        Surface(
                            color = DarkCard,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                .clickable { descriptionExpanded = !descriptionExpanded }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = details!!.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary,
                                    maxLines = if (descriptionExpanded) 80 else 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (descriptionExpanded) "접기" else "설명 더보기",
                                    color = EmeraldPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                        }
                    }
                }

                // Related videos header
                if (!details?.relatedVideos.isNullOrEmpty()) {
                    item(key = "related_header") {
                        Text(
                            text = "다음 추천 영상",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(start = 14.dp, top = 14.dp, bottom = 6.dp)
                        )
                    }
                    items(details!!.relatedVideos, key = { "rel_${it.videoId}" }) { rel ->
                        CompactVideoRow(
                            item = rel,
                            onClick = { PlaybackController.playVideo(rel) },
                            onAddToQueue = { PlaybackController.addToQueue(rel) },
                            onAddToPlaylist = { onRequestAddToPlaylist(rel) }
                        )
                    }
                }

                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
    }

    // Bottom sheets for Quality, Speed, Subtitles, Sleep Timer, Queue
    activeSheet?.let { sheet ->
        PlayerOptionBottomSheet(
            sheetType = sheet,
            state = state,
            onDismiss = { activeSheet = null }
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoSurfacePlayerView(
    attachPlayer: Boolean,
    modifier: Modifier = Modifier
) {
    val player by PlaybackController.playerInstance.collectAsState()
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            playerViewRef?.player = null
        }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                keepScreenOn = true
                playerViewRef = this
            }
        },
        update = { view ->
            view.player = if (attachPlayer) player else null
        },
        modifier = modifier
    )
}

@Composable
private fun PlayerVideoContainer(
    state: PlayerUiState,
    modifier: Modifier,
    onCollapse: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onEnterPip: () -> Unit,
    onStartFloatingPopup: () -> Unit,
    onOpenSheet: (PlayerSheetType) -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var showControls by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    // Gesture feedback states
    var seekFeedbackText by remember { mutableStateOf<String?>(null) }
    var hudLabel by remember { mutableStateOf<String?>(null) }
    var hudPercent by remember { mutableFloatStateOf(0f) }

    // Auto-hide controls after 3.5s when playing
    LaunchedEffect(showControls, state.isPlaying, isLocked) {
        if (showControls && state.isPlaying && !isLocked) {
            delay(3_500L)
            showControls = false
        }
    }

    // Auto-clear seek feedback
    LaunchedEffect(seekFeedbackText) {
        if (seekFeedbackText != null) {
            delay(850L)
            seekFeedbackText = null
        }
    }

    // Auto-clear brightness/volume HUD
    LaunchedEffect(hudLabel, hudPercent) {
        if (hudLabel != null) {
            delay(1_100L)
            hudLabel = null
        }
    }

    Box(
        modifier = modifier
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
            .pointerInput(isLocked) {
                detectTapGestures(
                    onTap = {
                        showControls = !showControls
                    },
                    onDoubleTap = { offset ->
                        if (isLocked) return@detectTapGestures
                        val width = containerSize.width.coerceAtLeast(1)
                        if (offset.x < width * 0.45f) {
                            PlaybackController.seekBy(-10_000L)
                            seekFeedbackText = "⏪ -10초"
                        } else if (offset.x > width * 0.55f) {
                            PlaybackController.seekBy(10_000L)
                            seekFeedbackText = "+10초 ⏩"
                        } else {
                            PlaybackController.togglePlayPause()
                        }
                    }
                )
            }
            .pointerInput(isLocked) {
                var startX = 0f
                var startBrightness = 0.5f
                var startVolume = 0.5f
                var accumulatedDy = 0f

                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        if (isLocked) return@detectVerticalDragGestures
                        startX = offset.x
                        accumulatedDy = 0f
                        val lp = activity?.window?.attributes
                        startBrightness = lp?.screenBrightness?.takeIf { it in 0f..1f } ?: 0.5f
                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
                    },
                    onVerticalDrag = { change, dragAmount ->
                        if (isLocked) return@detectVerticalDragGestures
                        val height = containerSize.height.coerceAtLeast(1).toFloat()
                        val width = containerSize.width.coerceAtLeast(1).toFloat()
                        accumulatedDy -= dragAmount
                        val deltaFraction = accumulatedDy / (height * 0.75f)

                        if (startX < width * 0.5f) {
                            // Left half: brightness
                            val next = (startBrightness + deltaFraction).coerceIn(0.02f, 1.0f)
                            activity?.window?.let { win ->
                                val lp = win.attributes
                                lp.screenBrightness = next
                                win.attributes = lp
                            }
                            hudLabel = "밝기"
                            hudPercent = next
                        } else {
                            // Right half: volume
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val next = (startVolume + deltaFraction).coerceIn(0f, 1.0f)
                            val targetVol = (next * maxVol).toInt().coerceIn(0, maxVol)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                            hudLabel = "볼륨"
                            hudPercent = targetVol.toFloat() / maxVol
                        }
                        change.consume()
                    }
                )
            }
    ) {
        // 1. Video surface or audio-only cover
        if (state.audioOnly) {
            Box(modifier = Modifier.fillMaxSize()) {
                AsyncImage(
                    model = state.currentVideo?.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xBB0D1114)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.Headphones,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "오디오 전용 재생 중",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        } else {
            VideoSurfacePlayerView(
                attachPlayer = !state.isFloatingPopupActive,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 2. Loading / Error overlays
        if (state.isLoading || state.isBuffering) {
            CircularProgressIndicator(
                color = EmeraldPrimary,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        if (state.errorMessage != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xDD141A1F))
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = state.errorMessage,
                    color = Color.White,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { PlaybackController.retryCurrent() },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("다시 시도")
                }
            }
        }

        // 3. Double-tap seek feedback badge
        AnimatedVisibility(
            visible = seekFeedbackText != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xBB000000))
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    text = seekFeedbackText.orEmpty(),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        }

        // 4. Brightness / Volume HUD indicator
        AnimatedVisibility(
            visible = hudLabel != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 44.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (hudLabel == "밝기") Icons.Default.Brightness6 else Icons.Default.VolumeUp,
                    contentDescription = null,
                    tint = EmeraldPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${hudLabel.orEmpty()} ${(hudPercent * 100).toInt()}%",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 5. SponsorBlock skip toast banner with Undo
        state.lastSkipEvent?.let { skip ->
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xDD111827))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${skip.segment.categoryLabelKo} 건너뜀",
                    color = EmeraldPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(onClick = { PlaybackController.undoLastSponsorSkip() }) {
                    Text("되돌리기", color = Color.White, fontSize = 12.sp)
                }
            }
        }

        // 6. Controls Overlay (Locked vs Unlocked)
        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            if (isLocked) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Surface(
                        color = Color(0xAA000000),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 16.dp)
                            .clickable { isLocked = false }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = "잠금 해제", tint = EmeraldPrimary)
                            Spacer(Modifier.width(6.dp))
                            Text("잠금 해제", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x77000000))
                ) {
                    // Top Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            if (state.isFullscreen) onToggleFullscreen() else onCollapse()
                        }) {
                            Icon(Icons.Default.KeyboardArrowDown, "접기", tint = Color.White)
                        }
                        Text(
                            text = state.currentVideo?.title.orEmpty(),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { PlaybackController.setAudioOnly(!state.audioOnly) }) {
                            Icon(
                                Icons.Default.Headphones,
                                "오디오 전용",
                                tint = if (state.audioOnly) EmeraldPrimary else Color.White
                            )
                        }
                        IconButton(onClick = onStartFloatingPopup) {
                            Icon(Icons.Default.Layers, "플로팅 팝업", tint = Color.White)
                        }
                        IconButton(onClick = onEnterPip) {
                            Icon(Icons.Default.PictureInPictureAlt, "PiP", tint = Color.White)
                        }
                        IconButton(onClick = { onOpenSheet(PlayerSheetType.SUBTITLES) }) {
                            Icon(
                                if (state.selectedSubtitle != null) Icons.Default.ClosedCaption else Icons.Default.ClosedCaptionOff,
                                "자막",
                                tint = if (state.selectedSubtitle != null) EmeraldPrimary else Color.White
                            )
                        }
                        IconButton(onClick = { onOpenSheet(PlayerSheetType.QUALITY) }) {
                            Icon(Icons.Default.Tune, "화질/설정", tint = Color.White)
                        }
                    }

                    // Center Transport Controls
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { PlaybackController.playPrevious() }) {
                            Icon(
                                Icons.Default.SkipPrevious,
                                "이전",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        IconButton(onClick = {
                            PlaybackController.seekBy(-10_000L)
                            seekFeedbackText = "⏪ -10초"
                        }) {
                            Icon(
                                Icons.Default.Replay10,
                                "10초 뒤로",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        IconButton(
                            onClick = { PlaybackController.togglePlayPause() },
                            modifier = Modifier
                                .size(60.dp)
                                .clip(CircleShape)
                                .background(Color(0xAA000000))
                        ) {
                            if (state.isLoading || state.isBuffering) {
                                CircularProgressIndicator(
                                    color = EmeraldPrimary,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(30.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "재생/일시정지",
                                    tint = EmeraldPrimary,
                                    modifier = Modifier.size(38.dp)
                                )
                            }
                        }
                        IconButton(onClick = {
                            PlaybackController.seekBy(10_000L)
                            seekFeedbackText = "+10초 ⏩"
                        }) {
                            Icon(
                                Icons.Default.Forward10,
                                "10초 앞으로",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        IconButton(onClick = { PlaybackController.playNext() }) {
                            Icon(
                                Icons.Default.SkipNext,
                                "다음",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    // Bottom Seekbar & Time & Utility Controls
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (state.details?.isLive == true) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(LiveRed)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("● LIVE", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Text(
                                    text = "${formatDurationMs(state.positionMs)} / ${formatDurationMs(state.durationMs)}",
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = { PlaybackController.cycleRepeatMode() },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = when (state.repeatMode) {
                                        RepeatMode.ONE -> Icons.Default.RepeatOne
                                        else -> Icons.Default.Repeat
                                    },
                                    contentDescription = "반복",
                                    tint = if (state.repeatMode != RepeatMode.OFF) EmeraldPrimary else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { onOpenSheet(PlayerSheetType.SLEEP_TIMER) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.Bedtime,
                                    contentDescription = "수면 타이머",
                                    tint = if (state.sleepTimerMode != SleepTimerMode.OFF) EmeraldPrimary else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { isLocked = true },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.LockOpen,
                                    contentDescription = "화면 잠금",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = onToggleFullscreen,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = if (state.isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                    contentDescription = "전체화면",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        if (state.details?.isLive != true) {
                            SponsorSeekBar(
                                positionMs = state.positionMs,
                                bufferedMs = state.bufferedPositionMs,
                                durationMs = state.durationMs,
                                sponsorSegments = state.sponsorSegments,
                                onSeekTo = { PlaybackController.seekTo(it) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SponsorSeekBar(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    sponsorSegments: List<SponsorSegment>,
    onSeekTo: (Long) -> Unit
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }

    val playedFraction = if (dragging) {
        dragFraction
    } else if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val bufferedFraction = if (durationMs > 0L) {
        (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .onSizeChanged { barWidthPx = it.width.coerceAtLeast(1).toFloat() }
            .pointerInput(durationMs) {
                detectTapGestures { offset ->
                    if (durationMs > 0L) {
                        val f = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        onSeekTo((f * durationMs).toLong())
                    }
                }
            }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        dragFraction = (offset.x / barWidthPx).coerceIn(0f, 1f)
                    },
                    onHorizontalDrag = { change, _ ->
                        dragFraction = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                        change.consume()
                    },
                    onDragEnd = {
                        dragging = false
                        if (durationMs > 0L) {
                            onSeekTo((dragFraction * durationMs).toLong())
                        }
                    },
                    onDragCancel = {
                        dragging = false
                    }
                )
            }
    ) {
        val trackHeight = 4.dp.toPx()
        val centerY = size.height / 2f
        val topY = centerY - trackHeight / 2f
        val radius = CornerRadius(trackHeight / 2f, trackHeight / 2f)

        // Base track
        drawRoundRect(
            color = Color(0x55FFFFFF),
            topLeft = Offset(0f, topY),
            size = Size(size.width, trackHeight),
            cornerRadius = radius
        )
        // Buffered track
        drawRoundRect(
            color = Color(0x88FFFFFF),
            topLeft = Offset(0f, topY),
            size = Size(size.width * bufferedFraction, trackHeight),
            cornerRadius = radius
        )
        // Played track
        drawRoundRect(
            color = EmeraldPrimary,
            topLeft = Offset(0f, topY),
            size = Size(size.width * playedFraction, trackHeight),
            cornerRadius = radius
        )
        // SponsorBlock segment markers
        if (durationMs > 0L) {
            sponsorSegments.forEach { seg ->
                val startX = ((seg.startMs.toFloat() / durationMs).coerceIn(0f, 1f)) * size.width
                val endX = ((seg.endMs.toFloat() / durationMs).coerceIn(0f, 1f)) * size.width
                val segWidth = (endX - startX).coerceAtLeast(3.dp.toPx())
                drawRect(
                    color = sponsorCategoryColor(seg.category),
                    topLeft = Offset(startX, topY - 1.dp.toPx()),
                    size = Size(segWidth, trackHeight + 2.dp.toPx())
                )
            }
        }
        // Thumb circle
        drawCircle(
            color = Color.White,
            radius = if (dragging) 8.dp.toPx() else 6.dp.toPx(),
            center = Offset(size.width * playedFraction, centerY)
        )
    }
}

private fun sponsorCategoryColor(category: String): Color = when (category) {
    "sponsor" -> Color(0xFF00D400)
    "selfpromo" -> Color(0xFFFFFF00)
    "interaction" -> Color(0xFFCC00FF)
    "intro" -> Color(0xFF00FFFF)
    "outro" -> Color(0xFF0202ED)
    "preview" -> Color(0xFF008FD6)
    "music_offtopic" -> Color(0xFFFF9900)
    else -> Color(0xFF22C55E)
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerOptionBottomSheet(
    sheetType: PlayerSheetType,
    state: PlayerUiState,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DarkCard
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            when (sheetType) {
                PlayerSheetType.QUALITY -> {
                    Text("화질 선택", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    // Audio-only shortcut
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                PlaybackController.setAudioOnly(true)
                                onDismiss()
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "오디오 전용 (백그라운드·데이터 절약)",
                            color = if (state.audioOnly) EmeraldPrimary else Color.White,
                            fontWeight = if (state.audioOnly) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                    HorizontalDivider()
                    val streams = state.details?.videoStreams.orEmpty()
                    if (streams.isEmpty()) {
                        Text("선택 가능한 화질 정보가 없습니다.", color = TextSecondary, modifier = Modifier.padding(12.dp))
                    } else {
                        LazyColumn(modifier = Modifier.height(260.dp)) {
                            items(streams) { option ->
                                val selected = !state.audioOnly && state.selectedQuality?.id == option.id
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            PlaybackController.selectQuality(option)
                                            onDismiss()
                                        }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = option.label,
                                        color = if (selected) EmeraldPrimary else Color.White,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (selected) {
                                        Text("선택됨", color = EmeraldPrimary, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                PlayerSheetType.AUDIO_TRACK -> {
                    Text("음성 트랙 (언어) 선택", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    val tracks = state.details?.audioStreams.orEmpty()
                    if (tracks.isEmpty()) {
                        Text("선택 가능한 음성 트랙이 없습니다.", color = TextSecondary, modifier = Modifier.padding(12.dp))
                    } else {
                        LazyColumn(modifier = Modifier.height(260.dp)) {
                            items(tracks) { track ->
                                val selected = state.selectedAudio?.url == track.url
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            PlaybackController.selectAudioTrack(track)
                                            onDismiss()
                                        }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = track.label,
                                        color = if (selected) EmeraldPrimary else Color.White,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (selected) {
                                        Text("선택됨", color = EmeraldPrimary, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                PlayerSheetType.SPEED -> {
                    Text("재생 속도", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f)
                    speeds.forEach { spd ->
                        val selected = state.playbackSpeed == spd
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    PlaybackController.setPlaybackSpeed(spd)
                                    onDismiss()
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (spd == 1.0f) "1.0x (보통)" else "${spd}x",
                                color = if (selected) EmeraldPrimary else Color.White,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                            if (selected) Text("선택됨", color = EmeraldPrimary, fontSize = 12.sp)
                        }
                    }
                }

                PlayerSheetType.SUBTITLES -> {
                    Text("자막 선택", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                PlaybackController.selectSubtitle(null)
                                onDismiss()
                            }
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "자막 끄기",
                            color = if (state.selectedSubtitle == null) EmeraldPrimary else Color.White,
                            fontWeight = if (state.selectedSubtitle == null) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                    HorizontalDivider()
                    val subs = state.details?.subtitles.orEmpty()
                    if (subs.isEmpty()) {
                        Text("이 영상에는 자막이 없습니다.", color = TextSecondary, modifier = Modifier.padding(12.dp))
                    } else {
                        LazyColumn(modifier = Modifier.height(260.dp)) {
                            items(subs) { sub ->
                                val selected = state.selectedSubtitle?.url == sub.url
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            PlaybackController.selectSubtitle(sub)
                                            onDismiss()
                                        }
                                        .padding(12.dp)
                                ) {
                                    Text(
                                        text = sub.label,
                                        color = if (selected) EmeraldPrimary else Color.White,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }
                }

                PlayerSheetType.SLEEP_TIMER -> {
                    Text("수면 타이머", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    val presets = listOf(0 to "끄기", 15 to "15분 후 정지", 30 to "30분 후 정지", 45 to "45분 후 정지", 60 to "60분 후 정지", 90 to "90분 후 정지")
                    presets.forEach { (min, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    PlaybackController.setSleepTimerMinutes(min)
                                    onDismiss()
                                }
                                .padding(12.dp)
                        ) {
                            Text(label, color = Color.White)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                PlaybackController.setSleepTimerEndOfVideo()
                                onDismiss()
                            }
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "현재 영상 끝나면 정지",
                            color = if (state.sleepTimerMode == SleepTimerMode.END_OF_VIDEO) EmeraldPrimary else Color.White,
                            fontWeight = if (state.sleepTimerMode == SleepTimerMode.END_OF_VIDEO) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }

                PlayerSheetType.QUEUE -> {
                    Text("재생 대기열 (${state.queue.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    if (state.queue.isEmpty()) {
                        Text("대기열이 비어 있습니다.", color = TextSecondary, modifier = Modifier.padding(12.dp))
                    } else {
                        LazyColumn(modifier = Modifier.height(320.dp)) {
                            items(state.queue, key = { "q_${it.videoId}" }) { qItem ->
                                CompactVideoRow(
                                    item = qItem,
                                    isCurrent = qItem.videoId == state.currentVideo?.videoId,
                                    onClick = {
                                        PlaybackController.playVideo(qItem, queue = state.queue, expandPlayer = true)
                                        onDismiss()
                                    },
                                    onRemove = { PlaybackController.removeFromQueue(qItem.videoId) }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
