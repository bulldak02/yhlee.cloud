package cloud.yhlee.rider

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class MailAlertItem(
    val id: String,
    val from: String,
    val subject: String,
    val date: String
)

sealed class MailLoginResult {
    data class Success(
        val username: String,
        val email: String,
        val pushToken: String,
        val cursor: String
    ) : MailLoginResult()

    data class Error(val message: String) : MailLoginResult()
}

data class MailPollResult(
    val ok: Boolean,
    val unauthorized: Boolean,
    val cursor: String,
    val messages: List<MailAlertItem>
)

object MailPushClient {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val shortClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(80, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun loginForPushToken(serverUrl: String, username: String, password: String): MailLoginResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) {
            return MailLoginResult.Error("보안을 위해 https:// 메일 서버 주소만 허용됩니다.")
        }
        val body = JSONObject().apply {
            put("username", username.trim())
            put("password", password)
        }.toString().toRequestBody(jsonMedia)

        val req = Request.Builder()
            .url("$base/api/push/token/login")
            .post(body)
            .build()

        return try {
            shortClient.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                val json = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
                if (!resp.isSuccessful) {
                    val err = json.optString("error", "메일 인증 실패 (HTTP ${resp.code})")
                    return MailLoginResult.Error(err)
                }
                val token = json.optString("push_token", "")
                val uname = json.optString("username", username.trim())
                val email = json.optString("email", "$uname@yhlee.cloud")
                val cursor = json.optString("cursor", "")
                if (token.isBlank()) {
                    MailLoginResult.Error("알림 토큰 발급 응답이 올바르지 않습니다.")
                } else {
                    MailLoginResult.Success(uname, email, token, cursor)
                }
            }
        } catch (_: Exception) {
            MailLoginResult.Error("메일 서버에 연결할 수 없습니다.")
        }
    }

    fun revokePushToken(serverUrl: String, token: String) {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || token.isBlank()) return
        val req = Request.Builder()
            .url("$base/api/push/token/revoke")
            .header("Authorization", "Bearer $token")
            .post("{}".toRequestBody(jsonMedia))
            .build()
        try {
            shortClient.newCall(req).execute().close()
        } catch (_: Exception) {
        }
    }

    fun pollNewMail(serverUrl: String, token: String, cursor: String): MailPollResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || token.isBlank()) {
            return MailPollResult(false, false, cursor, emptyList())
        }
        val enc = URLEncoder.encode(cursor, "UTF-8")
        val req = Request.Builder()
            .url("$base/api/push/poll?cursor=$enc")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return try {
            shortClient.newCall(req).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    return MailPollResult(false, true, cursor, emptyList())
                }
                if (!resp.isSuccessful) {
                    return MailPollResult(false, false, cursor, emptyList())
                }
                val json = JSONObject(resp.body?.string() ?: "{}")
                val newCursor = json.optString("cursor", cursor)
                val msgs = parseMessages(json.optJSONArray("messages"))
                MailPollResult(true, false, newCursor, msgs)
            }
        } catch (_: Exception) {
            MailPollResult(false, false, cursor, emptyList())
        }
    }

    /**
     * Opens one SSE cycle (~55s) against `/api/push/stream`.
     * Returns: 0 = normal reconnect cycle, 401 = token unauthorized, -1 = transient network error.
     */
    fun streamOnce(
        serverUrl: String,
        token: String,
        cursor: String,
        shouldContinue: () -> Boolean,
        onCursor: (String) -> Unit,
        onMessages: (List<MailAlertItem>) -> Unit,
        onCallCreated: (Call?) -> Unit = {}
    ): Int {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || token.isBlank()) return -1
        val enc = URLEncoder.encode(cursor, "UTF-8")
        val req = Request.Builder()
            .url("$base/api/push/stream?cursor=$enc")
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .get()
            .build()

        val call = streamClient.newCall(req)
        onCallCreated(call)
        return try {
            call.execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    return 401
                }
                if (!resp.isSuccessful) {
                    return -1
                }
                val body = resp.body ?: return -1
                val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
                var currentEvent = ""
                val dataBuf = StringBuilder()

                while (shouldContinue()) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) {
                        if (dataBuf.isNotEmpty()) {
                            handleSseEvent(currentEvent, dataBuf.toString(), onCursor, onMessages)
                            dataBuf.setLength(0)
                        }
                        currentEvent = ""
                    } else if (line.startsWith(":")) {
                        // keepalive comment
                    } else if (line.startsWith("event:")) {
                        currentEvent = line.substring(6).trim()
                    } else if (line.startsWith("data:")) {
                        if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                        dataBuf.append(line.substring(5).trim())
                    }
                }
                0
            }
        } catch (_: Exception) {
            -1
        } finally {
            onCallCreated(null)
        }
    }

    private fun handleSseEvent(
        event: String,
        data: String,
        onCursor: (String) -> Unit,
        onMessages: (List<MailAlertItem>) -> Unit
    ) {
        try {
            val json = JSONObject(data)
            val cur = json.optString("cursor", "")
            if (cur.isNotBlank()) onCursor(cur)
            if (event == "mail") {
                val msgs = parseMessages(json.optJSONArray("messages"))
                if (msgs.isNotEmpty()) onMessages(msgs)
            }
        } catch (_: Exception) {
        }
    }

    private fun parseMessages(arr: JSONArray?): List<MailAlertItem> {
        if (arr == null) return emptyList()
        val list = ArrayList<MailAlertItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                MailAlertItem(
                    id = obj.optString("id", ""),
                    from = obj.optString("from", "발신자 미상"),
                    subject = obj.optString("subject", "(제목 없음)"),
                    date = obj.optString("date", "")
                )
            )
        }
        return list
    }
}
