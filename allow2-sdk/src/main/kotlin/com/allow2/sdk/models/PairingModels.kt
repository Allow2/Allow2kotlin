package com.allow2.sdk.models

import kotlinx.serialization.Serializable

data class PairingInfo(
    val pin: String,
    val sessionId: String?,
    val qrUrl: String,
    val connected: Boolean
)

@Serializable
data class Credentials(
    val uuid: String,
    val userId: Long = 0,
    val pairId: Long = 0,
    val pairToken: String = "",
    val children: List<Child> = emptyList()
) {
    val isPaired: Boolean
        get() = pairId != 0L && pairToken.isNotEmpty()
}

data class RequestParams(
    val duration: Int,
    val activity: Int,
    val message: String? = null
)

@Serializable
data class RequestResult(
    val requestId: String,
    val statusSecret: String
)

@Serializable
data class RequestStatus(
    val status: String,
    val activityId: Int? = null,
    val duration: Int? = null,
    val reason: String? = null
)

enum class WarningLevel {
    INFO,
    URGENT,
    FINAL,
    COUNTDOWN
}

data class WarningThreshold(
    val remainingSeconds: Int,
    val level: WarningLevel
)

data class Warning(
    val level: WarningLevel,
    val activityId: Int,
    val remaining: Int
)
