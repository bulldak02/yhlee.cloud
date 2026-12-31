package cloud.yhlee.rider

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class QueuedWebhook(
    val id: Long,
    val endpoint: String,
    val payloadJson: String,
    val createdAt: String,
    val retryCount: Int,
    val lastError: String
)

data class SyncLogEntry(
    val id: Long,
    val category: String,
    val status: String,
    val message: String,
    val createdAt: String,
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

data class RearCameraRecord(
    val id: Long,
    val lat: Double,
    val lng: Double,
    val roadName: String,
    val direction: String,
    val speedLimit: Int,
    val source: String,
    val memo: String
)

class QueueDbHelper(context: Context) : SQLiteOpenHelper(context, "rider_queue.db", null, 4) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE pending_webhooks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                endpoint TEXT NOT NULL,
                payload_json TEXT NOT NULL,
                created_at TEXT NOT NULL,
                retry_count INTEGER NOT NULL DEFAULT 0,
                last_error TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE sync_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                category TEXT NOT NULL,
                status TEXT NOT NULL,
                message TEXT NOT NULL,
                created_at TEXT NOT NULL,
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
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sync_logs_event_key ON sync_logs(event_key)")
        createRearCamerasTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createRearCamerasTable(db)
        }
        if (oldVersion < 3) {
            val alters = listOf(
                "ALTER TABLE sync_logs ADD COLUMN platform TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE sync_logs ADD COLUMN cycle_seq INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE sync_logs ADD COLUMN cycle_orders INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE sync_logs ADD COLUMN cycle_distance_km REAL NOT NULL DEFAULT 0",
                "ALTER TABLE sync_logs ADD COLUMN cycle_duration_sec INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE sync_logs ADD COLUMN start_clock TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE sync_logs ADD COLUMN end_clock TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE sync_logs ADD COLUMN next_anchored INTEGER NOT NULL DEFAULT 0"
            )
            for (sql in alters) {
                runCatching { db.execSQL(sql) }
            }
        }
        if (oldVersion < 4) {
            val altersV4 = listOf(
                "ALTER TABLE sync_logs ADD COLUMN fee_won INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE sync_logs ADD COLUMN expected_fee_won INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE sync_logs ADD COLUMN cook_wait_sec INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE sync_logs ADD COLUMN order_code TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE sync_logs ADD COLUMN store_name TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE sync_logs ADD COLUMN event_key TEXT NOT NULL DEFAULT ''"
            )
            for (sql in altersV4) {
                runCatching { db.execSQL(sql) }
            }
            runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_sync_logs_event_key ON sync_logs(event_key)") }
            runCatching { db.execSQL("DELETE FROM sync_logs WHERE category IN ('운행상태', '배달화면', '미션화면')") }
            runCatching {
                val regex = Regex("""합계\s*([\d,]+)원""")
                db.rawQuery("SELECT id, message FROM sync_logs WHERE category = '사이클' AND fee_won = 0", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val msg = c.getString(1).orEmpty()
                        val fee = regex.find(msg)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: 0
                        if (fee in 500..500_000) {
                            db.execSQL("UPDATE sync_logs SET fee_won = ? WHERE id = ?", arrayOf(fee, id))
                        }
                    }
                }
            }
        }
    }

    private fun createRearCamerasTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS rear_cameras (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                lat REAL NOT NULL,
                lng REAL NOT NULL,
                road_name TEXT NOT NULL DEFAULT '',
                direction TEXT NOT NULL DEFAULT '',
                speed_limit INTEGER NOT NULL DEFAULT 50,
                source TEXT NOT NULL DEFAULT 'shared',
                memo TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rider_cameras_lat_lng ON rear_cameras(lat, lng)")
    }

    fun enqueue(endpoint: String, payloadJson: String, createdAt: String, error: String): Long {
        val cv = ContentValues().apply {
            put("endpoint", endpoint)
            put("payload_json", payloadJson)
            put("created_at", createdAt)
            put("retry_count", 0)
            put("last_error", error)
        }
        return writableDatabase.insert("pending_webhooks", null, cv)
    }

    fun listPending(): List<QueuedWebhook> {
        val list = mutableListOf<QueuedWebhook>()
        readableDatabase.rawQuery(
            "SELECT id, endpoint, payload_json, created_at, retry_count, last_error FROM pending_webhooks ORDER BY id ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    QueuedWebhook(
                        id = c.getLong(0),
                        endpoint = c.getString(1),
                        payloadJson = c.getString(2),
                        createdAt = c.getString(3),
                        retryCount = c.getInt(4),
                        lastError = c.getString(5)
                    )
                )
            }
        }
        return list
    }

    fun pendingCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM pending_webhooks", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun deletePending(id: Long) {
        writableDatabase.delete("pending_webhooks", "id = ?", arrayOf(id.toString()))
    }

    fun markRetryFailed(id: Long, error: String) {
        writableDatabase.execSQL(
            "UPDATE pending_webhooks SET retry_count = retry_count + 1, last_error = ? WHERE id = ?",
            arrayOf(error, id)
        )
    }

    fun addLog(
        category: String,
        status: String,
        message: String,
        createdAt: String,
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
                "SELECT id FROM sync_logs WHERE event_key = ? ORDER BY id DESC LIMIT 1",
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
                    db.update("sync_logs", up, "id = ?", arrayOf(existingId.toString()))
                }
                return
            }
        }
        val cv = ContentValues().apply {
            put("category", cleanCat)
            put("status", status.trim().take(24))
            put("message", cleanMsg)
            put("created_at", createdAt)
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
        db.insert("sync_logs", null, cv)
        db.execSQL(
            "DELETE FROM sync_logs WHERE id NOT IN (SELECT id FROM sync_logs ORDER BY id DESC LIMIT 1000)"
        )
    }

    fun insertRearCamera(
        lat: Double,
        lng: Double,
        roadName: String,
        direction: String = "",
        speedLimit: Int = 50,
        source: String = "shared",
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
            put("source", source.trim().ifBlank { "shared" })
            put("memo", memo.trim().take(120))
        }
        return writableDatabase.insert("rear_cameras", null, cv)
    }

    fun listRearCameras(limit: Int = 3000): List<RearCameraRecord> {
        val out = ArrayList<RearCameraRecord>()
        readableDatabase.rawQuery(
            "SELECT id, lat, lng, road_name, direction, speed_limit, source, memo FROM rear_cameras ORDER BY id DESC LIMIT $limit",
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
                        memo = c.getString(7).orEmpty()
                    )
                )
            }
        }
        return out
    }

    fun replaceSharedCameras(items: List<RearCameraRecord>): Int {
        val wdb = writableDatabase
        var inserted = 0
        wdb.beginTransaction()
        try {
            wdb.delete("rear_cameras", "source = ?", arrayOf("shared"))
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
            "SELECT id, lat, lng, road_name, direction, speed_limit, source, memo FROM rear_cameras WHERE source = 'user' ORDER BY id DESC LIMIT 1",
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
                memo = c.getString(7).orEmpty()
            )
        }
    }

    fun deleteRearCamera(id: Long): Int =
        writableDatabase.delete("rear_cameras", "id = ?", arrayOf(id.toString()))

    fun countRearCameras(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM rear_cameras", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun listRecentLogs(category: String = "", limit: Int = 200): List<SyncLogEntry> {
        val list = mutableListOf<SyncLogEntry>()
        val args = ArrayList<String>()
        val where = when (category.trim()) {
            "", "all" -> "WHERE category NOT IN ('운행상태', '배달화면', '미션화면')"
            else -> {
                args.add(category.trim())
                "WHERE category = ?"
            }
        }
        args.add(limit.coerceIn(1, 1000).toString())
        readableDatabase.rawQuery(
            """
            SELECT id, category, status, message, created_at, platform,
                   cycle_seq, cycle_orders, cycle_distance_km, cycle_duration_sec,
                   start_clock, end_clock, next_anchored,
                   fee_won, expected_fee_won, cook_wait_sec, order_code, store_name, event_key
            FROM sync_logs
            $where
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SyncLogEntry(
                        id = c.getLong(0),
                        category = c.getString(1).orEmpty(),
                        status = c.getString(2).orEmpty(),
                        message = c.getString(3).orEmpty(),
                        createdAt = c.getString(4).orEmpty(),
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
        return list
    }

    fun buildActivityLogsCsv(category: String = ""): String {
        val logs = listRecentLogs(category = category, limit = 1000)
        fun cell(v: String): String {
            val safe = if (v.startsWith("=") || v.startsWith("+") || v.startsWith("-") || v.startsWith("@")) "'$v" else v
            return "\"${safe.replace("\"", "\"\"")}\""
        }
        fun fmtDur(sec: Long): String {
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
        return buildString {
            append('\uFEFF')
            append("날짜,발생시각,구분,플랫폼,주문번호,매장명,사이클번호,건수,거리(km),소요시간(초),소요시간,조리대기(초),가격(원),제시금액(원),차액(원),km당단가(원),시급환산(원),시작시각,종료시각,후속콜,상세내용\n")
            for (l in logs) {
                val datePart = if (l.createdAt.length >= 10) l.createdAt.substring(0, 10) else ""
                val diffStr = if (l.feeWon > 0 && l.expectedFeeWon > 0) (l.feeWon - l.expectedFeeWon).toString() else ""
                val wonPerKmStr = if (l.feeWon > 0 && l.cycleDistanceKm >= 0.1) Math.round(l.feeWon / l.cycleDistanceKm).toString() else ""
                val hourlyStr = if (l.feeWon > 0 && l.cycleDurationSec >= 60L) ((l.feeWon.toLong() * 3600L) / l.cycleDurationSec).toString() else ""
                append(cell(datePart)).append(',')
                append(cell(l.createdAt)).append(',')
                append(cell(l.category)).append(',')
                append(cell(l.platform)).append(',')
                append(cell(l.orderCode)).append(',')
                append(cell(l.storeName)).append(',')
                append(if (l.cycleSeq > 0) l.cycleSeq.toString() else "").append(',')
                append(if (l.cycleOrders > 0) l.cycleOrders.toString() else "").append(',')
                append(if (l.cycleDistanceKm > 0.0 || l.category == "사이클") String.format(java.util.Locale.US, "%.2f", l.cycleDistanceKm) else "").append(',')
                append(if (l.cycleDurationSec > 0L) l.cycleDurationSec.toString() else "").append(',')
                append(cell(fmtDur(l.cycleDurationSec))).append(',')
                append(if (l.cookWaitSec > 0L) l.cookWaitSec.toString() else "").append(',')
                append(if (l.feeWon > 0) l.feeWon.toString() else "").append(',')
                append(if (l.expectedFeeWon > 0) l.expectedFeeWon.toString() else "").append(',')
                append(diffStr).append(',')
                append(wonPerKmStr).append(',')
                append(hourlyStr).append(',')
                append(cell(l.startClock)).append(',')
                append(cell(l.endClock)).append(',')
                append(if (l.nextAnchored) "Y" else "").append(',')
                append(cell(l.message)).append('\n')
            }
        }
    }

    fun clearAll() {
        writableDatabase.delete("pending_webhooks", null, null)
        writableDatabase.delete("sync_logs", null, null)
    }
}
