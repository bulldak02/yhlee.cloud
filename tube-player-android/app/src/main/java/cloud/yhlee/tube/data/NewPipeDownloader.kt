package cloud.yhlee.tube.data

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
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
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"

        @Volatile
        private var instance: NewPipeDownloader? = null

        @Volatile
        private var sharedPlaybackClient: OkHttpClient? = null

        fun getInstance(): NewPipeDownloader =
            instance ?: synchronized(this) {
                instance ?: NewPipeDownloader().also { instance = it }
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
    }
}
