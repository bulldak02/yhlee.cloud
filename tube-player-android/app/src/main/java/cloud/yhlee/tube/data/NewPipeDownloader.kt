package cloud.yhlee.tube.data

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NewPipeDownloader private constructor() : Downloader() {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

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

        client.newCall(builder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", url)
            }
            val bodyString = response.body?.string() ?: ""
            val latestUrl = response.request.url.toString()
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                bodyString,
                latestUrl
            )
        }
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private const val YOUTUBE_BASE_URL = "https://www.youtube.com"
        private val POST_BODY = byteArrayOf(0x78, 0x00)
        private val requestCounter = AtomicInteger(0)

        @Volatile
        private var instance: NewPipeDownloader? = null

        fun getInstance(): NewPipeDownloader =
            instance ?: synchronized(this) {
                instance ?: NewPipeDownloader().also { instance = it }
            }

        /**
         * Creates an OkHttpClient tuned for Media3 OkHttpDataSource streaming of YouTube
         * videoplayback & HLS URLs without HTTP 403 errors.
         */
        fun createPlaybackHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                val rawUrl = original.url.toString()
                val isVideoPlayback = original.url.encodedPath.startsWith("/videoplayback")

                val targetUrl = if (isVideoPlayback && !rawUrl.contains("&rn=")) {
                    original.url.newBuilder()
                        .addQueryParameter("rn", requestCounter.getAndIncrement().toString())
                        .build()
                } else {
                    original.url
                }

                val ua = if (YoutubeParsingHelper.isVisionOsStreamingUrl(rawUrl)) {
                    YoutubeParsingHelper.getVisionOsUserAgent(null)
                } else {
                    USER_AGENT
                }

                val builder = original.newBuilder()
                    .url(targetUrl)
                    .header("User-Agent", ua)
                    .header("TE", "trailers")

                if (YoutubeParsingHelper.isWebStreamingUrl(rawUrl)) {
                    builder
                        .header("Origin", YOUTUBE_BASE_URL)
                        .header("Referer", YOUTUBE_BASE_URL)
                        .header("Sec-Fetch-Dest", "empty")
                        .header("Sec-Fetch-Mode", "cors")
                        .header("Sec-Fetch-Site", "cross-site")
                }

                val req = builder.build()
                val resp = chain.proceed(req)
                if (resp.code == 403 && isVideoPlayback && req.method.equals("GET", ignoreCase = true)) {
                    resp.close()
                    val postReq = req.newBuilder()
                        .post(POST_BODY.toRequestBody(null))
                        .build()
                    chain.proceed(postReq)
                } else {
                    resp
                }
            }
            .build()
    }
}
