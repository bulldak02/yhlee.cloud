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
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Media3 DataSource optimized for YouTube googlevideo.com streams.
 *
 * Uses YouTube's native POST + `&range=` + `&rn=` chunked protocol for `/videoplayback`
 * DASH segments to avoid open-ended GET throttling, matches the extractor's VisionOS
 * localization User-Agent, gracefully handles HTTP 416 at EOF, and automatically falls back
 * from POST to standard GET + `Range:` header if googlevideo rejects a POST request.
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

        val isVideoPlayback = dataSpec.uri.path?.startsWith("/videoplayback") == true
        var usedRangeParam = isVideoPlayback && rangeParameterEnabled

        var executedResponse = executeRequest(
            dataSpec = dataSpec,
            isVideoPlayback = isVideoPlayback,
            usePostWithRangeParam = usedRangeParam,
            appendRn = isVideoPlayback && rnParameterEnabled
        )

        // If YouTube rejects a chunked POST (e.g. HTTP 403/400/405), immediately retry once
        // using standard GET + Range header before surfacing an error to ExoPlayer.
        if (usedRangeParam && executedResponse.code in POST_FALLBACK_STATUS_CODES) {
            runCatching { executedResponse.close() }
            usedRangeParam = false
            executedResponse = executeRequest(
                dataSpec = dataSpec,
                isVideoPlayback = isVideoPlayback,
                usePostWithRangeParam = false,
                appendRn = false
            )
        }

        response = executedResponse
        val code = executedResponse.code

        if (!executedResponse.isSuccessful) {
            val headers = executedResponse.headers.toMultimap()

            // Handle HTTP 416 gracefully when requesting exactly at EOF (matches NewPipe behavior)
            if (code == 416) {
                val documentSize = parseDocumentSize(executedResponse.header("Content-Range"))
                if (documentSize != C.LENGTH_UNSET.toLong() && dataSpec.position == documentSize) {
                    closeConnectionQuietly()
                    opened = true
                    bytesToRead = 0L
                    transferStarted(dataSpec)
                    return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else 0L
                }
            }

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
        val bytesToSkip = if (!usedRangeParam && code == 200 && dataSpec.position > 0L) {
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

    private fun executeRequest(
        dataSpec: DataSpec,
        isVideoPlayback: Boolean,
        usePostWithRangeParam: Boolean,
        appendRn: Boolean
    ): Response {
        var requestUrl = dataSpec.uri.toString()

        if (appendRn && !requestUrl.contains("&rn=")) {
            val sep = if (requestUrl.contains("?")) "&" else "?"
            requestUrl += "${sep}rn=${requestCounter.getAndIncrement()}"
        }

        if (usePostWithRangeParam && !requestUrl.contains("&range=")) {
            // Never send a rangeless POST to /videoplayback — always supply explicit range=
            val rangeParam = buildRangeQueryParam(dataSpec.position, dataSpec.length)
            val sep = if (requestUrl.contains("?")) "&" else "?"
            requestUrl += "$sep$rangeParam"
        }

        val isVisionOsUrl = YoutubeParsingHelper.isVisionOsStreamingUrl(requestUrl) ||
            requestUrl.contains("/c/VISIONOS/", ignoreCase = true) ||
            requestUrl.contains("googlevideo.com/api/manifest/hls_", ignoreCase = true)
        val userAgent = if (isVisionOsUrl) {
            YoutubeParsingHelper.getVisionOsUserAgent(VISIONOS_LOCALIZATION)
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

        // Standard HTTP Range header when NOT using YouTube's `&range=` query param
        if (!usePostWithRangeParam) {
            val rangeHeader = buildRangeHeader(dataSpec.position, dataSpec.length)
            if (rangeHeader != null) {
                reqBuilder.header("Range", rangeHeader)
            }
        }

        if (usePostWithRangeParam) {
            reqBuilder.post(POST_BODY.toRequestBody(null))
        } else {
            reqBuilder.get()
        }

        return try {
            client.newCall(reqBuilder.build()).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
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

    private fun buildRangeQueryParam(position: Long, length: Long): String {
        val safePos = position.coerceAtLeast(0L)
        val sb = StringBuilder("range=").append(safePos).append("-")
        if (length != C.LENGTH_UNSET.toLong() && length > 0L) {
            sb.append(safePos + length - 1L)
        }
        return sb.toString()
    }

    private fun buildRangeHeader(position: Long, length: Long): String? {
        if (position <= 0L && length == C.LENGTH_UNSET.toLong()) return null
        val safePos = position.coerceAtLeast(0L)
        val sb = StringBuilder("bytes=").append(safePos).append("-")
        if (length != C.LENGTH_UNSET.toLong() && length > 0L) {
            sb.append(safePos + length - 1L)
        }
        return sb.toString()
    }

    private fun parseDocumentSize(contentRangeHeader: String?): Long {
        if (contentRangeHeader.isNullOrBlank()) return C.LENGTH_UNSET.toLong()
        val slashIdx = contentRangeHeader.lastIndexOf('/')
        if (slashIdx < 0 || slashIdx == contentRangeHeader.lastIndex) return C.LENGTH_UNSET.toLong()
        return contentRangeHeader.substring(slashIdx + 1).trim().toLongOrNull() ?: C.LENGTH_UNSET.toLong()
    }

    companion object {
        private const val YOUTUBE_BASE_URL = "https://www.youtube.com"
        private val VISIONOS_LOCALIZATION = Localization("ko", "KR")
        private val POST_BODY = byteArrayOf(0x78, 0x00)
        private val POST_FALLBACK_STATUS_CODES = setOf(400, 403, 405)
        private val requestCounter = AtomicInteger(0)
    }
}
