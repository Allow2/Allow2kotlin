package com.allow2.sdk.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Child(
    val id: Long,
    val name: String,
    val pinHash: String? = null,
    val pinSalt: String? = null,
    val avatarUrl: String? = null,
    val color: String? = null,
    val hasAccount: Boolean = false,
    @SerialName("LinkedUserId")
    val linkedUserId: Long? = null,
    val osUsername: String? = null,
    val lastUsedAt: String? = null
) {
    fun toSafe(): Child = copy(pinHash = null, pinSalt = null)
}
