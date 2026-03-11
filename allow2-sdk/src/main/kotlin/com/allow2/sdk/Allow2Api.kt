package com.allow2.sdk

import com.allow2.sdk.models.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

class Allow2Api(
    val baseUrl: String = System.getenv("ALLOW2_API_URL") ?: DEFAULT_API_URL,
    val vid: Int = System.getenv("ALLOW2_VID")?.toIntOrNull() ?: DEFAULT_VID,
    val token: String = System.getenv("ALLOW2_TOKEN") ?: DEFAULT_TOKEN,
    val timeoutMs: Long = 15_000,
    client: OkHttpClient? = null
) {

    companion object {
        const val DEFAULT_API_URL = "https://api.allow2.com"
        const val DEFAULT_VID = 0
        const val DEFAULT_TOKEN = ""
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val httpClient: OkHttpClient = client ?: OkHttpClient.Builder()
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    internal suspend fun fetch(
        path: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap()
    ): String = withContext(Dispatchers.IO) {
        val url = baseUrl + path
        val requestBuilder = Request.Builder().url(url)
        requestBuilder.header("Content-Type", "application/json")

        for ((key, value) in headers) {
            requestBuilder.header(key, value)
        }

        val requestBody = body?.toRequestBody(JSON_MEDIA)
        when (method.uppercase()) {
            "GET" -> requestBuilder.get()
            "POST" -> requestBuilder.post(requestBody ?: "".toRequestBody(JSON_MEDIA))
            "PUT" -> requestBuilder.put(requestBody ?: "".toRequestBody(JSON_MEDIA))
            "DELETE" -> requestBuilder.delete(requestBody)
            else -> requestBuilder.method(method, requestBody)
        }

        val request = requestBuilder.build()

        try {
            val response = httpClient.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (response.code == 401) {
                throw Allow2Error.Unpaired()
            }

            if (!response.isSuccessful) {
                val errorMessage = try {
                    val obj = json.parseToJsonElement(responseBody).jsonObject
                    obj["message"]?.jsonPrimitive?.contentOrNull ?: "API error ${response.code}"
                } catch (_: Exception) {
                    "API error ${response.code}"
                }
                val errorCode = try {
                    val obj = json.parseToJsonElement(responseBody).jsonObject
                    obj["code"]?.jsonPrimitive?.contentOrNull
                } catch (_: Exception) {
                    null
                }
                throw Allow2Error.ApiError(response.code, errorCode, errorMessage)
            }

            responseBody
        } catch (e: Allow2Error) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw Allow2Error.NetworkError("Request timed out", e)
        } catch (e: IOException) {
            throw Allow2Error.NetworkError(e.message ?: "Network error", e)
        }
    }

    private suspend fun fetchJson(
        path: String,
        method: String = "GET",
        body: JsonObject? = null,
        headers: Map<String, String> = emptyMap()
    ): JsonObject {
        val bodyStr = body?.let { Json.encodeToString(JsonObject.serializer(), it) }
        val responseStr = fetch(path, method, bodyStr, headers)
        return try {
            json.parseToJsonElement(responseStr).jsonObject
        } catch (e: Exception) {
            throw Allow2Error.ParseError("Unexpected response format", e)
        }
    }

    suspend fun initPINPairing(uuid: String, deviceName: String, platform: String = "jvm"): JsonObject {
        return fetchJson("/api/pair/pin/init", "POST", buildJsonObject {
            put("uuid", uuid)
            put("name", deviceName)
            put("deviceToken", token)
            put("vid", vid)
            put("platform", platform)
        })
    }

    suspend fun initQRPairing(uuid: String, deviceName: String, platform: String = "jvm"): JsonObject {
        return fetchJson("/api/pair/qr/init", "POST", buildJsonObject {
            put("uuid", uuid)
            put("name", deviceName)
            put("deviceToken", token)
            put("vid", vid)
            put("platform", platform)
        })
    }

    suspend fun checkPairingStatus(pairingSessionId: String): JsonObject {
        return fetchJson("/api/pair/status/$pairingSessionId")
    }

    suspend fun check(
        userId: Long,
        pairId: Long,
        pairToken: String,
        childId: Long,
        activities: Map<Int, Int>,
        tz: String,
        log: Boolean = true
    ): CheckResult {
        val activitiesJson = buildJsonObject {
            for ((key, value) in activities) {
                put(key.toString(), value)
            }
        }
        val body = buildJsonObject {
            put("userId", userId)
            put("pairId", pairId)
            put("pairToken", pairToken)
            put("deviceToken", token)
            put("tz", tz)
            put("childId", childId)
            put("activities", activitiesJson)
            put("log", log)
        }
        val responseStr = fetch("/serviceapi/check", "POST", Json.encodeToString(JsonObject.serializer(), body))
        return try {
            json.decodeFromString<CheckResult>(responseStr)
        } catch (e: Exception) {
            throw Allow2Error.ParseError("Failed to parse check result", e)
        }
    }

    suspend fun getUpdates(
        userId: Long,
        pairId: Long,
        pairToken: String,
        timestampMillis: Long? = null
    ): JsonObject {
        val params = buildString {
            append("?userId=$userId")
            append("&pairId=$pairId")
            append("&pairToken=$pairToken")
            append("&deviceToken=$token")
            if (timestampMillis != null) {
                append("&timestampMillis=$timestampMillis")
            }
        }
        return fetchJson("/api/getUpdates$params")
    }

    suspend fun createRequest(
        userId: Long,
        pairId: Long,
        pairToken: String,
        childId: Long,
        duration: Int,
        activity: Int,
        message: String? = null
    ): RequestResult {
        val body = buildJsonObject {
            put("userId", userId)
            put("pairId", pairId)
            put("pairToken", pairToken)
            put("childId", childId)
            put("duration", duration)
            put("activity", activity)
            if (message != null) put("message", message)
        }
        val responseStr = fetch("/api/request/createRequest", "POST", Json.encodeToString(JsonObject.serializer(), body))
        return try {
            json.decodeFromString<RequestResult>(responseStr)
        } catch (e: Exception) {
            throw Allow2Error.ParseError("Failed to parse request result", e)
        }
    }

    suspend fun getRequestStatus(requestId: String, statusSecret: String): RequestStatus {
        val responseStr = fetch(
            "/api/request/$requestId/status",
            headers = mapOf("X-Status-Secret" to statusSecret)
        )
        return try {
            json.decodeFromString<RequestStatus>(responseStr)
        } catch (e: Exception) {
            throw Allow2Error.ParseError("Failed to parse request status", e)
        }
    }

    suspend fun submitFeedback(
        userId: Long,
        pairId: Long,
        pairToken: String,
        childId: Long?,
        vid: Int?,
        category: String,
        message: String,
        deviceContext: DeviceContext?
    ): FeedbackResult {
        val body = buildJsonObject {
            put("userId", userId)
            put("pairId", pairId)
            put("pairToken", pairToken)
            if (childId != null) put("childId", childId)
            put("vid", vid ?: this@Allow2Api.vid)
            put("category", category)
            put("message", message)
            if (deviceContext != null) {
                put("deviceContext", json.encodeToJsonElement(DeviceContext.serializer(), deviceContext))
            }
        }
        val responseStr = fetch("/api/feedback/submit", "POST", Json.encodeToString(JsonObject.serializer(), body))
        return try {
            json.decodeFromString<FeedbackResult>(responseStr)
        } catch (e: Exception) {
            throw Allow2Error.ParseError("Failed to parse feedback result", e)
        }
    }

    suspend fun loadFeedback(userId: Long, pairId: Long, pairToken: String): JsonObject {
        return fetchJson("/api/feedback/load", "POST", buildJsonObject {
            put("userId", userId)
            put("pairId", pairId)
            put("pairToken", pairToken)
        })
    }

    suspend fun feedbackReply(
        userId: Long,
        pairId: Long,
        pairToken: String,
        discussionId: String,
        message: String
    ): FeedbackReplyResult {
        val body = buildJsonObject {
            put("userId", userId)
            put("pairId", pairId)
            put("pairToken", pairToken)
            put("discussionId", discussionId)
            put("message", message)
        }
        val responseStr = fetch("/api/feedback/reply", "POST", Json.encodeToString(JsonObject.serializer(), body))
        return try {
            json.decodeFromString<FeedbackReplyResult>(responseStr)
        } catch (e: Exception) {
            throw Allow2Error.ParseError("Failed to parse feedback reply result", e)
        }
    }

    suspend fun logUsage(
        userId: Long,
        pairId: Long,
        pairToken: String,
        childId: Long,
        activities: Map<Int, Int>
    ): JsonObject {
        val activitiesJson = buildJsonObject {
            for ((key, value) in activities) {
                put(key.toString(), value)
            }
        }
        return fetchJson("/api/logUsage", "POST", buildJsonObject {
            put("userId", userId)
            put("pairId", pairId)
            put("pairToken", pairToken)
            put("deviceToken", token)
            put("childId", childId)
            put("activities", activitiesJson)
        })
    }
}
