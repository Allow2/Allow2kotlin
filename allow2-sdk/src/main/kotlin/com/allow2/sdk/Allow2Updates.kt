package com.allow2.sdk

import com.allow2.sdk.models.Allow2Error
import com.allow2.sdk.models.Child
import com.allow2.sdk.models.Credentials
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal class Allow2Updates(
    private val api: Allow2Api,
    private val emit: (Allow2Event) -> Unit,
    private val pollIntervalMs: Long = 30_000,
    private val scope: CoroutineScope
) {

    private var lastTimestamp: Long? = null
    private var pollingJob: Job? = null
    private var credentials: Credentials? = null

    fun start(credentials: Credentials) {
        if (pollingJob != null) return
        this.credentials = credentials
        pollingJob = scope.launch {
            pollLoop()
        }
    }

    fun stop() {
        pollingJob?.cancel()
        pollingJob = null
    }

    private suspend fun pollLoop() {
        while (coroutineContext.isActive) {
            try {
                fetchUpdates()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleError(e)
            }
            delay(pollIntervalMs)
        }
    }

    private suspend fun fetchUpdates() {
        val creds = credentials ?: return
        val result = api.getUpdates(
            userId = creds.userId,
            pairId = creds.pairId,
            pairToken = creds.pairToken,
            timestampMillis = lastTimestamp
        )

        result["timestampMillis"]?.jsonPrimitive?.longOrNull?.let {
            lastTimestamp = it
        }

        processUpdates(result)
    }

    private fun processUpdates(result: JsonObject) {
        val extensions = result["extensions"]?.jsonArray
        if (extensions != null && extensions.isNotEmpty()) {
            for (ext in extensions) {
                val obj = ext.jsonObject
                emit(Allow2Event.Extension(
                    childId = obj["childId"]?.jsonPrimitive?.longOrNull ?: continue,
                    activity = obj["activity"]?.jsonPrimitive?.contentOrNull ?: "",
                    additionalMinutes = obj["additionalMinutes"]?.jsonPrimitive?.intOrNull ?: 0
                ))
            }
        }

        val dayTypeChanges = result["dayTypeChanges"]?.jsonArray
        if (dayTypeChanges != null && dayTypeChanges.isNotEmpty()) {
            for (dtc in dayTypeChanges) {
                val obj = dtc.jsonObject
                emit(Allow2Event.DayTypeChanged(
                    childId = obj["childId"]?.jsonPrimitive?.longOrNull ?: continue,
                    dayType = obj["dayType"]?.jsonPrimitive?.contentOrNull ?: ""
                ))
            }
        }

        val quotaUpdates = result["quotaUpdates"]?.jsonArray
        if (quotaUpdates != null && quotaUpdates.isNotEmpty()) {
            for (qu in quotaUpdates) {
                val obj = qu.jsonObject
                emit(Allow2Event.QuotaUpdated(
                    childId = obj["childId"]?.jsonPrimitive?.longOrNull ?: continue,
                    activity = obj["activity"]?.jsonPrimitive?.contentOrNull ?: "",
                    newQuota = obj["newQuota"]?.jsonPrimitive?.intOrNull ?: 0
                ))
            }
        }

        val bans = result["bans"]?.jsonArray
        if (bans != null && bans.isNotEmpty()) {
            for (ban in bans) {
                val obj = ban.jsonObject
                emit(Allow2Event.Ban(
                    childId = obj["childId"]?.jsonPrimitive?.longOrNull ?: continue,
                    activity = obj["activity"]?.jsonPrimitive?.contentOrNull ?: "",
                    banned = obj["banned"]?.jsonPrimitive?.booleanOrNull ?: true
                ))
            }
        }

        val children = result["children"]?.jsonArray
        if (children != null && children.isNotEmpty()) {
            val parsed = children.mapNotNull { elem ->
                try {
                    val obj = elem.jsonObject
                    Child(
                        id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null,
                        name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "",
                        pinHash = obj["pinHash"]?.jsonPrimitive?.contentOrNull,
                        pinSalt = obj["pinSalt"]?.jsonPrimitive?.contentOrNull,
                        avatarUrl = obj["avatarUrl"]?.jsonPrimitive?.contentOrNull,
                        color = obj["color"]?.jsonPrimitive?.contentOrNull,
                        hasAccount = obj["hasAccount"]?.jsonPrimitive?.booleanOrNull ?: false,
                        linkedUserId = obj["LinkedUserId"]?.jsonPrimitive?.longOrNull
                            ?: obj["linkedUserId"]?.jsonPrimitive?.longOrNull
                    )
                } catch (_: Exception) {
                    null
                }
            }
            emit(Allow2Event.ChildrenUpdated(parsed))
        }
    }

    private fun handleError(err: Throwable) {
        if (err is Allow2Error.Unpaired) {
            emit(Allow2Event.Unpaired(err))
            stop()
            return
        }
    }
}
