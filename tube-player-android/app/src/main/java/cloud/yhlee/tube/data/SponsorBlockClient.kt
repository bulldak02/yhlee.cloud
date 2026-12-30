package cloud.yhlee.tube.data

import cloud.yhlee.tube.model.SponsorSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class SponsorBlockClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    suspend fun fetchSegments(
        videoId: String,
        categories: List<String>
    ): List<SponsorSegment> = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || categories.isEmpty()) return@withContext emptyList()
        runCatching {
            val hashPrefix = sha256Hex(videoId).take(4)
            val categoriesJson = JSONArray(categories).toString()
            val url = "https://sponsor.ajay.app/api/skipSegments/$hashPrefix"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("categories", categoriesJson)
                .build()

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "YhTube-Android/1.0")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return@use emptyList()

                val array = JSONArray(body)
                val matched = mutableListOf<SponsorSegment>()
                for (i in 0 until array.length()) {
                    val entry = array.optJSONObject(i) ?: continue
                    if (entry.optString("videoID") != videoId) continue
                    val segments = entry.optJSONArray("segments") ?: continue
                    for (j in 0 until segments.length()) {
                        val seg = segments.optJSONObject(j) ?: continue
                        val actionType = seg.optString("actionType", "skip")
                        if (actionType != "skip") continue
                        val segTimes = seg.optJSONArray("segment") ?: continue
                        if (segTimes.length() < 2) continue
                        val startMs = (segTimes.optDouble(0, 0.0) * 1000.0).toLong()
                        val endMs = (segTimes.optDouble(1, 0.0) * 1000.0).toLong()
                        if (endMs > startMs + 500L) {
                            matched += SponsorSegment(
                                uuid = seg.optString("UUID", "$videoId-$j"),
                                category = seg.optString("category", "sponsor"),
                                startMs = startMs,
                                endMs = endMs
                            )
                        }
                    }
                }
                matched.sortedBy { it.startMs }
            }
        }.getOrDefault(emptyList())
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
