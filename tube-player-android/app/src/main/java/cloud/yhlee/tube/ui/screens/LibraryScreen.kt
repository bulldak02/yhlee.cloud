package cloud.yhlee.tube.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.model.LocalPlaylist
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.components.CompactVideoRow
import cloud.yhlee.tube.ui.theme.DarkCard
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import cloud.yhlee.tube.ui.theme.TextSecondary
import coil.compose.AsyncImage

@Composable
fun LibraryScreen(
    onRequestAddToPlaylist: (VideoItem) -> Unit
) {
    val db = TubeApplication.instance.database
    val history by db.history.collectAsState()
    val favorites by db.favorites.collectAsState()
    val playlists by db.playlists.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var openedPlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }

    if (openedPlaylist != null) {
        val pl = openedPlaylist!!
        var playlistItems by remember(pl.id, playlists) {
            mutableStateOf(db.getPlaylistVideos(pl.id))
        }
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { openedPlaylist = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(pl.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${playlistItems.size}개 영상", color = TextSecondary, fontSize = 12.sp)
                }
                if (playlistItems.isNotEmpty()) {
                    Button(
                        onClick = { PlaybackController.playVideo(playlistItems.first(), queue = playlistItems) },
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                    ) {
                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("모두 재생")
                    }
                }
            }

            if (playlistItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("이 재생목록이 비어 있습니다.", color = TextSecondary)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(playlistItems, key = { "pl_${pl.id}_${it.videoId}" }) { video ->
                        CompactVideoRow(
                            item = video,
                            onClick = { PlaybackController.playVideo(video, queue = playlistItems) },
                            onAddToQueue = { PlaybackController.addToQueue(video) },
                            onRemove = {
                                db.removeVideoFromPlaylist(pl.id, video.videoId)
                                playlistItems = db.getPlaylistVideos(pl.id)
                            }
                        )
                    }
                }
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("시청 기록 (${history.size})") }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("즐겨찾기 (${favorites.size})") }
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                text = { Text("재생목록 (${playlists.size})") }
            )
        }

        when (selectedTab) {
            0 -> {
                if (history.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("시청 기록이 없습니다.", color = TextSecondary)
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { db.clearHistory() }) {
                            Text("기록 전체 삭제", fontSize = 12.sp)
                        }
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(history, key = { "hist_${it.videoId}" }) { rec ->
                            val frac = if (rec.durationSec > 0L) {
                                (rec.positionMs.toFloat() / (rec.durationSec * 1000f)).coerceIn(0f, 1f)
                            } else null
                            val video = rec.toVideoItem()
                            CompactVideoRow(
                                item = video,
                                progressFraction = frac,
                                onClick = { PlaybackController.playVideo(video) },
                                onAddToQueue = { PlaybackController.addToQueue(video) },
                                onAddToPlaylist = { onRequestAddToPlaylist(video) },
                                onRemove = { db.removeHistoryItem(rec.videoId) }
                            )
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }

            1 -> {
                if (favorites.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("즐겨찾기한 영상이 없습니다.", color = TextSecondary)
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = { PlaybackController.playVideo(favorites.first(), queue = favorites) },
                            colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                        ) {
                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("즐겨찾기 모두 재생")
                        }
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(favorites, key = { "fav_${it.videoId}" }) { video ->
                            CompactVideoRow(
                                item = video,
                                onClick = { PlaybackController.playVideo(video, queue = favorites) },
                                onAddToQueue = { PlaybackController.addToQueue(video) },
                                onAddToPlaylist = { onRequestAddToPlaylist(video) },
                                onRemove = { db.toggleFavorite(video) }
                            )
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }

            2 -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = { showCreateDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                    ) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("새 재생목록")
                    }
                }

                if (playlists.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("생성된 로컬 재생목록이 없습니다.", color = TextSecondary)
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(playlists, key = { "plrow_${it.id}" }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { openedPlaylist = pl }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(96.dp)
                                        .height(54.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(DarkCard),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (pl.thumbnailUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = pl.thumbnailUrl,
                                            contentDescription = pl.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(Icons.Default.PlaylistPlay, null, tint = EmeraldPrimary, modifier = Modifier.size(28.dp))
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pl.name, fontWeight = FontWeight.SemiBold)
                                    Text("영상 ${pl.itemCount}개", color = TextSecondary, fontSize = 12.sp)
                                }
                                IconButton(onClick = { db.deletePlaylist(pl.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "삭제", tint = TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("새 재생목록 만들기") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("재생목록 이름") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (name.isNotBlank()) {
                            db.createPlaylist(name.trim())
                            showCreateDialog = false
                        }
                    },
                    enabled = name.isNotBlank()
                ) { Text("만들기") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("취소") }
            }
        )
    }
}
