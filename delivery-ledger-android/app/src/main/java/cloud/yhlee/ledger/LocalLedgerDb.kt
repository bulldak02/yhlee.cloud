package cloud.yhlee.ledger

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class EarningRecord(
    val id: Long,
    val workDate: String,
    val platform: String,
    val deliveryCount: Int,
    val basePay: Int,
    val promoPay: Int,
    val deduction: Int,
    val memo: String,
    val source: String,
    val createdAt: String,
    val updatedAt: String
) {
    val netPay: Int get() = basePay + promoPay - deduction
}

data class FuelRecord(
    val id: Long,
    val workDate: String,
    val station: String,
    val amount: Int,
    val memo: String,
    val source: String,
    val createdAt: String
)

data class MaintenanceRecord(
    val id: Long,
    val serviceDate: String,
    val odometer: Int,
    val category: String,
    val itemName: String,
    val cost: Int,
    val shopName: String,
    val nextDueKm: Int,
    val nextDueDate: String,
    val memo: String,
    val createdAt: String
)

data class ActivityLogEntry(
    val id: Long,
    val category: String,
    val status: String,
    val message: String,
    val occurredAt: String,
    val platform: String = "",
    val cycleSeq: Int = 0,
    val cycleOrders: Int = 0,
    val cycleDistanceKm: Double = 0.0,
    val cycleDurationSec: Long = 0L,
    val startClock: String = "",
    val endClock: String = "",
    val nextAnchored: Boolean = false,
    val feeWon: Int = 0,
    val expectedFeeWon: Int = 0,
    val cookWaitSec: Long = 0L,
    val orderCode: String = "",
    val storeName: String = "",
    val eventKey: String = ""
)

data class RideSessionRecord(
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
    val memo: String,
    val createdAt: String
)

data class RearCameraRecord(
    val id: Long,
    val lat: Double,
    val lng: Double,
    val roadName: String,
    val direction: String,
    val speedLimit: Int,
    val source: String,
    val memo: String,
    val createdAt: String
)

data class LedgerSummary(
    val totalNet: Long,
    val totalDeliveries: Int,
    val baeminNet: Long,
    val coupangNet: Long,
    val baeminCount: Int,
    val coupangCount: Int,
    val totalFuel: Long,
    val fuelCount: Int,
    val totalMaintenance: Long = 0L,
    val maintenanceCount: Int = 0,
    val totalDurationSec: Long = 0L,
    val totalWaitCallSec: Long = 0L,
    val totalWaitCookSec: Long = 0L,
    val totalDistanceKm: Double = 0.0
) {
    val totalExpense: Long get() = totalFuel + totalMaintenance
    val netAfterFuel: Long get() = totalNet - totalFuel - totalMaintenance
    val avgPerDelivery: Long get() = if (totalDeliveries > 0) totalNet / totalDeliveries else 0L
    val hourlyWage: Long get() = if (totalDurationSec >= 60L) (totalNet * 3600L) / totalDurationSec else 0L
    val wonPerKm: Long get() = if (totalDistanceKm >= 0.2) (totalNet / totalDistanceKm).toLong() else 0L
}

data class DailyStat(
    val workDate: String,
    val baeminNet: Long,
    val coupangNet: Long,
    val deliveryCount: Int,
    val fuelAmount: Long,
    val maintenanceAmount: Long = 0L
) {
    val totalNet: Long get() = baeminNet + coupangNet
    val netReal: Long get() = totalNet - fuelAmount - maintenanceAmount
}

enum class UpsertOutcome { INSERTED, UPDATED, SKIPPED_SAME, SKIPPED_SETTLED }
enum class MissionClaimOutcome { ADDED, DUPLICATE }

class LocalLedgerDb(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE earnings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                work_date TEXT NOT NULL,
                platform TEXT NOT NULL,
                delivery_count INTEGER NOT NULL DEFAULT 0,
                base_pay INTEGER NOT NULL DEFAULT 0,
                promo_pay INTEGER NOT NULL DEFAULT 0,
                deduction INTEGER NOT NULL DEFAULT 0,
                memo TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'manual',
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_earnings_date_platform ON earnings(work_date, platform)")

        db.execSQL(
            """
            CREATE TABLE fuel_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                work_date TEXT NOT NULL,
                station TEXT NOT NULL DEFAULT '',
                amount INTEGER NOT NULL DEFAULT 0,
                memo TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'manual',
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_fuel_date ON fuel_logs(work_date)")

        db.execSQL(
            """
            CREATE TABLE activity_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                category TEXT NOT NULL,
                status TEXT NOT NULL,
                message TEXT NOT NULL,
                occurred_at TEXT NOT NULL,
                platform TEXT NOT NULL DEFAULT '',
                cycle_seq INTEGER NOT NULL DEFAULT 0,
                cycle_orders INTEGER NOT NULL DEFAULT 0,
                cycle_distance_km REAL NOT NULL DEFAULT 0,
                cycle_duration_sec INTEGER NOT NULL DEFAULT 0,
                start_clock TEXT NOT NULL DEFAULT '',
                end_clock TEXT NOT NULL DEFAULT '',
                next_anchored INTEGER NOT NULL DEFAULT 0,
                fee_won INTEGER NOT NULL DEFAULT 0,
                expected_fee_won INTEGER NOT NULL DEFAULT 0,
                cook_wait_sec INTEGER NOT NULL DEFAULT 0,
                order_code TEXT NOT NULL DEFAULT '',
                store_name TEXT NOT NULL DEFAULT '',
                event_key TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_activity_logs_time ON activity_logs(occurred_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_activity_logs_cat ON activity_logs(category)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_activity_logs_event_key ON activity_logs(event_key)")

        createMissionClaimsTable(db)
        createMaintenanceTable(db)
        createRideAndCameraTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createMissionClaimsTable(db)
        }
        if (oldVersion < 3) {
            createMaintenanceTable(db)
        }
        if (oldVersion < 4) {
            createRideAndCameraTables(db)
        }
        if (oldVersion < 5) {
            upgradeActivityLogsTable(db)
        }
        if (oldVersion < 6) {
            upgradeActivityLogsV6(db)
        }
    }

    private fun upgradeActivityLogsV6(db: SQLiteDatabase) {
        val alters = listOf(
            "ALTER TABLE activity_logs ADD COLUMN fee_won INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE activity_logs ADD COLUMN expected_fee_won INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE activity_logs ADD COLUMN cook_wait_sec INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE activity_logs ADD COLUMN order_code TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE activity_logs ADD COLUMN store_name TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE activity_logs ADD COLUMN event_key TEXT NOT NULL DEFAULT ''"
        )
        for (sql in alters) {
            runCatching { db.execSQL(sql) }
        }
        runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_activity_logs_event_key ON activity_logs(event_key)") }
        runCatching { db.execSQL("DELETE FROM activity_logs WHERE category IN ('운행상태', '배달화면', '미션화면')") }
        runCatching {
            val regex = Regex("""합계\s*([\d,]+)원""")
            db.rawQuery("SELECT id, message FROM activity_logs WHERE category = '사이클' AND fee_won = 0", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val msg = c.getString(1).orEmpty()
                    val fee = regex.find(msg)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: 0
                    if (fee in 500..500_000) {
                        db.execSQL("UPDATE activity_logs SET fee_won = ? WHERE id = ?", arrayOf(fee, id))
                    }
                }
            }
        }
    }

    private fun upgradeActivityLogsTable(db: SQLiteDatabase) {
        val alters = listOf(
            "ALTER TABLE activity_logs ADD COLUMN platform TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE activity_logs ADD COLUMN cycle_seq INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE activity_logs ADD COLUMN cycle_orders INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE activity_logs ADD COLUMN cycle_distance_km REAL NOT NULL DEFAULT 0",
            "ALTER TABLE activity_logs ADD COLUMN cycle_duration_sec INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE activity_logs ADD COLUMN start_clock TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE activity_logs ADD COLUMN end_clock TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE activity_logs ADD COLUMN next_anchored INTEGER NOT NULL DEFAULT 0"
        )
        for (sql in alters) {
            runCatching { db.execSQL(sql) }
        }
        runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_activity_logs_time ON activity_logs(occurred_at)") }
        runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_activity_logs_cat ON activity_logs(category)") }
    }

    private fun createRideAndCameraTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ride_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                work_date TEXT NOT NULL,
                started_at TEXT NOT NULL DEFAULT '',
                ended_at TEXT NOT NULL DEFAULT '',
                duration_sec INTEGER NOT NULL DEFAULT 0,
                wait_call_sec INTEGER NOT NULL DEFAULT 0,
                wait_cook_sec INTEGER NOT NULL DEFAULT 0,
                delivering_sec INTEGER NOT NULL DEFAULT 0,
                distance_km REAL NOT NULL DEFAULT 0,
                completed_orders INTEGER NOT NULL DEFAULT 0,
                track_json TEXT NOT NULL DEFAULT '[]',
                events_json TEXT NOT NULL DEFAULT '[]',
                memo TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rides_date ON ride_sessions(work_date)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS rear_cameras (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                lat REAL NOT NULL,
                lng REAL NOT NULL,
                road_name TEXT NOT NULL DEFAULT '',
                direction TEXT NOT NULL DEFAULT '',
                speed_limit INTEGER NOT NULL DEFAULT 50,
                source TEXT NOT NULL DEFAULT 'user',
                memo TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cameras_lat_lng ON rear_cameras(lat, lng)")
    }

    private fun createMaintenanceTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS maintenance_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                service_date TEXT NOT NULL,
                odometer INTEGER NOT NULL DEFAULT 0,
                category TEXT NOT NULL DEFAULT '엔진오일',
                item_name TEXT NOT NULL DEFAULT '',
                cost INTEGER NOT NULL DEFAULT 0,
                shop_name TEXT NOT NULL DEFAULT '',
                next_due_km INTEGER NOT NULL DEFAULT 0,
                next_due_date TEXT NOT NULL DEFAULT '',
                memo TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_maint_date ON maintenance_logs(service_date)")
    }

    private fun createMissionClaimsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mission_claims (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                claim_key TEXT NOT NULL UNIQUE,
                work_date TEXT NOT NULL,
                platform TEXT NOT NULL,
                amount INTEGER NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'auto',
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    fun insertEarning(
        workDate: String,
        platform: String,
        deliveryCount: Int,
        basePay: Int,
        promoPay: Int = 0,
        deduction: Int = 0,
        memo: String = "",
        source: String = "manual"
    ): Long {
        val now = nowText()
        val cv = ContentValues().apply {
            put("work_date", workDate.trim())
            put("platform", normalizePlatform(platform))
            put("delivery_count", deliveryCount.coerceAtLeast(0))
            put("base_pay", basePay.coerceAtLeast(0))
            put("promo_pay", promoPay.coerceAtLeast(0))
            put("deduction", deduction.coerceAtLeast(0))
            put("memo", memo.trim())
            put("source", source)
            put("created_at", now)
            put("updated_at", now)
        }
        return writableDatabase.insert("earnings", null, cv)
    }

    fun updateEarning(
        id: Long,
        workDate: String,
        platform: String,
        deliveryCount: Int,
        basePay: Int,
        promoPay: Int,
        deduction: Int,
        memo: String
    ): Int {
        val cv = ContentValues().apply {
            put("work_date", workDate.trim())
            put("platform", normalizePlatform(platform))
            put("delivery_count", deliveryCount.coerceAtLeast(0))
            put("base_pay", basePay.coerceAtLeast(0))
            put("promo_pay", promoPay.coerceAtLeast(0))
            put("deduction", deduction.coerceAtLeast(0))
            put("memo", memo.trim())
            put("updated_at", nowText())
        }
        return writableDatabase.update("earnings", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteEarning(id: Long): Int =
        writableDatabase.delete("earnings", "id = ?", arrayOf(id.toString()))

    /**
     * 배민·쿠팡 화면 자동수집 결과를 로컬 SQLite DB에 스마트 Upsert한다.
     * - 기존 행이 없으면 INSERT
     * - 기존 행에 '명세서' 메모나 프로모션/공제액이 있으면 정산 확정 데이터로 간주해 보호(SKIP)
     * - 동일 일자·플랫폼의 건수/금액이 늘었거나 갱신되면 UPDATE
     */
    fun upsertScreenSync(
        platform: String,
        workDate: String,
        deliveryCount: Int,
        basePay: Int,
        memo: String
    ): UpsertOutcome {
        val normPlatform = normalizePlatform(platform)
        val db = writableDatabase
        db.rawQuery(
            """
            SELECT id, delivery_count, base_pay, promo_pay, deduction, memo
            FROM earnings
            WHERE work_date = ? AND platform = ?
            ORDER BY id DESC LIMIT 1
            """.trimIndent(),
            arrayOf(workDate, normPlatform)
        ).use { c ->
            if (!c.moveToFirst()) {
                insertEarning(
                    workDate = workDate,
                    platform = normPlatform,
                    deliveryCount = deliveryCount,
                    basePay = basePay,
                    memo = memo,
                    source = "screen_auto"
                )
                return UpsertOutcome.INSERTED
            }
            val existingId = c.getLong(0)
            val oldCount = c.getInt(1)
            val oldBase = c.getInt(2)
            val oldPromo = c.getInt(3)
            val oldDed = c.getInt(4)
            val oldMemo = c.getString(5).orEmpty()

            // 주간 정산 확정 명세서('명세서' 메모 또는 공제액 존재)만 덮어쓰기 보호.
            // 미션보상금(promo_pay)이 먼저 적립된 날도 기본 배달료(base_pay) 화면 자동수집은 계속 갱신 허용.
            if (oldMemo.contains("명세서") || oldDed > 0) {
                return UpsertOutcome.SKIPPED_SETTLED
            }
            if (oldCount == deliveryCount && oldBase == basePay) {
                return UpsertOutcome.SKIPPED_SAME
            }
            val isProvisionalOld = oldMemo.contains("오늘수입") || oldMemo.contains("실시간 완료")
            val isOfficialNew = memo.contains("일일 배달내역") || memo.contains("마이페이지 요약") || memo.contains("일별 배달 수수료")
            if ((deliveryCount >= oldCount && basePay >= oldBase) || (isProvisionalOld && isOfficialNew)) {
                val mergedMemo = if (oldPromo > 0 && oldMemo.contains("미션")) oldMemo else memo
                val cv = ContentValues().apply {
                    put("delivery_count", deliveryCount)
                    put("base_pay", basePay)
                    put("memo", mergedMemo)
                    put("updated_at", nowText())
                }
                db.update("earnings", cv, "id = ?", arrayOf(existingId.toString()))
                return UpsertOutcome.UPDATED
            }
            return UpsertOutcome.SKIPPED_SAME
        }
    }

    /**
     * 미션보상금(프로모션)을 중복 방지 키(claimKey)와 함께 원자적으로 promo_pay에 누적한다.
     * - 동일 claimKey가 이미 처리되었으면 DUPLICATE 반환(화면 재열람/중복 알림 방어)
     * - 해당 날짜·플랫폼 수익 행이 있으면 promo_pay에 합산, 없으면 신규 행 생성
     */
    fun addMissionBonus(
        platform: String,
        workDate: String,
        amount: Int,
        title: String,
        claimKey: String,
        source: String
    ): MissionClaimOutcome {
        if (amount <= 0) return MissionClaimOutcome.DUPLICATE
        val normPlatform = normalizePlatform(platform)
        val cleanDate = workDate.trim()
        val cleanTitle = title.trim().ifBlank { "미션 보상" }.take(60)
        val now = nowText()
        val db = writableDatabase

        db.beginTransaction()
        try {
            val claimCv = ContentValues().apply {
                put("claim_key", claimKey)
                put("work_date", cleanDate)
                put("platform", normPlatform)
                put("amount", amount)
                put("title", cleanTitle)
                put("source", source)
                put("created_at", now)
            }
            val insertedClaim = db.insertWithOnConflict("mission_claims", null, claimCv, SQLiteDatabase.CONFLICT_IGNORE)
            if (insertedClaim == -1L) {
                db.setTransactionSuccessful()
                return MissionClaimOutcome.DUPLICATE
            }

            var existingId: Long? = null
            var oldPromo = 0
            var oldMemo = ""
            db.rawQuery(
                """
                SELECT id, promo_pay, memo
                FROM earnings
                WHERE work_date = ? AND platform = ?
                ORDER BY id DESC LIMIT 1
                """.trimIndent(),
                arrayOf(cleanDate, normPlatform)
            ).use { c ->
                if (c.moveToFirst()) {
                    existingId = c.getLong(0)
                    oldPromo = c.getInt(1)
                    oldMemo = c.getString(2).orEmpty()
                }
            }

            val tag = "미션($cleanTitle +${String.format(Locale.KOREA, "%,d", amount)}원)"
            if (existingId != null) {
                val nextMemo = when {
                    oldMemo.isBlank() -> tag
                    oldMemo.contains(tag) -> oldMemo
                    else -> "$oldMemo · $tag".take(160)
                }
                val cv = ContentValues().apply {
                    put("promo_pay", oldPromo + amount)
                    put("memo", nextMemo)
                    put("updated_at", now)
                }
                db.update("earnings", cv, "id = ?", arrayOf(existingId.toString()))
            } else {
                val cv = ContentValues().apply {
                    put("work_date", cleanDate)
                    put("platform", normPlatform)
                    put("delivery_count", 0)
                    put("base_pay", 0)
                    put("promo_pay", amount)
                    put("deduction", 0)
                    put("memo", tag)
                    put("source", source)
                    put("created_at", now)
                    put("updated_at", now)
                }
                db.insert("earnings", null, cv)
            }

            db.setTransactionSuccessful()
            return MissionClaimOutcome.ADDED
        } finally {
            db.endTransaction()
        }
    }

    fun insertFuel(
        workDate: String,
        station: String,
        amount: Int,
        memo: String = "",
        source: String = "manual"
    ): Long {
        val cv = ContentValues().apply {
            put("work_date", workDate.trim())
            put("station", station.trim())
            put("amount", amount.coerceAtLeast(0))
            put("memo", memo.trim())
            put("source", source)
            put("created_at", nowText())
        }
        return writableDatabase.insert("fuel_logs", null, cv)
    }

    fun deleteFuel(id: Long): Int =
        writableDatabase.delete("fuel_logs", "id = ?", arrayOf(id.toString()))

    fun hasDuplicateFuel(workDate: String, amount: Int, station: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM fuel_logs WHERE work_date = ? AND amount = ? AND station = ?",
            arrayOf(workDate.trim(), amount.toString(), station.trim())
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) > 0
        }
    }

    fun getSummary(startDate: String?, endDate: String?): LedgerSummary {
        var totalNet = 0L
        var totalDeliveries = 0
        var baeminNet = 0L
        var coupangNet = 0L
        var baeminCount = 0
        var coupangCount = 0

        val whereClause = buildDateWhere(startDate, endDate)
        val args = buildDateArgs(startDate, endDate)

        readableDatabase.rawQuery(
            """
            SELECT platform,
                   SUM(delivery_count),
                   SUM(base_pay + promo_pay - deduction)
            FROM earnings
            $whereClause
            GROUP BY platform
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                val p = c.getString(0).orEmpty()
                val cnt = c.getInt(1)
                val net = c.getLong(2)
                totalDeliveries += cnt
                totalNet += net
                if (p == "baemin") {
                    baeminCount += cnt
                    baeminNet += net
                } else if (p == "coupang") {
                    coupangCount += cnt
                    coupangNet += net
                }
            }
        }

        var totalFuel = 0L
        var fuelCount = 0
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(amount), 0) FROM fuel_logs $whereClause",
            args
        ).use { c ->
            if (c.moveToFirst()) {
                fuelCount = c.getInt(0)
                totalFuel = c.getLong(1)
            }
        }

        var totalMaint = 0L
        var maintCount = 0
        val maintWhere = whereClause.replace("work_date", "service_date")
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(cost), 0) FROM maintenance_logs $maintWhere",
            args
        ).use { c ->
            if (c.moveToFirst()) {
                maintCount = c.getInt(0)
                totalMaint = c.getLong(1)
            }
        }

        var totalDurationSec = 0L
        var totalWaitCallSec = 0L
        var totalWaitCookSec = 0L
        var totalDistanceKm = 0.0
        readableDatabase.rawQuery(
            """
            SELECT COALESCE(SUM(duration_sec), 0),
                   COALESCE(SUM(wait_call_sec), 0),
                   COALESCE(SUM(wait_cook_sec), 0),
                   COALESCE(SUM(distance_km), 0.0)
            FROM ride_sessions $whereClause
            """.trimIndent(),
            args
        ).use { c ->
            if (c.moveToFirst()) {
                totalDurationSec = c.getLong(0)
                totalWaitCallSec = c.getLong(1)
                totalWaitCookSec = c.getLong(2)
                totalDistanceKm = c.getDouble(3)
            }
        }

        return LedgerSummary(
            totalNet = totalNet,
            totalDeliveries = totalDeliveries,
            baeminNet = baeminNet,
            coupangNet = coupangNet,
            baeminCount = baeminCount,
            coupangCount = coupangCount,
            totalFuel = totalFuel,
            fuelCount = fuelCount,
            totalMaintenance = totalMaint,
            maintenanceCount = maintCount,
            totalDurationSec = totalDurationSec,
            totalWaitCallSec = totalWaitCallSec,
            totalWaitCookSec = totalWaitCookSec,
            totalDistanceKm = totalDistanceKm
        )
    }

    fun listEarnings(startDate: String?, endDate: String?, limit: Int = 200): List<EarningRecord> {
        val out = ArrayList<EarningRecord>()
        val whereClause = buildDateWhere(startDate, endDate)
        val args = buildDateArgs(startDate, endDate)
        readableDatabase.rawQuery(
            """
            SELECT id, work_date, platform, delivery_count, base_pay, promo_pay, deduction,
                   memo, source, created_at, updated_at
            FROM earnings
            $whereClause
            ORDER BY work_date DESC, id DESC
            LIMIT $limit
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    EarningRecord(
                        id = c.getLong(0),
                        workDate = c.getString(1),
                        platform = c.getString(2),
                        deliveryCount = c.getInt(3),
                        basePay = c.getInt(4),
                        promoPay = c.getInt(5),
                        deduction = c.getInt(6),
                        memo = c.getString(7).orEmpty(),
                        source = c.getString(8).orEmpty(),
                        createdAt = c.getString(9).orEmpty(),
                        updatedAt = c.getString(10).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun listFuel(startDate: String?, endDate: String?, limit: Int = 200): List<FuelRecord> {
        val out = ArrayList<FuelRecord>()
        val whereClause = buildDateWhere(startDate, endDate)
        val args = buildDateArgs(startDate, endDate)
        readableDatabase.rawQuery(
            """
            SELECT id, work_date, station, amount, memo, source, created_at
            FROM fuel_logs
            $whereClause
            ORDER BY work_date DESC, id DESC
            LIMIT $limit
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    FuelRecord(
                        id = c.getLong(0),
                        workDate = c.getString(1),
                        station = c.getString(2).orEmpty(),
                        amount = c.getInt(3),
                        memo = c.getString(4).orEmpty(),
                        source = c.getString(5).orEmpty(),
                        createdAt = c.getString(6).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun getAllEarnings(): List<EarningRecord> = listEarnings(null, null, 50_000)

    fun getAllFuel(): List<FuelRecord> = listFuel(null, null, 50_000)

    fun insertMaintenance(
        serviceDate: String,
        odometer: Int,
        category: String,
        itemName: String,
        cost: Int,
        shopName: String = "",
        nextDueKm: Int = 0,
        nextDueDate: String = "",
        memo: String = ""
    ): Long {
        val cv = ContentValues().apply {
            put("service_date", serviceDate.trim())
            put("odometer", odometer.coerceAtLeast(0))
            put("category", category.trim().ifBlank { "엔진오일" })
            put("item_name", itemName.trim())
            put("cost", cost.coerceAtLeast(0))
            put("shop_name", shopName.trim())
            put("next_due_km", nextDueKm.coerceAtLeast(0))
            put("next_due_date", nextDueDate.trim())
            put("memo", memo.trim())
            put("created_at", nowText())
        }
        return writableDatabase.insert("maintenance_logs", null, cv)
    }

    fun updateMaintenance(
        id: Long,
        serviceDate: String,
        odometer: Int,
        category: String,
        itemName: String,
        cost: Int,
        shopName: String,
        nextDueKm: Int,
        nextDueDate: String,
        memo: String
    ): Int {
        val cv = ContentValues().apply {
            put("service_date", serviceDate.trim())
            put("odometer", odometer.coerceAtLeast(0))
            put("category", category.trim().ifBlank { "엔진오일" })
            put("item_name", itemName.trim())
            put("cost", cost.coerceAtLeast(0))
            put("shop_name", shopName.trim())
            put("next_due_km", nextDueKm.coerceAtLeast(0))
            put("next_due_date", nextDueDate.trim())
            put("memo", memo.trim())
        }
        return writableDatabase.update("maintenance_logs", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteMaintenance(id: Long): Int =
        writableDatabase.delete("maintenance_logs", "id = ?", arrayOf(id.toString()))

    fun listMaintenance(startDate: String?, endDate: String?, limit: Int = 200): List<MaintenanceRecord> {
        val out = ArrayList<MaintenanceRecord>()
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (!startDate.isNullOrBlank()) {
            clauses.add("service_date >= ?")
            args.add(startDate)
        }
        if (!endDate.isNullOrBlank()) {
            clauses.add("service_date <= ?")
            args.add(endDate)
        }
        val whereClause = if (clauses.isEmpty()) "" else "WHERE " + clauses.joinToString(" AND ")
        readableDatabase.rawQuery(
            """
            SELECT id, service_date, odometer, category, item_name, cost, shop_name, next_due_km, next_due_date, memo, created_at
            FROM maintenance_logs
            $whereClause
            ORDER BY service_date DESC, id DESC
            LIMIT $limit
            """.trimIndent(),
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MaintenanceRecord(
                        id = c.getLong(0),
                        serviceDate = c.getString(1).orEmpty(),
                        odometer = c.getInt(2),
                        category = c.getString(3).orEmpty(),
                        itemName = c.getString(4).orEmpty(),
                        cost = c.getInt(5),
                        shopName = c.getString(6).orEmpty(),
                        nextDueKm = c.getInt(7),
                        nextDueDate = c.getString(8).orEmpty(),
                        memo = c.getString(9).orEmpty(),
                        createdAt = c.getString(10).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun getAllMaintenance(): List<MaintenanceRecord> = listMaintenance(null, null, 50_000)

    fun countMaintenance(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM maintenance_logs", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    /**
     * 선택 기간의 일자별 수익(배민/쿠팡)·건수·주유 집계 (달력 보기 및 일별 막대 차트 공용).
     */
    fun getDailyStats(startDate: String?, endDate: String?): List<DailyStat> {
        val whereClause = buildDateWhere(startDate, endDate)
        val args = buildDateArgs(startDate, endDate)

        data class Acc(
            var baeminNet: Long = 0L,
            var coupangNet: Long = 0L,
            var count: Int = 0,
            var fuel: Long = 0L,
            var maint: Long = 0L
        )

        val map = LinkedHashMap<String, Acc>()
        readableDatabase.rawQuery(
            """
            SELECT work_date, platform,
                   SUM(delivery_count),
                   SUM(base_pay + promo_pay - deduction)
            FROM earnings
            $whereClause
            GROUP BY work_date, platform
            ORDER BY work_date ASC
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                val d = c.getString(0).orEmpty()
                val p = c.getString(1).orEmpty()
                val cnt = c.getInt(2)
                val net = c.getLong(3)
                val acc = map.getOrPut(d) { Acc() }
                acc.count += cnt
                if (p == "coupang") acc.coupangNet += net else acc.baeminNet += net
            }
        }

        readableDatabase.rawQuery(
            """
            SELECT work_date, COALESCE(SUM(amount), 0)
            FROM fuel_logs
            $whereClause
            GROUP BY work_date
            ORDER BY work_date ASC
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                val d = c.getString(0).orEmpty()
                val amt = c.getLong(1)
                val acc = map.getOrPut(d) { Acc() }
                acc.fuel += amt
            }
        }

        val maintWhere = whereClause.replace("work_date", "service_date")
        readableDatabase.rawQuery(
            """
            SELECT service_date, COALESCE(SUM(cost), 0)
            FROM maintenance_logs
            $maintWhere
            GROUP BY service_date
            ORDER BY service_date ASC
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                val d = c.getString(0).orEmpty()
                val amt = c.getLong(1)
                val acc = map.getOrPut(d) { Acc() }
                acc.maint += amt
            }
        }

        return map.entries
            .sortedBy { it.key }
            .map { (date, acc) ->
                DailyStat(
                    workDate = date,
                    baeminNet = acc.baeminNet,
                    coupangNet = acc.coupangNet,
                    deliveryCount = acc.count,
                    fuelAmount = acc.fuel,
                    maintenanceAmount = acc.maint
                )
            }
    }

    fun countAll(): Pair<Int, Int> {
        var eCnt = 0
        var fCnt = 0
        readableDatabase.rawQuery("SELECT COUNT(*) FROM earnings", null).use { c ->
            if (c.moveToFirst()) eCnt = c.getInt(0)
        }
        readableDatabase.rawQuery("SELECT COUNT(*) FROM fuel_logs", null).use { c ->
            if (c.moveToFirst()) fCnt = c.getInt(0)
        }
        return eCnt to fCnt
    }

    /**
     * 백업 스냅샷을 단일 원자적 트랜잭션으로 복원한다.
     * - replaceAll = true: 기존 수익/주유 테이블 비우고 전체 복원
     * - replaceAll = false: 중복(일자+플랫폼+건수+기본료 / 일자+주유소+금액)을 제외하고 병합 추가
     */
    fun restoreSnapshot(
        earnings: List<EarningRecord>,
        fuels: List<FuelRecord>,
        replaceAll: Boolean,
        maintenances: List<MaintenanceRecord> = emptyList()
    ): Triple<Int, Int, Int> {
        val db = writableDatabase
        var insertedEarnings = 0
        var insertedFuels = 0
        var insertedMaint = 0
        db.beginTransaction()
        try {
            if (replaceAll) {
                db.delete("earnings", null, null)
                db.delete("fuel_logs", null, null)
                db.delete("maintenance_logs", null, null)
            }

            for (e in earnings) {
                if (!replaceAll && earningExists(db, e)) continue
                val cv = ContentValues().apply {
                    put("work_date", e.workDate)
                    put("platform", normalizePlatform(e.platform))
                    put("delivery_count", e.deliveryCount.coerceAtLeast(0))
                    put("base_pay", e.basePay.coerceAtLeast(0))
                    put("promo_pay", e.promoPay.coerceAtLeast(0))
                    put("deduction", e.deduction.coerceAtLeast(0))
                    put("memo", e.memo)
                    put("source", e.source.ifBlank { "backup" })
                    put("created_at", e.createdAt.ifBlank { nowText() })
                    put("updated_at", e.updatedAt.ifBlank { nowText() })
                }
                if (db.insert("earnings", null, cv) > 0) insertedEarnings++
            }

            for (f in fuels) {
                if (!replaceAll && fuelExists(db, f)) continue
                val cv = ContentValues().apply {
                    put("work_date", f.workDate)
                    put("station", f.station)
                    put("amount", f.amount.coerceAtLeast(0))
                    put("memo", f.memo)
                    put("source", f.source.ifBlank { "backup" })
                    put("created_at", f.createdAt.ifBlank { nowText() })
                }
                if (db.insert("fuel_logs", null, cv) > 0) insertedFuels++
            }

            for (m in maintenances) {
                if (!replaceAll && maintenanceExists(db, m)) continue
                val cv = ContentValues().apply {
                    put("service_date", m.serviceDate)
                    put("odometer", m.odometer.coerceAtLeast(0))
                    put("category", m.category.ifBlank { "엔진오일" })
                    put("item_name", m.itemName)
                    put("cost", m.cost.coerceAtLeast(0))
                    put("shop_name", m.shopName)
                    put("next_due_km", m.nextDueKm.coerceAtLeast(0))
                    put("next_due_date", m.nextDueDate)
                    put("memo", m.memo)
                    put("created_at", m.createdAt.ifBlank { nowText() })
                }
                if (db.insert("maintenance_logs", null, cv) > 0) insertedMaint++
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return Triple(insertedEarnings, insertedFuels, insertedMaint)
    }

    private fun maintenanceExists(db: SQLiteDatabase, m: MaintenanceRecord): Boolean {
        db.rawQuery(
            "SELECT COUNT(*) FROM maintenance_logs WHERE service_date = ? AND item_name = ? AND cost = ? AND odometer = ?",
            arrayOf(m.serviceDate, m.itemName, m.cost.toString(), m.odometer.toString())
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) > 0
        }
    }

    private fun earningExists(db: SQLiteDatabase, e: EarningRecord): Boolean {
        db.rawQuery(
            """
            SELECT COUNT(*) FROM earnings
            WHERE work_date = ? AND platform = ? AND delivery_count = ? AND base_pay = ? AND promo_pay = ? AND deduction = ?
            """.trimIndent(),
            arrayOf(
                e.workDate,
                normalizePlatform(e.platform),
                e.deliveryCount.toString(),
                e.basePay.toString(),
                e.promoPay.toString(),
                e.deduction.toString()
            )
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) > 0
        }
    }

    private fun fuelExists(db: SQLiteDatabase, f: FuelRecord): Boolean {
        db.rawQuery(
            "SELECT COUNT(*) FROM fuel_logs WHERE work_date = ? AND station = ? AND amount = ?",
            arrayOf(f.workDate, f.station, f.amount.toString())
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) > 0
        }
    }

    fun addLog(
        category: String,
        status: String,
        message: String,
        occurredAt: String = nowText(),
        platform: String = "",
        cycleSeq: Int = 0,
        cycleOrders: Int = 0,
        cycleDistanceKm: Double = 0.0,
        cycleDurationSec: Long = 0L,
        startClock: String = "",
        endClock: String = "",
        nextAnchored: Boolean = false,
        feeWon: Int = 0,
        expectedFeeWon: Int = 0,
        cookWaitSec: Long = 0L,
        orderCode: String = "",
        storeName: String = "",
        eventKey: String = ""
    ) {
        val cleanCat = category.trim().ifBlank { "기타" }.take(24)
        if (cleanCat in setOf("운행상태", "배달화면", "미션화면")) return
        val db = writableDatabase
        val cleanKey = eventKey.trim().take(100)
        val cleanMsg = message.take(320)
        val cleanStore = storeName.trim().take(80)
        val cleanOrder = orderCode.trim().take(24)
        val safeFee = feeWon.coerceAtLeast(0)
        val safeExpected = expectedFeeWon.coerceAtLeast(0)
        val safeCook = cookWaitSec.coerceAtLeast(0L)
        if (cleanKey.isNotEmpty()) {
            var existingId = -1L
            db.rawQuery(
                "SELECT id FROM activity_logs WHERE event_key = ? ORDER BY id DESC LIMIT 1",
                arrayOf(cleanKey)
            ).use { c ->
                if (c.moveToFirst()) existingId = c.getLong(0)
            }
            if (existingId > 0L) {
                val up = ContentValues().apply {
                    if (safeFee > 0) put("fee_won", safeFee)
                    if (safeExpected > 0) put("expected_fee_won", safeExpected)
                    if (safeCook > 0L) put("cook_wait_sec", safeCook)
                    if (cleanMsg.isNotBlank()) put("message", cleanMsg)
                    if (cleanStore.isNotBlank()) put("store_name", cleanStore)
                    if (cleanOrder.isNotBlank()) put("order_code", cleanOrder)
                }
                if (up.size() > 0) {
                    db.update("activity_logs", up, "id = ?", arrayOf(existingId.toString()))
                }
                return
            }
        }
        val cv = ContentValues().apply {
            put("category", cleanCat)
            put("status", status.trim().take(24))
            put("message", cleanMsg)
            put("occurred_at", occurredAt)
            put("platform", platform.trim().take(24))
            put("cycle_seq", cycleSeq.coerceAtLeast(0))
            put("cycle_orders", cycleOrders.coerceAtLeast(0))
            put("cycle_distance_km", if (cycleDistanceKm.isFinite() && cycleDistanceKm >= 0.0) cycleDistanceKm else 0.0)
            put("cycle_duration_sec", cycleDurationSec.coerceAtLeast(0L))
            put("start_clock", startClock.trim().take(12))
            put("end_clock", endClock.trim().take(12))
            put("next_anchored", if (nextAnchored) 1 else 0)
            put("fee_won", safeFee)
            put("expected_fee_won", safeExpected)
            put("cook_wait_sec", safeCook)
            put("order_code", cleanOrder)
            put("store_name", cleanStore)
            put("event_key", cleanKey)
        }
        db.insert("activity_logs", null, cv)
        db.execSQL("DELETE FROM activity_logs WHERE id NOT IN (SELECT id FROM activity_logs ORDER BY id DESC LIMIT 3000)")
    }

    fun getRecentLogs(limit: Int = 100): List<ActivityLogEntry> =
        listActivityLogs(startDate = null, endDate = null, category = "", limit = limit)

    fun listActivityLogs(
        startDate: String?,
        endDate: String?,
        category: String = "",
        limit: Int = 500
    ): List<ActivityLogEntry> {
        val out = ArrayList<ActivityLogEntry>()
        val clauses = ArrayList<String>()
        val args = ArrayList<String>()
        clauses.add("category NOT IN ('운행상태', '배달화면', '미션화면')")
        if (!startDate.isNullOrBlank()) {
            clauses.add("substr(occurred_at, 1, 10) >= ?")
            args.add(startDate)
        }
        if (!endDate.isNullOrBlank()) {
            clauses.add("substr(occurred_at, 1, 10) <= ?")
            args.add(endDate)
        }
        when (category.trim()) {
            "", "all" -> Unit
            else -> {
                clauses.add("category = ?")
                args.add(category.trim())
            }
        }
        val where = "WHERE " + clauses.joinToString(" AND ")
        args.add(limit.coerceIn(1, 3000).toString())
        readableDatabase.rawQuery(
            """
            SELECT id, category, status, message, occurred_at, platform,
                   cycle_seq, cycle_orders, cycle_distance_km, cycle_duration_sec,
                   start_clock, end_clock, next_anchored,
                   fee_won, expected_fee_won, cook_wait_sec, order_code, store_name, event_key
            FROM activity_logs
            $where
            ORDER BY occurred_at DESC, id DESC
            LIMIT ?
            """.trimIndent(),
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ActivityLogEntry(
                        id = c.getLong(0),
                        category = c.getString(1).orEmpty(),
                        status = c.getString(2).orEmpty(),
                        message = c.getString(3).orEmpty(),
                        occurredAt = c.getString(4).orEmpty(),
                        platform = c.getString(5).orEmpty(),
                        cycleSeq = c.getInt(6),
                        cycleOrders = c.getInt(7),
                        cycleDistanceKm = c.getDouble(8),
                        cycleDurationSec = c.getLong(9),
                        startClock = c.getString(10).orEmpty(),
                        endClock = c.getString(11).orEmpty(),
                        nextAnchored = c.getInt(12) != 0,
                        feeWon = c.getInt(13),
                        expectedFeeWon = c.getInt(14),
                        cookWaitSec = c.getLong(15),
                        orderCode = c.getString(16).orEmpty(),
                        storeName = c.getString(17).orEmpty(),
                        eventKey = c.getString(18).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun deleteActivityLog(id: Long): Int =
        writableDatabase.delete("activity_logs", "id = ?", arrayOf(id.toString()))

    fun clearLogs() {
        writableDatabase.delete("activity_logs", null, null)
    }

    fun insertRideSession(
        workDate: String,
        startedAt: String,
        endedAt: String,
        durationSec: Long,
        waitCallSec: Long,
        waitCookSec: Long,
        deliveringSec: Long,
        distanceKm: Double,
        completedOrders: Int,
        trackJson: String = "[]",
        eventsJson: String = "[]",
        memo: String = ""
    ): Long {
        val cv = ContentValues().apply {
            put("work_date", workDate.trim())
            put("started_at", startedAt.trim())
            put("ended_at", endedAt.trim())
            put("duration_sec", durationSec.coerceAtLeast(0L))
            put("wait_call_sec", waitCallSec.coerceAtLeast(0L))
            put("wait_cook_sec", waitCookSec.coerceAtLeast(0L))
            put("delivering_sec", deliveringSec.coerceAtLeast(0L))
            put("distance_km", (Math.round(distanceKm.coerceAtLeast(0.0) * 100.0) / 100.0))
            put("completed_orders", completedOrders.coerceAtLeast(0))
            put("track_json", trackJson)
            put("events_json", eventsJson)
            put("memo", memo.trim())
            put("created_at", nowText())
        }
        return writableDatabase.insert("ride_sessions", null, cv)
    }

    fun listRideSessions(startDate: String?, endDate: String?, limit: Int = 150): List<RideSessionRecord> {
        val out = ArrayList<RideSessionRecord>()
        val whereClause = buildDateWhere(startDate, endDate)
        val args = buildDateArgs(startDate, endDate)
        readableDatabase.rawQuery(
            """
            SELECT id, work_date, started_at, ended_at, duration_sec, wait_call_sec, wait_cook_sec,
                   delivering_sec, distance_km, completed_orders, track_json, events_json, memo, created_at
            FROM ride_sessions
            $whereClause
            ORDER BY work_date DESC, id DESC
            LIMIT $limit
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RideSessionRecord(
                        id = c.getLong(0),
                        workDate = c.getString(1).orEmpty(),
                        startedAt = c.getString(2).orEmpty(),
                        endedAt = c.getString(3).orEmpty(),
                        durationSec = c.getLong(4),
                        waitCallSec = c.getLong(5),
                        waitCookSec = c.getLong(6),
                        deliveringSec = c.getLong(7),
                        distanceKm = c.getDouble(8),
                        completedOrders = c.getInt(9),
                        trackJson = c.getString(10).orEmpty(),
                        eventsJson = c.getString(11).orEmpty(),
                        memo = c.getString(12).orEmpty(),
                        createdAt = c.getString(13).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun deleteRideSession(id: Long): Int =
        writableDatabase.delete("ride_sessions", "id = ?", arrayOf(id.toString()))

    fun getDistanceKmSince(sinceDate: String): Double {
        readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(distance_km), 0.0) FROM ride_sessions WHERE work_date >= ?",
            arrayOf(sinceDate)
        ).use { c ->
            return if (c.moveToFirst()) c.getDouble(0) else 0.0
        }
    }

    fun getLatestMaintenanceOdometer(): Pair<Int, String> {
        readableDatabase.rawQuery(
            "SELECT odometer, service_date FROM maintenance_logs WHERE odometer > 0 ORDER BY odometer DESC, service_date DESC LIMIT 1",
            null
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) to c.getString(1).orEmpty() else 0 to ""
        }
    }

    fun insertRearCamera(
        lat: Double,
        lng: Double,
        roadName: String,
        direction: String = "",
        speedLimit: Int = 50,
        source: String = "user",
        memo: String = ""
    ): Long {
        if (lat !in 32.5..39.2 || lng !in 124.0..132.5) return -1L
        readableDatabase.rawQuery(
            "SELECT id FROM rear_cameras WHERE ABS(lat - ?) < 0.00045 AND ABS(lng - ?) < 0.00055 LIMIT 1",
            arrayOf(lat.toString(), lng.toString())
        ).use { c ->
            if (c.moveToFirst()) return -1L
        }
        val cv = ContentValues().apply {
            put("lat", lat)
            put("lng", lng)
            put("road_name", roadName.trim().ifBlank { "후면단속 지점" }.take(80))
            put("direction", direction.trim().take(40))
            put("speed_limit", speedLimit.coerceIn(20, 120))
            put("source", source.trim().ifBlank { "user" })
            put("memo", memo.trim().take(120))
            put("created_at", nowText())
        }
        return writableDatabase.insert("rear_cameras", null, cv)
    }

    fun listRearCameras(limit: Int = 3000): List<RearCameraRecord> {
        val out = ArrayList<RearCameraRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, lat, lng, road_name, direction, speed_limit, source, memo, created_at
            FROM rear_cameras
            ORDER BY id DESC
            LIMIT $limit
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RearCameraRecord(
                        id = c.getLong(0),
                        lat = c.getDouble(1),
                        lng = c.getDouble(2),
                        roadName = c.getString(3).orEmpty(),
                        direction = c.getString(4).orEmpty(),
                        speedLimit = c.getInt(5),
                        source = c.getString(6).orEmpty(),
                        memo = c.getString(7).orEmpty(),
                        createdAt = c.getString(8).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun countRearCameras(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM rear_cameras", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun replaceSharedCameras(items: List<RearCameraRecord>): Int {
        val wdb = writableDatabase
        var inserted = 0
        wdb.beginTransaction()
        try {
            wdb.delete("rear_cameras", "source = ?", arrayOf("shared"))
            val now = nowText()
            for (item in items) {
                if (item.lat !in 32.5..39.2 || item.lng !in 124.0..132.5) continue
                var dup = false
                val dirTrim = item.direction.trim().take(40)
                wdb.rawQuery(
                    "SELECT id FROM rear_cameras WHERE ABS(lat - ?) < 0.00032 AND ABS(lng - ?) < 0.00040 AND (direction = ? OR direction = '' OR ? = '') LIMIT 1",
                    arrayOf(item.lat.toString(), item.lng.toString(), dirTrim, dirTrim)
                ).use { c ->
                    dup = c.moveToFirst()
                }
                if (dup) continue
                val cv = ContentValues().apply {
                    put("lat", item.lat)
                    put("lng", item.lng)
                    put("road_name", item.roadName.trim().ifBlank { "후면단속 지점" }.take(80))
                    put("direction", dirTrim)
                    put("speed_limit", item.speedLimit.coerceIn(20, 120))
                    put("source", "shared")
                    put("memo", item.memo.trim().take(120))
                    put("created_at", now)
                }
                if (wdb.insert("rear_cameras", null, cv) > 0L) inserted++
            }
            wdb.setTransactionSuccessful()
        } finally {
            wdb.endTransaction()
        }
        deduplicateRearCameras()
        return inserted
    }

    fun deduplicateRearCameras(): Int {
        val all = listRearCameras(5000)
        if (all.size < 2) return 0
        val prioritized = all.sortedWith(
            compareBy<RearCameraRecord>(
                { if (it.direction.isNotBlank()) 0 else 1 },
                { when (it.source) { "user" -> 0; "shared" -> 1; else -> 2 } },
                { -it.id }
            )
        )
        val kept = ArrayList<RearCameraRecord>(prioritized.size)
        val removeIds = ArrayList<Long>()
        for (c in prioritized) {
            val cDir = c.direction.trim()
            val cRoad = c.roadName.trim()
            val isDup = kept.any { k ->
                val kDir = k.direction.trim()
                val sameOrBlankDir = cDir.equals(kDir, ignoreCase = true) || cDir.isBlank() || kDir.isBlank()
                val near35m = kotlin.math.abs(c.lat - k.lat) < 0.00032 && kotlin.math.abs(c.lng - k.lng) < 0.00040
                val sameNameNear55m = cRoad.isNotEmpty() && cRoad == k.roadName.trim() &&
                    cDir.equals(kDir, ignoreCase = true) &&
                    kotlin.math.abs(c.lat - k.lat) < 0.00050 && kotlin.math.abs(c.lng - k.lng) < 0.00060
                (near35m && sameOrBlankDir) || sameNameNear55m
            }
            if (isDup) {
                removeIds.add(c.id)
            } else {
                kept.add(c)
            }
        }
        if (removeIds.isEmpty()) return 0
        val wdb = writableDatabase
        wdb.beginTransaction()
        try {
            for (id in removeIds) {
                wdb.delete("rear_cameras", "id = ?", arrayOf(id.toString()))
            }
            wdb.setTransactionSuccessful()
        } finally {
            wdb.endTransaction()
        }
        return removeIds.size
    }

    fun getLatestUserRearCamera(): RearCameraRecord? {
        readableDatabase.rawQuery(
            """
            SELECT id, lat, lng, road_name, direction, speed_limit, source, memo, created_at
            FROM rear_cameras
            WHERE source = 'user'
            ORDER BY id DESC
            LIMIT 1
            """.trimIndent(),
            null
        ).use { c ->
            if (!c.moveToFirst()) return null
            return RearCameraRecord(
                id = c.getLong(0),
                lat = c.getDouble(1),
                lng = c.getDouble(2),
                roadName = c.getString(3).orEmpty(),
                direction = c.getString(4).orEmpty(),
                speedLimit = c.getInt(5),
                source = c.getString(6).orEmpty(),
                memo = c.getString(7).orEmpty(),
                createdAt = c.getString(8).orEmpty()
            )
        }
    }

    fun deleteRearCamera(id: Long): Int =
        writableDatabase.delete("rear_cameras", "id = ?", arrayOf(id.toString()))

    private fun normalizePlatform(p: String): String =
        when (p.trim().lowercase(Locale.ROOT)) {
            "coupang", "쿠팡", "쿠팡이츠" -> "coupang"
            else -> "baemin"
        }

    private fun buildDateWhere(start: String?, end: String?): String {
        val clauses = mutableListOf<String>()
        if (!start.isNullOrBlank()) clauses.add("work_date >= ?")
        if (!end.isNullOrBlank()) clauses.add("work_date <= ?")
        return if (clauses.isEmpty()) "" else "WHERE " + clauses.joinToString(" AND ")
    }

    private fun buildDateArgs(start: String?, end: String?): Array<String> {
        val list = mutableListOf<String>()
        if (!start.isNullOrBlank()) list.add(start)
        if (!end.isNullOrBlank()) list.add(end)
        return list.toTypedArray()
    }

    companion object {
        private const val DB_NAME = "delivery_ledger.db"
        private const val DB_VERSION = 6

        fun nowText(): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
    }
}
