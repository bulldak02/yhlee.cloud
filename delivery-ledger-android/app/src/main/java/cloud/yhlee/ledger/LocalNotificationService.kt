package cloud.yhlee.ledger

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 기기 내부 알림 자동 파밍 서비스 (100% 로컬 SQLite 저장).
 * 1) 주유 결제 알림 → fuel_logs (오토바이 2만원 미만 / 자동차 전액)
 * 2) 배민·쿠팡 미션 달성/프로모션 지급 알림 → earnings.promo_pay (중복 방지 + 광고/미달성 제외)
 * 3) 은행 입출금 알림은 화면 자동수집과 중복되므로 제외한다.
 */
class LocalNotificationService : NotificationListenerService() {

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

        val store = SecureAuthStore(applicationContext)
        val nowMs = System.currentTimeMillis()
        if (!store.hasValidOfflineAccess(nowMs)) return

        val lower = combined.lowercase(Locale.ROOT)
        if (CANCEL_KEYWORDS.any { lower.contains(it) }) return

        // 1) 배민·쿠팡 앱의 미션 달성 / 프로모션 지급 알림 파밍
        if (pkg == PKG_BAEMIN || pkg == PKG_COUPANG) {
            if (tryHandleMissionNotification(pkg, title, combined, lower, sbn.postTime, nowMs, store)) {
                return
            }
        }

        // 2) 주유 결제 알림 파밍
        if (!FUEL_KEYWORDS.any { lower.contains(it) }) return
        val amount = extractWonAmount(combined) ?: return
        if (amount < 1_000 || amount > 300_000) return

        if (isDuplicateRecent("fuel|$pkg|$amount|${combined.take(60)}", nowMs)) return

        val workDate = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date(sbn.postTime))
        val station = extractStationName(combined)
        val vehicle = store.getVehicleType()

        executor.execute {
            val db = LocalLedgerDb(applicationContext)
            if (vehicle == "motorcycle" && amount >= 20_000) {
                db.addLog("주유", "excluded", "오토바이 모드: 2만원 이상(${formatNum(amount)}원) 자동 제외 ($station)")
                return@execute
            }
            if (db.hasDuplicateFuel(workDate, amount, station)) {
                db.addLog("주유", "duplicate", "동일 주유 내역 무시 (${formatNum(amount)}원 · $station)")
                return@execute
            }
            db.insertFuel(
                workDate = workDate,
                station = station,
                amount = amount,
                memo = "[자동] ${combined.take(80)}",
                source = "notify_auto"
            )
            db.addLog("주유", "ok", "로컬 저장 완료: ${formatNum(amount)}원 ($station)")
            BackupManager.writeAutoSnapshot(applicationContext, store.getUsername())
        }
    }

    private fun tryHandleMissionNotification(
        pkg: String,
        title: String,
        combined: String,
        lower: String,
        postTime: Long,
        nowMs: Long,
        store: SecureAuthStore
    ): Boolean {
        if (!MISSION_KEYWORDS.any { lower.contains(it) }) return false
        if (!MISSION_ACHIEVED_WORDS.any { lower.contains(it) }) return false
        if (MISSION_REJECT_WORDS.any { lower.contains(it) }) return false

        val amount = extractWonAmount(combined) ?: return false
        if (amount < 1_000 || amount > 500_000 || amount % 100 != 0) return false

        if (isDuplicateRecent("mission|$pkg|$amount|${combined.take(60)}", nowMs)) return true

        val platform = if (pkg == PKG_COUPANG) "coupang" else "baemin"
        val appLabel = if (pkg == PKG_COUPANG) "쿠팡이츠" else "배민커넥트"
        val workDate = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date(postTime))
        val missionTitle = title.ifBlank { "미션 보상" }.take(40)
        val normTitle = missionTitle.lowercase(Locale.ROOT).replace(Regex("\\s+"), "")
        val claimKey = "mission|$platform|$workDate|$amount|$normTitle"

        executor.execute {
            val db = LocalLedgerDb(applicationContext)
            when (db.addMissionBonus(platform, workDate, amount, missionTitle, claimKey, "mission_notify")) {
                MissionClaimOutcome.ADDED -> {
                    db.addLog("미션알림", "ok", "$appLabel 미션보상금 +${formatNum(amount)}원 적립 ($missionTitle)")
                    BackupManager.writeAutoSnapshot(applicationContext, store.getUsername())
                }
                MissionClaimOutcome.DUPLICATE -> {
                    db.addLog("미션알림", "duplicate", "$appLabel 동일 미션 알림 무시 (+${formatNum(amount)}원)")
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

    private fun extractWonAmount(text: String): Int? {
        var target = text
        for (marker in listOf("잔액", "총누적", "누적금액", "누적")) {
            val idx = target.indexOf(marker)
            if (idx > 0) target = target.substring(0, idx)
        }
        val m = WON_AMOUNT_REGEX.find(target) ?: WON_AMOUNT_REGEX.find(text) ?: return null
        return m.groupValues[1].replace(",", "").toIntOrNull()
    }

    private fun extractStationName(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        if (lower.contains("에스지에너지") || lower.contains("주식회사 에스*") || lower.contains("주식회사에스*") ||
            lower.contains("(주)에스*") || lower.contains("(주) 에스*")
        ) {
            return "에스지에너지"
        }
        val m = STATION_REGEX.find(text)
        if (m != null) return m.value.trim().take(28)
        return when {
            lower.contains("gs칼텍스") || lower.contains("칼텍스") -> "GS칼텍스"
            lower.contains("sk에너지") || lower.contains("sk주유") -> "SK에너지"
            lower.contains("s-oil") || lower.contains("에쓰오일") || lower.contains("에스오일") -> "S-OIL"
            lower.contains("오일뱅크") -> "현대오일뱅크"
            lower.contains("알뜰주유") -> "알뜰주유소"
            else -> "주유소"
        }
    }

    private fun formatNum(n: Int): String = String.format(Locale.KOREA, "%,d", n)

    companion object {
        private const val PKG_BAEMIN = "com.woowahan.bros"
        private const val PKG_COUPANG = "com.coupang.mobile.eats.courier"

        private val FUEL_KEYWORDS = listOf(
            "주유소", "주유", "셀프주유", "알뜰주유",
            "gs칼텍스", "칼텍스", "sk에너지", "sk주유",
            "s-oil", "에쓰오일", "에스오일", "에스지에너지",
            "주식회사 에스*", "주식회사에스*", "(주)에스*", "(주) 에스*",
            "오일뱅크", "현대오일", "충전소"
        )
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
        private val STATION_REGEX = Regex("""[가-힣A-Za-z0-9\-]+(?:셀프)?(?:주유소|충전소|칼텍스|오일뱅크|에너지)""")
    }
}
