package cloud.yhlee.tube.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.data.ParsedYouTubeLink
import cloud.yhlee.tube.data.YouTubeRepository
import cloud.yhlee.tube.model.SearchResultItem
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.components.ChannelCard
import cloud.yhlee.tube.ui.components.VideoCard
import cloud.yhlee.tube.ui.theme.DarkBg
import cloud.yhlee.tube.ui.theme.DarkCard
import cloud.yhlee.tube.ui.theme.EmeraldPrimary
import cloud.yhlee.tube.ui.theme.TextSecondary
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenChannel: (String) -> Unit,
    onRequestAddToPlaylist: (VideoItem) -> Unit
) {
    val repo = TubeApplication.instance.repository
    val db = TubeApplication.instance.database
    val searchHistory by db.searchHistory.collectAsState()
    val subscriptions by db.subscriptions.collectAsState()
    val favorites by db.favorites.collectAsState()
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var results by remember { mutableStateOf<List<SearchResultItem>>(emptyList()) }
    var hasSearched by remember { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var currentHandler by remember { mutableStateOf<SearchQueryHandler?>(null) }
    var nextPage by remember { mutableStateOf<Page?>(null) }

    LaunchedEffect(query) {
        if (query.trim().length >= 2 && !hasSearched) {
            delay(250L)
            suggestions = repo.getSuggestions(query)
        } else if (query.isBlank()) {
            suggestions = emptyList()
        }
    }

    fun executeSearch(term: String) {
        val trimmed = term.trim()
        if (trimmed.isEmpty()) return
        keyboardController?.hide()

        // Allow pasting YouTube video / channel / playlist links directly into the search bar
        when (val parsed = YouTubeRepository.parseLink(trimmed)) {
            is ParsedYouTubeLink.Video -> {
                PlaybackController.playUrl(parsed.url, expandPlayer = true)
                onBack()
                return
            }
            is ParsedYouTubeLink.Channel -> {
                onOpenChannel(parsed.url)
                return
            }
            is ParsedYouTubeLink.Playlist -> {
                isSearching = true
                errorMsg = null
                scope.launch {
                    runCatching { repo.getPlaylistVideos(parsed.url) }
                        .onSuccess { (_, items) ->
                            isSearching = false
                            if (items.isNotEmpty()) {
                                PlaybackController.playVideo(items.first(), queue = items, expandPlayer = true)
                                onBack()
                            } else {
                                errorMsg = "재생목록에 영상이 없습니다."
                            }
                        }
                        .onFailure {
                            isSearching = false
                            errorMsg = "재생목록을 불러오지 못했습니다."
                        }
                }
                return
            }
            null -> Unit
        }

        query = trimmed
        hasSearched = true
        isSearching = true
        errorMsg = null
        suggestions = emptyList()
        db.addSearchQuery(trimmed)

        scope.launch {
            runCatching { repo.search(trimmed) }
                .onSuccess { page ->
                    results = page.items
                    currentHandler = page.queryHandler
                    nextPage = page.nextPage
                    isSearching = false
                }
                .onFailure { err ->
                    errorMsg = "검색 오류: ${err.localizedMessage ?: err.javaClass.simpleName}"
                    isSearching = false
                }
        }
    }

    fun loadMore() {
        val handler = currentHandler ?: return
        val page = nextPage ?: return
        if (isLoadingMore) return
        isLoadingMore = true
        scope.launch {
            runCatching { repo.searchMore(handler, page) }
                .onSuccess { (more, next) ->
                    results = results + more
                    nextPage = next
                    isLoadingMore = false
                }
                .onFailure {
                    isLoadingMore = false
                }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBg)
    ) {
        // Top Search Input Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
            }
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    if (hasSearched) hasSearched = false
                },
                placeholder = { Text("검색어 또는 YouTube 링크 입력", fontSize = 14.sp) },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            query = ""
                            hasSearched = false
                            results = emptyList()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "지우기")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { executeSearch(query) }),
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { executeSearch(query) }) {
                Icon(Icons.Default.Search, contentDescription = "검색", tint = EmeraldPrimary)
            }
        }

        when {
            isSearching -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = EmeraldPrimary)
                }
            }
            errorMsg != null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Text(errorMsg.orEmpty(), color = TextSecondary)
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { executeSearch(query) },
                            colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                        ) { Text("다시 검색") }
                    }
                }
            }
            !hasSearched -> {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (suggestions.isNotEmpty()) {
                        items(suggestions) { sug ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { executeSearch(sug) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Search, null, tint = EmeraldPrimary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(sug, modifier = Modifier.weight(1f))
                            }
                        }
                        item { HorizontalDivider() }
                    }

                    if (searchHistory.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "최근 검색어",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TextSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { db.clearSearchHistory() }) {
                                    Text("전체 삭제", fontSize = 12.sp)
                                }
                            }
                        }
                        items(searchHistory) { q ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { executeSearch(q) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.History, null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(q, modifier = Modifier.weight(1f))
                                IconButton(
                                    onClick = { db.removeSearchQuery(q) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "삭제", tint = TextSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            results.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("검색 결과가 없습니다.", color = TextSecondary)
                }
            }
            else -> {
                val videoQueue = remember(results) {
                    results.filterIsInstance<SearchResultItem.Video>().map { it.item }
                }
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(results) { item ->
                        when (item) {
                            is SearchResultItem.Video -> {
                                val v = item.item
                                val isFav = favorites.any { it.videoId == v.videoId }
                                VideoCard(
                                    item = v,
                                    isFavorite = isFav,
                                    onClick = { PlaybackController.playVideo(v, queue = videoQueue) },
                                    onChannelClick = if (v.uploaderUrl.isNotBlank()) {
                                        { onOpenChannel(v.uploaderUrl) }
                                    } else null,
                                    onAddToQueue = { PlaybackController.addToQueue(v) },
                                    onToggleFavorite = { db.toggleFavorite(v) },
                                    onAddToPlaylist = { onRequestAddToPlaylist(v) }
                                )
                            }
                            is SearchResultItem.Channel -> {
                                val c = item.item
                                val isSub = subscriptions.any { it.channelUrl == c.url }
                                ChannelCard(
                                    channel = c,
                                    isSubscribed = isSub,
                                    onClick = { onOpenChannel(c.url) },
                                    onToggleSubscribe = {
                                        db.toggleSubscription(c.url, c.name, c.avatarUrl, c.subscriberCount)
                                    }
                                )
                            }
                            is SearchResultItem.Playlist -> {
                                val p = item.item
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            scope.launch {
                                                runCatching { repo.getPlaylistVideos(p.url) }
                                                    .onSuccess { (_, vids) ->
                                                        if (vids.isNotEmpty()) {
                                                            PlaybackController.playVideo(vids.first(), queue = vids)
                                                        }
                                                    }
                                            }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AsyncImage(
                                        model = p.thumbnailUrl,
                                        contentDescription = p.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .width(136.dp)
                                            .height(76.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(DarkCard)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.PlaylistPlay, null, tint = EmeraldPrimary, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = p.name,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = buildString {
                                                append(p.uploaderName)
                                                if (p.streamCount > 0) append(" · 영상 ${p.streamCount}개")
                                            },
                                            color = TextSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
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
                                        Text("검색 결과 더 불러오기")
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
