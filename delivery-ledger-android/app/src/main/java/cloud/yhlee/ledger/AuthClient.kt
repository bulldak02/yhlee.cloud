package cloud.yhlee.ledger

import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class AuthResult {
    data class Success(val username: String, val sessionCookie: String) : AuthResult()
    data class Error(val message: String) : AuthResult()
}

sealed class RegisterResult {
    data class Success(val message: String) : RegisterResult()
    data class Error(val message: String) : RegisterResult()
}

sealed class VerifyResult {
    data class Valid(val username: String) : VerifyResult()
    data class Revoked(val message: String) : VerifyResult()
    data class Offline(val message: String) : VerifyResult()
}

/**
 * 접속 인증 전용 경량 클라이언트.
 * - delivery.yhlee.cloud 서버의 승인 계정 로그인/가입신청/세션 유효성 확인만 수행한다.
 * - 수익·주유·로그 등 개인 장부 데이터는 서버로 일절 전송하지 않는다.
 */
object AuthClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    fun login(serverUrl: String, username: String, password: String): AuthResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) {
            return AuthResult.Error("보안상 https:// 주소만 사용할 수 있습니다.")
        }
        return try {
            val body = JSONObject().apply {
                put("username", username.trim())
                put("password", password)
            }.toString().toRequestBody(JSON_MEDIA)

            val req = Request.Builder()
                .url("$base/api/auth/login")
                .header("X-Requested-With", "fetch")
                .post(body)
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                    return AuthResult.Error(
                        if (!errMsg.isNullOrBlank()) errMsg else "로그인 실패 (HTTP ${resp.code})"
                    )
                }

                var sessionCookie = ""
                for (c in resp.headers("Set-Cookie")) {
                    val pair = c.substringBefore(';').trim()
                    if (pair.startsWith("de_session=") || pair.startsWith("session_token=") || pair.contains("=")) {
                        sessionCookie = pair
                        break
                    }
                }
                if (sessionCookie.isBlank()) {
                    return AuthResult.Error("인증 세션을 받지 못했습니다.")
                }

                var resolvedUser = username.trim()
                runCatching {
                    val u = JSONObject(raw).optJSONObject("user")?.optString("username")
                    if (!u.isNullOrBlank()) resolvedUser = u
                }
                AuthResult.Success(resolvedUser, sessionCookie)
            }
        } catch (e: Exception) {
            AuthResult.Error("인증 서버 연결 실패: ${e.message ?: "네트워크 오류"}")
        }
    }

    fun register(serverUrl: String, username: String, email: String, password: String): RegisterResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) {
            return RegisterResult.Error("보안상 https:// 주소만 사용할 수 있습니다.")
        }
        return try {
            val body = JSONObject().apply {
                put("username", username.trim())
                put("email", email.trim())
                put("password", password)
            }.toString().toRequestBody(JSON_MEDIA)

            val req = Request.Builder()
                .url("$base/api/auth/register")
                .header("X-Requested-With", "fetch")
                .post(body)
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    val err = obj?.optString("error").orEmpty()
                    return RegisterResult.Error(err.ifBlank { "가입 신청 실패 (HTTP ${resp.code})" })
                }
                val msg = obj?.optString("message").orEmpty()
                RegisterResult.Success(
                    msg.ifBlank { "가입 신청이 접수되었습니다. 관리자 승인 후 로그인할 수 있습니다." }
                )
            }
        } catch (e: Exception) {
            RegisterResult.Error("서버 연결 실패: ${e.message ?: "네트워크 오류"}")
        }
    }

    fun verifySession(serverUrl: String, sessionCookie: String): VerifyResult {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || sessionCookie.isBlank()) {
            return VerifyResult.Revoked("유효한 인증 세션이 없습니다.")
        }
        return try {
            val req = Request.Builder()
                .url("$base/api/auth/me")
                .header("Cookie", sessionCookie)
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                when {
                    resp.isSuccessful -> {
                        val u = runCatching {
                            JSONObject(raw).optJSONObject("user")?.optString("username")
                        }.getOrNull().orEmpty()
                        VerifyResult.Valid(u)
                    }
                    resp.code == 401 || resp.code == 403 -> {
                        VerifyResult.Revoked("세션이 만료되었거나 접속 권한이 해제되었습니다. 다시 로그인해 주세요.")
                    }
                    else -> {
                        VerifyResult.Offline("서버 일시 응답 지연 (HTTP ${resp.code})")
                    }
                }
            }
        } catch (e: Exception) {
            VerifyResult.Offline(e.message ?: "오프라인 상태")
        }
    }

    fun fetchUpdateToken(serverUrl: String, sessionCookie: String): String? {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || sessionCookie.isBlank()) return null
        return runCatching {
            val req = Request.Builder()
                .url("$base/api/webhook/token")
                .header("Cookie", sessionCookie)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                JSONObject(resp.body?.string().orEmpty()).optString("token", "").trim().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    fun logout(serverUrl: String, sessionCookie: String) {
        if (serverUrl.isBlank() || sessionCookie.isBlank()) return
        runCatching {
            val req = Request.Builder()
                .url("${serverUrl.trimEnd('/')}/api/auth/logout")
                .header("Cookie", sessionCookie)
                .header("X-Requested-With", "fetch")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().close()
        }
    }
}
