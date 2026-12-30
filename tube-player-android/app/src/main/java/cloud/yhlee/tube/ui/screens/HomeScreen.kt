package cloud.yhlee.tube.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.unit.dp
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.components.VideoCard
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import cloud.yhlee.tube.ui.theme.TextSecondary

@Composable
fun HomeScreen(
    onOpenChannel: (String) -> Unit,
    onRequestAddToPlaylist: (VideoItem) -> Unit
) {
    val repo = TubeApplication.instance.repository
    val db = TubeApplication.instance.database
    val favorites by db.favorites.collectAsState()
    val categories = repo.kioskCategories

    var selectedCategoryId by remember { mutableStateOf(categories.first().id) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedCategoryId, refreshTrigger) {
        isLoading = true
        errorMsg = null
        runCatching { repo.getKioskFeed(selectedCategoryId) }
            .onSuccess { list ->
                videos = list
                isLoading = false
            }
            .onFailure { err ->
                errorMsg = "피드를 불러오지 못했습니다: ${err.localizedMessage ?: err.javaClass.simpleName}"
                isLoading = false
            }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                categories.forEach { cat ->
                    val selected = cat.id == selectedCategoryId
                    FilterChip(
                        selected = selected,
                        onClick = { selectedCategoryId = cat.id },
                        label = { Text(cat.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = EmeraldPrimary.copy(alpha = 0.22f),
                            selectedLabelColor = EmeraldPrimary
                        )
                    )
                }
            }
            IconButton(onClick = { refreshTrigger++ }) {
                Icon(Icons.Default.Refresh, contentDescription = "새로고침", tint = TextSecondary)
            }
        }

        when {
            isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = EmeraldPrimary)
                }
            }
            errorMsg != null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(errorMsg.orEmpty(), color = TextSecondary)
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { refreshTrigger++ },
                            colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                        ) { Text("다시 시도") }
                    }
                }
            }
            videos.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("표시할 영상이 없습니다.", color = TextSecondary)
                }
            }
            else -> {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(videos, key = { "${selectedCategoryId}_${it.videoId}" }) { video ->
                        val isFav = favorites.any { it.videoId == video.videoId }
                        VideoCard(
                            item = video,
                            isFavorite = isFav,
                            onClick = { PlaybackController.playVideo(video, queue = videos) },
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
}
