package cloud.yhlee.tube.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import cloud.yhlee.tube.data.NewPipeDownloader
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Media3 DataSource optimized for YouTube googlevideo.com streams.
 *
 * Uses YouTube's native POST + `&range=` + `&rn=` chunked protocol for `/videoplayback`
 * endpoints to avoid YouTube's open-ended GET throttling and avoid slow byte-skipping on seeks.
 */
@OptIn(UnstableApi::class)
class YoutubeChunkedDataSource(
    private val client: OkHttpClient,
    private val rangeParameterEnabled: Boolean,
    private val rnParameterEnabled: Boolean
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val client: OkHttpClient,
        private val rangeParameterEnabled: Boolean,
        private val rnParameterEnabled: Boolean
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            YoutubeChunkedDataSource(client, rangeParameterEnabled, rnParameterEnabled)
    }

    private var currentDataSpec: DataSpec? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var opened = false
    private var bytesToRead = 0L
    private var bytesRead = 0L

    override fun open(dataSpec: DataSpec): Long {
        currentDataSpec = dataSpec
        bytesRead = 0L
        bytesToRead = 0L
        transferInitializing(dataSpec)

        var requestUrl = dataSpec.uri.toString()
        val isVideoPlayback = dataSpec.uri.path?.startsWith("/videoplayback") == true

        if (isVideoPlayback && rnParameterEnabled && !requestUrl.contains("&rn=")) {
            val sep = if (requestUrl.contains("?")) "&" else "?"
            requestUrl += "${sep}rn=${requestCounter.getAndIncrement()}"
        }

        val useRangeParam = isVideoPlayback && rangeParameterEnabled
        if (useRangeParam) {
            val rangeParam = buildRangeQueryParam(dataSpec.position, dataSpec.length)
            if (rangeParam != null) {
                val sep = if (requestUrl.contains("?")) "&" else "?"
                requestUrl += "$sep$rangeParam"
            }
        }

        val userAgent = if (YoutubeParsingHelper.isVisionOsStreamingUrl(requestUrl)) {
            YoutubeParsingHelper.getVisionOsUserAgent(null)
        } else {
            NewPipeDownloader.USER_AGENT
        }

        val reqBuilder = Request.Builder()
            .url(requestUrl)
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")
            .header("TE", "trailers")

        if (YoutubeParsingHelper.isWebStreamingUrl(requestUrl)) {
            reqBuilder
                .header("Origin", YOUTUBE_BASE_URL)
                .header("Referer", YOUTUBE_BASE_URL)
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "cross-site")
        }

        // Standard Range header only when NOT using YouTube's &range= query param
        if (!useRangeParam) {
            val rangeHeader = buildRangeHeader(dataSpec.position, dataSpec.length)
            if (rangeHeader != null) {
                reqBuilder.header("Range", rangeHeader)
            }
        }

        // YouTube /videoplayback uses POST with tiny 2-byte body; HLS manifests/subtitles use GET
        if (isVideoPlayback && rangeParameterEnabled) {
            reqBuilder.post(POST_BODY.toRequestBody(null))
        } else {
            reqBuilder.get()
        }

        val executedResponse = try {
            client.newCall(reqBuilder.build()).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        response = executedResponse
        val code = executedResponse.code

        if (!executedResponse.isSuccessful) {
            val headers = executedResponse.headers.toMultimap()
            val errorBody = runCatching { executedResponse.body?.bytes() }.getOrNull() ?: ByteArray(0)
            closeConnectionQuietly()
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                executedResponse.message,
                null,
                headers,
                dataSpec,
                errorBody
            )
        }

        val body = executedResponse.body ?: run {
            closeConnectionQuietly()
            throw HttpDataSource.HttpDataSourceException(
                IOException("Empty HTTP response body"),
                dataSpec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        // With YouTube `&range=`, a 200 OK already starts at `dataSpec.position` (bytesToSkip = 0)
        val bytesToSkip = if (!useRangeParam && code == 200 && dataSpec.position > 0L) {
            dataSpec.position
        } else {
            0L
        }

        bytesToRead = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            val contentLength = body.contentLength()
            if (contentLength >= 0L) {
                (contentLength - bytesToSkip).coerceAtLeast(0L)
            } else {
                C.LENGTH_UNSET.toLong()
            }
        }

        inputStream = body.byteStream()
        opened = true
        transferStarted(dataSpec)

        if (bytesToSkip > 0L) {
            try {
                skipFully(bytesToSkip, dataSpec)
            } catch (e: IOException) {
                closeConnectionQuietly()
                if (e is HttpDataSource.HttpDataSourceException) throw e
                throw HttpDataSource.HttpDataSourceException(
                    e,
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
        }

        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val stream = inputStream ?: return C.RESULT_END_OF_INPUT

        val maxToRead = if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            minOf(length.toLong(), remaining).toInt()
        } else {
            length
        }

        return try {
            val read = stream.read(buffer, offset, maxToRead)
            if (read == -1) {
                C.RESULT_END_OF_INPUT
            } else {
                bytesRead += read
                bytesTransferred(read)
                read
            }
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                currentDataSpec ?: DataSpec(Uri.EMPTY),
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
    }

    override fun getUri(): Uri? =
        response?.request?.url?.toString()?.let { Uri.parse(it) } ?: currentDataSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun close() {
        val wasOpened = opened
        closeConnectionQuietly()
        currentDataSpec = null
        if (wasOpened) {
            opened = false
            transferEnded()
        }
    }

    private fun closeConnectionQuietly() {
        runCatching { inputStream?.close() }
        inputStream = null
        runCatching { response?.close() }
        response = null
    }

    private fun skipFully(bytesToSkip: Long, dataSpec: DataSpec) {
        var remaining = bytesToSkip
        val stream = inputStream ?: return
        val skipBuf = ByteArray(4096)
        while (remaining > 0L) {
            val read = stream.read(skipBuf, 0, minOf(remaining, skipBuf.size.toLong()).toInt())
            if (read == -1) {
                throw HttpDataSource.HttpDataSourceException(
                    EOFException("Unexpected EOF while skipping"),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
            remaining -= read
            bytesTransferred(read)
        }
    }

    private fun buildRangeQueryParam(position: Long, length: Long): String? {
        if (position == 0L && length == C.LENGTH_UNSET.toLong()) return null
        val sb = StringBuilder("range=").append(position).append("-")
        if (length != C.LENGTH_UNSET.toLong()) {
            sb.append(position + length - 1L)
        }
        return sb.toString()
    }

    private fun buildRangeHeader(position: Long, length: Long): String? {
        if (position == 0L && length == C.LENGTH_UNSET.toLong()) return null
        val sb = StringBuilder("bytes=").append(position).append("-")
        if (length != C.LENGTH_UNSET.toLong()) {
            sb.append(position + length - 1L)
        }
        return sb.toString()
    }

    companion object {
        private const val YOUTUBE_BASE_URL = "https://www.youtube.com"
        private val POST_BODY = byteArrayOf(0x78, 0x00)
        private val requestCounter = AtomicInteger(0)
    }
}
