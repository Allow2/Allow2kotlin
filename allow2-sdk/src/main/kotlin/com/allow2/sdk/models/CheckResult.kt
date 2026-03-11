package com.allow2.sdk.models

import kotlinx.serialization.Serializable

@Serializable
data class CheckResult(
    val activities: Map<String, ActivityStatus> = emptyMap()
)

@Serializable
data class ActivityStatus(
    val id: Int = 0,
    val activity: String? = null,
    val allowed: Boolean = true,
    val remaining: Int? = null
)
