package cloud.yhlee.ledger

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

data class CameraSyncResult(
    val ok: Boolean,
    val added: Int,
    val total: Int,
    val message: String
)

/**
 * 후면단속카메라 지인 공유 서버(delivery.yhlee.cloud/api/cameras) 동기화 및 공공데이터 CSV 파서.
 */
object CameraSyncClient {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    fun pullFromServer(serverUrl: String, sessionCookie: String, db: LocalLedgerDb): CameraSyncResult {
        if (sessionCookie.isBlank()) {
            return CameraSyncResult(false, 0, db.countRearCameras(), "로그인 세션이 필요합니다.")
        }
        return runCatching {
            val url = serverUrl.trimEnd('/') + "/api/cameras"
            val req = Request.Builder()
                .url(url)
                .header("Cookie", sessionCookie)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return CameraSyncResult(false, 0, db.countRearCameras(), "서버 응답 오류 (HTTP ${resp.code})")
                }
                val body = resp.body?.string().orEmpty()
                val root = JSONObject(body)
                val arr = root.optJSONArray("cameras") ?: return CameraSyncResult(true, 0, db.countRearCameras(), "서버에 등록된 카메라가 없습니다.")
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
                            memo = o.optString("memo", ""),
                            createdAt = ""
                        )
                    )
                }
                val synced = db.replaceSharedCameras(list)
                val total = db.countRearCameras()
                CameraSyncResult(true, synced, total, "공유 DB 동기화 완료 (공유 ${synced}개 · 전체 ${total}개)")
            }
        }.getOrElse {
            CameraSyncResult(false, 0, db.countRearCameras(), "오프라인 또는 연결 오류: ${it.message}")
        }
    }

    fun pushToServer(
        serverUrl: String,
        sessionCookie: String,
        lat: Double,
        lng: Double,
        roadName: String,
        direction: String,
        speedLimit: Int,
        memo: String
    ): Boolean {
        if (sessionCookie.isBlank()) return false
        return runCatching {
            val base = serverUrl.trimEnd('/')
            val payload = JSONObject().apply {
                put("lat", lat)
                put("lng", lng)
                put("road_name", roadName)
                put("direction", direction)
                put("speed_limit", speedLimit)
                put("memo", memo)
            }.toString()
            val req = Request.Builder()
                .url("$base/api/cameras")
                .header("Cookie", sessionCookie)
                .header("Origin", base)
                .header("X-Requested-With", "fetch")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    fun deleteNearOnServer(
        serverUrl: String,
        sessionCookie: String,
        lat: Double,
        lng: Double
    ): Boolean {
        if (sessionCookie.isBlank()) return false
        return runCatching {
            val base = serverUrl.trimEnd('/')
            val payload = JSONObject().apply {
                put("lat", lat)
                put("lng", lng)
            }.toString()
            val req = Request.Builder()
                .url("$base/api/cameras/delete-near")
                .header("Cookie", sessionCookie)
                .header("Origin", base)
                .header("X-Requested-With", "fetch")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /**
     * 공공데이터포털(전국무인교통단속카메라표준데이터) CSV 스트림에서 후면단속/단속카메라 좌표를 추출해 로컬 DB에 저장한다.
     * - UTF-8과 EUC-KR(CP949) 인코딩을 자동 감지한다.
     */
    fun importPublicCsv(rawBytes: ByteArray, db: LocalLedgerDb): Pair<Int, Int> {
        val utf8Text = String(rawBytes, Charsets.UTF_8)
        val text = if (utf8Text.contains("위도") || utf8Text.lowercase().contains("lat")) {
            utf8Text
        } else {
            runCatching { String(rawBytes, Charset.forName("EUC-KR")) }.getOrDefault(utf8Text)
        }

        val lines = text.split(Regex("\\r?\\n")).filter { it.isNotBlank() }
        if (lines.size < 2) return 0 to 0

        val header = splitCsvLine(lines[0])
        val latIdx = header.indexOfFirst { it.contains("위도") || it.equals("lat", true) }
        val lngIdx = header.indexOfFirst { it.contains("경도") || it.equals("lng", true) || it.equals("lon", true) }
        val roadIdx = header.indexOfFirst { it.contains("설치장소") || it.contains("도로명") || it.contains("위치") || it.equals("road_name", true) }
        val dirIdx = header.indexOfFirst { it.contains("방향") || it.equals("direction", true) }
        val spdIdx = header.indexOfFirst { it.contains("제한속도") || it.equals("speed_limit", true) }
        val memoIdx = header.indexOfFirst { it.contains("단속구분") || it.contains("유형") || it.contains("메모") || it.contains("비고") }
        if (latIdx < 0 || lngIdx < 0) return 0 to 0

        val largeNationalFile = lines.size > 500
        var added = 0
        var skipped = 0
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (largeNationalFile && !line.contains("후면") && !line.contains("이륜")) {
                continue
            }
            val cols = splitCsvLine(line)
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
            val id = db.insertRearCamera(lat, lng, road, dir, spd, "public_csv", memo)
            if (id > 0L) added++ else skipped++
            if (added >= 2000) break
        }
        return added to skipped
    }

    private fun splitCsvLine(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    out.add(sb.toString().trim())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString().trim())
        return out
    }
}
