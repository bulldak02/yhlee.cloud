package cloud.yhlee.tube.data

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Prefers IPv4 addresses ahead of IPv6 (while keeping IPv6 as full fallback) so both
 * InnerTube API extraction (`youtubei.googleapis.com`) and media playback (`googlevideo.com`)
 * consistently use the same IP family on dual-stack LTE/VPN connections, preventing YouTube
 * signed `ip=` mismatch HTTP 403 errors.
 */
private object ConsistentIpFamilyDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        if (addresses.size <= 1) return addresses
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        if (ipv4.isEmpty() || ipv4.size == addresses.size) return addresses
        val others = addresses.filterNot { it is Inet4Address }
        return ipv4 + others
    }
}

class NewPipeDownloader private constructor() : Downloader() {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .dns(ConsistentIpFamilyDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        // NewPipeExtractor's YoutubeService restricts SUPPORTED_LANGUAGES to `en-GB` so its
        // view/subscriber/tab parsers stay English-only, which causes YouTube to auto-translate
        // Korean creators' video titles into English on search/next/browse. Fetch a parallel
        // `hl=ko` twin request on the same HTTP/2 pool solely to harvest original Korean titles
        // while returning the untouched `en-GB` JSON to NewPipeExtractor.
        val koTitleFuture: Future<*>? = maybeLaunchKoreanTitleHarvest(httpMethod, url, headers, dataToSend)

        val requestBody = dataToSend?.toRequestBody(null)
            ?: if (httpMethod.equals("POST", ignoreCase = true)) ByteArray(0).toRequestBody(null) else null

        val builder = okhttp3.Request.Builder()
            .method(httpMethod, requestBody)
            .url(url)
            .header("User-Agent", USER_AGENT)

        headers.forEach { (headerName, headerValues) ->
            builder.removeHeader(headerName)
            headerValues.forEach { value ->
                builder.addHeader(headerName, value)
            }
        }

        val result = client.newCall(builder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", url)
            }
            val bodyString = response.body?.string() ?: ""
            val latestUrl = response.request.url.toString()
            Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                bodyString,
                latestUrl
            )
        }

        if (koTitleFuture != null) {
            runCatching { koTitleFuture.get(1_200L, TimeUnit.MILLISECONDS) }
        }
        return result
    }

    private fun maybeLaunchKoreanTitleHarvest(
        httpMethod: String,
        url: String,
        headers: Map<String, List<String>>,
        dataToSend: ByteArray?
    ): Future<*>? {
        if (!httpMethod.equals("POST", ignoreCase = true) || dataToSend == null || dataToSend.isEmpty()) {
            return null
        }
        val isTargetEndpoint = url.contains("youtube.com/youtubei/v1/search") ||
            url.contains("youtube.com/youtubei/v1/next") ||
            url.contains("youtube.com/youtubei/v1/browse")
        if (!isTargetEndpoint) return null

        val bodyText = runCatching { String(dataToSend, Charsets.UTF_8) }.getOrNull() ?: return null
        if (!HL_ENGLISH_REGEX.containsMatchIn(bodyText)) return null
        val koBodyBytes = HL_ENGLISH_REGEX.replace(bodyText, "\"hl\":\"ko\"").toByteArray(Charsets.UTF_8)

        return koTitleExecutor.submit {
            runCatching {
                val reqBuilder = okhttp3.Request.Builder()
                    .post(koBodyBytes.toRequestBody(null))
                    .url(url)
                    .header("User-Agent", USER_AGENT)

                headers.forEach { (headerName, headerValues) ->
                    if (!headerName.equals("Accept-Language", ignoreCase = true)) {
                        reqBuilder.removeHeader(headerName)
                        headerValues.forEach { value ->
                            reqBuilder.addHeader(headerName, value)
                        }
                    }
                }
                reqBuilder.header("Accept-Language", "ko-KR,ko;q=0.9")

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val koJson = resp.body?.string() ?: return@use
                    if (koJson.isBlank()) return@use
                    val harvested = HashMap<String, String>(64)
                    walkKoreanTitles(JSONObject(koJson), harvested)
                    if (harvested.isNotEmpty()) {
                        synchronized(koreanTitleCache) {
                            koreanTitleCache.putAll(harvested)
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"

        private val HL_ENGLISH_REGEX = Regex("\"hl\"\\s*:\\s*\"en(?:-[A-Za-z0-9]+)?\"")

        private val koTitleExecutor = Executors.newFixedThreadPool(3) { r ->
            Thread(r, "yt-ko-titles").apply { isDaemon = true }
        }

        private val koreanTitleCache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > 1_200
        }

        @Volatile
        private var instance: NewPipeDownloader? = null

        @Volatile
        private var sharedPlaybackClient: OkHttpClient? = null

        fun getInstance(): NewPipeDownloader =
            instance ?: synchronized(this) {
                instance ?: NewPipeDownloader().also { instance = it }
            }

        fun getKoreanTitle(videoId: String): String? {
            if (videoId.isBlank()) return null
            return synchronized(koreanTitleCache) { koreanTitleCache[videoId] }
        }

        /**
         * Shared OkHttpClient with warm HTTP/2 connection pooling and consistent IP-family DNS
         * for fast YouTube DASH/HLS streaming without dual-stack IP mismatch 403s.
         */
        fun getPlaybackHttpClient(): OkHttpClient =
            sharedPlaybackClient ?: synchronized(this) {
                sharedPlaybackClient ?: OkHttpClient.Builder()
                    .dns(ConsistentIpFamilyDns)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .build()
                    .also { sharedPlaybackClient = it }
            }

        /**
         * Evicts idle pooled sockets so session-refresh retries after HTTP 403 start cleanly.
         */
        fun evictIdleConnections() {
            runCatching { sharedPlaybackClient?.connectionPool?.evictAll() }
            runCatching { instance?.client?.connectionPool?.evictAll() }
        }

        private fun extractText(node: Any?): String {
            if (node == null || node === JSONObject.NULL) return ""
            if (node is String) return node.trim()
            if (node is JSONObject) {
                val simple = node.optString("simpleText", "").trim()
                if (simple.isNotEmpty()) return simple
                val content = node.optString("content", "").trim()
                if (content.isNotEmpty()) return content
                val runs = node.optJSONArray("runs")
                if (runs != null && runs.length() > 0) {
                    val sb = StringBuilder()
                    for (i in 0 until runs.length()) {
                        val runObj = runs.optJSONObject(i) ?: continue
                        sb.append(runObj.optString("text", ""))
                    }
                    return sb.toString().trim()
                }
            }
            return ""
        }

        private fun walkKoreanTitles(node: Any?, out: MutableMap<String, String>) {
            when (node) {
                is JSONObject -> {
                    val vid = node.optString("videoId", "")
                    if (vid.length == 11 && !out.containsKey(vid)) {
                        val title = extractText(node.opt("title")).ifEmpty {
                            extractText(node.opt("headline"))
                        }
                        if (title.isNotEmpty()) {
                            out[vid] = title
                        }
                    }

                    val contentId = node.optString("contentId", "")
                    if (contentId.length == 11 &&
                        node.optString("contentType", "") == "LOCKUP_CONTENT_TYPE_VIDEO" &&
                        !out.containsKey(contentId)
                    ) {
                        val meta = node.optJSONObject("metadata")
                            ?.optJSONObject("lockupMetadataViewModel")
                        val title = extractText(meta?.opt("title"))
                        if (title.isNotEmpty()) {
                            out[contentId] = title
                        }
                    }

                    val overlayMeta = node.optJSONObject("overlayMetadata")
                    val onTap = node.optJSONObject("onTap")
                    if (overlayMeta != null && onTap != null) {
                        val shortVid = onTap.optJSONObject("innertubeCommand")
                            ?.optJSONObject("reelWatchEndpoint")
                            ?.optString("videoId", "")
                            .orEmpty()
                        if (shortVid.length == 11 && !out.containsKey(shortVid)) {
                            val title = extractText(overlayMeta.opt("primaryText"))
                            if (title.isNotEmpty()) {
                                out[shortVid] = title
                            }
                        }
                    }

                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = node.opt(k)
                        if (v is JSONObject || v is JSONArray) {
                            walkKoreanTitles(v, out)
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        val v = node.opt(i)
                        if (v is JSONObject || v is JSONArray) {
                            walkKoreanTitles(v, out)
                        }
                    }
                }
            }
        }
    }
}
