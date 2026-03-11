package com.allow2.sdk

import com.allow2.sdk.models.*
import kotlinx.serialization.json.JsonObject

class Allow2Feedback(
    private val api: Allow2Api
) {

    companion object {
        fun categoryToLabel(category: FeedbackCategory): String = category.label
    }

    fun canSubmit(
        state: Allow2State,
        credentials: Credentials?,
        childId: Long?
    ): Boolean {
        if (state == Allow2State.PARENT) return true
        if (credentials == null || credentials.userId == 0L) return false

        if (childId != null) {
            val child = credentials.children.firstOrNull { it.id == childId }
            if (child != null) {
                return child.linkedUserId != null
            }
            return false
        }

        return credentials.userId != 0L
    }

    suspend fun submit(
        credentials: Credentials,
        childId: Long?,
        category: FeedbackCategory,
        message: String,
        deviceContext: DeviceContext?
    ): FeedbackResult {
        return api.submitFeedback(
            userId = credentials.userId,
            pairId = credentials.pairId,
            pairToken = credentials.pairToken,
            childId = childId,
            vid = api.vid,
            category = category.name.lowercase(),
            message = message,
            deviceContext = deviceContext
        )
    }

    suspend fun load(credentials: Credentials): JsonObject {
        return api.loadFeedback(
            userId = credentials.userId,
            pairId = credentials.pairId,
            pairToken = credentials.pairToken
        )
    }

    suspend fun reply(
        credentials: Credentials,
        discussionId: String,
        message: String
    ): FeedbackReplyResult {
        return api.feedbackReply(
            userId = credentials.userId,
            pairId = credentials.pairId,
            pairToken = credentials.pairToken,
            discussionId = discussionId,
            message = message
        )
    }
}
