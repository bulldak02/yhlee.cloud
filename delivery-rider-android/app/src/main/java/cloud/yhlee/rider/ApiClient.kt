package cloud.yhlee.rider

import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class LoginResult {
    data class Success(val username: String, val sessionCookie: String, val webhookToken: String) : LoginResult()
    data class Error(val message: String) : LoginResult()
}

sealed class WebhookSendResult {
    data class Sent(val status: String, val reason: String?, val excludedAsCar: Boolean, val duplicate: Boolean) : WebhookSendResult()
    data class AuthFailed(val message: String) : WebhookSendResult()
    data class RetryableFailure(val message: String) : WebhookSendResult()
    data class BadPayload(val message: String) : WebhookSendResult()
}

object ApiClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    fun login(serverUrl: String, username: String, password: String): LoginResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) {
            return LoginResult.Error("보안상 https:// 주소만 사용할 수 있습니다.")
        }
        return try {
            val loginBody = JSONObject().apply {
                put("username", username.trim())
                put("password", password)
            }.toString().toRequestBody(JSON_MEDIA)

            val loginReq = Request.Builder()
                .url("$base/api/auth/login")
                .post(loginBody)
                .build()

            var sessionCookie = ""
            var resolvedUsername = username.trim()

            client.newCall(loginReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                    return LoginResult.Error(
                        if (!errMsg.isNullOrBlank()) errMsg else "로그인 실패 (HTTP ${resp.code})"
                    )
                }
                val cookies = resp.headers("Set-Cookie")
                for (c in cookies) {
                    val pair = c.substringBefore(';').trim()
                    if (pair.startsWith("session_token=") || pair.contains("=")) {
                        sessionCookie = pair
                        break
                    }
                }
                runCatching {
                    val obj = JSONObject(raw)
                    val u = obj.optJSONObject("user")?.optString("username")
                    if (!u.isNullOrBlank()) resolvedUsername = u
                }
            }

            if (sessionCookie.isBlank()) {
                return LoginResult.Error("세션 쿠키를 받지 못했습니다.")
            }

            val tokenReq = Request.Builder()
                .url("$base/api/webhook/token")
                .header("Cookie", sessionCookie)
                .get()
                .build()

            client.newCall(tokenReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return LoginResult.Error("Webhook 토큰 조회 실패 (HTTP ${resp.code})")
                }
                val token = JSONObject(raw).optString("token", "").trim()
                if (token.isBlank()) {
                    return LoginResult.Error("서버에서 Webhook 토큰을 받지 못했습니다.")
                }
                LoginResult.Success(resolvedUsername, sessionCookie, token)
            }
        } catch (e: Exception) {
            LoginResult.Error("서버 연결 실패: ${e.message ?: "네트워크 오류"}")
        }
    }

    fun logout(serverUrl: String, sessionCookie: String) {
        if (serverUrl.isBlank() || sessionCookie.isBlank()) return
        runCatching {
            val req = Request.Builder()
                .url("${serverUrl.trimEnd('/')}/api/auth/logout")
                .header("Cookie", sessionCookie)
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().close()
        }
    }

    fun checkHealth(serverUrl: String): Boolean {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) return false
        return runCatching {
            val req = Request.Builder().url("$base/api/health").get().build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    fun sendWebhook(
        serverUrl: String,
        endpoint: String,
        webhookToken: String,
        payloadJson: String
    ): WebhookSendResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) {
            return WebhookSendResult.BadPayload("HTTPS URL만 지원합니다.")
        }
        return try {
            val req = Request.Builder()
                .url("$base$endpoint")
                .header("Authorization", "Bearer $webhookToken")
                .header("Content-Type", "application/json")
                .post(payloadJson.toRequestBody(JSON_MEDIA))
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                when {
                    resp.code == 401 || resp.code == 403 ->
                        WebhookSendResult.AuthFailed("인증 토큰이 만료되었거나 유효하지 않습니다.")
                    resp.code == 400 -> {
                        val err = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                        WebhookSendResult.BadPayload(err ?: "잘못된 요청 형식")
                    }
                    resp.code >= 500 || resp.code == 429 ->
                        WebhookSendResult.RetryableFailure("서버 응답 오류 (HTTP ${resp.code})")
                    resp.isSuccessful -> {
                        val obj = runCatching { JSONObject(raw) }.getOrNull()
                        WebhookSendResult.Sent(
                            status = obj?.optString("status", "ok") ?: "ok",
                            reason = obj?.optString("reason")?.takeIf { it.isNotBlank() && it != "null" },
                            excludedAsCar = obj?.optBoolean("excluded_as_car", false) ?: false,
                            duplicate = obj?.optBoolean("duplicate", false) ?: false
                        )
                    }
                    else -> WebhookSendResult.RetryableFailure("HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            WebhookSendResult.RetryableFailure(e.message ?: "서버 꺼짐 또는 네트워크 오류")
        }
    }

    data class TodayHudStats(
        val todayNet: Long,
        val todayDeliveries: Int,
        val todayDurationSec: Long,
        val todayDistanceKm: Double
    )

    data class WebEarningItem(
        val id: Long,
        val workDate: String,
        val platform: String,
        val deliveryCount: Int,
        val basePay: Long,
        val promoPay: Long,
        val deduction: Long,
        val netPay: Long,
        val memo: String
    )

    data class WebFuelItem(
        val id: Long,
        val fuelDate: String,
        val stationName: String,
        val totalCost: Long,
        val liters: Double,
        val memo: String
    )

    data class WebMaintItem(
        val id: Long,
        val serviceDate: String,
        val odometer: Long,
        val category: String,
        val itemName: String,
        val cost: Long,
        val shopName: String,
        val nextDueKm: Long,
        val memo: String
    )

    data class WebRideItem(
        val id: Long,
        val workDate: String,
        val startedAt: String,
        val endedAt: String,
        val durationSec: Long,
        val waitCallSec: Long,
        val waitCookSec: Long,
        val deliveringSec: Long,
        val distanceKm: Double,
        val completedOrders: Int,
        val memo: String
    )

    data class WebDailyBucket(
        val workDate: String,
        val baeminNet: Long,
        val coupangNet: Long,
        val totalNet: Long,
        val deliveryCount: Int
    )

    data class WebDashboardData(
        val totalNet: Long,
        val totalDeliveries: Int,
        val avgPerDelivery: Long,
        val baeminNet: Long,
        val baeminCount: Int,
        val coupangNet: Long,
        val coupangCount: Int,
        val monthlyGoal: Long,
        val currentMonthNet: Long,
        val fuelCost: Long,
        val fuelCount: Int,
        val maintCost: Long,
        val maintCount: Int,
        val latestOdometer: Long,
        val estimatedOdometer: Long,
        val nextDueLabel: String,
        val rideDurationSec: Long,
        val rideWaitCallSec: Long,
        val rideWaitCookSec: Long,
        val rideDeliveringSec: Long,
        val rideDistanceKm: Double,
        val taxEnabled: Boolean,
        val totalTaxRatePct: Double,
        val daily: List<WebDailyBucket>,
        val earnings: List<WebEarningItem>,
        val fuelLogs: List<WebFuelItem>,
        val maintenanceLogs: List<WebMaintItem>,
        val rides: List<WebRideItem>
    )

    sealed class DashboardResult {
        data class Ok(val data: WebDashboardData) : DashboardResult()
        data class AuthError(val message: String) : DashboardResult()
        data class Error(val message: String) : DashboardResult()
    }

    fun fetchDashboard(
        serverUrl: String,
        webhookToken: String,
        startDate: String?,
        endDate: String?
    ): DashboardResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || webhookToken.isBlank()) {
            return DashboardResult.AuthError("웹 연동 로그인이 필요합니다.")
        }
        val params = ArrayList<String>(2)
        if (!startDate.isNullOrBlank()) params.add("start_date=$startDate")
        if (!endDate.isNullOrBlank()) params.add("end_date=$endDate")
        val qs = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return try {
            val req = Request.Builder()
                .url("$base/api/webhook/dashboard$qs")
                .header("Authorization", "Bearer $webhookToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    return DashboardResult.AuthError("인증 토큰이 만료되었습니다. 설정에서 다시 로그인해 주세요.")
                }
                if (!resp.isSuccessful) {
                    return DashboardResult.Error("서버 응답 오류 (HTTP ${resp.code})")
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                val sum = root.optJSONObject("summary") ?: JSONObject()
                val b = sum.optJSONObject("baemin") ?: JSONObject()
                val c = sum.optJSONObject("coupang") ?: JSONObject()
                val fSum = root.optJSONObject("fuel_summary") ?: JSONObject()
                val mSum = root.optJSONObject("maint_summary") ?: JSONObject()
                val rSum = root.optJSONObject("ride_summary") ?: JSONObject()
                val tax = root.optJSONObject("tax_settings") ?: JSONObject()

                val dailyList = ArrayList<WebDailyBucket>()
                val dailyArr = sum.optJSONArray("daily")
                if (dailyArr != null) {
                    for (i in 0 until dailyArr.length()) {
                        val o = dailyArr.optJSONObject(i) ?: continue
                        dailyList.add(
                            WebDailyBucket(
                                workDate = o.optString("work_date", ""),
                                baeminNet = o.optLong("baemin_net", 0L),
                                coupangNet = o.optLong("coupang_net", 0L),
                                totalNet = o.optLong("total_net", 0L),
                                deliveryCount = o.optInt("delivery_count", 0)
                            )
                        )
                    }
                }

                val earningsList = ArrayList<WebEarningItem>()
                val earnArr = root.optJSONArray("earnings")
                if (earnArr != null) {
                    for (i in 0 until earnArr.length()) {
                        val o = earnArr.optJSONObject(i) ?: continue
                        earningsList.add(
                            WebEarningItem(
                                id = o.optLong("id", 0L),
                                workDate = o.optString("work_date", ""),
                                platform = o.optString("platform", "baemin"),
                                deliveryCount = o.optInt("delivery_count", 0),
                                basePay = o.optLong("base_pay", 0L),
                                promoPay = o.optLong("promo_pay", 0L),
                                deduction = o.optLong("deduction", 0L),
                                netPay = o.optLong("net_pay", 0L),
                                memo = o.optString("memo", "")
                            )
                        )
                    }
                }

                val fuelList = ArrayList<WebFuelItem>()
                val fuelArr = root.optJSONArray("fuel_logs")
                if (fuelArr != null) {
                    for (i in 0 until fuelArr.length()) {
                        val o = fuelArr.optJSONObject(i) ?: continue
                        fuelList.add(
                            WebFuelItem(
                                id = o.optLong("id", 0L),
                                fuelDate = o.optString("fuel_date", ""),
                                stationName = o.optString("station_name", "주유소"),
                                totalCost = o.optLong("total_cost", 0L),
                                liters = o.optDouble("liters", 0.0),
                                memo = o.optString("memo", "")
                            )
                        )
                    }
                }

                val maintList = ArrayList<WebMaintItem>()
                val maintArr = root.optJSONArray("maintenance_logs")
                if (maintArr != null) {
                    for (i in 0 until maintArr.length()) {
                        val o = maintArr.optJSONObject(i) ?: continue
                        maintList.add(
                            WebMaintItem(
                                id = o.optLong("id", 0L),
                                serviceDate = o.optString("service_date", ""),
                                odometer = o.optLong("odometer", 0L),
                                category = o.optString("category", "정비"),
                                itemName = o.optString("item_name", ""),
                                cost = o.optLong("cost", 0L),
                                shopName = o.optString("shop_name", ""),
                                nextDueKm = o.optLong("next_due_km", 0L),
                                memo = o.optString("memo", "")
                            )
                        )
                    }
                }

                val ridesList = ArrayList<WebRideItem>()
                val rideArr = root.optJSONArray("rides")
                if (rideArr != null) {
                    for (i in 0 until rideArr.length()) {
                        val o = rideArr.optJSONObject(i) ?: continue
                        ridesList.add(
                            WebRideItem(
                                id = o.optLong("id", 0L),
                                workDate = o.optString("work_date", ""),
                                startedAt = o.optString("started_at", ""),
                                endedAt = o.optString("ended_at", ""),
                                durationSec = o.optLong("duration_sec", 0L),
                                waitCallSec = o.optLong("wait_call_sec", 0L),
                                waitCookSec = o.optLong("wait_cook_sec", 0L),
                                deliveringSec = o.optLong("delivering_sec", 0L),
                                distanceKm = o.optDouble("distance_km", 0.0),
                                completedOrders = o.optInt("completed_orders", 0),
                                memo = o.optString("memo", "")
                            )
                        )
                    }
                }

                val taxEnabled = tax.optBoolean("enabled", false)
                val taxRate = tax.optDouble("income_tax_rate", 3.3) +
                    tax.optDouble("emp_ins_rate", 0.8) +
                    tax.optDouble("ind_ins_rate", 0.8)

                DashboardResult.Ok(
                    WebDashboardData(
                        totalNet = sum.optLong("total_net", 0L),
                        totalDeliveries = sum.optInt("total_deliveries", 0),
                        avgPerDelivery = sum.optLong("avg_per_delivery", 0L),
                        baeminNet = b.optLong("total_net", 0L),
                        baeminCount = b.optInt("delivery_count", 0),
                        coupangNet = c.optLong("total_net", 0L),
                        coupangCount = c.optInt("delivery_count", 0),
                        monthlyGoal = sum.optLong("monthly_goal", 0L),
                        currentMonthNet = sum.optLong("current_month_net", 0L),
                        fuelCost = fSum.optLong("total_cost", 0L),
                        fuelCount = fSum.optInt("fill_count", 0),
                        maintCost = mSum.optLong("total_cost", 0L),
                        maintCount = mSum.optInt("service_count", 0),
                        latestOdometer = mSum.optLong("latest_odometer", 0L),
                        estimatedOdometer = mSum.optLong("estimated_odometer", 0L),
                        nextDueLabel = mSum.optString("next_due_label", ""),
                        rideDurationSec = rSum.optLong("total_duration_sec", 0L),
                        rideWaitCallSec = rSum.optLong("total_wait_call_sec", 0L),
                        rideWaitCookSec = rSum.optLong("total_wait_cook_sec", 0L),
                        rideDeliveringSec = rSum.optLong("total_delivering_sec", 0L),
                        rideDistanceKm = rSum.optDouble("total_distance_km", 0.0),
                        taxEnabled = taxEnabled,
                        totalTaxRatePct = taxRate,
                        daily = dailyList,
                        earnings = earningsList,
                        fuelLogs = fuelList,
                        maintenanceLogs = maintList,
                        rides = ridesList
                    )
                )
            }
        } catch (e: Exception) {
            DashboardResult.Error("서버 연결 실패: ${e.message ?: "네트워크 오류"}")
        }
    }

    data class WebRideDetail(
        val id: Long,
        val workDate: String,
        val startedAt: String,
        val endedAt: String,
        val durationSec: Long,
        val waitCallSec: Long,
        val waitCookSec: Long,
        val deliveringSec: Long,
        val distanceKm: Double,
        val completedOrders: Int,
        val trackJson: String,
        val eventsJson: String,
        val dayNet: Long,
        val dayDeliveries: Int,
        val mergedCount: Int = 1
    )

    fun fetchRideDetail(serverUrl: String, webhookToken: String, rideId: Long): WebRideDetail? {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || webhookToken.isBlank()) return null
        return runCatching {
            val req = Request.Builder()
                .url("$base/api/webhook/ride/$rideId")
                .header("Authorization", "Bearer $webhookToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JSONObject(resp.body?.string().orEmpty())
                val s = root.optJSONObject("session") ?: return@runCatching null
                WebRideDetail(
                    id = s.optLong("id", rideId),
                    workDate = s.optString("work_date", ""),
                    startedAt = s.optString("started_at", ""),
                    endedAt = s.optString("ended_at", ""),
                    durationSec = s.optLong("duration_sec", 0L),
                    waitCallSec = s.optLong("wait_call_sec", 0L),
                    waitCookSec = s.optLong("wait_cook_sec", 0L),
                    deliveringSec = s.optLong("delivering_sec", 0L),
                    distanceKm = s.optDouble("distance_km", 0.0),
                    completedOrders = s.optInt("completed_orders", 0),
                    trackJson = s.optString("track_json", "[]"),
                    eventsJson = s.optString("events_json", "[]"),
                    dayNet = root.optLong("day_net", 0L),
                    dayDeliveries = root.optInt("day_deliveries", 0)
                )
            }
        }.getOrNull()
    }

    fun fetchRidesByDate(
        serverUrl: String,
        webhookToken: String,
        workDate: String,
        fallbackRideIds: List<Long> = emptyList()
    ): List<WebRideDetail> {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || webhookToken.isBlank() || workDate.isBlank()) return emptyList()
        val fromBatch = runCatching {
            val req = Request.Builder()
                .url("$base/api/webhook/rides-by-date/${workDate.trim()}")
                .header("Authorization", "Bearer $webhookToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val root = JSONObject(resp.body?.string().orEmpty())
                val arr = root.optJSONArray("sessions") ?: return@runCatching emptyList()
                val dayNet = root.optLong("day_net", 0L)
                val dayDeliveries = root.optInt("day_deliveries", 0)
                val out = ArrayList<WebRideDetail>(arr.length())
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    out.add(
                        WebRideDetail(
                            id = s.optLong("id", 0L),
                            workDate = s.optString("work_date", workDate),
                            startedAt = s.optString("started_at", ""),
                            endedAt = s.optString("ended_at", ""),
                            durationSec = s.optLong("duration_sec", 0L),
                            waitCallSec = s.optLong("wait_call_sec", 0L),
                            waitCookSec = s.optLong("wait_cook_sec", 0L),
                            deliveringSec = s.optLong("delivering_sec", 0L),
                            distanceKm = s.optDouble("distance_km", 0.0),
                            completedOrders = s.optInt("completed_orders", 0),
                            trackJson = s.optString("track_json", "[]"),
                            eventsJson = s.optString("events_json", "[]"),
                            dayNet = dayNet,
                            dayDeliveries = dayDeliveries
                        )
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
        if (fromBatch.isNotEmpty()) return fromBatch

        if (fallbackRideIds.isEmpty()) return emptyList()
        val fallback = ArrayList<WebRideDetail>(fallbackRideIds.size)
        for (rid in fallbackRideIds) {
            fetchRideDetail(serverUrl, webhookToken, rid)?.let { fallback.add(it) }
        }
        return fallback
    }

    fun fetchTodaySummary(serverUrl: String, webhookToken: String): TodayHudStats? {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || webhookToken.isBlank()) return null
        return runCatching {
            val req = Request.Builder()
                .url("$base/api/webhook/today-summary")
                .header("Authorization", "Bearer $webhookToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val obj = JSONObject(resp.body?.string().orEmpty())
                TodayHudStats(
                    todayNet = obj.optLong("today_net", 0L),
                    todayDeliveries = obj.optInt("today_deliveries", 0),
                    todayDurationSec = obj.optLong("today_duration_sec", 0L),
                    todayDistanceKm = obj.optDouble("today_distance_km", 0.0)
                )
            }
        }.getOrNull()
    }

    fun pullSharedCameras(serverUrl: String, webhookToken: String, db: QueueDbHelper): Pair<Int, String> {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || webhookToken.isBlank()) {
            return 0 to "웹 연동 로그인 후 이용할 수 있습니다."
        }
        return runCatching {
            val req = Request.Builder()
                .url("$base/api/webhook/cameras")
                .header("Authorization", "Bearer $webhookToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching 0 to "서버 오류 (HTTP ${resp.code})"
                val root = JSONObject(resp.body?.string().orEmpty())
                val arr = root.optJSONArray("cameras") ?: return@runCatching 0 to "등록된 카메라가 없습니다."
                val list = ArrayList<RearCameraRecord>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    list.add(
                        RearCameraRecord(
                            id = 0L,
                            lat = o.optDouble("lat", 0.0),
                            lng = o.optDouble("lng", 0.0),
                            roadName = o.optString("road_name", "후면단속 지점"),
                            direction = o.optString("direction", ""),
                            speedLimit = o.optInt("speed_limit", 50),
                            source = "shared",
                            memo = o.optString("memo", "")
                        )
                    )
                }
                val synced = db.replaceSharedCameras(list)
                synced to "공유 후면단속 동기화 완료 (공유 ${synced}개 · 전체 ${db.countRearCameras()}개)"
            }
        }.getOrElse { 0 to "연결 실패: ${it.message}" }
    }

    fun deleteCameraNearOnServer(serverUrl: String, webhookToken: String, lat: Double, lng: Double): Boolean {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || webhookToken.isBlank()) return false
        return runCatching {
            val payload = JSONObject().apply {
                put("lat", lat)
                put("lng", lng)
            }.toString()
            val req = Request.Builder()
                .url("$base/api/webhook/camera/delete-near")
                .header("Authorization", "Bearer $webhookToken")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    fun importPublicCameraCsv(rawBytes: ByteArray, db: QueueDbHelper): Pair<Int, Int> {
        val utf8Text = String(rawBytes, Charsets.UTF_8)
        val text = if (utf8Text.contains("위도") || utf8Text.lowercase().contains("lat")) {
            utf8Text
        } else {
            runCatching { String(rawBytes, java.nio.charset.Charset.forName("EUC-KR")) }.getOrDefault(utf8Text)
        }
        val lines = text.split(Regex("\\r?\\n")).filter { it.isNotBlank() }
        if (lines.size < 2) return 0 to 0

        fun splitLine(line: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var q = false
            for (ch in line) {
                when {
                    ch == '"' -> q = !q
                    ch == ',' && !q -> {
                        out.add(sb.toString().trim())
                        sb.setLength(0)
                    }
                    else -> sb.append(ch)
                }
            }
            out.add(sb.toString().trim())
            return out
        }

        val header = splitLine(lines[0])
        val latIdx = header.indexOfFirst { it.contains("위도") || it.equals("lat", true) }
        val lngIdx = header.indexOfFirst { it.contains("경도") || it.equals("lng", true) || it.equals("lon", true) }
        val roadIdx = header.indexOfFirst { it.contains("설치장소") || it.contains("도로명") || it.contains("위치") || it.equals("road_name", true) }
        val dirIdx = header.indexOfFirst { it.contains("방향") || it.equals("direction", true) }
        val spdIdx = header.indexOfFirst { it.contains("제한속도") || it.equals("speed_limit", true) }
        val memoIdx = header.indexOfFirst { it.contains("단속구분") || it.contains("유형") || it.contains("메모") || it.contains("비고") }
        if (latIdx < 0 || lngIdx < 0) return 0 to 0

        val largeNational = lines.size > 500
        var added = 0
        var skipped = 0
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (largeNational && !line.contains("후면") && !line.contains("이륜")) continue
            val cols = splitLine(line)
            val lat = cols.getOrNull(latIdx)?.toDoubleOrNull()
            val lng = cols.getOrNull(lngIdx)?.toDoubleOrNull()
            if (lat == null || lng == null || lat !in 32.5..39.2 || lng !in 124.0..132.5) {
                skipped++
                continue
            }
            val road = cols.getOrNull(roadIdx).orEmpty().ifBlank { "후면단속카메라" }
            val dir = cols.getOrNull(dirIdx).orEmpty()
            val spd = cols.getOrNull(spdIdx)?.filter { it.isDigit() }?.toIntOrNull() ?: 50
            val memo = cols.getOrNull(memoIdx).orEmpty().ifBlank { "공공데이터 CSV" }
            if (db.insertRearCamera(lat, lng, road, dir, spd, "public_csv", memo) > 0L) added++ else skipped++
            if (added >= 2000) break
        }
        return added to skipped
    }
}
