package cloud.yhlee.ledger

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ParsedBackup(
    val exportedAt: String,
    val account: String,
    val earnings: List<EarningRecord>,
    val fuels: List<FuelRecord>,
    val maintenances: List<MaintenanceRecord> = emptyList()
)

data class AutoBackupInfo(
    val file: File,
    val displayName: String,
    val sizeBytes: Long
)

/**
 * 완전 로컬 DB 백업·복원 매니저.
 * - SHA-256 무결성 체크섬 포함 JSON 백업 생성/검증/복원
 * - 엑셀/구글시트 호환 UTF-8 BOM CSV 내보내기
 * - 데이터 변경 시 앱 전용 저장소에 최근 7일 롤링 자동 스냅샷 보관
 */
object BackupManager {
    private const val FORMAT_ID = "yhlee-delivery-ledger-backup"
    private const val FORMAT_VERSION = 2
    private const val AUTO_BACKUP_DIR = "auto_backups"
    private const val MAX_ROLLING_FILES = 7

    fun buildBackupJson(context: Context, account: String): String {
        val db = LocalLedgerDb(context)
        val earnings = db.getAllEarnings()
        val fuels = db.getAllFuel()
        val maintenances = db.getAllMaintenance()
        val exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())

        val earningsArr = JSONArray()
        for (e in earnings) {
            earningsArr.put(
                JSONObject().apply {
                    put("work_date", e.workDate)
                    put("platform", e.platform)
                    put("delivery_count", e.deliveryCount)
                    put("base_pay", e.basePay)
                    put("promo_pay", e.promoPay)
                    put("deduction", e.deduction)
                    put("memo", e.memo)
                    put("source", e.source)
                    put("created_at", e.createdAt)
                    put("updated_at", e.updatedAt)
                }
            )
        }

        val fuelsArr = JSONArray()
        for (f in fuels) {
            fuelsArr.put(
                JSONObject().apply {
                    put("work_date", f.workDate)
                    put("station", f.station)
                    put("amount", f.amount)
                    put("memo", f.memo)
                    put("source", f.source)
                    put("created_at", f.createdAt)
                }
            )
        }

        val maintArr = JSONArray()
        for (m in maintenances) {
            maintArr.put(
                JSONObject().apply {
                    put("service_date", m.serviceDate)
                    put("odometer", m.odometer)
                    put("category", m.category)
                    put("item_name", m.itemName)
                    put("cost", m.cost)
                    put("shop_name", m.shopName)
                    put("next_due_km", m.nextDueKm)
                    put("next_due_date", m.nextDueDate)
                    put("memo", m.memo)
                    put("created_at", m.createdAt)
                }
            )
        }

        val payloadForHash = earningsArr.toString() + "|" + fuelsArr.toString() + "|" + maintArr.toString()
        val checksum = sha256Hex(payloadForHash)

        return JSONObject().apply {
            put("format", FORMAT_ID)
            put("version", FORMAT_VERSION)
            put("exported_at", exportedAt)
            put("account", account)
            put("earnings_count", earnings.size)
            put("fuel_count", fuels.size)
            put("maintenance_count", maintenances.size)
            put("checksum_sha256", checksum)
            put("earnings", earningsArr)
            put("fuel_logs", fuelsArr)
            put("maintenance_logs", maintArr)
        }.toString(2)
    }

    fun parseAndVerifyBackupJson(rawJson: String): Result<ParsedBackup> {
        return runCatching {
            val root = JSONObject(rawJson)
            val format = root.optString("format", "")
            require(format == FORMAT_ID) { "배달장부 백업 파일 형식이 아닙니다." }
            val version = root.optInt("version", 0)
            require(version in 1..FORMAT_VERSION) { "지원하지 않는 백업 버전입니다 (v$version)." }

            val earningsArr = root.optJSONArray("earnings") ?: JSONArray()
            val fuelsArr = root.optJSONArray("fuel_logs") ?: JSONArray()
            val maintArr = root.optJSONArray("maintenance_logs") ?: JSONArray()

            val expectedHash = root.optString("checksum_sha256", "").trim()
            if (expectedHash.isNotEmpty()) {
                val hashInput = if (version >= 2) {
                    earningsArr.toString() + "|" + fuelsArr.toString() + "|" + maintArr.toString()
                } else {
                    earningsArr.toString() + "|" + fuelsArr.toString()
                }
                val actualHash = sha256Hex(hashInput)
                require(expectedHash.equals(actualHash, ignoreCase = true)) {
                    "백업 파일이 손상되었거나 변조되었습니다 (체크섬 불일치)."
                }
            }

            val earnings = ArrayList<EarningRecord>(earningsArr.length())
            for (i in 0 until earningsArr.length()) {
                val o = earningsArr.getJSONObject(i)
                val workDate = o.optString("work_date", "").trim()
                if (!DATE_REGEX.matches(workDate)) continue
                earnings.add(
                    EarningRecord(
                        id = 0L,
                        workDate = workDate,
                        platform = o.optString("platform", "baemin"),
                        deliveryCount = o.optInt("delivery_count", 0).coerceAtLeast(0),
                        basePay = o.optInt("base_pay", 0).coerceAtLeast(0),
                        promoPay = o.optInt("promo_pay", 0).coerceAtLeast(0),
                        deduction = o.optInt("deduction", 0).coerceAtLeast(0),
                        memo = o.optString("memo", ""),
                        source = o.optString("source", "backup"),
                        createdAt = o.optString("created_at", ""),
                        updatedAt = o.optString("updated_at", "")
                    )
                )
            }

            val fuels = ArrayList<FuelRecord>(fuelsArr.length())
            for (i in 0 until fuelsArr.length()) {
                val o = fuelsArr.getJSONObject(i)
                val workDate = o.optString("work_date", "").trim()
                if (!DATE_REGEX.matches(workDate)) continue
                fuels.add(
                    FuelRecord(
                        id = 0L,
                        workDate = workDate,
                        station = o.optString("station", ""),
                        amount = o.optInt("amount", 0).coerceAtLeast(0),
                        memo = o.optString("memo", ""),
                        source = o.optString("source", "backup"),
                        createdAt = o.optString("created_at", "")
                    )
                )
            }

            val maintenances = ArrayList<MaintenanceRecord>(maintArr.length())
            for (i in 0 until maintArr.length()) {
                val o = maintArr.getJSONObject(i)
                val serviceDate = o.optString("service_date", "").trim()
                if (!DATE_REGEX.matches(serviceDate)) continue
                maintenances.add(
                    MaintenanceRecord(
                        id = 0L,
                        serviceDate = serviceDate,
                        odometer = o.optInt("odometer", 0).coerceAtLeast(0),
                        category = o.optString("category", "엔진오일"),
                        itemName = o.optString("item_name", ""),
                        cost = o.optInt("cost", 0).coerceAtLeast(0),
                        shopName = o.optString("shop_name", ""),
                        nextDueKm = o.optInt("next_due_km", 0).coerceAtLeast(0),
                        nextDueDate = o.optString("next_due_date", ""),
                        memo = o.optString("memo", ""),
                        createdAt = o.optString("created_at", "")
                    )
                )
            }

            ParsedBackup(
                exportedAt = root.optString("exported_at", "-"),
                account = root.optString("account", "-"),
                earnings = earnings,
                fuels = fuels,
                maintenances = maintenances
            )
        }
    }

    fun buildCsvExport(context: Context): String {
        val db = LocalLedgerDb(context)
        val earnings = db.getAllEarnings()
        val fuels = db.getAllFuel()
        val maintenances = db.getAllMaintenance()

        return buildString {
            append('\uFEFF') // Excel 한글 깨짐 방지 UTF-8 BOM
            append("구분,일자,플랫폼/주유소/분류,배달건수/주행km,기본금액,프로모션,공제,순금액,항목/메모,출처/정비소\n")
            for (e in earnings) {
                val pLabel = if (e.platform == "coupang") "쿠팡이츠" else "배민커넥트"
                append("수익,")
                append(csvCell(e.workDate)).append(',')
                append(csvCell(pLabel)).append(',')
                append(e.deliveryCount).append(',')
                append(e.basePay).append(',')
                append(e.promoPay).append(',')
                append(e.deduction).append(',')
                append(e.netPay).append(',')
                append(csvCell(e.memo)).append(',')
                append(csvCell(e.source)).append('\n')
            }
            for (f in fuels) {
                append("주유,")
                append(csvCell(f.workDate)).append(',')
                append(csvCell(f.station.ifBlank { "주유소" })).append(',')
                append("0,0,0,0,")
                append(-f.amount).append(',')
                append(csvCell(f.memo)).append(',')
                append(csvCell(f.source)).append('\n')
            }
            for (m in maintenances) {
                val detail = buildString {
                    append(m.itemName)
                    if (m.nextDueKm > 0) append(" (다음 ${m.nextDueKm}km)")
                    if (m.memo.isNotBlank()) append(" · ${m.memo}")
                }
                append("정비,")
                append(csvCell(m.serviceDate)).append(',')
                append(csvCell(m.category)).append(',')
                append(m.odometer).append(",0,0,0,")
                append(-m.cost).append(',')
                append(csvCell(detail)).append(',')
                append(csvCell(m.shopName.ifBlank { "manual" })).append('\n')
            }
        }
    }

    @Synchronized
    fun writeAutoSnapshot(context: Context, account: String): Boolean {
        return runCatching {
            val dir = File(context.applicationContext.filesDir, AUTO_BACKUP_DIR)
            if (!dir.exists()) dir.mkdirs()

            val json = buildBackupJson(context, account)
            val dayTag = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date())
            val tsText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(Date())

            val dailyFile = File(dir, "auto_backup_$dayTag.json")
            dailyFile.writeText(json, Charsets.UTF_8)

            // 최근 7일치 스냅샷만 보존
            val allFiles = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.sortedByDescending { it.name }
                .orEmpty()
            for (old in allFiles.drop(MAX_ROLLING_FILES)) {
                old.delete()
            }

            SecureAuthStore(context).setLastAutoBackupText(tsText)
            true
        }.getOrDefault(false)
    }

    fun listAutoSnapshots(context: Context): List<AutoBackupInfo> {
        val dir = File(context.applicationContext.filesDir, AUTO_BACKUP_DIR)
        if (!dir.exists()) return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.name }
            ?.map { f ->
                val datePart = f.name.removePrefix("auto_backup_").removeSuffix(".json")
                val modified = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(f.lastModified()))
                AutoBackupInfo(
                    file = f,
                    displayName = "$datePart ($modified · ${f.length() / 1024 + 1}KB)",
                    sizeBytes = f.length()
                )
            }
            .orEmpty()
    }

    fun suggestJsonFileName(): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(Date())
        return "배달장부_백업_$ts.json"
    }

    fun suggestCsvFileName(): String {
        val ts = SimpleDateFormat("yyyyMMdd", Locale.KOREA).format(Date())
        return "배달장부_내역_$ts.csv"
    }

    fun suggestActivityCsvFileName(): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(Date())
        return "배달장부_활동로그_$ts.csv"
    }

    fun buildActivityLogsCsvExport(
        context: Context,
        startDate: String?,
        endDate: String?,
        category: String = ""
    ): String {
        val db = LocalLedgerDb(context)
        val logs = db.listActivityLogs(startDate, endDate, category, 3000)
        return buildString {
            append('\uFEFF')
            append("날짜,발생시각,구분,플랫폼,주문번호,매장명,사이클번호,건수,거리(km),소요시간(초),소요시간,조리대기(초),가격(원),제시금액(원),차액(원),km당단가(원),시급환산(원),시작시각,종료시각,후속콜,상세내용\n")
            for (l in logs) {
                val datePart = if (l.occurredAt.length >= 10) l.occurredAt.substring(0, 10) else ""
                val durStr = formatDurSec(l.cycleDurationSec)
                val diffStr = if (l.feeWon > 0 && l.expectedFeeWon > 0) (l.feeWon - l.expectedFeeWon).toString() else ""
                val wonPerKmStr = if (l.feeWon > 0 && l.cycleDistanceKm >= 0.1) Math.round(l.feeWon / l.cycleDistanceKm).toString() else ""
                val hourlyStr = if (l.feeWon > 0 && l.cycleDurationSec >= 60L) ((l.feeWon.toLong() * 3600L) / l.cycleDurationSec).toString() else ""
                append(csvCell(datePart)).append(',')
                append(csvCell(l.occurredAt)).append(',')
                append(csvCell(l.category)).append(',')
                append(csvCell(l.platform)).append(',')
                append(csvCell(l.orderCode)).append(',')
                append(csvCell(l.storeName)).append(',')
                append(if (l.cycleSeq > 0) l.cycleSeq.toString() else "").append(',')
                append(if (l.cycleOrders > 0) l.cycleOrders.toString() else "").append(',')
                append(if (l.cycleDistanceKm > 0.0 || l.category == "사이클") String.format(Locale.US, "%.2f", l.cycleDistanceKm) else "").append(',')
                append(if (l.cycleDurationSec > 0L) l.cycleDurationSec.toString() else "").append(',')
                append(csvCell(durStr)).append(',')
                append(if (l.cookWaitSec > 0L) l.cookWaitSec.toString() else "").append(',')
                append(if (l.feeWon > 0) l.feeWon.toString() else "").append(',')
                append(if (l.expectedFeeWon > 0) l.expectedFeeWon.toString() else "").append(',')
                append(diffStr).append(',')
                append(wonPerKmStr).append(',')
                append(hourlyStr).append(',')
                append(csvCell(l.startClock)).append(',')
                append(csvCell(l.endClock)).append(',')
                append(if (l.nextAnchored) "Y" else "").append(',')
                append(csvCell(l.message)).append('\n')
            }
        }
    }

    private fun formatDurSec(sec: Long): String {
        if (sec <= 0L) return ""
        val h = sec / 3600L
        val m = (sec % 3600L) / 60L
        val s = sec % 60L
        return when {
            h > 0L && m > 0L -> "${h}시간 ${m}분"
            h > 0L -> "${h}시간"
            m > 0L && s > 0L -> "${m}분 ${s}초"
            m > 0L -> "${m}분"
            else -> "${s}초"
        }
    }

    private fun csvCell(v: String): String {
        val safe = if (v.startsWith("=") || v.startsWith("+") || v.startsWith("-") || v.startsWith("@")) {
            "'$v"
        } else {
            v
        }
        val escaped = safe.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private val DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
}
