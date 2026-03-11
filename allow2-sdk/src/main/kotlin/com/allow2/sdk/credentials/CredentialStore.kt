package com.allow2.sdk.credentials

import com.allow2.sdk.models.Credentials

interface CredentialStore {
    suspend fun store(credentials: Credentials)
    suspend fun load(): Credentials?
    suspend fun clear()
    suspend fun loadLastUsed(): Map<String, String>
    suspend fun updateLastUsed(childId: Long)
}
