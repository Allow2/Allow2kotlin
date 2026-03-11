package com.allow2.sdk

import com.allow2.sdk.models.Warning
import com.allow2.sdk.models.WarningLevel
import com.allow2.sdk.models.WarningThreshold

internal class Allow2Warnings(
    private val emit: (Allow2Event) -> Unit,
    thresholds: List<WarningThreshold>? = null
) {

    companion object {
        val DEFAULT_THRESHOLDS = listOf(
            WarningThreshold(900, WarningLevel.INFO),
            WarningThreshold(300, WarningLevel.URGENT),
            WarningThreshold(60, WarningLevel.FINAL),
            WarningThreshold(30, WarningLevel.COUNTDOWN)
        )
    }

    private val thresholds: List<WarningThreshold> =
        (thresholds ?: DEFAULT_THRESHOLDS).sortedByDescending { it.remainingSeconds }

    private val fired: MutableMap<Int, MutableSet<WarningLevel>> = mutableMapOf()

    fun update(activities: Map<Int, Int>) {
        for ((activityId, remaining) in activities) {
            if (remaining < 0) continue

            val firedSet = fired.getOrPut(activityId) { mutableSetOf() }

            for (threshold in this.thresholds) {
                if (remaining <= threshold.remainingSeconds && threshold.level !in firedSet) {
                    firedSet.add(threshold.level)
                    emit(Allow2Event.Warning(Warning(threshold.level, activityId, remaining)))
                }
            }
        }
    }

    fun resetActivity(activityId: Int) {
        fired.remove(activityId)
    }

    fun resetAll() {
        fired.clear()
    }
}
