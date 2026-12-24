package cloud.yhlee.ledger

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
import android.util.AttributeSet
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 무료 OpenStreetMap 실제 한국 도로 지도 타일 위에 GPS 배달 동선과
 * 번호형 픽업(🟨)/전달(⬛) 마커, 구간 하이라이트, 말풍선 콜아웃을 그리는 네이티브 지도 뷰.
 * - 외부 유료 지도 SDK/API 키 0개 (디스크 + 메모리 타일 캐시)
 * - 드래그 이동, 버튼 확대/축소, 마커 탭 콜아웃 지원
 */
class RideTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class MapMarker(
        val type: String,
        val lat: Double,
        val lng: Double,
        val label: String,
        val plat: String,
        val seq: Int,
        val cookSec: Long,
        val timeText: String,
        val trackIdx: Int
    )

    private data class HitBox(val idx: Int, val rect: RectF)

    private var trackPoints: List<Pair<Double, Double>> = emptyList()
    private var breakBefore: BooleanArray = BooleanArray(0)
    private var markers: List<MapMarker> = emptyList()
    private var hitBoxes: ArrayList<HitBox> = ArrayList()
    private var callSec: Long = 0L
    private var cookSec: Long = 0L
    private var delivSec: Long = 0L

    private var zoom: Int = 14
    private var centerLat: Double = 37.716
    private var centerLng: Double = 126.753
    private var selectedMarkerIdx: Int = -1
    private var needsAutoFit: Boolean = true
    private var tileServerUrl: String = ""
    private var tileSessionCookie: String = ""
    private var isVworldActive: Boolean = false

    private var downX = 0f
    private var downY = 0f
    private var downLat = 0.0
    private var downLng = 0.0
    private var dragged = false

    private val dp = resources.displayMetrics.density

    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") }
    private val tilePlaceholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EEF2F6") }
    private val tileGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DBE2EA")
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val softVeilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(34, 255, 255, 255) }

    private val routeCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 6.2f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val highlightRoutePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        style = Paint.Style.STROKE
        strokeWidth = 4.8f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val startPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981") }
    private val endPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EF4444") }
    private val whiteStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
    }
    private val pickupBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FACC15") }
    private val pickupStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#854D0E")
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * dp
    }
    private val deliverBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
    private val deliverStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FACC15")
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * dp
    }
    private val selStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * dp
    }
    private val camPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DC2626") }

    private val badgeDarkText = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textSize = 11.5f * dp
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val badgeGoldText = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.parseColor("#FACC15")
        textSize = 11.5f * dp
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val calloutBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(242, 15, 23, 42) }
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val calloutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * dp
        typeface = Typeface.DEFAULT_BOLD
    }
    private val attribBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(205, 15, 23, 42) }
    private val attribTextPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = 9.5f * dp
    }
    private val barCallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#38BDF8") }
    private val barCookPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F59E0B") }
    private val barDelivPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#34D399") }

    fun setTileServer(serverUrl: String, sessionCookie: String) {
        tileServerUrl = serverUrl.trim().trimEnd('/')
        tileSessionCookie = sessionCookie.trim()
    }

    fun setSession(session: RideSessionRecord) {
        callSec = session.waitCallSec
        cookSec = session.waitCookSec
        delivSec = session.deliveringSec

        val pts = ArrayList<Pair<Double, Double>>()
        val brks = ArrayList<Boolean>()
        runCatching {
            val arr = JSONArray(session.trackJson)
            for (i in 0 until arr.length()) {
                val p = arr.optJSONArray(i) ?: continue
                if (p.length() >= 2) {
                    pts.add(p.getDouble(0) to p.getDouble(1))
                    brks.add(p.length() >= 3 && p.optInt(2, 0) == 1)
                }
            }
        }
        val rawBreaks = BooleanArray(brks.size) { brks[it] }
        trackPoints = pts

        val mks = ArrayList<MapMarker>()
        var pSeq = 0
        var dSeq = 0
        runCatching {
            val arr = JSONArray(session.eventsJson)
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
                if (t == "pickup") {
                    pSeq++
                    if (seq <= 0) seq = pSeq
                } else if (t == "deliver") {
                    dSeq++
                    if (seq <= 0) seq = dSeq
                }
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
                mks.add(
                    MapMarker(
                        type = t,
                        lat = lat,
                        lng = lng,
                        label = lbl,
                        plat = plat,
                        seq = seq,
                        cookSec = o.optLong("cook", 0L),
                        timeText = o.optString("tm", ""),
                        trackIdx = idx
                    )
                )
            }
        }
        if (rawBreaks.any { it }) {
            trackPoints = pts
            breakBefore = rawBreaks
            markers = mks
            selectedMarkerIdx = if (mks.isNotEmpty()) 0 else -1
        } else {
            val (fixedPts, fixedMarkers) = reconstructTruncatedTail(pts, mks)
            trackPoints = fixedPts
            breakBefore = BooleanArray(fixedPts.size)
            markers = fixedMarkers
            selectedMarkerIdx = if (fixedMarkers.isNotEmpty()) 0 else -1
        }
        needsAutoFit = true
        invalidate()
    }

    private fun reconstructTruncatedTail(
        rawPts: List<Pair<Double, Double>>,
        rawMarkers: List<MapMarker>
    ): Pair<List<Pair<Double, Double>>, List<MapMarker>> {
        if (rawMarkers.isEmpty()) return rawPts to rawMarkers
        if (rawPts.size < 2) {
            val routeMarkers = rawMarkers.filter { it.type == "pickup" || it.type == "deliver" }
            if (routeMarkers.size < 2) return rawPts to rawMarkers
            val outPts = ArrayList<Pair<Double, Double>>()
            val outMks = ArrayList<MapMarker>(rawMarkers.size)
            var curLat = routeMarkers.first().lat
            var curLng = routeMarkers.first().lng
            outPts.add(curLat to curLng)
            for (m in rawMarkers) {
                if (m.type == "pickup" || m.type == "deliver") {
                    appendLeg(outPts, curLat, curLng, m.lat, m.lng)
                    curLat = m.lat
                    curLng = m.lng
                    outMks.add(m.copy(trackIdx = outPts.lastIndex))
                } else {
                    outMks.add(m.copy(trackIdx = outPts.lastIndex))
                }
            }
            return outPts to outMks
        }
        val lastRawIdx = rawPts.lastIndex
        val anchor = rawPts[lastRawIdx]
        var tailCount = 0
        var maxDist = 0.0
        for (m in rawMarkers) {
            if ((m.type == "pickup" || m.type == "deliver") && m.trackIdx >= lastRawIdx) {
                tailCount++
                val d = haversineKm(anchor.first, anchor.second, m.lat, m.lng)
                if (d > maxDist) maxDist = d
            }
        }
        if (tailCount < 2 && maxDist <= 0.08) return rawPts to rawMarkers
        val outPts = ArrayList<Pair<Double, Double>>(rawPts.size + tailCount * 10)
        outPts.addAll(rawPts)
        val outMks = ArrayList<MapMarker>(rawMarkers.size)
        var curLat = anchor.first
        var curLng = anchor.second
        for (m in rawMarkers) {
            if ((m.type == "pickup" || m.type == "deliver") && m.trackIdx >= lastRawIdx) {
                appendLeg(outPts, curLat, curLng, m.lat, m.lng)
                curLat = m.lat
                curLng = m.lng
                outMks.add(m.copy(trackIdx = outPts.lastIndex))
            } else {
                outMks.add(m)
            }
        }
        return outPts to outMks
    }

    private fun appendLeg(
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

    private fun haversineKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
    }

    fun zoomIn() {
        if (zoom < 18) {
            zoom++
            invalidate()
        }
    }

    fun zoomOut() {
        if (zoom > 10) {
            zoom--
            invalidate()
        }
    }

    fun fitToRoute() {
        needsAutoFit = true
        autoFitIfNeeded()
        invalidate()
    }

    fun getCurrentSelectedMarkerIdx(): Int = selectedMarkerIdx

    private fun tileScale(): Pair<Int, Double> {
        val tileSizePx = (256f * (dp / 2.4f).coerceIn(1.0f, 1.25f)).toInt()
        return tileSizePx to (tileSizePx / 256.0)
    }

    private fun autoFitIfNeeded() {
        if (!needsAutoFit || width <= 0 || height <= 0) return
        needsAutoFit = false
        val all = ArrayList<Pair<Double, Double>>(trackPoints.size + markers.size)
        all.addAll(trackPoints)
        for (m in markers) all.add(m.lat to m.lng)
        if (all.isEmpty()) {
            centerLat = 37.716
            centerLng = 126.753
            zoom = 13
            return
        }
        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLng = Double.MAX_VALUE
        var maxLng = -Double.MAX_VALUE
        for ((lat, lng) in all) {
            if (lat < minLat) minLat = lat
            if (lat > maxLat) maxLat = lat
            if (lng < minLng) minLng = lng
            if (lng > maxLng) maxLng = lng
        }
        centerLat = (minLat + maxLat) / 2.0
        centerLng = (minLng + maxLng) / 2.0
        val (_, scaleFactor) = tileScale()
        val mapW = width.toDouble()
        val mapH = (height - 20f * dp).coerceAtLeast(120f).toDouble()
        var bestZ = 16
        for (z in 17 downTo 10) {
            val (x1, y1) = latLngToWorldPx(maxLat, minLng, z)
            val (x2, y2) = latLngToWorldPx(minLat, maxLng, z)
            if (abs(x2 - x1) * scaleFactor <= mapW * 0.78 && abs(y2 - y1) * scaleFactor <= mapH * 0.74) {
                bestZ = z
                break
            }
            bestZ = z
        }
        zoom = bestZ.coerceIn(11, 17)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                downY = event.y
                downLat = centerLat
                downLng = centerLng
                dragged = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > 6 * dp || abs(dy) > 6 * dp) dragged = true
                if (dragged) {
                    val (_, scaleFactor) = tileScale()
                    val (wx, wy) = latLngToWorldPx(downLat, downLng, zoom)
                    val (nLat, nLng) = worldPxToLatLng(wx - dx / scaleFactor, wy - dy / scaleFactor, zoom)
                    centerLat = nLat.coerceIn(32.5, 39.0)
                    centerLng = nLng.coerceIn(124.0, 132.0)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!dragged) {
                    var hit = -1
                    for (i in hitBoxes.indices.reversed()) {
                        val b = hitBoxes[i]
                        if (event.x >= b.rect.left - 8 * dp && event.x <= b.rect.right + 8 * dp &&
                            event.y >= b.rect.top - 8 * dp && event.y <= b.rect.bottom + 8 * dp
                        ) {
                            hit = b.idx
                            break
                        }
                    }
                    selectedMarkerIdx = hit
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        autoFitIfNeeded()

        val barH = 11f * dp
        val mapH = h - barH - 6f * dp

        canvas.save()
        val clipPath = Path().apply {
            addRoundRect(RectF(0f, 0f, w, mapH), 12f * dp, 12f * dp, Path.Direction.CW)
        }
        canvas.clipPath(clipPath)
        drawMapArea(canvas, w, mapH, updateHitBoxes = true, drawOverlayAttrib = true)
        canvas.restore()

        // 하단 3색 단계 비율 바 (콜대기 / 조리대기 / 배달중)
        drawPhaseBar(canvas, 0f, mapH + 5f * dp, w, barH)
    }

    private fun drawPhaseBar(canvas: Canvas, x: Float, yTop: Float, w: Float, barH: Float) {
        val total = (callSec + cookSec + delivSec).coerceAtLeast(1L).toFloat()
        val callW = (callSec / total) * w
        val cookW = (cookSec / total) * w
        val delivW = w - callW - cookW
        canvas.drawRect(x, yTop, x + callW, yTop + barH, barCallPaint)
        canvas.drawRect(x + callW, yTop, x + callW + cookW, yTop + barH, barCookPaint)
        canvas.drawRect(x + callW + cookW, yTop, x + callW + cookW + delivW, yTop + barH, barDelivPaint)
    }

    private fun drawMapArea(
        canvas: Canvas,
        w: Float,
        mapH: Float,
        updateHitBoxes: Boolean,
        drawOverlayAttrib: Boolean
    ) {
        canvas.drawRect(0f, 0f, w, mapH, bgPaint)

        // 1) 브이월드 / OpenStreetMap 실제 도로 타일 그리기
        val (tileSizePx, scaleFactor) = tileScale()
        val (cx, cy) = latLngToWorldPx(centerLat, centerLng, zoom)
        val topLeftX = cx * scaleFactor - w / 2.0
        val topLeftY = cy * scaleFactor - mapH / 2.0

        val minTx = floor(topLeftX / tileSizePx).toInt()
        val maxTx = floor((topLeftX + w) / tileSizePx).toInt()
        val minTy = floor(topLeftY / tileSizePx).toInt()
        val maxTy = floor((topLeftY + mapH) / tileSizePx).toInt()
        val maxCoord = 1 shl zoom

        val dstRect = Rect()
        for (tx in minTx..maxTx) {
            for (ty in minTy..maxTy) {
                if (tx < 0 || ty < 0 || tx >= maxCoord || ty >= maxCoord) continue
                val left = (tx * tileSizePx - topLeftX).toInt()
                val top = (ty * tileSizePx - topLeftY).toInt()
                dstRect.set(left, top, left + tileSizePx + 1, top + tileSizePx + 1)
                val entry = getOrFetchTile(context, tileServerUrl, tileSessionCookie, zoom, tx, ty) { postInvalidate() }
                if (entry != null && !entry.bitmap.isRecycled) {
                    if (entry.provider == "vworld") isVworldActive = true
                    canvas.drawBitmap(entry.bitmap, null, dstRect, tilePaint)
                } else {
                    canvas.drawRect(dstRect, tilePlaceholderPaint)
                    canvas.drawRect(dstRect, tileGridPaint)
                }
            }
        }
        canvas.drawRect(0f, 0f, w, mapH, softVeilPaint)

        fun toScreen(lat: Double, lng: Double): Pair<Float, Float> {
            val (wx, wy) = latLngToWorldPx(lat, lng, zoom)
            return ((wx * scaleFactor) - topLeftX).toFloat() to ((wy * scaleFactor) - topLeftY).toFloat()
        }

        // 2) GPS 주행 동선 폴리라인
        if (trackPoints.size >= 2) {
            val path = Path()
            trackPoints.forEachIndexed { idx, (lat, lng) ->
                val (sx, sy) = toScreen(lat, lng)
                if (idx == 0 || (idx < breakBefore.size && breakBefore[idx])) path.moveTo(sx, sy)
                else path.lineTo(sx, sy)
            }
            canvas.drawPath(path, routeCasingPaint)
            canvas.drawPath(path, routePaint)

            // 선택된 주문 구간 파란색 하이라이트
            val sel = markers.getOrNull(selectedMarkerIdx)
            if (sel != null && sel.trackIdx >= 0) {
                var fromIdx = sel.trackIdx
                var toIdx = sel.trackIdx
                if (sel.type == "pickup") {
                    val deliv = markers.firstOrNull { it.type == "deliver" && it.seq == sel.seq }
                    if (deliv != null && deliv.trackIdx > fromIdx) toIdx = deliv.trackIdx
                } else if (sel.type == "deliver") {
                    val pick = markers.firstOrNull { it.type == "pickup" && it.seq == sel.seq }
                    if (pick != null && pick.trackIdx in 0 until toIdx) fromIdx = pick.trackIdx
                }
                if (toIdx > fromIdx) {
                    val legPath = Path()
                    for (i in fromIdx..toIdx.coerceAtMost(trackPoints.lastIndex)) {
                        val (sx, sy) = toScreen(trackPoints[i].first, trackPoints[i].second)
                        if (i == fromIdx || (i < breakBefore.size && breakBefore[i])) legPath.moveTo(sx, sy)
                        else legPath.lineTo(sx, sy)
                    }
                    canvas.drawPath(legPath, highlightRoutePaint)
                }
            }

            // 출발(초록) · 도착(빨강) 점
            val (sx, sy) = toScreen(trackPoints.first().first, trackPoints.first().second)
            val (ex, ey) = toScreen(trackPoints.last().first, trackPoints.last().second)
            canvas.drawCircle(sx, sy, 5.5f * dp, startPaint)
            canvas.drawCircle(sx, sy, 5.5f * dp, whiteStrokePaint)
            canvas.drawCircle(ex, ey, 5.5f * dp, endPaint)
            canvas.drawCircle(ex, ey, 5.5f * dp, whiteStrokePaint)
        } else if (markers.isEmpty()) {
            val box = RectF(w / 2f - 145 * dp, mapH / 2f - 18 * dp, w / 2f + 145 * dp, mapH / 2f + 18 * dp)
            canvas.drawRoundRect(box, 8 * dp, 8 * dp, calloutBgPaint)
            calloutTextPaint.color = Color.WHITE
            calloutTextPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("GPS 경로 없음 (실외 운행 시 자동 기록)", w / 2f, mapH / 2f + 4 * dp, calloutTextPaint)
        }

        // 3) 번호형 픽업(🟨) · 전달(⬛) · 후면단속(🔴) 마커
        if (updateHitBoxes) hitBoxes.clear()
        markers.forEachIndexed { idx, m ->
            val (mx, my) = toScreen(m.lat, m.lng)
            val isSel = idx == selectedMarkerIdx
            val half = (if (isSel) 12.5f else 10.5f) * dp
            val r = RectF(mx - half, my - half, mx + half, my + half)
            if (updateHitBoxes) hitBoxes.add(HitBox(idx, r))

            when (m.type) {
                "pickup" -> {
                    canvas.drawRoundRect(r, 5 * dp, 5 * dp, pickupBgPaint)
                    canvas.drawRoundRect(r, 5 * dp, 5 * dp, if (isSel) selStrokePaint else pickupStrokePaint)
                    canvas.drawText((if (m.seq > 0) m.seq.toString() else "P"), mx, my + 4f * dp, badgeDarkText)
                }
                "deliver" -> {
                    canvas.drawRoundRect(r, 5 * dp, 5 * dp, deliverBgPaint)
                    canvas.drawRoundRect(r, 5 * dp, 5 * dp, if (isSel) selStrokePaint else deliverStrokePaint)
                    canvas.drawText((if (m.seq > 0) m.seq.toString() else "D"), mx, my + 4f * dp, badgeGoldText)
                }
                else -> {
                    canvas.drawCircle(mx, my, 9f * dp, camPaint)
                    canvas.drawCircle(mx, my, 9f * dp, whiteStrokePaint)
                    canvas.drawText("C", mx, my + 3.5f * dp, badgeGoldText)
                }
            }
        }

        // 4) 선택된 마커 말풍선 콜아웃 ([쿠팡] [픽업] 조리 19초)
        val selM = markers.getOrNull(selectedMarkerIdx)
        if (selM != null) {
            val (mx, my) = toScreen(selM.lat, selM.lng)
            val plat = selM.plat.ifBlank { "배달" }
            val kindText = when (selM.type) {
                "pickup" -> "픽업"
                "deliver" -> "전달"
                else -> "단속"
            }
            val extra = when {
                selM.type == "pickup" && selM.cookSec > 0L -> {
                    val cm = selM.cookSec / 60
                    val cs = selM.cookSec % 60
                    if (cm > 0) "조리 ${cm}분 ${cs}초" else "조리 ${cs}초"
                }
                selM.timeText.isNotBlank() -> selM.timeText
                selM.seq > 0 -> "#${selM.seq}"
                else -> ""
            }

            calloutTextPaint.textAlign = Paint.Align.LEFT
            val platW = calloutTextPaint.measureText(plat) + 12 * dp
            val kindW = calloutTextPaint.measureText(kindText) + 12 * dp
            val extraW = if (extra.isNotBlank()) calloutTextPaint.measureText(extra) + 12 * dp else 0f
            val pillW = platW + kindW + extraW + 14 * dp
            val pillH = 26 * dp
            val px = (mx - pillW / 2f).coerceIn(6 * dp, (w - pillW - 6 * dp).coerceAtLeast(6 * dp))
            val py = (my - 42 * dp).coerceAtLeast(6 * dp)

            canvas.drawRoundRect(RectF(px, py, px + pillW, py + pillH), 7 * dp, 7 * dp, calloutBgPaint)

            chipPaint.color = Color.parseColor(
                when (plat) {
                    "쿠팡" -> "#0284C7"
                    "배민" -> "#14B8A6"
                    else -> "#475569"
                }
            )
            val rPlat = RectF(px + 4 * dp, py + 4 * dp, px + 4 * dp + platW, py + pillH - 4 * dp)
            canvas.drawRoundRect(rPlat, 4 * dp, 4 * dp, chipPaint)
            calloutTextPaint.color = Color.WHITE
            calloutTextPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(plat, rPlat.centerX(), py + pillH * 0.66f, calloutTextPaint)

            chipPaint.color = Color.parseColor(
                when (selM.type) {
                    "pickup" -> "#FACC15"
                    "deliver" -> "#334155"
                    else -> "#DC2626"
                }
            )
            val rKind = RectF(rPlat.right + 3 * dp, py + 4 * dp, rPlat.right + 3 * dp + kindW, py + pillH - 4 * dp)
            canvas.drawRoundRect(rKind, 4 * dp, 4 * dp, chipPaint)
            calloutTextPaint.color = if (selM.type == "pickup") Color.parseColor("#0F172A") else Color.parseColor("#FACC15")
            canvas.drawText(kindText, rKind.centerX(), py + pillH * 0.66f, calloutTextPaint)

            if (extra.isNotBlank()) {
                calloutTextPaint.color = Color.WHITE
                calloutTextPaint.textAlign = Paint.Align.LEFT
                canvas.drawText(extra, rKind.right + 6 * dp, py + pillH * 0.66f, calloutTextPaint)
            }
        }

        // 5) 좌하단 지도 출처 배지 (화면 표시용)
        if (drawOverlayAttrib) {
            val attrib = if (isVworldActive) "출처: 국토교통부 브이월드" else "© OpenStreetMap 기여자"
            val aw = attribTextPaint.measureText(attrib) + 12 * dp
            canvas.drawRoundRect(RectF(6 * dp, mapH - 22 * dp, 6 * dp + aw, mapH - 5 * dp), 5 * dp, 5 * dp, attribBgPaint)
            canvas.drawText(attrib, 12 * dp, mapH - 10 * dp, attribTextPaint)
        }
    }

    /**
     * 상단 다크 요약 배너 + 현재 브이월드/OSM 지도 + 동선/마커/말풍선 + 하단 출처 바를
     * 갤러리 저장용 고해상도 PNG Bitmap으로 합성한다.
     */
    fun renderShareCardBitmap(
        headerTopLine: String,
        countText: String,
        payText: String,
        metaLine: String
    ): Bitmap {
        val outW = width.coerceAtLeast((360 * dp).toInt())
        val headerH = (114 * dp).toInt()
        val mapH = (height - 17f * dp).toInt().coerceAtLeast((320 * dp).toInt())
        val barH = (8 * dp).toInt()
        val footerH = (32 * dp).toInt()
        val totalH = headerH + mapH + barH + footerH

        val bmp = Bitmap.createBitmap(outW, totalH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val wF = outW.toFloat()

        // 상단 다크 헤더
        val darkBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B1120") }
        val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#131C31") }
        val topPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            textSize = 11.5f * dp
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val mainWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = 21f * dp
            typeface = Typeface.DEFAULT_BOLD
        }
        val mainGold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FACC15")
            textSize = 21f * dp
            typeface = Typeface.DEFAULT_BOLD
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 11f * dp
            textAlign = Paint.Align.CENTER
        }

        c.drawRect(0f, 0f, wF, headerH.toFloat(), darkBg)
        c.drawRoundRect(RectF(16 * dp, 14 * dp, wF - 16 * dp, 44 * dp), 10 * dp, 10 * dp, pillBg)
        c.drawText("배달장부  ·  $headerTopLine", wF / 2f, 33 * dp, topPaint)

        if (payText.isNotBlank()) {
            val leftPart = "$countText  ·  "
            val lw = mainWhite.measureText(leftPart)
            val rw = mainGold.measureText(payText)
            val startX = (wF - (lw + rw)) / 2f
            c.drawText(leftPart, startX, 76 * dp, mainWhite)
            c.drawText(payText, startX + lw, 76 * dp, mainGold)
        } else {
            mainWhite.textAlign = Paint.Align.CENTER
            c.drawText(countText, wF / 2f, 76 * dp, mainWhite)
        }
        c.drawText(metaLine, wF / 2f, 100 * dp, subPaint)

        // 지도 본문
        c.save()
        c.translate(0f, headerH.toFloat())
        c.clipRect(0f, 0f, wF, mapH.toFloat())
        drawMapArea(c, wF, mapH.toFloat(), updateHitBoxes = false, drawOverlayAttrib = false)
        c.restore()

        // 3색 단계 바
        drawPhaseBar(c, 0f, (headerH + mapH).toFloat(), wF, barH.toFloat())

        // 하단 출처 바
        val footY = (headerH + mapH + barH).toFloat()
        c.drawRect(0f, footY, wF, totalH.toFloat(), darkBg)
        val footPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 10.5f * dp
            textAlign = Paint.Align.LEFT
        }
        val attrib = if (isVworldActive) "출처: 국토교통부 브이월드" else "© OpenStreetMap 기여자"
        c.drawText(attrib, 14 * dp, footY + 20 * dp, footPaint)
        footPaint.textAlign = Paint.Align.RIGHT
        c.drawText("yhlee.cloud", wF - 14 * dp, footY + 20 * dp, footPaint)

        return bmp
    }

    companion object {
        private data class TileEntry(val bitmap: Bitmap, val provider: String)

        private val memCache = LruCache<String, TileEntry>(64)
        private val inFlight = ConcurrentHashMap<String, Boolean>()
        private val tileExecutor = Executors.newFixedThreadPool(3)
        private val tileHttp = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()

        private fun isPng(bytes: ByteArray?): Boolean =
            bytes != null && bytes.size > 100 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()

        private fun latLngToWorldPx(lat: Double, lng: Double, z: Int): Pair<Double, Double> {
            val scale = 256.0 * 2.0.pow(z.toDouble())
            val x = ((lng + 180.0) / 360.0) * scale
            val sinLat = sin(lat * PI / 180.0).coerceIn(-0.9999, 0.9999)
            val y = (0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)) * scale
            return x to y
        }

        private fun worldPxToLatLng(wx: Double, wy: Double, z: Int): Pair<Double, Double> {
            val scale = 256.0 * 2.0.pow(z.toDouble())
            val lng = (wx / scale) * 360.0 - 180.0
            val n = PI - (2.0 * PI * wy) / scale
            val lat = (180.0 / PI) * atan(0.5 * (exp(n) - exp(-n)))
            return lat to lng
        }

        private fun getOrFetchTile(
            context: Context,
            serverUrl: String,
            sessionCookie: String,
            z: Int,
            x: Int,
            y: Int,
            onLoaded: () -> Unit
        ): TileEntry? {
            val useProxy = serverUrl.startsWith("https://") && sessionCookie.isNotBlank()
            val key = if (useProxy) "vw/$z/$x/$y" else "osm/$z/$x/$y"
            memCache.get(key)?.let { return it }
            if (inFlight.putIfAbsent(key, true) != null) return null

            val appCtx = context.applicationContext
            tileExecutor.execute {
                try {
                    val vwDir = File(appCtx.cacheDir, "vworld_tiles/$z/$x")
                    val vwFile = File(vwDir, "$y.png")
                    val osmDir = File(appCtx.cacheDir, "osm_tiles/$z/$x")
                    val osmFile = File(osmDir, "$y.png")

                    var loadedBytes: ByteArray? = null
                    var provider = "osm"

                    // 1) 디스크에 이미 캐싱된 브이월드 타일 우선 사용 (오프라인 호환)
                    if (vwFile.exists() && vwFile.length() > 100L) {
                        val raw = runCatching { vwFile.readBytes() }.getOrNull()
                        if (isPng(raw)) {
                            loadedBytes = raw
                            provider = "vworld"
                        }
                    }

                    // 2) 로그인 세션이 있으면 홈서버 브이월드 프록시 조회 (API 키는 서버에만 보관)
                    if (loadedBytes == null && useProxy) {
                        val req = Request.Builder()
                            .url("$serverUrl/api/map-tiles/$z/$x/$y.png?v=vw")
                            .header("Cookie", sessionCookie)
                            .header("User-Agent", "yhlee-delivery-ledger/2.1 (Android)")
                            .get()
                            .build()
                        val resPair = runCatching {
                            tileHttp.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    val prov = resp.header("X-Map-Attribution") ?: "vworld"
                                    val raw = resp.body?.bytes()
                                    if (isPng(raw)) raw!! to prov else null
                                } else null
                            }
                        }.getOrNull()
                        if (resPair != null) {
                            loadedBytes = resPair.first
                            provider = resPair.second
                            val targetDir = if (provider == "vworld") vwDir else osmDir
                            val targetFile = if (provider == "vworld") vwFile else osmFile
                            runCatching {
                                targetDir.mkdirs()
                                targetFile.writeBytes(resPair.first)
                            }
                        }
                    }

                    // 3) 미인증·오프라인·프록시 실패 시 무료 OpenStreetMap 자동 폴백
                    if (loadedBytes == null) {
                        provider = "osm"
                        loadedBytes = if (osmFile.exists() && osmFile.length() > 100L) {
                            runCatching { osmFile.readBytes() }.getOrNull()?.takeIf { isPng(it) }
                        } else {
                            val req = Request.Builder()
                                .url("https://tile.openstreetmap.org/$z/$x/$y.png")
                                .header("User-Agent", "yhlee-delivery-ledger/2.1 (Android)")
                                .get()
                                .build()
                            runCatching {
                                tileHttp.newCall(req).execute().use { resp ->
                                    if (resp.isSuccessful) resp.body?.bytes() else null
                                }
                            }.getOrNull()?.takeIf { isPng(it) }?.also { raw ->
                                runCatching {
                                    osmDir.mkdirs()
                                    osmFile.writeBytes(raw)
                                }
                            }
                        }
                    }

                    if (loadedBytes != null) {
                        val bmp = BitmapFactory.decodeByteArray(loadedBytes, 0, loadedBytes.size)
                        if (bmp != null) {
                            memCache.put(key, TileEntry(bmp, provider))
                            onLoaded()
                        }
                    }
                } finally {
                    inFlight.remove(key)
                }
            }
            return null
        }
    }
}
