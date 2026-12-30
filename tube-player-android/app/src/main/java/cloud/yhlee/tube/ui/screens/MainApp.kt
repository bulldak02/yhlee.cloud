package cloud.yhlee.tube.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.data.AppUpdater
import cloud.yhlee.tube.data.ReleaseUpdateInfo
import cloud.yhlee.tube.data.UpdateUiState
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.components.AddToPlaylistDialog
import cloud.yhlee.tube.ui.components.ExpandedPlayerScreen
import cloud.yhlee.tube.ui.components.MiniPlayerBar
import cloud.yhlee.tube.ui.theme.DarkSurface
import cloud.yhlee.tube.ui.theme.EmeraldContainer
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import java.io.File

enum class MainTab(val label: String) {
    HOME("홈"),
    SUBSCRIPTIONS("구독"),
    LIBRARY("보관함"),
    SETTINGS("설정")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainApp(
    isInPipMode: Boolean,
    externalChannelToOpen: String?,
    onExternalChannelConsumed: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onEnterPip: () -> Unit,
    onStartFloatingPopup: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onHandleLinkInput: (String) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDownloadAndInstallUpdate: (ReleaseUpdateInfo) -> Unit,
    onInstallReadyApk: (File) -> Unit
) {
    val db = TubeApplication.instance.database
    val playlists by db.playlists.collectAsState()
    val playerState by PlaybackController.uiState.collectAsState()
    val updateState by AppUpdater.state.collectAsState()

    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var showSearch by remember { mutableStateOf(false) }
    var activeChannelUrl by remember { mutableStateOf<String?>(null) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var videoForPlaylistDialog by remember { mutableStateOf<VideoItem?>(null) }

    if (externalChannelToOpen != null) {
        activeChannelUrl = externalChannelToOpen
        PlaybackController.setExpanded(false)
        onExternalChannelConsumed()
    }

    // Back button navigation hierarchy
    BackHandler(
        enabled = playerState.isFullscreen ||
            playerState.isExpanded ||
            activeChannelUrl != null ||
            showSearch ||
            currentTab != MainTab.HOME
    ) {
        when {
            playerState.isFullscreen -> onToggleFullscreen()
            playerState.isExpanded -> PlaybackController.setExpanded(false)
            activeChannelUrl != null -> activeChannelUrl = null
            showSearch -> showSearch = false
            currentTab != MainTab.HOME -> currentTab = MainTab.HOME
        }
    }

    // In PiP mode, render only the clean video player
    if (isInPipMode && playerState.currentVideo != null) {
        ExpandedPlayerScreen(
            state = playerState,
            isInPipMode = true,
            onCollapse = {},
            onToggleFullscreen = {},
            onEnterPip = {},
            onStartFloatingPopup = {},
            onOpenChannel = {},
            onRequestAddToPlaylist = {}
        )
        return
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.fillMaxSize()
    ) {
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                if (!showSearch && activeChannelUrl == null) {
                    TopAppBar(
                        title = {
                            Text(
                                text = "YhTube",
                                fontWeight = FontWeight.ExtraBold,
                                color = EmeraldPrimary
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { currentTab = MainTab.HOME }) {
                                Icon(Icons.Default.PlayCircle, contentDescription = null, tint = EmeraldPrimary)
                            }
                        },
                        actions = {
                            IconButton(onClick = { showUrlDialog = true }) {
                                Icon(Icons.Default.Link, contentDescription = "링크 열기")
                            }
                            IconButton(onClick = { showSearch = true }) {
                                Icon(Icons.Default.Search, contentDescription = "검색")
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkSurface)
                    )
                }
            },
            bottomBar = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (playerState.currentVideo != null && !playerState.isExpanded) {
                        MiniPlayerBar(
                            state = playerState,
                            onExpand = { PlaybackController.setExpanded(true) },
                            onTogglePlayPause = { PlaybackController.togglePlayPause() },
                            onOpenFloatingPopup = onStartFloatingPopup,
                            onClose = { PlaybackController.stopAndClearPlayer() }
                        )
                    }
                    NavigationBar(containerColor = DarkSurface) {
                        NavigationBarItem(
                            selected = currentTab == MainTab.HOME && !showSearch && activeChannelUrl == null,
                            onClick = {
                                showSearch = false
                                activeChannelUrl = null
                                currentTab = MainTab.HOME
                            },
                            icon = { Icon(Icons.Default.Home, contentDescription = "홈") },
                            label = { Text("홈") }
                        )
                        NavigationBarItem(
                            selected = currentTab == MainTab.SUBSCRIPTIONS && !showSearch && activeChannelUrl == null,
                            onClick = {
                                showSearch = false
                                activeChannelUrl = null
                                currentTab = MainTab.SUBSCRIPTIONS
                            },
                            icon = { Icon(Icons.Default.Subscriptions, contentDescription = "구독") },
                            label = { Text("구독") }
                        )
                        NavigationBarItem(
                            selected = currentTab == MainTab.LIBRARY && !showSearch && activeChannelUrl == null,
                            onClick = {
                                showSearch = false
                                activeChannelUrl = null
                                currentTab = MainTab.LIBRARY
                            },
                            icon = { Icon(Icons.Default.VideoLibrary, contentDescription = "보관함") },
                            label = { Text("보관함") }
                        )
                        NavigationBarItem(
                            selected = currentTab == MainTab.SETTINGS && !showSearch && activeChannelUrl == null,
                            onClick = {
                                showSearch = false
                                activeChannelUrl = null
                                currentTab = MainTab.SETTINGS
                            },
                            icon = { Icon(Icons.Default.Settings, contentDescription = "설정") },
                            label = { Text("설정") }
                        )
                    }
                }
            }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                UpdateBanner(
                    state = updateState,
                    onDownload = onDownloadAndInstallUpdate,
                    onInstall = onInstallReadyApk,
                    onDismiss = { AppUpdater.dismissBanner() }
                )

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    activeChannelUrl != null -> {
                        ChannelScreen(
                            channelUrl = activeChannelUrl!!,
                            onBack = { activeChannelUrl = null },
                            onRequestAddToPlaylist = { videoForPlaylistDialog = it }
                        )
                    }
                    showSearch -> {
                        SearchScreen(
                            onBack = { showSearch = false },
                            onOpenChannel = { url -> activeChannelUrl = url },
                            onRequestAddToPlaylist = { videoForPlaylistDialog = it }
                        )
                    }
                    else -> {
                        when (currentTab) {
                            MainTab.HOME -> HomeScreen(
                                onOpenChannel = { activeChannelUrl = it },
                                onRequestAddToPlaylist = { videoForPlaylistDialog = it }
                            )
                            MainTab.SUBSCRIPTIONS -> SubscriptionsScreen(
                                onOpenChannel = { activeChannelUrl = it },
                                onRequestAddToPlaylist = { videoForPlaylistDialog = it }
                            )
                            MainTab.LIBRARY -> LibraryScreen(
                                onRequestAddToPlaylist = { videoForPlaylistDialog = it }
                            )
                            MainTab.SETTINGS -> SettingsScreen(
                                onRequestOverlayPermission = onRequestOverlayPermission,
                                onExportBackup = onExportBackup,
                                onImportBackup = onImportBackup,
                                onCheckUpdate = onCheckUpdate,
                                onDownloadAndInstallUpdate = onDownloadAndInstallUpdate,
                                onInstallReadyApk = onInstallReadyApk
                            )
                        }
                    }
                }
                }
            }
        }

        // Expanded Full Player Overlay
        if (playerState.currentVideo != null && playerState.isExpanded) {
            ExpandedPlayerScreen(
                state = playerState,
                isInPipMode = false,
                onCollapse = { PlaybackController.setExpanded(false) },
                onToggleFullscreen = onToggleFullscreen,
                onEnterPip = onEnterPip,
                onStartFloatingPopup = onStartFloatingPopup,
                onOpenChannel = { channelUrl ->
                    PlaybackController.setExpanded(false)
                    activeChannelUrl = channelUrl
                },
                onRequestAddToPlaylist = { videoForPlaylistDialog = it }
            )
        }
    }
    }

    // Direct URL Play Dialog
    if (showUrlDialog) {
        var urlText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text("YouTube 링크로 바로 열기") },
            text = {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    label = { Text("영상 / 재생목록 / 채널 URL 붙여넣기") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (urlText.isNotBlank()) {
                            onHandleLinkInput(urlText.trim())
                            showUrlDialog = false
                        }
                    },
                    enabled = urlText.isNotBlank()
                ) { Text("열기") }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) { Text("취소") }
            }
        )
    }

    // Add to Playlist Dialog
    videoForPlaylistDialog?.let { targetVideo ->
        AddToPlaylistDialog(
            playlists = playlists,
            onSelectPlaylist = { pid ->
                db.addVideoToPlaylist(pid, targetVideo)
                videoForPlaylistDialog = null
            },
            onCreateAndAdd = { newName ->
                val newId = db.createPlaylist(newName)
                if (newId > 0L) {
                    db.addVideoToPlaylist(newId, targetVideo)
                }
                videoForPlaylistDialog = null
            },
            onDismiss = { videoForPlaylistDialog = null }
        )
    }
}

@Composable
private fun UpdateBanner(
    state: UpdateUiState,
    onDownload: (ReleaseUpdateInfo) -> Unit,
    onInstall: (File) -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        is UpdateUiState.Available -> {
            if (state.dismissedBanner) return
            Surface(color = EmeraldContainer, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.SystemUpdate, null, tint = EmeraldPrimary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "새 버전 v${state.info.versionName} 출시",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onDownload(state.info) },
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                    ) { Text("업데이트", fontSize = 12.sp) }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Close, "닫기", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
        is UpdateUiState.Downloading -> {
            Surface(color = EmeraldContainer, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = "v${state.info.versionName} 다운로드 중... ${(state.progress * 100).toInt()}%",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = EmeraldPrimary
                    )
                }
            }
        }
        is UpdateUiState.ReadyToInstall -> {
            Surface(color = EmeraldContainer, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.SystemUpdate, null, tint = EmeraldPrimary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "v${state.info.versionName} 준비 완료 (SHA-256 검증됨)",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onInstall(state.apkFile) },
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                    ) { Text("지금 설치", fontSize = 12.sp) }
                }
            }
        }
        else -> Unit
    }
}
