package com.allow2.sdk

import com.allow2.sdk.models.CheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class Allow2Offline(
    val gracePeriodSeconds: Int = 300,
    private val cachePath: String = defaultCachePath()
) {

    companion object {
        fun defaultCachePath(): String {
            val home = System.getProperty("user.home")
            return "$home/.allow2/cache.json"
        }
    }

    @Serializable
    internal data class CachedCheck(
        val result: CheckResult,
        val timestamp: Long
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var cached: CachedCheck? = null
    private var loaded = false

    suspend fun cacheResult(checkResult: CheckResult) {
        val entry = CachedCheck(checkResult, System.currentTimeMillis())
        cached = entry
        writeDisk(entry)
    }

    suspend fun getCachedResult(): CheckResult? {
        if (!loaded) loadDisk()
        return cached?.result
    }

    suspend fun getGraceElapsed(): Long {
        if (!loaded) loadDisk()
        val c = cached ?: return Long.MAX_VALUE
        return (System.currentTimeMillis() - c.timestamp) / 1000
    }

    suspend fun isInGracePeriod(): Boolean {
        val elapsed = getGraceElapsed()
        return elapsed < gracePeriodSeconds
    }

    suspend fun shouldDeny(): Boolean {
        val elapsed = getGraceElapsed()
        return elapsed >= gracePeriodSeconds
    }

    private suspend fun writeDisk(data: CachedCheck) = withContext(Dispatchers.IO) {
        try {
            val file = File(cachePath)
            val dir = file.parentFile
            if (!dir.exists()) {
                dir.mkdirs()
            }
            file.writeText(json.encodeToString(data))
        } catch (_: Exception) {
            // Disk write failure is non-fatal
        }
    }

    private suspend fun loadDisk() = withContext(Dispatchers.IO) {
        loaded = true
        try {
            val file = File(cachePath)
            if (!file.exists()) return@withContext
            val raw = file.readText()
            val parsed = json.decodeFromString<CachedCheck>(raw)
            cached = parsed
        } catch (_: Exception) {
            // No cache or corrupt
        }
    }
}
