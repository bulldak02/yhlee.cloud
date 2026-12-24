package cloud.yhlee.ledger

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 고화질 Full HD 브이월드/OSM 배달 동선 PNG(1080×1560) & 타임랩스 MP4(1080×1920, 30fps, 10Mbps) 내보내기 엔진.
 * - 모든 지도 타일에 FILTER_BITMAP_FLAG 이중선형 보간 + 1.25× 고선명 스케일 적용 (한글 깨짐 원천 차단)
 * - 모든 텍스트에 SUBPIXEL_TEXT_FLAG 적용
 * - 1080p 하드웨어 인코더 미지원 기기에서는 자동으로 720p(6Mbps)로 안전 폴백
 */
object RouteVideoExporter {

    private const val FHD_W = 1080
    private const val FHD_H = 1920
    private const val FHD_BITRATE = 10_000_000
    private const val HD_W = 720
    private const val HD_H = 1280
    private const val HD_BITRATE = 6_000_000
    private const val FPS = 30
    private const val TILE_SCALE = 1.25

    private data class EvMarker(
        val type: String,
        val lat: Double,
        val lng: Double,
        val plat: String,
        val seq: Int,
        val cookSec: Long,
        val timeText: String,
        val trackIdx: Int
    )

    private val httpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * 같은 날짜의 여러 운행 세션을 시간순으로 하나의 통합 세션으로 합친다.
     * - 세션별 구버전 꼬리 잘림 복원을 먼저 수행한 뒤, 세션 경계 첫 점에 break 플래그([lat, lng, 1])를 기록해
     *   휴식/종료 구간 사이 직선 점프선과 파란 배달선 번짐을 원천 차단한다.
     * - 픽업·전달 마커 번호(seq)는 하루 전체 기준 1번부터 연속 재부여한다.
     */
    fun mergeDailySessions(sessions: List<RideSessionRecord>): RideSessionRecord {
        require(sessions.isNotEmpty()) { "합칠 운행 기록이 없습니다." }
        val sorted = sessions.sortedWith(compareBy<RideSessionRecord>({ it.startedAt.ifBlank { "99:99" } }, { it.id }))
        if (sorted.size == 1) return sorted.first()

        val mergedPtsArr = JSONArray()
        val mergedEvsArr = JSONArray()
        var ptCount = 0
        var pSeq = 0
        var dSeq = 0

        for (s in sorted) {
            val (rawPts, rawBreaks) = parseTrackPointsWithBreaks(s.trackJson)
            val rawMarkers = parseMarkers(s.eventsJson, rawPts)
            val (sPts, sBreaks, sMarkers) = if (rawBreaks.any { it }) {
                Triple(rawPts, rawBreaks, rawMarkers)
            } else {
                val (rp, rm) = reconstructTruncatedTail(rawPts, rawMarkers)
                Triple(rp, BooleanArray(rp.size), rm)
            }
            val ptOffset = ptCount
            for (i in sPts.indices) {
                val isBreak = (i == 0 && ptOffset > 0) || (i < sBreaks.size && sBreaks[i])
                val pArr = JSONArray().apply {
                    put(sPts[i].first)
                    put(sPts[i].second)
                    if (isBreak) put(1)
                }
                mergedPtsArr.put(pArr)
                ptCount++
            }
            for (m in sMarkers) {
                val seq = when (m.type) {
                    "pickup" -> { pSeq++; pSeq }
                    "deliver" -> { dSeq++; dSeq }
                    else -> m.seq
                }
                val shiftedIdx = if (sPts.isNotEmpty()) {
                    ptOffset + m.trackIdx.coerceIn(0, sPts.lastIndex)
                } else {
                    (ptCount - 1).coerceAtLeast(0)
                }
                mergedEvsArr.put(
                    JSONObject().apply {
                        put("t", m.type)
                        put("lat", m.lat)
                        put("lng", m.lng)
                        put("plat", m.plat)
                        put("seq", seq)
                        put("cook", m.cookSec)
                        put("tm", m.timeText)
                        put("idx", shiftedIdx)
                    }
                )
            }
        }

        val firstStart = sorted.firstOrNull { it.startedAt.isNotBlank() }?.startedAt.orEmpty()
        val lastEnd = sorted.lastOrNull { it.endedAt.isNotBlank() }?.endedAt.orEmpty()
        val totalDist = Math.round(sorted.sumOf { it.distanceKm } * 100.0) / 100.0
        return RideSessionRecord(
            id = -1L,
            workDate = sorted.first().workDate,
            startedAt = firstStart,
            endedAt = lastEnd,
            durationSec = sorted.sumOf { it.durationSec },
            waitCallSec = sorted.sumOf { it.waitCallSec },
            waitCookSec = sorted.sumOf { it.waitCookSec },
            deliveringSec = sorted.sumOf { it.deliveringSec },
            distanceKm = totalDist,
            completedOrders = sorted.sumOf { it.completedOrders },
            trackJson = mergedPtsArr.toString(),
            eventsJson = mergedEvsArr.toString(),
            memo = "당일 ${sorted.size}회 운행 통합",
            createdAt = sorted.last().createdAt
        )
    }

    /**
     * Full HD 1080×1560 무손실 PNG 동선 공유 카드를 백그라운드에서 타일 선로딩 후 갤러리(Pictures/배달장부)에 저장한다.
     */
    fun exportImageToGallery(
        context: Context,
        session: RideSessionRecord,
        dayNetWon: Long,
        dayDeliveries: Int,
        serverUrl: String,
        sessionCookie: String,
        selectedMarkerIdx: Int,
        mergedCount: Int = 1,
        onProgress: (String) -> Unit
    ): Result<String> {
        val imgW = 1080
        val headerH = 260
        val mapH = 1220
        val barH = 18
        val footerH = 62
        val totalH = headerH + mapH + barH + footerH

        val (rawPts, rawBreaks) = parseTrackPointsWithBreaks(session.trackJson)
        val rawMarkers = parseMarkers(session.eventsJson, rawPts)
        val (pts, breakBefore, markers) = if (mergedCount > 1 || rawBreaks.any { it }) {
            Triple(rawPts, rawBreaks, rawMarkers)
        } else {
            val (rp, rm) = reconstructTruncatedTail(rawPts, rawMarkers)
            Triple(rp, BooleanArray(rp.size), rm)
        }
        val totalOrders = if (dayDeliveries > 0) dayDeliveries else maxOf(session.completedOrders, markers.count { it.type == "deliver" })
        val dispTotalKm = if (session.distanceKm > 0.05) session.distanceKm else computePathKm(pts, breakBefore)
        val (ovLat, ovLng, ovZoom) = if (pts.isNotEmpty() || markers.isNotEmpty()) {
            computeFitBounds(pts, markers, imgW, mapH)
        } else {
            Triple(37.716, 126.753, 14)
        }

        val appCtx = context.applicationContext
        val tileCache = HashMap<String, Bitmap>()
        var sawVworld = false
        try {
            val needed = collectTilesForView(ovLat, ovLng, ovZoom, imgW, mapH)
            val list = needed.toList()
            list.forEachIndexed { idx, (z, tx, ty) ->
                onProgress("🗺️ 고화질 지도 불러오는 중... (${idx + 1}/${list.size})")
                val pair = fetchTileSync(appCtx, serverUrl, sessionCookie, z, tx, ty)
                if (pair != null) {
                    tileCache["$z/$tx/$ty"] = pair.first
                    if (pair.second == "vworld") sawVworld = true
                }
            }

            onProgress("🖼️ 고화질 PNG 합성 중...")
            val bmp = Bitmap.createBitmap(imgW, totalH, Bitmap.Config.ARGB_8888)
            try {
                val c = Canvas(bmp)
                val paints = VideoPaints(1.5f)
                val mergeTag = if (mergedCount > 1) " (${mergedCount}회 통합)" else ""
                val headerTop = "${session.workDate}$mergeTag · ${session.startedAt} ~ ${session.endedAt} · ${formatDurHM(session.durationSec)}"
                val metaLine = "${String.format(Locale.US, "%.1f", dispTotalKm)}km · 콜대기 ${formatDurHM(session.waitCallSec)} · 조리대기 ${formatDurHM(session.waitCookSec)} · 배달 ${formatDurHM(session.deliveringSec)}"
                val attrib = if (sawVworld) "출처: 국토교통부 브이월드" else "© OpenStreetMap 기여자"

                // 상단 다크 헤더
                c.drawRect(0f, 0f, imgW.toFloat(), headerH.toFloat(), paints.solidDarkBg)
                c.drawRoundRect(RectF(42f, 28f, imgW - 42f, 96f), 18f, 18f, paints.headerPillBg)
                c.drawText("배달장부  ·  $headerTop", imgW / 2f, 72f, paints.topPillText)

                val countStr = "${totalOrders}건"
                if (dayNetWon > 0L) {
                    val leftPart = "$countStr  ·  "
                    val payPart = "${String.format(Locale.KOREA, "%,d", dayNetWon)}원"
                    val lw = paints.counterWhite.measureText(leftPart)
                    val rw = paints.counterGold.measureText(payPart)
                    val sx = (imgW - (lw + rw)) / 2f
                    c.drawText(leftPart, sx, 168f, paints.counterWhite)
                    c.drawText(payPart, sx + lw, 168f, paints.counterGold)
                } else {
                    paints.counterWhite.textAlign = Paint.Align.CENTER
                    c.drawText(countStr, imgW / 2f, 168f, paints.counterWhite)
                    paints.counterWhite.textAlign = Paint.Align.LEFT
                }
                c.drawText(metaLine, imgW / 2f, 224f, paints.counterSub)

                // 본문 고화질 브이월드 지도
                c.save()
                c.translate(0f, headerH.toFloat())
                c.clipRect(0f, 0f, imgW.toFloat(), mapH.toFloat())
                val isBlueSeg = buildBlueLegFlags(pts.size, markers, breakBefore)
                drawMapCanvas(
                    canvas = c,
                    paints = paints,
                    tileCache = tileCache,
                    w = imgW.toFloat(),
                    h = mapH.toFloat(),
                    camLat = ovLat,
                    camLng = ovLng,
                    zoom = ovZoom,
                    pts = pts,
                    breakBefore = breakBefore,
                    isBlueSeg = isBlueSeg,
                    progressFloat = (pts.size - 1).coerceAtLeast(0).toFloat(),
                    markers = markers,
                    showRiderDot = false,
                    calloutMarkers = selectCalloutMarkers(markers, selectedMarkerIdx),
                    calloutTopLimit = 24f
                )
                c.restore()

                // 3색 단계 바
                val barY = (headerH + mapH).toFloat()
                val totPhase = (session.waitCallSec + session.waitCookSec + session.deliveringSec).coerceAtLeast(1L).toFloat()
                val callW = (session.waitCallSec / totPhase) * imgW
                val cookW = (session.waitCookSec / totPhase) * imgW
                c.drawRect(0f, barY, callW, barY + barH, paints.barCall)
                c.drawRect(callW, barY, callW + cookW, barY + barH, paints.barCook)
                c.drawRect(callW + cookW, barY, imgW.toFloat(), barY + barH, paints.barDeliv)

                // 하단 출처 바
                val footY = barY + barH
                c.drawRect(0f, footY, imgW.toFloat(), totalH.toFloat(), paints.solidDarkBg)
                paints.attribText.textAlign = Paint.Align.LEFT
                c.drawText(attrib, 28f, footY + 40f, paints.attribText)
                paints.attribText.textAlign = Paint.Align.RIGHT
                c.drawText("yhlee.cloud", imgW - 28f, footY + 40f, paints.attribText)
                paints.attribText.textAlign = Paint.Align.LEFT

                val where = savePngToGallery(appCtx, bmp, session.workDate)
                return Result.success(where)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        } catch (t: Throwable) {
            return Result.failure(t)
        } finally {
            tileCache.values.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
            tileCache.clear()
        }
    }

    /**
     * Full HD 1080×1920 30fps (10Mbps) H.264 MP4 타임랩스 동영상을 생성해 갤러리(Movies/배달장부)에 저장한다.
     */
    fun exportToGallery(
        context: Context,
        session: RideSessionRecord,
        dayNetWon: Long,
        dayDeliveries: Int,
        serverUrl: String,
        sessionCookie: String,
        mergedCount: Int = 1,
        onProgress: (String) -> Unit
    ): Result<String> {
        val (rawPts, rawBreaks) = parseTrackPointsWithBreaks(session.trackJson)
        val rawMarkers = parseMarkers(session.eventsJson, rawPts)
        val (pts, breakBefore, markers) = if (mergedCount > 1 || rawBreaks.any { it }) {
            Triple(rawPts, rawBreaks, rawMarkers)
        } else {
            val (rp, rm) = reconstructTruncatedTail(rawPts, rawMarkers)
            Triple(rp, BooleanArray(rp.size), rm)
        }
        if (pts.size < 2) {
            return Result.failure(IllegalStateException("GPS 이동 경로가 2개 이상 기록된 운행에서만 동영상을 만들 수 있습니다."))
        }
        val totalOrders = if (dayDeliveries > 0) dayDeliveries else maxOf(session.completedOrders, markers.count { it.type == "deliver" })

        val cumDist = DoubleArray(pts.size)
        for (i in 1 until pts.size) {
            val segKm = if (i < breakBefore.size && breakBefore[i]) 0.05
            else haversineKm(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second)
            cumDist[i] = cumDist[i - 1] + segKm
        }
        val pathTotalKm = cumDist.last().coerceAtLeast(0.001)
        val dispTotalKm = if (session.distanceKm > 0.05) session.distanceKm else computePathKm(pts, breakBefore)
        val isBlueSeg = buildBlueLegFlags(pts.size, markers, breakBefore)

        val (ovLat, ovLng, ovZoom) = computeFitBounds(pts, markers, FHD_W, FHD_H - 420)
        val followZoom = (ovZoom + 1).coerceIn(14, 16)

        val appCtx = context.applicationContext
        val tileCache = HashMap<String, Bitmap>()
        var sawVworld = false
        val neededTiles = LinkedHashSet<Triple<Int, Int, Int>>()

        neededTiles.addAll(collectTilesForView(ovLat, ovLng, ovZoom, FHD_W, FHD_H))
        val sampleStep = (pts.size / 36).coerceAtLeast(1)
        for (i in pts.indices step sampleStep) {
            neededTiles.addAll(collectTilesForView(pts[i].first, pts[i].second, followZoom, FHD_W, FHD_H))
        }
        for (m in markers) {
            if (m.type == "pickup" || m.type == "deliver") {
                neededTiles.addAll(collectTilesForView(m.lat, m.lng, followZoom, FHD_W, FHD_H))
            }
        }
        neededTiles.addAll(collectTilesForView(pts.last().first, pts.last().second, followZoom, FHD_W, FHD_H))

        val tileList = neededTiles.toList().take(280)
        tileList.forEachIndexed { idx, (z, tx, ty) ->
            onProgress("🗺️ 고화질 지도 타일 준비 중... (${idx + 1}/${tileList.size})")
            val pair = fetchTileSync(appCtx, serverUrl, sessionCookie, z, tx, ty)
            if (pair != null) {
                tileCache["$z/$tx/$ty"] = pair.first
                if (pair.second == "vworld") sawVworld = true
            }
        }

        val tmpFile = File(appCtx.cacheDir, "tmp_route_fhd_${System.currentTimeMillis()}.mp4")
        try {
            val rideSec = (12 + totalOrders / 4).coerceIn(14, 24)
            val introFrames = FPS * 1
            val rideFrames = FPS * rideSec
            val zoomOutFrames = FPS * 1
            val outroFrames = FPS * 4
            val totalFrames = introFrames + rideFrames + zoomOutFrames + outroFrames

            val (encoder, videoW, videoH) = configureAvcEncoder()
            val uiScale = videoW / 720f
            var muxer: MediaMuxer? = null
            var inputSurface: android.view.Surface? = null
            var muxerStarted = false
            var trackIndex = -1
            var outFrameIdx = 0L
            val bufInfo = MediaCodec.BufferInfo()
            val outInfo = MediaCodec.BufferInfo()
            val frameDurUs = 1_000_000L / FPS

            fun drain(endOfStream: Boolean) {
                if (endOfStream) encoder.signalEndOfInputStream()
                var eosRetries = 0
                var firstPoll = true
                while (true) {
                    val timeoutUs = when {
                        endOfStream -> 10_000L
                        firstPoll -> 2_000L
                        else -> 0L
                    }
                    firstPoll = false
                    val outIdx = encoder.dequeueOutputBuffer(bufInfo, timeoutUs)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                            eosRetries++
                            if (eosRetries > 300) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val m = muxer ?: error("Muxer null")
                            trackIndex = m.addTrack(encoder.outputFormat)
                            m.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val encoded = encoder.getOutputBuffer(outIdx)
                            if (encoded != null && bufInfo.size > 0 && (bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                if (muxerStarted) {
                                    encoded.position(bufInfo.offset)
                                    encoded.limit(bufInfo.offset + bufInfo.size)
                                    outInfo.set(bufInfo.offset, bufInfo.size, outFrameIdx * frameDurUs, bufInfo.flags)
                                    muxer?.writeSampleData(trackIndex, encoded, outInfo)
                                    outFrameIdx++
                                }
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            val paints = VideoPaints(uiScale)
            val mergeTag = if (mergedCount > 1) " (${mergedCount}회 통합)" else ""
            val headerTop = "${session.workDate}$mergeTag · ${session.startedAt} ~ ${session.endedAt} · ${formatDurHM(session.durationSec)}"
            val attribText = if (sawVworld) "출처: 국토교통부 브이월드" else "© OpenStreetMap 기여자"
            val resLabel = if (videoW >= 1080) "1080p" else "720p"

            var smoothCamLat = pts.first().first
            var smoothCamLng = pts.first().second
            val delivTotal = markers.count { it.type == "deliver" }

            try {
                inputSurface = encoder.createInputSurface()
                encoder.start()
                muxer = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                for (f in 0 until totalFrames) {
                    if (f % 15 == 0) {
                        val pct = ((f * 100) / totalFrames).coerceIn(1, 99)
                        onProgress("🎬 고화질($resLabel) 인코딩 중... ${pct}%")
                    }

                    val canvas = inputSurface.lockCanvas(null)
                    try {
                        when {
                            f < introFrames -> {
                                drawVideoFrame(
                                    canvas, paints, tileCache, videoW.toFloat(), videoH.toFloat(), uiScale,
                                    ovLat, ovLng, ovZoom, pts, breakBefore, isBlueSeg, (pts.size - 1).toFloat(), markers,
                                    headerTop, totalOrders, totalOrders, dayNetWon, dayNetWon > 0L,
                                    dispTotalKm, session.durationSec, false, attribText, 0f
                                )
                            }
                            f < introFrames + rideFrames -> {
                                val t = (f - introFrames).toFloat() / (rideFrames - 1).coerceAtLeast(1).toFloat()
                                val progF = progressForDistanceFraction(cumDist, pathTotalKm, t.toDouble())
                                val idx0 = floor(progF).toInt().coerceIn(0, pts.lastIndex)
                                val idx1 = (idx0 + 1).coerceAtMost(pts.lastIndex)
                                val frac = (progF - idx0).toDouble().coerceIn(0.0, 1.0)
                                val curLat = pts[idx0].first + (pts[idx1].first - pts[idx0].first) * frac
                                val curLng = pts[idx0].second + (pts[idx1].second - pts[idx0].second) * frac

                                if (f == introFrames) {
                                    smoothCamLat = curLat
                                    smoothCamLng = curLng
                                } else {
                                    smoothCamLat += (curLat - smoothCamLat) * 0.16
                                    smoothCamLng += (curLng - smoothCamLng) * 0.16
                                }

                                val delivPassed = markers.count { it.type == "deliver" && it.trackIdx <= idx0 }
                                val curOrders = if (delivTotal > 0) {
                                    ((delivPassed.toDouble() / delivTotal) * totalOrders).toInt().coerceIn(0, totalOrders)
                                } else {
                                    (t * totalOrders).toInt().coerceIn(0, totalOrders)
                                }
                                val curPay = if (totalOrders > 0 && dayNetWon > 0L) (dayNetWon * curOrders) / totalOrders else 0L
                                val curDist = dispTotalKm * ((cumDist[idx0] + (cumDist[idx1] - cumDist[idx0]) * frac) / pathTotalKm)
                                val curSec = (session.durationSec * t).toLong()

                                drawVideoFrame(
                                    canvas, paints, tileCache, videoW.toFloat(), videoH.toFloat(), uiScale,
                                    smoothCamLat, smoothCamLng, followZoom, pts, breakBefore, isBlueSeg, progF, markers,
                                    headerTop, curOrders, totalOrders, curPay, dayNetWon > 0L,
                                    curDist, curSec, true, attribText, 0f
                                )
                            }
                            f < introFrames + rideFrames + zoomOutFrames -> {
                                val t = (f - introFrames - rideFrames).toFloat() / zoomOutFrames.toFloat()
                                val ease = 1f - (1f - t) * (1f - t)
                                val cLat = smoothCamLat + (ovLat - smoothCamLat) * ease
                                val cLng = smoothCamLng + (ovLng - smoothCamLng) * ease
                                val z = if (t < 0.5f) followZoom else ovZoom
                                drawVideoFrame(
                                    canvas, paints, tileCache, videoW.toFloat(), videoH.toFloat(), uiScale,
                                    cLat, cLng, z, pts, breakBefore, isBlueSeg, (pts.size - 1).toFloat(), markers,
                                    headerTop, totalOrders, totalOrders, dayNetWon, dayNetWon > 0L,
                                    dispTotalKm, session.durationSec, false, attribText, 0f
                                )
                            }
                            else -> {
                                val outIdxF = f - (introFrames + rideFrames + zoomOutFrames)
                                val rawAlpha = (outIdxF.toFloat() / (FPS * 0.55f)).coerceIn(0f, 1f)
                                val outroAlpha = 1f - (1f - rawAlpha) * (1f - rawAlpha) * (1f - rawAlpha)
                                drawVideoFrame(
                                    canvas, paints, tileCache, videoW.toFloat(), videoH.toFloat(), uiScale,
                                    ovLat, ovLng, ovZoom, pts, breakBefore, isBlueSeg, (pts.size - 1).toFloat(), markers,
                                    headerTop, totalOrders, totalOrders, dayNetWon, dayNetWon > 0L,
                                    dispTotalKm, session.durationSec, false, attribText, outroAlpha,
                                    session.waitCallSec, session.waitCookSec, session.deliveringSec
                                )
                            }
                        }
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }
                    drain(endOfStream = false)
                }

                drain(endOfStream = true)
            } finally {
                runCatching { encoder.stop() }
                runCatching { encoder.release() }
                runCatching { inputSurface?.release() }
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { muxer?.release() }
            }

            if (!tmpFile.exists() || tmpFile.length() < 4096L) {
                return Result.failure(IllegalStateException("인코딩된 동영상 파일이 비어 있습니다."))
            }

            onProgress("💾 갤러리에 고화질 MP4 저장 중...")
            val savedWhere = saveMp4ToGallery(appCtx, tmpFile, session.workDate)
            return Result.success("$savedWhere ($resLabel)")
        } catch (t: Throwable) {
            return Result.failure(t)
        } finally {
            runCatching { tmpFile.delete() }
            tileCache.values.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
            tileCache.clear()
        }
    }

    private fun configureAvcEncoder(): Triple<MediaCodec, Int, Int> {
        val configs = listOf(
            Triple(FHD_W, FHD_H, FHD_BITRATE),
            Triple(HD_W, HD_H, HD_BITRATE)
        )
        var lastErr: Throwable? = null
        for ((w, h, br) in configs) {
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, br)
                    setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                }
                enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return Triple(enc, w, h)
            } catch (t: Throwable) {
                lastErr = t
                runCatching { enc.release() }
            }
        }
        throw lastErr ?: IllegalStateException("하드웨어 H.264 인코더 초기화 실패")
    }

    private fun drawVideoFrame(
        canvas: Canvas,
        paints: VideoPaints,
        tileCache: Map<String, Bitmap>,
        w: Float,
        h: Float,
        s: Float,
        camLat: Double,
        camLng: Double,
        zoom: Int,
        pts: List<Pair<Double, Double>>,
        breakBefore: BooleanArray,
        isBlueSeg: BooleanArray,
        progressFloat: Float,
        markers: List<EvMarker>,
        headerTop: String,
        curOrders: Int,
        totalOrders: Int,
        curPayWon: Long,
        showPay: Boolean,
        curDistKm: Double,
        curDurSec: Long,
        showRiderDot: Boolean,
        attribText: String,
        outroAlpha: Float = 0f,
        waitCallSec: Long = 0L,
        waitCookSec: Long = 0L,
        deliveringSec: Long = 0L
    ) {
        val maxIdx = floor(progressFloat).toInt().coerceIn(0, pts.lastIndex)
        val passedMarkers = markers.filter { it.trackIdx <= maxIdx }

        drawMapCanvas(
            canvas = canvas,
            paints = paints,
            tileCache = tileCache,
            w = w,
            h = h,
            camLat = camLat,
            camLng = camLng,
            zoom = zoom,
            pts = pts,
            breakBefore = breakBefore,
            isBlueSeg = isBlueSeg,
            progressFloat = progressFloat,
            markers = passedMarkers,
            showRiderDot = showRiderDot,
            calloutMarkers = passedMarkers.takeLast(2),
            calloutTopLimit = 228f * s
        )

        // 상단 플로팅 다크 요약 카드 (Full HD 선명 텍스트)
        canvas.drawRoundRect(RectF(26f * s, 34f * s, w - 26f * s, 94f * s), 16f * s, 16f * s, paints.topPillBg)
        canvas.drawText("배달장부   $headerTop", w / 2f, 72f * s, paints.topPillText)

        canvas.drawRoundRect(RectF(122f * s, 108f * s, w - 122f * s, 212f * s), 18f * s, 18f * s, paints.counterBg)
        val countPart = "${curOrders}/${totalOrders}건"
        val payPart = if (showPay) "${String.format(Locale.KOREA, "%,d", curPayWon)}원" else ""
        if (payPart.isNotBlank()) {
            val leftStr = "$countPart  ·  "
            val lw = paints.counterWhite.measureText(leftStr)
            val rw = paints.counterGold.measureText(payPart)
            val sx = (w - (lw + rw)) / 2f
            canvas.drawText(leftStr, sx, 158f * s, paints.counterWhite)
            canvas.drawText(payPart, sx + lw, 158f * s, paints.counterGold)
        } else {
            paints.counterWhite.textAlign = Paint.Align.CENTER
            canvas.drawText(countPart, w / 2f, 158f * s, paints.counterWhite)
            paints.counterWhite.textAlign = Paint.Align.LEFT
        }
        val subLine = "${String.format(Locale.US, "%.1f", curDistKm)}km  ·  ${formatDurHM(curDurSec)}"
        canvas.drawText(subLine, w / 2f, 194f * s, paints.counterSub)

        // 좌하단 지도 출처 배지
        paints.attribText.textAlign = Paint.Align.LEFT
        val aw = paints.attribText.measureText(attribText) + 28f * s
        canvas.drawRoundRect(RectF(20f * s, h - 62f * s, 20f * s + aw, h - 22f * s), 10f * s, 10f * s, paints.attribBg)
        canvas.drawText(attribText, 34f * s, h - 36f * s, paints.attribText)

        // 우하단 상시 브랜드 워터마크 (yhlee.cloud)
        val brandText = "yhlee.cloud"
        val bw = paints.brandPillText.measureText(brandText) + 28f * s
        canvas.drawRoundRect(RectF(w - 20f * s - bw, h - 62f * s, w - 20f * s, h - 22f * s), 10f * s, 10f * s, paints.attribBg)
        canvas.drawText(brandText, w - 20f * s - bw / 2f, h - 36f * s, paints.brandPillText)

        // 엔딩 아웃트로 운행 요약표(시·분) + yhlee.cloud 시그니처 카드 (마지막 4초 페이드인)
        if (outroAlpha > 0.01f) {
            val slideY = (1f - outroAlpha) * 26f * s
            val cardW = w - 48f * s
            val cardH = 204f * s
            val cardX = 24f * s
            val cardTop = h - 280f * s + slideY
            val cardRect = RectF(cardX, cardTop, cardX + cardW, cardTop + cardH)
            val aMain = (255 * outroAlpha).toInt().coerceIn(0, 255)

            paints.outroBg.alpha = (240 * outroAlpha).toInt().coerceIn(0, 255)
            paints.outroStroke.alpha = (185 * outroAlpha).toInt().coerceIn(0, 255)
            paints.outroTableHeadBg.alpha = (200 * outroAlpha).toInt().coerceIn(0, 255)
            paints.outroColLabel.alpha = (230 * outroAlpha).toInt().coerceIn(0, 255)
            paints.outroColVal.alpha = aMain
            paints.outroTitle.alpha = aMain
            paints.outroSub.alpha = (235 * outroAlpha).toInt().coerceIn(0, 255)

            canvas.drawRoundRect(cardRect, 20f * s, 20f * s, paints.outroBg)
            canvas.drawRoundRect(cardRect, 20f * s, 20f * s, paints.outroStroke)

            // 상단 4열 요약표 (운행시간 · 콜대기 · 조리대기 · 배달중)
            val innerPad = 14f * s
            val tableW = cardW - innerPad * 2f
            val colW = tableW / 4f
            canvas.drawRoundRect(
                RectF(cardX + innerPad, cardTop + 12f * s, cardX + innerPad + tableW, cardTop + 46f * s),
                9f * s, 9f * s, paints.outroTableHeadBg
            )
            val labels = arrayOf("운행시간", "콜대기", "조리대기", "배달중")
            val values = arrayOf(
                formatDurHM(curDurSec),
                formatDurHM(waitCallSec),
                formatDurHM(waitCookSec),
                formatDurHM(deliveringSec)
            )
            val colors = intArrayOf(
                Color.parseColor("#F8FAFC"),
                Color.parseColor("#38BDF8"),
                Color.parseColor("#F59E0B"),
                Color.parseColor("#34D399")
            )
            for (i in 0 until 4) {
                val colCx = cardX + innerPad + colW * (i + 0.5f)
                canvas.drawText(labels[i], colCx, cardTop + 34f * s, paints.outroColLabel)
                paints.outroColVal.color = colors[i]
                paints.outroColVal.alpha = aMain
                canvas.drawText(values[i], colCx, cardTop + 79f * s, paints.outroColVal)
            }

            // 3색 단계 비율 바 (콜대기 / 조리대기 / 배달중)
            val barLeft = cardX + 20f * s
            val barTop = cardTop + 97f * s
            val barW = cardW - 40f * s
            val barH = 7f * s
            val totPhase = (waitCallSec.coerceAtLeast(0L) + waitCookSec.coerceAtLeast(0L) + deliveringSec.coerceAtLeast(0L)).coerceAtLeast(1L).toFloat()
            val wCall = (waitCallSec.coerceAtLeast(0L) / totPhase) * barW
            val wCook = (waitCookSec.coerceAtLeast(0L) / totPhase) * barW
            canvas.save()
            val barClip = Path().apply {
                addRoundRect(RectF(barLeft, barTop, barLeft + barW, barTop + barH), 4f * s, 4f * s, Path.Direction.CW)
            }
            canvas.clipPath(barClip)
            paints.barCall.alpha = aMain
            paints.barCook.alpha = aMain
            paints.barDeliv.alpha = aMain
            canvas.drawRect(barLeft, barTop, barLeft + wCall, barTop + barH, paints.barCall)
            canvas.drawRect(barLeft + wCall, barTop, barLeft + wCall + wCook, barTop + barH, paints.barCook)
            canvas.drawRect(barLeft + wCall + wCook, barTop, barLeft + barW, barTop + barH, paints.barDeliv)
            paints.barCall.alpha = 255
            paints.barCook.alpha = 255
            paints.barDeliv.alpha = 255
            canvas.restore()

            // 하단 yhlee.cloud 브랜드 & 주행·완료 요약
            canvas.drawText("yhlee.cloud", w / 2f, cardTop + 148f * s, paints.outroTitle)
            canvas.drawText(
                "주행 ${String.format(Locale.US, "%.1f", curDistKm)}km  ·  완료 ${totalOrders}건  ·  오늘도 안전운행 수고하셨습니다",
                w / 2f,
                cardTop + 184f * s,
                paints.outroSub
            )
        }
    }

    private fun drawMapCanvas(
        canvas: Canvas,
        paints: VideoPaints,
        tileCache: Map<String, Bitmap>,
        w: Float,
        h: Float,
        camLat: Double,
        camLng: Double,
        zoom: Int,
        pts: List<Pair<Double, Double>>,
        breakBefore: BooleanArray,
        isBlueSeg: BooleanArray,
        progressFloat: Float,
        markers: List<EvMarker>,
        showRiderDot: Boolean,
        calloutMarkers: List<EvMarker>,
        calloutTopLimit: Float
    ) {
        val s = paints.scale
        canvas.drawRect(0f, 0f, w, h, paints.bg)
        val tileSize = (256.0 * TILE_SCALE).toInt()
        val (cx, cy) = latLngToWorldPx(camLat, camLng, zoom)
        val topLeftX = cx * TILE_SCALE - w / 2.0
        val topLeftY = cy * TILE_SCALE - h / 2.0

        val minTx = floor(topLeftX / tileSize).toInt()
        val maxTx = floor((topLeftX + w) / tileSize).toInt()
        val minTy = floor(topLeftY / tileSize).toInt()
        val maxTy = floor((topLeftY + h) / tileSize).toInt()
        val maxCoord = 1 shl zoom

        val dstRect = Rect()
        for (tx in minTx..maxTx) {
            for (ty in minTy..maxTy) {
                if (tx < 0 || ty < 0 || tx >= maxCoord || ty >= maxCoord) continue
                val left = (tx * tileSize - topLeftX).toInt()
                val top = (ty * tileSize - topLeftY).toInt()
                dstRect.set(left, top, left + tileSize + 1, top + tileSize + 1)
                val bmp = tileCache["$zoom/$tx/$ty"]
                if (bmp != null && !bmp.isRecycled) {
                    canvas.drawBitmap(bmp, null, dstRect, paints.tilePaint)
                } else {
                    canvas.drawRect(dstRect, paints.tileBg)
                    canvas.drawRect(dstRect, paints.tileGrid)
                }
            }
        }
        canvas.drawRect(0f, 0f, w, h, paints.veil)

        fun toScreen(lat: Double, lng: Double): Pair<Float, Float> {
            val (wx, wy) = latLngToWorldPx(lat, lng, zoom)
            return ((wx * TILE_SCALE) - topLeftX).toFloat() to ((wy * TILE_SCALE) - topLeftY).toFloat()
        }

        if (pts.size >= 2) {
            val maxIdx = floor(progressFloat).toInt().coerceIn(0, pts.lastIndex)
            val nextIdx = (maxIdx + 1).coerceAtMost(pts.lastIndex)
            val frac = (progressFloat - maxIdx).toDouble().coerceIn(0.0, 1.0)
            val headLat = pts[maxIdx].first + (pts[nextIdx].first - pts[maxIdx].first) * frac
            val headLng = pts[maxIdx].second + (pts[nextIdx].second - pts[maxIdx].second) * frac
            val (hx, hy) = toScreen(headLat, headLng)

            if (maxIdx >= 1 || frac > 0.01) {
                val fullPath = Path()
                val (s0x, s0y) = toScreen(pts[0].first, pts[0].second)
                fullPath.moveTo(s0x, s0y)
                for (i in 1..maxIdx) {
                    val (px, py) = toScreen(pts[i].first, pts[i].second)
                    if (i < breakBefore.size && breakBefore[i]) fullPath.moveTo(px, py)
                    else fullPath.lineTo(px, py)
                }
                if (nextIdx > maxIdx && !(nextIdx < breakBefore.size && breakBefore[nextIdx])) {
                    fullPath.lineTo(hx, hy)
                }
                canvas.drawPath(fullPath, paints.routeCasing)
                canvas.drawPath(fullPath, paints.routeGray)

                val bluePath = Path()
                var inBlue = false
                for (i in 1..maxIdx) {
                    val isBreak = i < breakBefore.size && breakBefore[i]
                    if (isBlueSeg[i] && !isBreak) {
                        val (ax, ay) = toScreen(pts[i - 1].first, pts[i - 1].second)
                        val (bx, by) = toScreen(pts[i].first, pts[i].second)
                        if (!inBlue) bluePath.moveTo(ax, ay)
                        bluePath.lineTo(bx, by)
                        inBlue = true
                    } else inBlue = false
                }
                if (nextIdx > maxIdx && isBlueSeg[nextIdx] && !(nextIdx < breakBefore.size && breakBefore[nextIdx])) {
                    val (ax, ay) = toScreen(pts[maxIdx].first, pts[maxIdx].second)
                    if (!inBlue) bluePath.moveTo(ax, ay)
                    bluePath.lineTo(hx, hy)
                }
                canvas.drawPath(bluePath, paints.routeBlue)
            }

            if (showRiderDot) {
                canvas.drawCircle(hx, hy, 18f * s, paints.riderGlow)
                canvas.drawCircle(hx, hy, 11f * s, paints.riderDot)
                canvas.drawCircle(hx, hy, 11f * s, paints.whiteStroke)
            }
        }

        // 번호형 마커(🟨 픽업 / ⬛ 전달 / 🔴 단속)
        for (m in markers) {
            val (mx, my) = toScreen(m.lat, m.lng)
            if (mx < -40f * s || mx > w + 40f * s || my < -40f * s || my > h + 40f * s) continue
            val half = 18f * s
            val r = RectF(mx - half, my - half, mx + half, my + half)
            when (m.type) {
                "pickup" -> {
                    canvas.drawRoundRect(r, 8f * s, 8f * s, paints.pickupBg)
                    canvas.drawRoundRect(r, 8f * s, 8f * s, paints.pickupStroke)
                    canvas.drawText(if (m.seq > 0) m.seq.toString() else "P", mx, my + 7f * s, paints.badgeDark)
                }
                "deliver" -> {
                    canvas.drawRoundRect(r, 8f * s, 8f * s, paints.deliverBg)
                    canvas.drawRoundRect(r, 8f * s, 8f * s, paints.deliverStroke)
                    canvas.drawText(if (m.seq > 0) m.seq.toString() else "D", mx, my + 7f * s, paints.badgeGold)
                }
                else -> {
                    canvas.drawCircle(mx, my, 15f * s, paints.camBg)
                    canvas.drawCircle(mx, my, 15f * s, paints.whiteStroke)
                    canvas.drawText("C", mx, my + 6f * s, paints.badgeGold)
                }
            }
        }

        // 말풍선 콜아웃
        val drawnRects = ArrayList<RectF>()
        for (m in calloutMarkers) {
            val (mx, my) = toScreen(m.lat, m.lng)
            if (mx < 10f || mx > w - 10f || my < calloutTopLimit || my > h - 60f * s) continue
            val plat = m.plat.ifBlank { "배달" }
            val kind = when (m.type) {
                "pickup" -> "픽업"
                "deliver" -> "전달"
                else -> "단속"
            }
            val extra = when {
                m.type == "pickup" && m.cookSec > 0L -> {
                    val cm = m.cookSec / 60
                    val cs = m.cookSec % 60
                    if (cm > 0) "조리 ${cm}분 ${cs}초" else "조리 ${cs}초"
                }
                m.timeText.isNotBlank() -> m.timeText
                m.seq > 0 -> "#${m.seq}"
                else -> ""
            }
            paints.calloutText.textAlign = Paint.Align.LEFT
            val platW = paints.calloutText.measureText(plat) + 22f * s
            val kindW = paints.calloutText.measureText(kind) + 22f * s
            val extraW = if (extra.isNotBlank()) paints.calloutText.measureText(extra) + 22f * s else 0f
            val pillW = platW + kindW + extraW + 24f * s
            val pillH = 44f * s
            val px = (mx - pillW / 2f).coerceIn(14f * s, (w - pillW - 14f * s).coerceAtLeast(14f * s))
            var py = (my - 72f * s).coerceIn(calloutTopLimit, (h - 110f * s).coerceAtLeast(calloutTopLimit))
            for (prev in drawnRects) {
                if (RectF.intersects(RectF(px, py, px + pillW, py + pillH), prev)) {
                    py = (prev.top - pillH - 8f * s).coerceAtLeast(calloutTopLimit)
                }
            }
            val box = RectF(px, py, px + pillW, py + pillH)
            drawnRects.add(box)
            canvas.drawRoundRect(box, 10f * s, 10f * s, paints.calloutBg)

            paints.chip.color = Color.parseColor(
                when (plat) {
                    "쿠팡" -> "#0284C7"
                    "배민" -> "#14B8A6"
                    else -> "#475569"
                }
            )
            val rPlat = RectF(px + 6f * s, py + 6f * s, px + 6f * s + platW, py + pillH - 6f * s)
            canvas.drawRoundRect(rPlat, 6f * s, 6f * s, paints.chip)
            paints.calloutText.color = Color.WHITE
            paints.calloutText.textAlign = Paint.Align.CENTER
            canvas.drawText(plat, rPlat.centerX(), py + pillH * 0.66f, paints.calloutText)

            paints.chip.color = Color.parseColor(
                when (m.type) {
                    "pickup" -> "#FACC15"
                    "deliver" -> "#334155"
                    else -> "#DC2626"
                }
            )
            val rKind = RectF(rPlat.right + 5f * s, py + 6f * s, rPlat.right + 5f * s + kindW, py + pillH - 6f * s)
            canvas.drawRoundRect(rKind, 6f * s, 6f * s, paints.chip)
            paints.calloutText.color = if (m.type == "pickup") Color.parseColor("#0F172A") else Color.parseColor("#FACC15")
            canvas.drawText(kind, rKind.centerX(), py + pillH * 0.66f, paints.calloutText)

            if (extra.isNotBlank()) {
                paints.calloutText.color = Color.WHITE
                paints.calloutText.textAlign = Paint.Align.LEFT
                canvas.drawText(extra, rKind.right + 10f * s, py + pillH * 0.66f, paints.calloutText)
            }
        }
    }

    private fun selectCalloutMarkers(markers: List<EvMarker>, selectedIdx: Int): List<EvMarker> {
        if (markers.isEmpty()) return emptyList()
        if (selectedIdx in markers.indices) return listOf(markers[selectedIdx])
        return markers.takeLast(2)
    }

    private fun collectTilesForView(cLat: Double, cLng: Double, z: Int, viewW: Int, viewH: Int): List<Triple<Int, Int, Int>> {
        val out = ArrayList<Triple<Int, Int, Int>>()
        val tileSize = (256.0 * TILE_SCALE).toInt()
        val (cx, cy) = latLngToWorldPx(cLat, cLng, z)
        val tlX = cx * TILE_SCALE - viewW / 2.0
        val tlY = cy * TILE_SCALE - viewH / 2.0
        val minTx = floor(tlX / tileSize).toInt() - 1
        val maxTx = floor((tlX + viewW) / tileSize).toInt() + 1
        val minTy = floor(tlY / tileSize).toInt() - 1
        val maxTy = floor((tlY + viewH) / tileSize).toInt() + 1
        val maxC = 1 shl z
        for (tx in minTx..maxTx) {
            for (ty in minTy..maxTy) {
                if (tx in 0 until maxC && ty in 0 until maxC) out.add(Triple(z, tx, ty))
            }
        }
        return out
    }

    private fun savePngToGallery(context: Context, bitmap: Bitmap, workDate: String): String {
        val ts = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val safeDate = workDate.replace(Regex("[^0-9\\-]"), "").ifBlank { "ride" }
        val fileName = "delivery-route-${safeDate}-${ts}.png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/배달장부")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore image insert failed")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) error("PNG compress failed")
            } ?: error("OutputStream null")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            return "갤러리(Pictures/배달장부)"
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "배달장부").apply { mkdirs() }
            val dst = File(dir, fileName)
            FileOutputStream(dst).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) error("PNG compress failed")
            }
            MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf("image/png"), null)
            return dst.name
        }
    }

    private fun saveMp4ToGallery(context: Context, tmpFile: File, workDate: String): String {
        val ts = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val safeDate = workDate.replace(Regex("[^0-9\\-]"), "").ifBlank { "ride" }
        val fileName = "delivery-route-${safeDate}-${ts}.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/배달장부")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore video insert failed")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(tmpFile).use { it.copyTo(out) }
            } ?: error("OutputStream null")
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            return "갤러리(Movies/배달장부)"
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "배달장부").apply { mkdirs() }
            val dst = File(dir, fileName)
            FileInputStream(tmpFile).use { input ->
                FileOutputStream(dst).use { out -> input.copyTo(out) }
            }
            MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf("video/mp4"), null)
            return dst.name
        }
    }

    /**
     * 구버전 600점 상한으로 뒤쪽 GPS 경로가 잘려 마지막 점에 몰려 저장된 운행 기록도
     * 실제 픽업/전달 마커 좌표를 순서대로 보간 연결해 전체 건수(예: 38건)까지 끊김 없이 재생한다.
     */
    private fun reconstructTruncatedTail(
        rawPts: List<Pair<Double, Double>>,
        rawMarkers: List<EvMarker>
    ): Pair<List<Pair<Double, Double>>, List<EvMarker>> {
        if (rawMarkers.isEmpty()) return rawPts to rawMarkers

        if (rawPts.size < 2) {
            val routeMarkers = rawMarkers.filter { it.type == "pickup" || it.type == "deliver" }
            if (routeMarkers.size < 2) return rawPts to rawMarkers
            val outPts = ArrayList<Pair<Double, Double>>()
            val outMarkers = ArrayList<EvMarker>(rawMarkers.size)
            var curLat = routeMarkers.first().lat
            var curLng = routeMarkers.first().lng
            outPts.add(curLat to curLng)
            for (m in rawMarkers) {
                if (m.type == "pickup" || m.type == "deliver") {
                    appendInterpolatedLeg(outPts, curLat, curLng, m.lat, m.lng)
                    curLat = m.lat
                    curLng = m.lng
                    outMarkers.add(m.copy(trackIdx = outPts.lastIndex))
                } else {
                    outMarkers.add(m.copy(trackIdx = outPts.lastIndex))
                }
            }
            return outPts to outMarkers
        }

        val lastRawIdx = rawPts.lastIndex
        var tailRouteCount = 0
        var maxTailDistKm = 0.0
        val tailAnchor = rawPts[lastRawIdx]
        for (m in rawMarkers) {
            if ((m.type == "pickup" || m.type == "deliver") && m.trackIdx >= lastRawIdx) {
                tailRouteCount++
                val d = haversineKm(tailAnchor.first, tailAnchor.second, m.lat, m.lng)
                if (d > maxTailDistKm) maxTailDistKm = d
            }
        }
        if (tailRouteCount < 2 && maxTailDistKm <= 0.08) {
            return rawPts to rawMarkers
        }

        val outPts = ArrayList<Pair<Double, Double>>(rawPts.size + tailRouteCount * 10)
        outPts.addAll(rawPts)
        val outMarkers = ArrayList<EvMarker>(rawMarkers.size)
        var curLat = tailAnchor.first
        var curLng = tailAnchor.second
        for (m in rawMarkers) {
            if ((m.type == "pickup" || m.type == "deliver") && m.trackIdx >= lastRawIdx) {
                appendInterpolatedLeg(outPts, curLat, curLng, m.lat, m.lng)
                curLat = m.lat
                curLng = m.lng
                outMarkers.add(m.copy(trackIdx = outPts.lastIndex))
            } else {
                outMarkers.add(m)
            }
        }
        return outPts to outMarkers
    }

    private fun appendInterpolatedLeg(
        outPts: MutableList<Pair<Double, Double>>,
        fromLat: Double,
        fromLng: Double,
        toLat: Double,
        toLng: Double
    ) {
        val dKm = haversineKm(fromLat, fromLng, toLat, toLng)
        if (dKm <= 0.012) return
        val steps = ceil(dKm / 0.08).toInt().coerceIn(1, 25)
        for (step in 1..steps) {
            val r = step.toDouble() / steps.toDouble()
            outPts.add((fromLat + (toLat - fromLat) * r) to (fromLng + (toLng - fromLng) * r))
        }
    }

    private fun progressForDistanceFraction(cumDist: DoubleArray, pathTotalKm: Double, t: Double): Float {
        if (cumDist.size < 2) return 0f
        if (t <= 0.0) return 0f
        if (t >= 1.0) return (cumDist.size - 1).toFloat()
        val target = t * pathTotalKm
        var lo = 0
        var hi = cumDist.lastIndex
        while (lo < hi - 1) {
            val mid = (lo + hi) ushr 1
            if (cumDist[mid] <= target) lo = mid else hi = mid
        }
        val seg = cumDist[hi] - cumDist[lo]
        val frac = if (seg > 1e-9) ((target - cumDist[lo]) / seg).coerceIn(0.0, 1.0) else 0.0
        return (lo + frac).toFloat()
    }

    private fun buildBlueLegFlags(ptCount: Int, markers: List<EvMarker>, breakBefore: BooleanArray): BooleanArray {
        val blue = BooleanArray(ptCount)
        val sorted = markers.filter { it.type == "pickup" || it.type == "deliver" }.sortedBy { it.trackIdx }
        if (sorted.isEmpty()) {
            for (i in 1 until ptCount) blue[i] = !(i < breakBefore.size && breakBefore[i])
            return blue
        }
        var carrying = 0
        var mPtr = 0
        for (i in 0 until ptCount) {
            if (i > 0 && i < breakBefore.size && breakBefore[i]) carrying = 0
            while (mPtr < sorted.size && sorted[mPtr].trackIdx <= i) {
                if (sorted[mPtr].type == "pickup") carrying++
                else if (sorted[mPtr].type == "deliver") carrying = (carrying - 1).coerceAtLeast(0)
                mPtr++
            }
            if (i > 0 && !(i < breakBefore.size && breakBefore[i]) && carrying > 0) blue[i] = true
        }
        return blue
    }

    private fun computePathKm(pts: List<Pair<Double, Double>>, breakBefore: BooleanArray): Double {
        var total = 0.0
        for (i in 1 until pts.size) {
            if (i < breakBefore.size && breakBefore[i]) continue
            total += haversineKm(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second)
        }
        return total
    }

    private fun parseTrackPointsWithBreaks(trackJson: String): Pair<List<Pair<Double, Double>>, BooleanArray> {
        val pts = ArrayList<Pair<Double, Double>>()
        val brks = ArrayList<Boolean>()
        runCatching {
            val arr = JSONArray(trackJson)
            for (i in 0 until arr.length()) {
                val p = arr.optJSONArray(i) ?: continue
                if (p.length() >= 2) {
                    pts.add(p.getDouble(0) to p.getDouble(1))
                    brks.add(p.length() >= 3 && p.optInt(2, 0) == 1)
                }
            }
        }
        return pts to BooleanArray(brks.size) { brks[it] }
    }

    private fun parseMarkers(eventsJson: String, pts: List<Pair<Double, Double>>): List<EvMarker> {
        val mks = ArrayList<EvMarker>()
        var pSeq = 0
        var dSeq = 0
        runCatching {
            val arr = JSONArray(eventsJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("t", "")
                val lat = o.optDouble("lat", Double.NaN)
                val lng = o.optDouble("lng", Double.NaN)
                if (lat.isNaN() || lng.isNaN()) continue
                val lbl = o.optString("l", "")
                val plat = o.optString("plat", "").ifBlank {
                    when {
                        lbl.contains("쿠팡") -> "쿠팡"
                        lbl.contains("배민") -> "배민"
                        else -> ""
                    }
                }
                var seq = o.optInt("seq", 0)
                if (t == "pickup") { pSeq++; if (seq <= 0) seq = pSeq }
                else if (t == "deliver") { dSeq++; if (seq <= 0) seq = dSeq }

                var idx = o.optInt("idx", -1)
                if (idx < 0 && pts.isNotEmpty()) {
                    var best = 0
                    var bestD = Double.MAX_VALUE
                    for (pi in pts.indices) {
                        val dl = pts[pi].first - lat
                        val dg = pts[pi].second - lng
                        val d2 = dl * dl + dg * dg
                        if (d2 < bestD) { bestD = d2; best = pi }
                    }
                    idx = best
                }
                mks.add(EvMarker(t, lat, lng, plat, seq, o.optLong("cook", 0L), o.optString("tm", ""), idx.coerceIn(0, (pts.size - 1).coerceAtLeast(0))))
            }
        }
        return mks
    }

    private fun computeFitBounds(
        pts: List<Pair<Double, Double>>,
        markers: List<EvMarker>,
        viewW: Int,
        viewH: Int
    ): Triple<Double, Double, Int> {
        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLng = Double.MAX_VALUE
        var maxLng = -Double.MAX_VALUE
        for ((la, ln) in pts) {
            if (la < minLat) minLat = la
            if (la > maxLat) maxLat = la
            if (ln < minLng) minLng = ln
            if (ln > maxLng) maxLng = ln
        }
        for (m in markers) {
            if (m.lat < minLat) minLat = m.lat
            if (m.lat > maxLat) maxLat = m.lat
            if (m.lng < minLng) minLng = m.lng
            if (m.lng > maxLng) maxLng = m.lng
        }
        val cLat = (minLat + maxLat) / 2.0
        val cLng = (minLng + maxLng) / 2.0
        var bestZ = 16
        for (z in 17 downTo 11) {
            val (x1, y1) = latLngToWorldPx(maxLat, minLng, z)
            val (x2, y2) = latLngToWorldPx(minLat, maxLng, z)
            if (abs(x2 - x1) * TILE_SCALE <= viewW * 0.78 && abs(y2 - y1) * TILE_SCALE <= viewH * 0.72) {
                bestZ = z
                break
            }
            bestZ = z
        }
        return Triple(cLat, cLng, bestZ.coerceIn(11, 16))
    }

    private fun isPng(bytes: ByteArray?): Boolean =
        bytes != null && bytes.size > 100 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()

    private fun fetchTileSync(
        appCtx: Context,
        serverUrl: String,
        sessionCookie: String,
        z: Int,
        x: Int,
        y: Int
    ): Pair<Bitmap, String>? {
        val vwDir = File(appCtx.cacheDir, "vworld_tiles/$z/$x")
        val vwFile = File(vwDir, "$y.png")
        val osmDir = File(appCtx.cacheDir, "osm_tiles/$z/$x")
        val osmFile = File(osmDir, "$y.png")

        var loaded: ByteArray? = null
        var prov = "osm"

        if (vwFile.exists() && vwFile.length() > 100L) {
            val raw = runCatching { vwFile.readBytes() }.getOrNull()
            if (isPng(raw)) { loaded = raw; prov = "vworld" }
        }
        if (loaded == null && serverUrl.startsWith("https://") && sessionCookie.isNotBlank()) {
            val req = Request.Builder()
                .url("${serverUrl.trimEnd('/')}/api/map-tiles/$z/$x/$y.png?v=vw")
                .header("Cookie", sessionCookie)
                .header("User-Agent", "yhlee-delivery-ledger/2.1 (Android)")
                .get()
                .build()
            val pair = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val p = resp.header("X-Map-Attribution") ?: "vworld"
                        val raw = resp.body?.bytes()
                        if (isPng(raw)) raw!! to p else null
                    } else null
                }
            }.getOrNull()
            if (pair != null) {
                loaded = pair.first
                prov = pair.second
                val d = if (prov == "vworld") vwDir else osmDir
                val f = if (prov == "vworld") vwFile else osmFile
                runCatching { d.mkdirs(); f.writeBytes(pair.first) }
            }
        }
        if (loaded == null) {
            prov = "osm"
            loaded = if (osmFile.exists() && osmFile.length() > 100L) {
                runCatching { osmFile.readBytes() }.getOrNull()?.takeIf { isPng(it) }
            } else {
                val req = Request.Builder()
                    .url("https://tile.openstreetmap.org/$z/$x/$y.png")
                    .header("User-Agent", "yhlee-delivery-ledger/2.1 (Android)")
                    .get()
                    .build()
                runCatching {
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body?.bytes() else null
                    }
                }.getOrNull()?.takeIf { isPng(it) }?.also { raw ->
                    runCatching { osmDir.mkdirs(); osmFile.writeBytes(raw) }
                }
            }
        }
        val raw = loaded ?: return null
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return null
        return bmp to prov
    }

    private fun latLngToWorldPx(lat: Double, lng: Double, z: Int): Pair<Double, Double> {
        val scale = 256.0 * 2.0.pow(z.toDouble())
        val x = ((lng + 180.0) / 360.0) * scale
        val sinLat = sin(lat * PI / 180.0).coerceIn(-0.9999, 0.9999)
        val y = (0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)) * scale
        return x to y
    }

    private fun haversineKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
    }

    private fun formatDurHM(sec: Long): String {
        val m = (sec.coerceAtLeast(0L) + 30L) / 60L
        val h = m / 60L
        val rm = m % 60L
        return when {
            h > 0L && rm == 0L -> "${h}시간"
            h > 0L -> "${h}시간 ${rm}분"
            else -> "${rm}분"
        }
    }

    private class VideoPaints(val scale: Float) {
        val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val solidDarkBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B1120") }
        val headerPillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#131C31") }
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") }
        val tileBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EEF2F6") }
        val tileGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DBE2EA")
            style = Paint.Style.STROKE
            strokeWidth = 1f * scale
        }
        val veil = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(20, 255, 255, 255) }
        val routeCasing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 11f * scale
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val routeGray = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            style = Paint.Style.STROKE
            strokeWidth = 6.5f * scale
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val routeBlue = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2563EB")
            style = Paint.Style.STROKE
            strokeWidth = 7.5f * scale
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val riderGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 239, 68, 68) }
        val riderDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EF4444") }
        val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.5f * scale
        }
        val pickupBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FACC15") }
        val pickupStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#854D0E")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * scale
        }
        val deliverBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
        val deliverStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FACC15")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * scale
        }
        val camBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DC2626") }
        val badgeDark = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 20f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val badgeGold = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#FACC15")
            textSize = 20f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val calloutBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(244, 15, 23, 42) }
        val chip = Paint(Paint.ANTI_ALIAS_FLAG)
        val calloutText = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.WHITE
            textSize = 19f * scale
            typeface = Typeface.DEFAULT_BOLD
        }
        val topPillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(238, 15, 23, 42) }
        val topPillText = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = 21f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val counterBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(240, 11, 17, 32) }
        val counterWhite = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = 36f * scale
            typeface = Typeface.DEFAULT_BOLD
        }
        val counterGold = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#FACC15")
            textSize = 36f * scale
            typeface = Typeface.DEFAULT_BOLD
        }
        val counterSub = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            textSize = 21f * scale
            textAlign = Paint.Align.CENTER
        }
        val attribBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 15, 23, 42) }
        val attribText = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            textSize = 18f * scale
        }
        val brandPillText = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#FACC15")
            textSize = 18f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val outroBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B1120") }
        val outroStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FACC15")
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * scale
        }
        val outroTableHeadBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E293B") }
        val outroColLabel = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 15.5f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val outroColVal = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = 21f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val outroTitle = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#FACC15")
            textSize = 31f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val outroSub = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            textSize = 16f * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val barCall = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#38BDF8") }
        val barCook = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F59E0B") }
        val barDeliv = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#34D399") }
    }
}
