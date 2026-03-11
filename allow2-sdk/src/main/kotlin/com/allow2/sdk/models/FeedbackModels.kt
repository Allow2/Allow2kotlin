package com.allow2.sdk.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class FeedbackCategory {
    @SerialName("bypass") BYPASS,
    @SerialName("missing_feature") MISSING_FEATURE,
    @SerialName("not_working") NOT_WORKING,
    @SerialName("question") QUESTION,
    @SerialName("other") OTHER;

    val label: String
        get() = when (this) {
            BYPASS -> "Bypass / Circumvention report"
            MISSING_FEATURE -> "Missing Feature report"
            NOT_WORKING -> "Not Working report"
            QUESTION -> "Question"
            OTHER -> "General feedback"
        }
}

data class FeedbackParams(
    val category: FeedbackCategory,
    val message: String,
    val deviceContext: DeviceContext? = null
)

@Serializable
data class DeviceContext(
    val deviceName: String? = null,
    val platform: String? = null,
    val sdkVersion: String? = null,
    val productName: String? = null
)

@Serializable
data class FeedbackResult(
    val discussionId: String
)

@Serializable
data class FeedbackReplyResult(
    val messageId: String
)
