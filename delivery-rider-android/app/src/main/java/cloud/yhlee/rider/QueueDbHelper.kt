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
    val memo: String
)

class QueueDbHelper(context: Context) : SQLiteOpenHelper(context, "rider_queue.db", null, 2) {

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
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        createRearCamerasTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createRearCamerasTable(db)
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

    fun addLog(category: String, status: String, message: String, createdAt: String) {
        val cv = ContentValues().apply {
            put("category", category)
            put("status", status)
            put("message", message)
            put("created_at", createdAt)
        }
        writableDatabase.insert("sync_logs", null, cv)
        writableDatabase.execSQL(
            "DELETE FROM sync_logs WHERE id NOT IN (SELECT id FROM sync_logs ORDER BY id DESC LIMIT 40)"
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

    fun listRecentLogs(): List<SyncLogEntry> {
        val list = mutableListOf<SyncLogEntry>()
        readableDatabase.rawQuery(
            "SELECT id, category, status, message, created_at FROM sync_logs ORDER BY id DESC LIMIT 30",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SyncLogEntry(
                        id = c.getLong(0),
                        category = c.getString(1),
                        status = c.getString(2),
                        message = c.getString(3),
                        createdAt = c.getString(4)
                    )
                )
            }
        }
        return list
    }

    fun clearAll() {
        writableDatabase.delete("pending_webhooks", null, null)
        writableDatabase.delete("sync_logs", null, null)
    }
}
