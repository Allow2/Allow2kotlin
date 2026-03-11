package com.allow2.sdk

import com.allow2.sdk.credentials.CredentialStore
import com.allow2.sdk.models.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonObject
import java.io.Closeable

interface ChildResolver {
    suspend fun resolve(children: List<Child>): ChildMatch?
}

data class ChildMatch(
    val childId: Long,
    val childName: String? = null
)

class Allow2Daemon(
    val deviceName: String = "Allow2 Device",
    val activities: List<Activity>,
    val credentialStore: CredentialStore,
    val childResolver: ChildResolver,
    val checkIntervalSeconds: Int = 60,
    val gracePeriodSeconds: Int = 300,
    val hardLockTimeoutSeconds: Int = 300,
    val warningThresholds: List<WarningThreshold>? = null,
    apiUrl: String? = null,
    vid: Int? = null,
    token: String? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {

    init {
        require(activities.isNotEmpty()) { "activities list is required and must not be empty" }
    }

    val api: Allow2Api = Allow2Api(
        baseUrl = apiUrl ?: System.getenv("ALLOW2_API_URL") ?: Allow2Api.DEFAULT_API_URL,
        vid = vid ?: System.getenv("ALLOW2_VID")?.toIntOrNull() ?: Allow2Api.DEFAULT_VID,
        token = token ?: System.getenv("ALLOW2_TOKEN") ?: Allow2Api.DEFAULT_TOKEN
    )

    private val _events = MutableSharedFlow<Allow2Event>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<Allow2Event> = _events.asSharedFlow()

    val warnings: Flow<Allow2Event.Warning>
        get() = events.filterIsInstance<Allow2Event.Warning>()

    val stateChanges: Flow<Allow2State>
        get() = events.filterIsInstance<Allow2Event.StateChanged>().map { it.state }

    private val listeners = mutableListOf<Allow2Listener>()

    @Volatile
    private var _state: Allow2State = Allow2State.UNPAIRED
    val state: Allow2State get() = _state

    @Volatile
    private var _credentials: Credentials? = null
    val credentials: Credentials? get() = _credentials

    @Volatile
    private var _childId: Long? = null
    val childId: Long? get() = _childId

    @Volatile
    private var _running = false
    val running: Boolean get() = _running

    val paired: Boolean
        get() = _credentials?.isPaired == true

    val isParentMode: Boolean
        get() = _state == Allow2State.PARENT

    private var checker: Allow2Checker? = null
    private var pairing: Allow2Pairing? = null
    private var heartbeatJob: Job? = null
    private val feedback = Allow2Feedback(api)

    val canSubmitFeedback: Boolean
        get() = feedback.canSubmit(_state, _credentials, _childId)

    fun addListener(listener: Allow2Listener): Closeable {
        listeners.add(listener)
        return Closeable { listeners.remove(listener) }
    }

    fun removeListener(listener: Allow2Listener) {
        listeners.remove(listener)
    }

    internal fun emit(event: Allow2Event) {
        _events.tryEmit(event)
        dispatchToListeners(event)
    }

    private fun dispatchToListeners(event: Allow2Event) {
        for (listener in listeners) {
            when (event) {
                is Allow2Event.StateChanged -> listener.onStateChanged(event.state)
                is Allow2Event.Paired -> listener.onPaired(event.userId, event.children)
                is Allow2Event.Unpaired -> listener.onUnpaired(event.error)
                is Allow2Event.ChildSelectRequired -> listener.onChildSelectRequired(event.children)
                is Allow2Event.ChildSelected -> listener.onChildSelected(event.childId, event.name)
                is Allow2Event.SoftLock -> listener.onSoftLock(event.reason)
                is Allow2Event.HardLock -> listener.onHardLock(event.reason)
                is Allow2Event.Unlock -> listener.onUnlock(event.reason)
                is Allow2Event.Warning -> listener.onWarning(event.warning)
                is Allow2Event.OfflineGrace -> listener.onOfflineGrace(event.graceRemainingMs)
                is Allow2Event.OfflineDeny -> listener.onOfflineDeny()
                is Allow2Event.PairingRequired -> listener.onPairingRequired(event.info)
                is Allow2Event.ActivityBlocked -> listener.onActivityBlocked(event.activityId)
                is Allow2Event.RequestApproved -> listener.onRequestApproved(event.requestId)
                is Allow2Event.RequestDenied -> listener.onRequestDenied(event.requestId)
                is Allow2Event.SessionTimeout -> listener.onSessionTimeout()
                is Allow2Event.ParentMode -> listener.onParentMode()
                else -> { }
            }
        }
    }

    private fun setState(newState: Allow2State) {
        _state = newState
        emit(Allow2Event.StateChanged(newState))
    }

    suspend fun start() {
        if (_running) return
        _running = true

        try {
            _credentials = credentialStore.load()
        } catch (_: Exception) {
            _credentials = null
        }

        if (_credentials == null || !_credentials!!.isPaired) {
            setState(Allow2State.UNPAIRED)
            return
        }

        setState(Allow2State.PAIRED)
        beginEnforcement()
    }

    fun stop() {
        _running = false
        stopHeartbeat()
        checker?.stop()
        checker = null
        pairing?.stop()
        pairing = null
        _childId = null

        if (_credentials != null && _credentials!!.isPaired) {
            _state = Allow2State.PAIRED
        } else {
            _state = Allow2State.UNPAIRED
        }
    }

    suspend fun openApp() {
        if (_state == Allow2State.UNPAIRED || _credentials == null || !_credentials!!.isPaired) {
            startPairing()
        } else {
            emit(Allow2Event.StatusRequested(
                state = _state,
                children = _credentials?.children ?: emptyList(),
                currentChildId = _childId,
                remaining = checker?.getRemaining()?.mapValues { (_, v) ->
                    mapOf("allowed" to v) as Any
                }
            ))
        }
    }

    fun closeApp() {
        pairing?.stop()
        pairing = null
        if (_credentials == null || !_credentials!!.isPaired) {
            _state = Allow2State.UNPAIRED
        }
    }

    fun enterParentMode() {
        checker?.stop()
        checker = null
        setState(Allow2State.PARENT)
    }

    suspend fun onPairingComplete(credentials: Credentials) {
        onPaired(credentials)
    }

    suspend fun selectChild(childId: Long, name: String? = null) {
        checker?.stop()
        _childId = childId
        setState(Allow2State.ENFORCING)
        emit(Allow2Event.ChildSelected(childId, name))
        updateLastUsed(childId)
        if (_running && _credentials != null) {
            startChecker()
        }
    }

    fun childPinFailed(childId: Long, attemptsRemaining: Int) {
        emit(Allow2Event.ChildPinFailed(childId, attemptsRemaining))
        if (attemptsRemaining <= 0) {
            emit(Allow2Event.ChildLockedOut(childId, 300))
        }
    }

    fun sessionTimeout() {
        checker?.stop()
        checker = null
        _childId = null
        setState(Allow2State.PAIRED)
        emit(Allow2Event.SessionTimeout)
        if (_running && _credentials != null) {
            scope.launch { resolveChild() }
        }
    }

    suspend fun requestMoreTime(params: RequestParams): RequestResult {
        val creds = _credentials ?: throw Allow2Error.InvalidState("Not paired")
        val child = _childId ?: throw Allow2Error.InvalidState("No child selected")
        return api.createRequest(
            userId = creds.userId,
            pairId = creds.pairId,
            pairToken = creds.pairToken,
            childId = child,
            duration = params.duration,
            activity = params.activity,
            message = params.message
        )
    }

    suspend fun pollRequestStatus(requestId: String, statusSecret: String): RequestStatus {
        val result = api.getRequestStatus(requestId, statusSecret)
        if (result.status == "approved") {
            emit(Allow2Event.RequestApproved(requestId, result.activityId, result.duration))
            if (checker != null && result.activityId != null) {
                checker!!.onTimeExtended(result.activityId)
            }
        } else if (result.status == "denied") {
            emit(Allow2Event.RequestDenied(requestId, result.reason))
        }
        return result
    }

    suspend fun submitFeedback(params: FeedbackParams): FeedbackResult {
        if (!canSubmitFeedback) {
            throw Allow2Error.InvalidState("Cannot submit feedback: no account associated")
        }
        val creds = _credentials ?: throw Allow2Error.InvalidState("Not paired")
        val context = DeviceContext(
            deviceName = params.deviceContext?.deviceName ?: deviceName,
            platform = params.deviceContext?.platform ?: "jvm",
            sdkVersion = params.deviceContext?.sdkVersion ?: "2.0.0",
            productName = params.deviceContext?.productName ?: "allow2"
        )
        val result = feedback.submit(creds, _childId, params.category, params.message, context)
        emit(Allow2Event.FeedbackSubmitted(result.discussionId, params.category))
        return result
    }

    suspend fun loadDeviceFeedback(): JsonObject {
        val creds = _credentials ?: throw Allow2Error.InvalidState("Device not paired")
        val result = feedback.load(creds)
        emit(Allow2Event.FeedbackLoaded(result))
        return result
    }

    suspend fun replyToFeedback(discussionId: String, message: String): FeedbackReplyResult {
        require(discussionId.isNotEmpty() && message.isNotEmpty()) {
            "discussionId and message are required"
        }
        val creds = _credentials ?: throw Allow2Error.InvalidState("Device not paired")
        val result = feedback.reply(creds, discussionId, message)
        emit(Allow2Event.FeedbackReplySent(discussionId, result.messageId))
        return result
    }

    private suspend fun startPairing() {
        if (_state == Allow2State.PAIRING && pairing != null) return
        setState(Allow2State.PAIRING)

        pairing = Allow2Pairing(
            api = api,
            credentialStore = credentialStore,
            deviceName = deviceName,
            scope = scope
        )

        scope.launch {
            pairing!!.events.collect { event ->
                when (event) {
                    is Allow2Event.Paired -> {
                        pairing = null
                        val creds = Credentials(
                            uuid = "",
                            userId = event.userId,
                            pairId = 0,
                            pairToken = "",
                            children = event.children
                        )
                        // Load actual credentials from store since pairing saved them
                        val storedCreds = credentialStore.load()
                        if (storedCreds != null) {
                            onPaired(storedCreds)
                        }
                    }
                    is Allow2Event.PairingError -> emit(event)
                    is Allow2Event.PairingConnectionStatus -> emit(event)
                    else -> { }
                }
            }
        }

        try {
            val info = pairing!!.start()
            emit(Allow2Event.PairingRequired(PairingInfo(
                pin = info.pin,
                sessionId = info.sessionId,
                qrUrl = info.qrUrl,
                connected = info.connected
            )))
        } catch (e: Exception) {
            emit(Allow2Event.PairingError(e))
        }
    }

    private suspend fun onPaired(credentials: Credentials) {
        _credentials = credentials
        setState(Allow2State.PAIRED)
        emit(Allow2Event.Paired(credentials.userId, credentials.children))
        if (_running) {
            beginEnforcement()
        }
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(60_000)
                if (checker != null || _credentials == null || !_credentials!!.isPaired) {
                    break
                }
                try {
                    val result = api.getUpdates(
                        userId = _credentials!!.userId,
                        pairId = _credentials!!.pairId,
                        pairToken = _credentials!!.pairToken
                    )
                    val childrenArr = result["children"]
                    if (childrenArr != null) {
                        // Refresh handled by updates processor if needed
                    }
                } catch (e: Allow2Error.Unpaired) {
                    stopHeartbeat()
                    _state = Allow2State.UNPAIRED
                    _credentials = null
                    _childId = null
                    try { credentialStore.clear() } catch (_: Exception) { }
                    emit(Allow2Event.Unpaired(e))
                    break
                } catch (_: Exception) {
                    // Network errors -- retry next interval
                }
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private suspend fun beginEnforcement() {
        resolveChild()
        if (_childId != null) {
            setState(Allow2State.ENFORCING)
            stopHeartbeat()
            startChecker()
        } else {
            startHeartbeat()
        }
    }

    private suspend fun resolveChild() {
        val children = (_credentials?.children ?: emptyList()).toMutableList()

        val lastUsedMap = try {
            credentialStore.loadLastUsed()
        } catch (_: Exception) {
            emptyMap()
        }

        val annotated = children.map { child ->
            val lastUsed = lastUsedMap[child.id.toString()]
            child.copy(lastUsedAt = lastUsed)
        }.sortedWith(compareBy<Child> {
            if (it.lastUsedAt != null) 0 else 1
        }.thenByDescending {
            it.lastUsedAt ?: ""
        })

        val match = childResolver.resolve(annotated)

        if (match != null && match.childId != 0L) {
            _childId = match.childId
            setState(Allow2State.ENFORCING)
            updateLastUsed(match.childId)
            emit(Allow2Event.ChildSelected(match.childId, match.childName))
        } else {
            emit(Allow2Event.ChildSelectRequired(annotated.map { it.toSafe() }))
        }
    }

    private fun startChecker() {
        checker?.stop()
        val creds = _credentials ?: return

        checker = Allow2Checker(
            api = api,
            emit = { event ->
                emit(event)
                if (event is Allow2Event.Unpaired) {
                    _state = Allow2State.UNPAIRED
                    _credentials = null
                    checker?.stop()
                    checker = null
                    _childId = null
                }
            },
            credentials = creds,
            childId = _childId ?: return,
            activities = activities,
            checkIntervalMs = checkIntervalSeconds * 1000L,
            hardLockTimeoutMs = hardLockTimeoutSeconds * 1000L,
            gracePeriodMs = gracePeriodSeconds * 1000L,
            warningThresholds = warningThresholds,
            scope = scope
        )

        checker!!.start()
    }

    private fun updateLastUsed(childId: Long) {
        scope.launch {
            try {
                credentialStore.updateLastUsed(childId)
            } catch (_: Exception) { }
        }
    }

    companion object {
        fun feedbackParamsToText(category: FeedbackCategory?): String {
            return category?.label ?: "Feedback"
        }
    }
}
