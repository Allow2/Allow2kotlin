package com.allow2.sdk

import com.allow2.sdk.models.*

enum class Allow2State {
    UNPAIRED,
    PAIRING,
    PAIRED,
    ENFORCING,
    PARENT
}

sealed class Allow2Event {
    data class StateChanged(val state: Allow2State) : Allow2Event()
    data class Paired(val userId: Long, val children: List<Child>) : Allow2Event()
    data class Unpaired(val error: Allow2Error? = null) : Allow2Event()

    data class ChildSelectRequired(val children: List<Child>) : Allow2Event()
    data class ChildSelected(val childId: Long, val name: String?) : Allow2Event()
    data class ChildPinFailed(val childId: Long, val attemptsRemaining: Int) : Allow2Event()
    data class ChildLockedOut(val childId: Long, val seconds: Int) : Allow2Event()
    data object SessionTimeout : Allow2Event()
    data object ParentMode : Allow2Event()

    data class ActivityBlocked(val activityId: Int, val activityName: String?, val remaining: Int) : Allow2Event()
    data class SoftLock(val reason: String) : Allow2Event()
    data class HardLock(val reason: String) : Allow2Event()
    data class Unlock(val reason: String, val activityId: Int? = null) : Allow2Event()

    data class Warning(val warning: com.allow2.sdk.models.Warning) : Allow2Event()

    data class OfflineGrace(val since: Long, val graceRemainingMs: Long) : Allow2Event()
    data class OfflineDeny(val since: Long, val offlineDurationMs: Long) : Allow2Event()

    data class PairingRequired(val info: PairingInfo) : Allow2Event()
    data class PairingError(val error: Throwable) : Allow2Event()
    data class PairingConnectionStatus(val connected: Boolean) : Allow2Event()

    data class RequestCreated(val requestId: String) : Allow2Event()
    data class RequestApproved(val requestId: String, val activityId: Int?, val duration: Int?) : Allow2Event()
    data class RequestDenied(val requestId: String, val reason: String?) : Allow2Event()
    data class RequestTimeout(val requestId: String) : Allow2Event()
    data class RequestError(val error: Throwable) : Allow2Event()

    data class FeedbackSubmitted(val discussionId: String, val category: FeedbackCategory) : Allow2Event()
    data class FeedbackLoaded(val discussions: kotlinx.serialization.json.JsonObject) : Allow2Event()
    data class FeedbackReplySent(val discussionId: String, val messageId: String) : Allow2Event()

    data class ChildrenUpdated(val children: List<Child>) : Allow2Event()
    data class StatusRequested(
        val state: Allow2State,
        val children: List<Child>,
        val currentChildId: Long?,
        val remaining: Map<Int, Any>?
    ) : Allow2Event()

    data class Extension(val childId: Long, val activity: String, val additionalMinutes: Int) : Allow2Event()
    data class DayTypeChanged(val childId: Long, val dayType: String) : Allow2Event()
    data class QuotaUpdated(val childId: Long, val activity: String, val newQuota: Int) : Allow2Event()
    data class Ban(val childId: Long, val activity: String, val banned: Boolean) : Allow2Event()
}

interface Allow2Listener {
    fun onStateChanged(state: Allow2State) {}
    fun onPaired(userId: Long, children: List<Child>) {}
    fun onUnpaired(error: Allow2Error?) {}
    fun onChildSelectRequired(children: List<Child>) {}
    fun onChildSelected(childId: Long, name: String?) {}
    fun onSoftLock(reason: String) {}
    fun onHardLock(reason: String) {}
    fun onUnlock(reason: String) {}
    fun onWarning(warning: com.allow2.sdk.models.Warning) {}
    fun onOfflineGrace(graceRemainingMs: Long) {}
    fun onOfflineDeny() {}
    fun onPairingRequired(info: PairingInfo) {}
    fun onActivityBlocked(activityId: Int) {}
    fun onRequestApproved(requestId: String) {}
    fun onRequestDenied(requestId: String) {}
    fun onSessionTimeout() {}
    fun onParentMode() {}
}
