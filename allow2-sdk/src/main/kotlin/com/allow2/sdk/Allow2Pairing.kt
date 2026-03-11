package com.allow2.sdk

import com.allow2.sdk.credentials.CredentialStore
import com.allow2.sdk.models.Credentials
import com.allow2.sdk.models.PairingInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.util.UUID

class Allow2Pairing(
    private val api: Allow2Api,
    private val credentialStore: CredentialStore,
    private val deviceName: String = "Allow2 Device",
    private var uuid: String? = null,
    private val scope: CoroutineScope
) {

    private val _events = MutableSharedFlow<Allow2Event>(extraBufferCapacity = 64)
    val events: SharedFlow<Allow2Event> = _events.asSharedFlow()

    private var _pin: String? = null
    private var _sessionId: String? = null
    private var _qrUrl: String? = null
    private var _connected = false
    private var _paired = false
    private var consecutiveErrors = 0

    private var pollJob: Job? = null
    private var retryJob: Job? = null

    val pin: String? get() = _pin
    val qrUrl: String? get() = _qrUrl
    val sessionId: String? get() = _sessionId
    val connected: Boolean get() = _connected
    val paired: Boolean get() = _paired

    suspend fun start(): PairingInfo {
        if (pollJob != null || retryJob != null) {
            return PairingInfo(
                pin = _pin ?: "------",
                sessionId = _sessionId,
                qrUrl = _qrUrl ?: "",
                connected = _connected
            )
        }

        _paired = false

        if (uuid == null) {
            uuid = loadOrCreateUuid()
        }

        var apiResult: kotlinx.serialization.json.JsonObject? = null
        try {
            apiResult = api.initPINPairing(uuid = uuid!!, deviceName = deviceName)
        } catch (_: Exception) {
            apiResult = null
        }

        if (apiResult != null) {
            val pinValue = apiResult["pin"]?.jsonPrimitive?.contentOrNull
            if (pinValue != null) {
                _pin = pinValue
                _sessionId = apiResult["sessionId"]?.jsonPrimitive?.contentOrNull
                    ?: apiResult["pairingSessionId"]?.jsonPrimitive?.contentOrNull
                _connected = true
                consecutiveErrors = 0
            } else {
                setDisconnected()
            }
        } else {
            setDisconnected()
            startInitRetry()
        }

        _qrUrl = "https://app.allow2.com/pair?pin=$_pin"

        if (_sessionId != null) {
            startPolling()
        }

        return PairingInfo(
            pin = _pin ?: "------",
            sessionId = _sessionId,
            qrUrl = _qrUrl ?: "",
            connected = _connected
        )
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        retryJob?.cancel()
        retryJob = null
    }

    suspend fun completePairing(userId: Long, pairId: Long, pairToken: String, children: List<com.allow2.sdk.models.Child>): Credentials {
        require(userId != 0L && pairId != 0L && pairToken.isNotEmpty()) {
            "Pairing callback missing required fields (userId, pairId, pairToken)"
        }

        val credentials = Credentials(
            uuid = uuid ?: "",
            userId = userId,
            pairId = pairId,
            pairToken = pairToken,
            children = children
        )

        credentialStore.store(credentials)
        _paired = true

        _events.tryEmit(Allow2Event.Paired(userId, children))
        stop()

        return credentials
    }

    private fun setDisconnected() {
        _pin = "------"
        _sessionId = null
        _connected = false
    }

    private suspend fun loadOrCreateUuid(): String {
        try {
            val creds = credentialStore.load()
            if (creds != null && creds.uuid.isNotEmpty()) {
                return creds.uuid
            }
        } catch (_: Exception) { }

        val newUuid = UUID.randomUUID().toString()
        try {
            credentialStore.store(Credentials(uuid = newUuid))
        } catch (_: Exception) { }
        return newUuid
    }

    private fun startInitRetry() {
        if (retryJob != null) return
        retryJob = scope.launch {
            while (isActive && !_paired && _sessionId == null) {
                delay(5_000)
                try {
                    val result = api.initPINPairing(uuid = uuid!!, deviceName = deviceName)
                    val pinValue = result["pin"]?.jsonPrimitive?.contentOrNull
                    if (pinValue != null) {
                        _pin = pinValue
                        _sessionId = result["sessionId"]?.jsonPrimitive?.contentOrNull
                            ?: result["pairingSessionId"]?.jsonPrimitive?.contentOrNull
                        _qrUrl = "https://app.allow2.com/pair?pin=$_pin"
                        _connected = true
                        consecutiveErrors = 0
                        _events.tryEmit(Allow2Event.PairingConnectionStatus(true))
                        startPolling()
                        break
                    }
                } catch (_: Exception) {
                    _events.tryEmit(Allow2Event.PairingConnectionStatus(false))
                }
            }
        }
    }

    private fun startPolling() {
        if (pollJob != null) return
        var pollCount = 0
        val maxPolls = 360

        pollJob = scope.launch {
            while (isActive && !_paired) {
                delay(5_000)
                pollCount++
                if (pollCount > maxPolls) {
                    _events.tryEmit(Allow2Event.PairingError(Exception("Pairing timed out after 30 minutes")))
                    break
                }

                try {
                    val result = api.checkPairingStatus(_sessionId!!)
                    val isPaired = result["paired"]?.jsonPrimitive?.booleanOrNull ?: false
                    val userId = result["userId"]?.jsonPrimitive?.longOrNull
                    val pairId = result["pairId"]?.jsonPrimitive?.longOrNull
                    val pairTokenValue = result["pairToken"]?.jsonPrimitive?.contentOrNull

                    if (isPaired && userId != null && pairId != null && pairTokenValue != null) {
                        val children = parseChildren(result)
                        completePairing(userId, pairId, pairTokenValue, children)
                        break
                    }

                    if (!_connected) {
                        _connected = true
                        consecutiveErrors = 0
                        _events.tryEmit(Allow2Event.PairingConnectionStatus(true))
                    }
                } catch (_: Exception) {
                    consecutiveErrors++
                    if (consecutiveErrors >= 2 && _connected) {
                        _connected = false
                        _events.tryEmit(Allow2Event.PairingConnectionStatus(false))
                    }
                }
            }
        }
    }

    private fun parseChildren(result: kotlinx.serialization.json.JsonObject): List<com.allow2.sdk.models.Child> {
        val childrenArray = result["children"]?.jsonArray ?: return emptyList()
        return childrenArray.mapNotNull { elem ->
            try {
                val obj = elem.jsonObject
                com.allow2.sdk.models.Child(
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
    }
}
