package com.allow2.sdk

import com.allow2.sdk.models.RequestResult
import com.allow2.sdk.models.RequestStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class Allow2Request(
    private val api: Allow2Api,
    private val pollIntervalMs: Long = 5_000,
    private val timeoutMs: Long = 300_000,
    private val scope: CoroutineScope
) {

    private val _events = MutableSharedFlow<Allow2Event>(extraBufferCapacity = 64)
    val events: SharedFlow<Allow2Event> = _events.asSharedFlow()

    private var pollingJob: Job? = null
    private var timeoutJob: Job? = null

    suspend fun createRequest(
        userId: Long,
        pairId: Long,
        pairToken: String,
        childId: Long,
        duration: Int,
        activity: Int,
        message: String? = null
    ): RequestResult {
        try {
            val result = api.createRequest(userId, pairId, pairToken, childId, duration, activity, message)
            _events.tryEmit(Allow2Event.RequestCreated(result.requestId))
            startPolling(result.requestId, result.statusSecret)
            return result
        } catch (e: Exception) {
            _events.tryEmit(Allow2Event.RequestError(e))
            throw e
        }
    }

    fun startPolling(requestId: String, statusSecret: String) {
        stopPolling()

        timeoutJob = scope.launch {
            delay(timeoutMs)
            stopPolling()
            _events.tryEmit(Allow2Event.RequestTimeout(requestId))
        }

        pollingJob = scope.launch {
            while (isActive) {
                delay(pollIntervalMs)
                try {
                    val status = api.getRequestStatus(requestId, statusSecret)
                    when (status.status) {
                        "approved" -> {
                            stopPolling()
                            _events.tryEmit(Allow2Event.RequestApproved(
                                requestId, status.activityId, status.duration
                            ))
                            return@launch
                        }
                        "denied" -> {
                            stopPolling()
                            _events.tryEmit(Allow2Event.RequestDenied(requestId, status.reason))
                            return@launch
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _events.tryEmit(Allow2Event.RequestError(e))
                }
            }
        }
    }

    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
        timeoutJob?.cancel()
        timeoutJob = null
    }
}
