package cloud.yhlee.rider

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class RiderNotificationService : NotificationListenerService() {

    private val executor = Executors.newSingleThreadExecutor()
    private val recentHashes = ConcurrentHashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.joinToString("\n")
            .orEmpty()
        val text = when {
            bigText.isNotBlank() -> bigText
            textLines.isNotBlank() -> textLines
            else -> extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        }
        val combined = "$title $text".trim()
        if (combined.isBlank()) return

        val store = SecureStore(applicationContext)
        if (!store.isLoggedIn()) return

        val nowMs = System.currentTimeMillis()
        val lower = combined.lowercase(Locale.ROOT)

        // 1) 배민·쿠팡 미션 달성 / 프로모션 지급 알림 자동 파밍 → /api/webhook/mission
        if (pkg == PKG_BAEMIN || pkg == PKG_COUPANG) {
            if (tryDispatchMissionNotification(pkg, title, combined, lower, sbn.postTime, nowMs, store)) {
                return
            }
        }

        // 2) 주유 결제 알림 & 배달 정산 알림
        val endpoint = classifyNotification(pkg, combined) ?: return
        if (isDuplicateRecent("$pkg|$endpoint|$combined", nowMs)) return

        val occurredAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date(sbn.postTime))
        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)

        val payloadJson = JSONObject().apply {
            put("app_name", appLabel)
            put("title", title)
            put("text", text)
            put("occurred_at", occurredAt)
            if (endpoint == "/api/webhook/fuel" && store.getVehicleType() == "car") {
                put("force", true)
            }
        }.toString()

        executor.execute {
            val db = QueueDbHelper(applicationContext)
            val category = if (endpoint == "/api/webhook/fuel") "주유" else "배달"
            when (val res = ApiClient.sendWebhook(store.getServerUrl(), endpoint, store.getWebhookToken(), payloadJson)) {
                is WebhookSendResult.Sent -> {
                    val msg = when {
                        res.excludedAsCar -> "자동차 주유(2만원 이상) 자동 제외"
                        res.duplicate -> "중복 알림 무시"
                        res.reason != null -> res.reason
                        else -> "즉시 등록 완료"
                    }
                    db.addLog(category, res.status, "$msg ($appLabel)", occurredAt)
                    if (!res.duplicate && !res.excludedAsCar) {
                        RiderAccessibilityService.notifyServerSynced()
                    }
                }
                is WebhookSendResult.RetryableFailure -> {
                    db.enqueue(endpoint, payloadJson, occurredAt, res.message)
                    db.addLog(category, "queued", "서버 미응답 → 2시간 재전송 대기열 저장", occurredAt)
                    RetryWorker.schedulePeriodic(applicationContext)
                }
                is WebhookSendResult.AuthFailed -> {
                    db.addLog(category, "auth_error", res.message, occurredAt)
                }
                is WebhookSendResult.BadPayload -> {
                    db.addLog(category, "ignored", res.message, occurredAt)
                }
            }
        }
    }

    private fun tryDispatchMissionNotification(
        pkg: String,
        title: String,
        combined: String,
        lower: String,
        postTime: Long,
        nowMs: Long,
        store: SecureStore
    ): Boolean {
        if (CANCEL_KEYWORDS.any { lower.contains(it) }) return false
        if (!MISSION_KEYWORDS.any { lower.contains(it) }) return false
        if (!MISSION_ACHIEVED_WORDS.any { lower.contains(it) }) return false
        if (MISSION_REJECT_WORDS.any { lower.contains(it) }) return false

        val amount = WON_AMOUNT_REGEX.find(combined)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
            ?: return false
        if (amount < 1_000 || amount > 500_000 || amount % 100 != 0) return false

        if (isDuplicateRecent("mission|$pkg|$amount|${combined.take(60)}", nowMs)) return true

        val platform = if (pkg == PKG_COUPANG) "coupang" else "baemin"
        val appLabel = if (pkg == PKG_COUPANG) "쿠팡이츠" else "배민커넥트"
        val workDate = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date(postTime))
        val occurredAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date(postTime))
        val missionTitle = title.ifBlank { "미션 보상" }.take(40)
        val normTitle = missionTitle.lowercase(Locale.ROOT).replace(Regex("\\s+"), "")
        val claimKey = "mission|$platform|$workDate|$amount|$normTitle"

        val items = JSONArray().put(
            JSONObject().apply {
                put("platform", platform)
                put("work_date", workDate)
                put("amount", amount)
                put("title", missionTitle)
                put("claim_key", claimKey)
                put("source", "mission_notify")
            }
        )
        val payloadJson = JSONObject().put("items", items).toString()

        executor.execute {
            val db = QueueDbHelper(applicationContext)
            when (val res = ApiClient.sendWebhook(store.getServerUrl(), ENDPOINT_MISSION, store.getWebhookToken(), payloadJson)) {
                is WebhookSendResult.Sent -> {
                    val detail = if (res.duplicate) "중복 미션 무시" else (res.reason ?: "미션 적립 완료")
                    db.addLog("미션알림", res.status, "$appLabel: $detail (+${String.format(Locale.KOREA, "%,d", amount)}원)", occurredAt)
                    if (!res.duplicate) {
                        RiderAccessibilityService.notifyServerSynced()
                    }
                }
                is WebhookSendResult.RetryableFailure -> {
                    db.enqueue(ENDPOINT_MISSION, payloadJson, occurredAt, res.message)
                    db.addLog("미션알림", "queued", "$appLabel 서버 미응답 → 재전송 대기열 저장 (+${amount}원)", occurredAt)
                    RetryWorker.schedulePeriodic(applicationContext)
                }
                is WebhookSendResult.AuthFailed -> {
                    db.addLog("미션알림", "auth_error", "$appLabel: ${res.message}", occurredAt)
                }
                is WebhookSendResult.BadPayload -> {
                    db.addLog("미션알림", "ignored", "$appLabel: ${res.message}", occurredAt)
                }
            }
        }
        return true
    }

    private fun isDuplicateRecent(dedupKey: String, nowMs: Long): Boolean {
        val prevMs = recentHashes[dedupKey]
        if (prevMs != null && nowMs - prevMs < 60_000L) return true
        recentHashes[dedupKey] = nowMs
        if (recentHashes.size > 100) {
            recentHashes.entries.removeIf { nowMs - it.value > 120_000L }
        }
        return false
    }

    private fun classifyNotification(pkg: String, text: String): String? {
        val lower = text.lowercase(Locale.ROOT)
        val fuelKeywords = listOf(
            "주유소", "주유", "셀프주유", "알뜰주유",
            "gs칼텍스", "칼텍스", "sk에너지", "sk주유",
            "s-oil", "에쓰오일", "에스오일", "에스지에너지",
            "주식회사 에스*", "주식회사에스*", "(주)에스*", "(주) 에스*",
            "오일뱅크", "현대오일", "충전소"
        )
        if (fuelKeywords.any { lower.contains(it) } && !lower.contains("취소")) {
            return "/api/webhook/fuel"
        }

        // 은행/금융 앱 입출금 알림은 배민·쿠팡 화면 자동수집과 중복되므로 수익 웹훅에서 제외
        val deliveryPackages = setOf(PKG_BAEMIN, PKG_COUPANG)
        if (pkg !in deliveryPackages) {
            return null
        }

        val deliveryPlatforms = listOf("우아한청년들", "배민", "배달의민족", "쿠팡이츠")
        val settlementWords = listOf("정산 완료", "정산완료", "정산되었", "지급 완료", "배달 완료", "배달완료")
        if (deliveryPlatforms.any { lower.contains(it) } && settlementWords.any { lower.contains(it) }) {
            return "/api/webhook/notify"
        }

        return null
    }

    companion object {
        private const val PKG_BAEMIN = "com.woowahan.bros"
        private const val PKG_COUPANG = "com.coupang.mobile.eats.courier"
        private const val ENDPOINT_MISSION = "/api/webhook/mission"

        private val CANCEL_KEYWORDS = listOf("취소", "거절", "실패", "환불")
        private val MISSION_KEYWORDS = listOf(
            "미션", "프로모션", "추가 배달료", "추가배달료", "추가수당", "추가 수당",
            "보상금", "보상", "피크타임", "우천", "할증", "보너스"
        )
        private val MISSION_ACHIEVED_WORDS = listOf(
            "달성", "완료", "지급", "획득", "적립", "확정", "성공", "받았"
        )
        private val MISSION_REJECT_WORDS = listOf(
            "최대", "친구초대", "친구랑", "초대", "도전", "참여", "진행중", "진행 중",
            "남았", "남음", "더 배달", "예정", "미달성", "만료", "안내", "시작",
            "정산", "원천징수", "공제", "계좌", "입금", "실지급", "보험료"
        )
        private val WON_AMOUNT_REGEX = Regex("""(\d{1,3}(?:,\d{3})+|\d{4,6})\s*원""")
    }
}
