package cloud.yhlee.tube.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.model.ChannelDetails
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.components.VideoCard
import cloud.yhlee.tube.ui.components.formatKoreanCount
import cloud.yhlee.tube.ui.theme.DarkBg
import cloud.yhlee.tube.ui.theme.DarkCard
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import cloud.yhlee.tube.ui.theme.TextSecondary
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler

@Composable
fun ChannelScreen(
    channelUrl: String,
    onBack: () -> Unit,
    onRequestAddToPlaylist: (VideoItem) -> Unit
) {
    val repo = TubeApplication.instance.repository
    val db = TubeApplication.instance.database
    val subscriptions by db.subscriptions.collectAsState()
    val favorites by db.favorites.collectAsState()
    val scope = rememberCoroutineScope()

    var details by remember { mutableStateOf<ChannelDetails?>(null) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var tabHandler by remember { mutableStateOf<ListLinkHandler?>(null) }
    var nextPage by remember { mutableStateOf<Page?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(channelUrl) {
        isLoading = true
        errorMsg = null
        runCatching { repo.getChannelDetails(channelUrl) }
            .onSuccess { res ->
                details = res.details
                videos = res.details.videos
                tabHandler = res.videosTabHandler
                nextPage = res.nextPage
                isLoading = false
            }
            .onFailure { err ->
                errorMsg = "채널 정보를 불러오지 못했습니다: ${err.localizedMessage ?: err.javaClass.simpleName}"
                isLoading = false
            }
    }

    fun loadMore() {
        val th = tabHandler ?: return
        val page = nextPage ?: return
        if (isLoadingMore) return
        isLoadingMore = true
        scope.launch {
            runCatching { repo.getMoreChannelVideos(th, page) }
                .onSuccess { (more, next) ->
                    videos = (videos + more).distinctBy { it.videoId }
                    nextPage = next
                    isLoadingMore = false
                }
                .onFailure { isLoadingMore = false }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBg)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
            }
            Text(
                text = details?.name ?: "채널",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }

        when {
            isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = EmeraldPrimary)
                }
            }
            errorMsg != null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(errorMsg.orEmpty(), color = TextSecondary, modifier = Modifier.padding(24.dp))
                }
            }
            details != null -> {
                val ch = details!!
                val isSub = subscriptions.any { it.channelUrl == ch.url || it.channelUrl == channelUrl }
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item(key = "ch_header") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (ch.bannerUrl.isNotBlank()) {
                                AsyncImage(
                                    model = ch.bannerUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(104.dp)
                                        .background(DarkCard)
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AsyncImage(
                                    model = ch.avatarUrl,
                                    contentDescription = ch.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(62.dp)
                                        .clip(CircleShape)
                                        .background(DarkCard)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = ch.name,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (ch.isVerified) {
                                            Spacer(Modifier.width(4.dp))
                                            Icon(Icons.Default.CheckCircle, null, tint = EmeraldPrimary, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    if (ch.subscriberCount >= 0L) {
                                        Text(
                                            text = "구독자 ${formatKoreanCount(ch.subscriberCount)}명",
                                            color = TextSecondary,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                                if (isSub) {
                                    OutlinedButton(
                                        onClick = { db.toggleSubscription(ch.url, ch.name, ch.avatarUrl, ch.subscriberCount) }
                                    ) { Text("구독중") }
                                } else {
                                    Button(
                                        onClick = { db.toggleSubscription(ch.url, ch.name, ch.avatarUrl, ch.subscriberCount) },
                                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                                    ) { Text("구독") }
                                }
                            }
                            if (ch.description.isNotBlank()) {
                                Text(
                                    text = ch.description,
                                    color = TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                                )
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        }
                    }

                    items(videos, key = { "chv_${it.videoId}" }) { video ->
                        val isFav = favorites.any { it.videoId == video.videoId }
                        VideoCard(
                            item = video,
                            isFavorite = isFav,
                            onClick = { PlaybackController.playVideo(video, queue = videos) },
                            onAddToQueue = { PlaybackController.addToQueue(video) },
                            onToggleFavorite = { db.toggleFavorite(video) },
                            onAddToPlaylist = { onRequestAddToPlaylist(video) }
                        )
                    }

                    if (nextPage != null) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isLoadingMore) {
                                    CircularProgressIndicator(color = EmeraldPrimary, modifier = Modifier.size(28.dp))
                                } else {
                                    OutlinedButton(onClick = { loadMore() }) {
                                        Text("영상 더 불러오기")
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(20.dp)) }
                }
            }
        }
    }
}
