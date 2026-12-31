package cloud.yhlee.tube.data

import androidx.core.text.HtmlCompat
import cloud.yhlee.tube.model.AudioStreamOption
import cloud.yhlee.tube.model.ChannelDetails
import cloud.yhlee.tube.model.ChannelItem
import cloud.yhlee.tube.model.PlaylistSummary
import cloud.yhlee.tube.model.SearchResultItem
import cloud.yhlee.tube.model.SubtitleOption
import cloud.yhlee.tube.model.VideoDetails
import cloud.yhlee.tube.model.VideoItem
import cloud.yhlee.tube.model.VideoStreamOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.regex.Pattern

data class SearchPageResult(
    val items: List<SearchResultItem>,
    val queryHandler: SearchQueryHandler,
    val nextPage: Page?
)

data class ChannelPageResult(
    val details: ChannelDetails,
    val videosTabHandler: ListLinkHandler?,
    val nextPage: Page?
)

data class KioskCategory(
    val id: String,
    val label: String
)

sealed interface ParsedYouTubeLink {
    data class Video(val url: String, val videoId: String) : ParsedYouTubeLink
    data class Playlist(val url: String) : ParsedYouTubeLink
    data class Channel(val url: String) : ParsedYouTubeLink
}

class YouTubeRepository {

    private data class CachedDetails(val details: VideoDetails, val cachedAtMs: Long)

    private val detailsCache = object : LinkedHashMap<String, CachedDetails>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDetails>?): Boolean =
            size > 20
    }

    val kioskCategories: List<KioskCategory> = listOf(
        KioskCategory("trending_music", "인기 음악"),
        KioskCategory("trending_gaming", "인기 게임"),
        KioskCategory("live", "실시간"),
        KioskCategory("trending_movies_and_shows", "영화/예고편"),
        KioskCategory("trending_podcasts_episodes", "팟캐스트")
    )

    suspend fun getKioskFeed(kioskId: String): List<VideoItem> = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val extractor = service.kioskList.getExtractorById(kioskId, null)
        extractor.fetchPage()
        val info = KioskInfo.getInfo(extractor)
        info.relatedItems.mapNotNull { it.toVideoItem() }
    }

    suspend fun getSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        runCatching {
            ServiceList.YouTube.suggestionExtractor.suggestionList(trimmed).take(8)
        }.getOrDefault(emptyList())
    }

    suspend fun search(query: String): SearchPageResult = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(query.trim())
        val info = SearchInfo.getInfo(service, handler)
        SearchPageResult(
            items = info.relatedItems.mapNotNull { it.toSearchResultItem() },
            queryHandler = handler,
            nextPage = info.nextPage
        )
    }

    suspend fun searchMore(
        queryHandler: SearchQueryHandler,
        nextPage: Page
    ): Pair<List<SearchResultItem>, Page?> = withContext(Dispatchers.IO) {
        val page = SearchInfo.getMoreItems(ServiceList.YouTube, queryHandler, nextPage)
        page.items.mapNotNull { it.toSearchResultItem() } to page.nextPage
    }

    suspend fun getVideoDetails(
        urlOrId: String,
        forceRefresh: Boolean = false
    ): VideoDetails = withContext(Dispatchers.IO) {
        val canonicalUrl = if (urlOrId.startsWith("http")) {
            urlOrId
        } else {
            "https://www.youtube.com/watch?v=$urlOrId"
        }
        val cacheKey = extractVideoId(canonicalUrl) ?: canonicalUrl
        if (forceRefresh) {
            synchronized(detailsCache) {
                detailsCache.remove(cacheKey)
            }
        } else {
            synchronized(detailsCache) {
                val cached = detailsCache[cacheKey]
                if (cached != null &&
                    !cached.details.isLive &&
                    System.currentTimeMillis() - cached.cachedAtMs < DETAILS_CACHE_TTL_MS
                ) {
                    return@withContext cached.details
                }
            }
        }

        val info = StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
        val isLive = info.streamType == StreamType.LIVE_STREAM ||
            info.streamType == StreamType.AUDIO_LIVE_STREAM

        val supportedMethods = setOf(
            DeliveryMethod.PROGRESSIVE_HTTP,
            DeliveryMethod.DASH,
            DeliveryMethod.HLS
        )

        val videoOptions = mutableListOf<VideoStreamOption>()

        // 1. Adaptive video-only streams (4K, 1440p, 1080p60, 1080p, 720p, 480p, 360p, ...)
        info.videoOnlyStreams.orEmpty()
            .filter { it.isUrl && !it.content.isNullOrBlank() && it.deliveryMethod in supportedMethods }
            .forEach { vs ->
                val height = vs.height.takeIf { it > 0 } ?: parseHeightFromResolution(vs.resolution)
                val mime = vs.format?.mimeType ?: "video/mp4"
                val codec = vs.codec.orEmpty()
                videoOptions += VideoStreamOption(
                    id = "vo_${height}_${vs.fps}_${vs.deliveryMethod.name}_${codec.ifBlank { mime }}",
                    url = vs.content,
                    resolution = vs.resolution.orEmpty().ifBlank { "${height}p" },
                    height = height,
                    fps = vs.fps.coerceAtLeast(30),
                    mimeType = mime,
                    codec = codec,
                    isVideoOnly = true,
                    bitrate = vs.bitrate,
                    deliveryMethod = vs.deliveryMethod,
                    itagItem = vs.itagItem
                )
            }

        // 2. Muxed progressive / HLS streams
        info.videoStreams.orEmpty()
            .filter { it.isUrl && !it.content.isNullOrBlank() && it.deliveryMethod in supportedMethods }
            .forEach { vs ->
                val height = vs.height.takeIf { it > 0 } ?: parseHeightFromResolution(vs.resolution)
                val mime = vs.format?.mimeType ?: "video/mp4"
                val codec = vs.codec.orEmpty()
                videoOptions += VideoStreamOption(
                    id = "vx_${height}_${vs.fps}_${vs.deliveryMethod.name}_${codec.ifBlank { mime }}",
                    url = vs.content,
                    resolution = vs.resolution.orEmpty().ifBlank { "${height}p" },
                    height = height,
                    fps = vs.fps.coerceAtLeast(30),
                    mimeType = mime,
                    codec = codec,
                    isVideoOnly = false,
                    bitrate = vs.bitrate,
                    deliveryMethod = vs.deliveryMethod,
                    itagItem = vs.itagItem
                )
            }

        // Deduplicate by (height, fps, isVideoOnly): prefer DASH-capable hardware-decoded codecs
        // (H.264 avc1 > VP9 > AV1) so first-frame decode and seeking are instant on all Android devices.
        val dedupedVideos = videoOptions
            .groupBy { Triple(it.height, it.fps, it.isVideoOnly) }
            .values
            .map { group ->
                group.sortedWith(
                    compareByDescending<VideoStreamOption> { codecPriority(it.codec, it.mimeType) }
                        .thenByDescending { it.itagItem != null || it.deliveryMethod == DeliveryMethod.HLS }
                        .thenByDescending { it.bitrate }
                ).first()
            }
            .sortedWith(
                compareByDescending<VideoStreamOption> { it.height }
                    .thenByDescending { it.fps }
                    .thenByDescending { it.isVideoOnly }
            )

        // Audio streams: deduplicate per audio track (keeping highest-quality DASH/M4A per language/track)
        // and prioritize Original / Korean tracks over AI-dubbed foreign tracks.
        val rawAudioOptions = info.audioStreams.orEmpty()
            .filter { it.isUrl && !it.content.isNullOrBlank() && it.deliveryMethod in supportedMethods }
            .map { audio ->
                val localeCode = audio.audioLocale?.language.orEmpty()
                val tName = audio.audioTrackName.orEmpty()
                val tType = audio.audioTrackType
                val isOrig = tType == AudioTrackType.ORIGINAL ||
                    tName.contains("original", ignoreCase = true) ||
                    tName.contains("원본")
                AudioStreamOption(
                    id = audio.id.orEmpty().ifBlank { "a_${localeCode}_${tType?.name.orEmpty()}_${audio.averageBitrate}" },
                    url = audio.content,
                    bitrate = audio.averageBitrate.takeIf { it > 0 } ?: audio.bitrate,
                    mimeType = audio.format?.mimeType ?: "audio/mp4",
                    locale = localeCode,
                    trackName = tName,
                    trackId = audio.audioTrackId.orEmpty(),
                    trackType = tType?.name.orEmpty(),
                    isOriginal = isOrig,
                    deliveryMethod = audio.deliveryMethod,
                    itagItem = audio.itagItem
                )
            }

        val allSortedAudioOptions = rawAudioOptions.sortedWith(
            compareByDescending<AudioStreamOption> { audioTrackPriority(it) }
                .thenByDescending { it.itagItem != null || it.deliveryMethod == DeliveryMethod.HLS }
                .thenByDescending { it.mimeType == "audio/mp4" }
                .thenByDescending { it.bitrate }
        )

        val audioOptions = rawAudioOptions
            .groupBy { opt ->
                opt.trackId.ifBlank { "${opt.locale.lowercase()}_${opt.trackType}_${opt.trackName}" }
            }
            .values
            .map { group ->
                group.sortedWith(
                    compareByDescending<AudioStreamOption> { it.itagItem != null || it.deliveryMethod == DeliveryMethod.HLS }
                        .thenByDescending { it.mimeType == "audio/mp4" }
                        .thenByDescending { it.bitrate }
                ).first()
            }
            .sortedWith(
                compareByDescending<AudioStreamOption> { audioTrackPriority(it) }
                    .thenByDescending { it.itagItem != null || it.deliveryMethod == DeliveryMethod.HLS }
                    .thenByDescending { it.mimeType == "audio/mp4" }
                    .thenByDescending { it.bitrate }
            )

        // Subtitles: prefer Korean & English first, manual before auto-generated
        val subtitles = info.subtitles.orEmpty()
            .filter { it.isUrl && !it.content.isNullOrBlank() }
            .mapNotNull { sub ->
                val mime = sub.format?.mimeType ?: return@mapNotNull null
                val langTag = sub.languageTag.orEmpty().ifBlank { "und" }
                val displayName = sub.displayLanguageName.orEmpty()
                    .ifBlank { sub.name.orEmpty() }
                    .ifBlank { langTag }
                SubtitleOption(
                    languageTag = langTag,
                    displayName = displayName,
                    url = sub.content,
                    mimeType = mime,
                    isAutoGenerated = sub.isAutoGenerated
                )
            }
            .distinctBy { "${it.languageTag}_${it.isAutoGenerated}" }
            .sortedWith(
                compareBy<SubtitleOption> {
                    when {
                        it.languageTag.startsWith("ko", ignoreCase = true) -> 0
                        it.languageTag.startsWith("en", ignoreCase = true) -> 1
                        else -> 2
                    }
                }.thenBy { it.isAutoGenerated }
                    .thenBy { it.displayName }
            )

        val rawRelated = info.relatedItems.orEmpty()
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { it.toVideoItem() }

        // If a Korean creator's related video missed the randomized parallel `next(hl=ko)`
        // response and came back with an auto-translated English title, restore its original
        // title via lightweight parallel oEmbed (bounded to 1.8s so loading is never delayed).
        val missedKoreanRelated = rawRelated.filter { item ->
            item.videoId.length == 11 &&
                NewPipeDownloader.getKoreanTitle(item.videoId) == null &&
                HANGUL_REGEX.containsMatchIn(item.uploaderName) &&
                !HANGUL_REGEX.containsMatchIn(item.title)
        }.take(6)

        val oEmbedFixedTitles: Map<String, String> = if (missedKoreanRelated.isNotEmpty()) {
            withTimeoutOrNull(1_800L) {
                coroutineScope {
                    missedKoreanRelated.map { item ->
                        async {
                            NewPipeDownloader.fetchOriginalTitleViaOEmbed(item.videoId)
                                ?.let { item.videoId to it }
                        }
                    }.awaitAll().filterNotNull().toMap()
                }
            }.orEmpty()
        } else {
            emptyMap()
        }

        val related = if (oEmbedFixedTitles.isEmpty()) {
            rawRelated
        } else {
            rawRelated.map { item ->
                val fixed = oEmbedFixedTitles[item.videoId]
                if (!fixed.isNullOrBlank()) item.copy(title = fixed) else item
            }
        }

        val resolvedVideoId = info.id.orEmpty().ifBlank { extractVideoId(canonicalUrl).orEmpty() }
        val localizedTitle = NewPipeDownloader.getKoreanTitle(resolvedVideoId)
            ?.takeIf { it.isNotBlank() }
            ?: info.name.orEmpty()
        val localizedDesc = NewPipeDownloader.getKoreanDescription(resolvedVideoId)
            ?.takeIf { it.isNotBlank() }
            ?: info.description?.content.orEmpty()

        val details = VideoDetails(
            videoId = resolvedVideoId,
            url = info.url.orEmpty().ifBlank { canonicalUrl },
            title = localizedTitle,
            description = cleanDescription(localizedDesc),
            uploaderName = info.uploaderName.orEmpty(),
            uploaderUrl = info.uploaderUrl.orEmpty(),
            uploaderAvatar = bestImageUrl(info.uploaderAvatars),
            subscriberCount = info.uploaderSubscriberCount,
            thumbnailUrl = bestImageUrl(info.thumbnails),
            durationSec = info.duration,
            viewCount = info.viewCount,
            likeCount = info.likeCount,
            uploadDateText = formatUploadDateText(info.textualUploadDate.orEmpty()),
            isLive = isLive,
            hlsUrl = info.hlsUrl?.takeIf { it.isNotBlank() },
            videoStreams = dedupedVideos,
            audioStreams = audioOptions,
            fallbackAudioStreams = allSortedAudioOptions,
            subtitles = subtitles,
            relatedVideos = related
        )
        if (!isLive && (dedupedVideos.isNotEmpty() || audioOptions.isNotEmpty())) {
            synchronized(detailsCache) {
                detailsCache[details.videoId.ifBlank { cacheKey }] =
                    CachedDetails(details, System.currentTimeMillis())
            }
        }
        details
    }

    suspend fun getChannelDetails(channelUrl: String): ChannelPageResult = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val info = ChannelInfo.getInfo(service, channelUrl)
        val videosTab = info.tabs.firstOrNull { tab ->
            tab.contentFilters.any { it.equals(ChannelTabs.VIDEOS, ignoreCase = true) }
        } ?: info.tabs.firstOrNull()

        var videos = emptyList<VideoItem>()
        var nextPage: Page? = null

        if (videosTab != null) {
            val tabInfo = ChannelTabInfo.getInfo(service, videosTab)
            videos = tabInfo.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { it.toVideoItem() }
            nextPage = tabInfo.nextPage
        }

        ChannelPageResult(
            details = ChannelDetails(
                name = info.name.orEmpty(),
                url = info.url.orEmpty().ifBlank { channelUrl },
                avatarUrl = bestImageUrl(info.avatars),
                bannerUrl = bestImageUrl(info.banners),
                subscriberCount = info.subscriberCount,
                description = cleanDescription(info.description.orEmpty()),
                isVerified = info.isVerified,
                videos = videos
            ),
            videosTabHandler = videosTab,
            nextPage = nextPage
        )
    }

    suspend fun getMoreChannelVideos(
        tabHandler: ListLinkHandler,
        nextPage: Page
    ): Pair<List<VideoItem>, Page?> = withContext(Dispatchers.IO) {
        val page = ChannelTabInfo.getMoreItems(ServiceList.YouTube, tabHandler, nextPage)
        val videos = page.items.filterIsInstance<StreamInfoItem>().mapNotNull { it.toVideoItem() }
        videos to page.nextPage
    }

    suspend fun getPlaylistVideos(playlistUrl: String): Pair<String, List<VideoItem>> =
        withContext(Dispatchers.IO) {
            val info = PlaylistInfo.getInfo(ServiceList.YouTube, playlistUrl)
            val items = info.relatedItems.mapNotNull { it.toVideoItem() }
            info.name.orEmpty() to items
        }

    /**
     * Fetches recent videos from all locally subscribed channels in parallel (throttled to 4 concurrent calls).
     */
    suspend fun fetchSubscriptionFeed(channelUrls: List<String>): List<VideoItem> =
        withContext(Dispatchers.IO) {
            if (channelUrls.isEmpty()) return@withContext emptyList()
            val semaphore = Semaphore(4)
            coroutineScope {
                channelUrls.map { url ->
                    async {
                        semaphore.withPermit {
                            runCatching {
                                getChannelDetails(url).details.videos.take(8)
                            }.getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
            }.flatten()
                .distinctBy { it.videoId }
                .sortedByDescending { it.uploadTimestampMs }
        }

    private fun InfoItem.toSearchResultItem(): SearchResultItem? = when (this) {
        is StreamInfoItem -> toVideoItem()?.let { SearchResultItem.Video(it) }
        is ChannelInfoItem -> SearchResultItem.Channel(
            ChannelItem(
                name = name.orEmpty(),
                url = url.orEmpty(),
                avatarUrl = bestImageUrl(thumbnails),
                subscriberCount = subscriberCount,
                description = description.orEmpty(),
                isVerified = isVerified
            )
        )
        is PlaylistInfoItem -> SearchResultItem.Playlist(
            PlaylistSummary(
                name = name.orEmpty(),
                url = url.orEmpty(),
                uploaderName = uploaderName.orEmpty(),
                thumbnailUrl = bestImageUrl(thumbnails),
                streamCount = streamCount
            )
        )
        else -> null
    }

    private fun StreamInfoItem.toVideoItem(): VideoItem? {
        val itemUrl = url.orEmpty()
        if (itemUrl.isBlank()) return null
        val vid = extractVideoId(itemUrl).orEmpty()
        val localizedTitle = if (vid.isNotBlank()) {
            NewPipeDownloader.getKoreanTitle(vid)?.takeIf { it.isNotBlank() } ?: name.orEmpty()
        } else {
            name.orEmpty()
        }
        val uploadMs = runCatching {
            uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() ?: 0L
        }.getOrDefault(0L)
        return VideoItem(
            videoId = vid.ifBlank { itemUrl.hashCode().toString() },
            url = itemUrl,
            title = localizedTitle,
            uploaderName = uploaderName.orEmpty(),
            uploaderUrl = uploaderUrl.orEmpty(),
            uploaderAvatar = bestImageUrl(uploaderAvatars),
            thumbnailUrl = bestImageUrl(thumbnails),
            durationSec = duration,
            viewCount = viewCount,
            uploadDateText = formatUploadDateText(textualUploadDate.orEmpty()),
            uploadTimestampMs = uploadMs,
            isLive = streamType == StreamType.LIVE_STREAM || streamType == StreamType.AUDIO_LIVE_STREAM,
            isShort = isShortFormContent
        )
    }

    private fun bestImageUrl(images: List<Image>?): String {
        if (images.isNullOrEmpty()) return ""
        return images.maxByOrNull { (it.width.coerceAtLeast(0)) * (it.height.coerceAtLeast(0)) }
            ?.url
            ?: images.last().url
    }

    private fun audioTrackPriority(opt: AudioStreamOption): Int {
        val isKorean = opt.locale.startsWith("ko", ignoreCase = true) ||
            opt.trackName.contains("한국어") ||
            opt.trackName.contains("korean", ignoreCase = true)
        val isDescriptive = opt.trackType == AudioTrackType.DESCRIPTIVE.name
        val isDubbed = opt.trackType == AudioTrackType.DUBBED.name
        val isSecondary = opt.trackType == AudioTrackType.SECONDARY.name

        return when {
            isDescriptive -> 0
            opt.isOriginal && isKorean -> 100
            opt.isOriginal -> 90
            !isDubbed && !isSecondary && isKorean -> 85
            !isDubbed && !isSecondary && opt.locale.isBlank() -> 80
            isKorean -> 70
            !isDubbed && !isSecondary -> 50
            else -> 10
        }
    }

    private fun codecPriority(codec: String, mimeType: String): Int {
        val c = codec.lowercase()
        return when {
            c.startsWith("avc") -> 4       // H.264: fastest universal HW decoder
            c.startsWith("vp9") || c.startsWith("vp09") -> 3 // VP9: widely HW accelerated
            c.startsWith("av01") -> 1      // AV1: often SW decoded on older devices
            mimeType == "video/mp4" -> 3
            else -> 2
        }
    }

    private fun parseHeightFromResolution(resolution: String?): Int {
        if (resolution.isNullOrBlank()) return 0
        val match = Regex("(\\d{3,4})p").find(resolution)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private fun cleanDescription(raw: String): String {
        if (raw.isBlank()) return ""
        return if (raw.contains('<') && raw.contains('>')) {
            HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_COMPACT)
                .toString()
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()
        } else {
            raw.trim()
        }
    }

    private fun formatUploadDateText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val isoMatch = Regex("^(\\d{4})-(\\d{2})-(\\d{2})(?:T.*)?$").find(trimmed)
        if (isoMatch != null) {
            return "${isoMatch.groupValues[1]}.${isoMatch.groupValues[2]}.${isoMatch.groupValues[3]}"
        }
        val relMatch = Regex(
            "^(?:(Streamed|Premiered)\\s+)?(\\d+)\\s+(second|minute|hour|day|week|month|year)s?\\s+ago$",
            RegexOption.IGNORE_CASE
        ).find(trimmed)
        if (relMatch != null) {
            val prefix = when (relMatch.groupValues[1].lowercase()) {
                "streamed" -> "스트리밍 "
                "premiered" -> "최초 공개 "
                else -> ""
            }
            val num = relMatch.groupValues[2]
            val unit = when (relMatch.groupValues[3].lowercase()) {
                "second" -> "초"
                "minute" -> "분"
                "hour" -> "시간"
                "day" -> "일"
                "week" -> "주"
                "month" -> "개월"
                "year" -> "년"
                else -> relMatch.groupValues[3]
            }
            return "$prefix${num}${unit} 전"
        }
        return trimmed
    }

    companion object {
        private const val DETAILS_CACHE_TTL_MS = 15 * 60 * 1000L
        private val HANGUL_REGEX = Regex("[\\uAC00-\\uD7A3]")
        private val URL_REGEX = Pattern.compile(
            "(https?://(?:www\\.|m\\.|music\\.)?(?:youtube\\.com|youtu\\.be)/[^\\s\"'<>]+)",
            Pattern.CASE_INSENSITIVE
        )
        private val VIDEO_ID_REGEX = Pattern.compile(
            "(?:v=|youtu\\.be/|/shorts/|/live/|/embed/)([a-zA-Z0-9_-]{11})"
        )

        fun extractFirstYouTubeUrl(text: String?): String? {
            if (text.isNullOrBlank()) return null
            val matcher = URL_REGEX.matcher(text)
            return if (matcher.find()) matcher.group(1) else null
        }

        fun extractVideoId(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val matcher = VIDEO_ID_REGEX.matcher(url)
            return if (matcher.find()) matcher.group(1) else null
        }

        fun parseLink(rawText: String?): ParsedYouTubeLink? {
            val url = extractFirstYouTubeUrl(rawText) ?: return null
            val vid = extractVideoId(url)
            if (!vid.isNullOrBlank()) {
                return ParsedYouTubeLink.Video(
                    url = "https://www.youtube.com/watch?v=$vid",
                    videoId = vid
                )
            }
            if (url.contains("/playlist", ignoreCase = true) || url.contains("list=", ignoreCase = true)) {
                return ParsedYouTubeLink.Playlist(url)
            }
            if (url.contains("/@", ignoreCase = true) ||
                url.contains("/channel/", ignoreCase = true) ||
                url.contains("/c/", ignoreCase = true) ||
                url.contains("/user/", ignoreCase = true)
            ) {
                return ParsedYouTubeLink.Channel(url)
            }
            return null
        }
    }
}
