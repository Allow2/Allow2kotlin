package com.allow2.sdk

import com.allow2.sdk.models.*
import kotlinx.coroutines.*
import java.time.ZoneId

internal class Allow2Checker(
    private val api: Allow2Api,
    private val emit: (Allow2Event) -> Unit,
    private val credentials: Credentials,
    private var childId: Long,
    private val activities: List<Activity>,
    private val checkIntervalMs: Long = 60_000,
    private val hardLockTimeoutMs: Long = 300_000,
    private val gracePeriodMs: Long = 300_000,
    warningThresholds: List<WarningThreshold>? = null,
    private val scope: CoroutineScope
) {

    companion object {
        const val SCREEN_TIME_ACTIVITY = 8
    }

    private data class ActivityState(val allowed: Boolean, val remaining: Int)

    private val activityStates: MutableMap<Int, ActivityState> = mutableMapOf()
    private var softLocked = false
    private var softLockJob: Job? = null
    private var offlineSince: Long? = null
    private var offlineGraceEmitted = false
    private val warnings = Allow2Warnings(emit, warningThresholds)
    private var job: Job? = null
    private val tz: String = try {
        ZoneId.systemDefault().id
    } catch (_: Exception) {
        "UTC"
    }

    fun start() {
        if (job != null) return
        job = scope.launch {
            runCheckLoop()
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        softLockJob?.cancel()
        softLockJob = null
    }

    fun onTimeExtended(activityId: Int) {
        warnings.resetActivity(activityId)
        if (softLocked) {
            softLocked = false
            softLockJob?.cancel()
            softLockJob = null
            emit(Allow2Event.Unlock("time-extended", activityId))
        }
    }

    fun getRemaining(): Map<Int, ActivityState>? {
        if (activityStates.isEmpty()) return null
        return activityStates.toMap()
    }

    fun reset(newChildId: Long) {
        childId = newChildId
        activityStates.clear()
        softLocked = false
        offlineSince = null
        offlineGraceEmitted = false
        warnings.resetAll()
        softLockJob?.cancel()
        softLockJob = null
    }

    private suspend fun runCheckLoop() {
        while (coroutineContext.isActive) {
            try {
                doCheck()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleError(e)
            }
            delay(checkIntervalMs)
        }
    }

    private suspend fun doCheck() {
        val activityMap = mutableMapOf<Int, Int>()
        for (act in activities) {
            activityMap[act.id] = 1
        }

        val result = api.check(
            userId = credentials.userId,
            pairId = credentials.pairId,
            pairToken = credentials.pairToken,
            childId = childId,
            activities = activityMap,
            tz = tz,
            log = true
        )

        if (offlineSince != null) {
            offlineSince = null
            offlineGraceEmitted = false
        }

        processResult(result)
    }

    private fun processResult(result: CheckResult) {
        val resultActivities = result.activities
        var allBlocked = true
        val warningData = mutableMapOf<Int, Int>()

        for ((idStr, current) in resultActivities) {
            val id = idStr.toIntOrNull() ?: continue
            val allowed = current.allowed
            val remaining = current.remaining ?: Int.MAX_VALUE
            val prev = activityStates[id]
            val wasAllowed = prev?.allowed ?: true

            if (wasAllowed && !allowed) {
                emit(Allow2Event.ActivityBlocked(id, current.activity, 0))
                if (id == SCREEN_TIME_ACTIVITY) {
                    triggerSoftLock("screen-time-exhausted")
                }
            }

            if (!wasAllowed && allowed && prev != null) {
                warnings.resetActivity(id)
            }

            activityStates[id] = ActivityState(allowed, remaining)

            if (allowed) {
                allBlocked = false
                warningData[id] = remaining
            }
        }

        if (resultActivities.isNotEmpty() && allBlocked && !softLocked) {
            triggerSoftLock("all-activities-blocked")
        }

        if (softLocked && !allBlocked) {
            softLocked = false
            softLockJob?.cancel()
            softLockJob = null
            emit(Allow2Event.Unlock("activity-unblocked"))
        }

        if (warningData.isNotEmpty()) {
            warnings.update(warningData)
        }
    }

    private fun triggerSoftLock(reason: String) {
        if (softLocked) return
        softLocked = true
        emit(Allow2Event.SoftLock(reason))

        softLockJob = scope.launch {
            delay(hardLockTimeoutMs)
            if (softLocked) {
                emit(Allow2Event.HardLock("soft-lock-timeout"))
            }
        }
    }

    private fun handleError(err: Throwable) {
        if (err is Allow2Error.Unpaired) {
            emit(Allow2Event.Unpaired(err))
            stop()
            return
        }

        val now = System.currentTimeMillis()
        if (offlineSince == null) {
            offlineSince = now
        }

        val offlineDuration = now - (offlineSince ?: now)

        if (offlineDuration < gracePeriodMs) {
            if (!offlineGraceEmitted) {
                offlineGraceEmitted = true
                emit(Allow2Event.OfflineGrace(offlineSince!!, gracePeriodMs - offlineDuration))
            }
        } else {
            emit(Allow2Event.OfflineDeny(offlineSince!!, offlineDuration))
        }
    }
}
