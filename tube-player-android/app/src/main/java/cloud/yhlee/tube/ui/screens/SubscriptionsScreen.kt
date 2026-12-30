package cloud.yhlee.tube.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.components.VideoCard
import cloud.yhlee.tube.ui.theme.DarkCard
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import cloud.yhlee.tube.ui.theme.TextSecondary
import coil.compose.AsyncImage

@Composable
fun SubscriptionsScreen(
    onOpenChannel: (String) -> Unit,
    onRequestAddToPlaylist: (VideoItem) -> Unit
) {
    val db = TubeApplication.instance.database
    val repo = TubeApplication.instance.repository
    val subscriptions by db.subscriptions.collectAsState()
    val favorites by db.favorites.collectAsState()

    var feedVideos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableIntStateOf(0) }

    val channelUrls = remember(subscriptions) { subscriptions.map { it.channelUrl } }

    LaunchedEffect(channelUrls, refreshTrigger) {
        if (channelUrls.isEmpty()) {
            feedVideos = emptyList()
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        feedVideos = repo.fetchSubscriptionFeed(channelUrls)
        isLoading = false
    }

    if (subscriptions.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(32.dp)
            ) {
                Icon(
                    Icons.Default.Subscriptions,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(56.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("구독한 채널이 없습니다", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "로그인 없이 폰 내부에 채널을 구독할 수 있습니다.\n검색이나 영상 화면에서 '구독'을 눌러보세요.",
                    color = TextSecondary,
                    textAlign = TextAlign.Center,
                    fontSize = 13.sp
                )
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Subscribed Channels Horizontal Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "내 구독 채널 (${subscriptions.size})",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { refreshTrigger++ }) {
                Icon(Icons.Default.Refresh, contentDescription = "피드 새로고침", tint = EmeraldPrimary)
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(subscriptions, key = { it.channelUrl }) { sub ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(68.dp)
                        .clickable { onOpenChannel(sub.channelUrl) }
                ) {
                    AsyncImage(
                        model = sub.avatarUrl,
                        contentDescription = sub.channelName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(DarkCard)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = sub.channelName,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        HorizontalDivider()

        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = EmeraldPrimary)
                    Spacer(Modifier.height(10.dp))
                    Text("구독 채널 최신 영상을 모으는 중...", color = TextSecondary, fontSize = 13.sp)
                }
            }
        } else if (feedVideos.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("불러온 구독 영상이 없습니다.", color = TextSecondary)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(feedVideos, key = { "sub_${it.videoId}" }) { video ->
                    val isFav = favorites.any { it.videoId == video.videoId }
                    VideoCard(
                        item = video,
                        isFavorite = isFav,
                        onClick = { PlaybackController.playVideo(video, queue = feedVideos) },
                        onChannelClick = if (video.uploaderUrl.isNotBlank()) {
                            { onOpenChannel(video.uploaderUrl) }
                        } else null,
                        onAddToQueue = { PlaybackController.addToQueue(video) },
                        onToggleFavorite = { db.toggleFavorite(video) },
                        onAddToPlaylist = { onRequestAddToPlaylist(video) }
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}
