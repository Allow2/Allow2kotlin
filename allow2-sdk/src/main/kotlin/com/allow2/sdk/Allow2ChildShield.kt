package com.allow2.sdk

import com.allow2.sdk.models.Allow2Error
import com.allow2.sdk.models.Child
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.security.MessageDigest

class Allow2ChildShield(
    children: List<Child>,
    val verificationLevel: VerificationLevel = VerificationLevel.PIN,
    val sessionTimeoutMs: Long = 300_000,
    private val scope: CoroutineScope
) {

    enum class VerificationLevel { HONOUR, PIN, PARENT_ONLY }

    private val _events = MutableSharedFlow<Allow2Event>(
        extraBufferCapacity = 64
    )
    val events: SharedFlow<Allow2Event> = _events.asSharedFlow()

    private var _children: MutableList<Child> = children.toMutableList()
    private var _currentChild: Child? = null
    private var _parentMode = false
    private var sessionJob: Job? = null
    private var lastActivity: Long = 0

    private data class AttemptRecord(var failed: Int = 0, var lockoutUntil: Long = 0)
    private val attempts: MutableMap<String, AttemptRecord> = mutableMapOf()

    val currentChild: Child? get() = _currentChild
    val isParentMode: Boolean get() = _parentMode

    fun selectChild(childId: Long, pin: String? = null): Boolean {
        if (verificationLevel == VerificationLevel.PARENT_ONLY) return false

        val child = findChild(childId) ?: return false

        if (isLockedOut(childId.toString())) {
            val remaining = lockoutRemaining(childId.toString())
            _events.tryEmit(Allow2Event.ChildLockedOut(childId, (remaining / 1000).toInt()))
            return false
        }

        if (verificationLevel == VerificationLevel.PIN) {
            if (pin == null) return false
            val hash = child.pinHash
            val salt = child.pinSalt
            if (hash != null && salt != null) {
                val computed = hashPin(pin, salt)
                if (!safeCompare(computed, hash)) {
                    recordFailedAttempt(childId.toString())
                    return false
                }
            }
        }

        clearAttempts(childId.toString())
        activateChild(child)
        return true
    }

    fun selectParent(pin: String): Boolean {
        val parentEntry = findParentEntry() ?: return false

        if (isLockedOut("parent")) {
            val remaining = lockoutRemaining("parent")
            _events.tryEmit(Allow2Event.ChildLockedOut(0, (remaining / 1000).toInt()))
            return false
        }

        val hash = parentEntry.pinHash ?: return false
        val salt = parentEntry.pinSalt ?: return false

        val computed = hashPin(pin, salt)
        if (!safeCompare(computed, hash)) {
            recordFailedAttempt("parent")
            return false
        }

        clearAttempts("parent")
        enterParentMode()
        return true
    }

    fun clearSelection() {
        stopSessionTimer()
        _currentChild = null
        _parentMode = false
        lastActivity = 0
        _events.tryEmit(Allow2Event.ChildSelectRequired(getChildren()))
    }

    fun recordActivity() {
        lastActivity = System.currentTimeMillis()
        if (_currentChild != null || _parentMode) {
            resetSessionTimer()
        }
    }

    fun updateChildren(children: List<Child>) {
        _children = children.toMutableList()
        val current = _currentChild
        if (current != null) {
            val still = findChild(current.id)
            if (still == null) {
                clearSelection()
            } else {
                _currentChild = still.copy()
            }
        }
    }

    fun getChildren(): List<Child> {
        return _children.map { it.toSafe() }
    }

    fun destroy() {
        stopSessionTimer()
        scope.cancel()
    }

    private fun findChild(childId: Long): Child? {
        return _children.firstOrNull { it.id == childId }
    }

    private fun findParentEntry(): Child? {
        return _children.firstOrNull { it.id == 0L || it.name == "__parent__" }
    }

    private fun activateChild(child: Child) {
        _parentMode = false
        _currentChild = child.copy()
        lastActivity = System.currentTimeMillis()
        resetSessionTimer()
        _events.tryEmit(Allow2Event.ChildSelected(child.id, child.name))
    }

    private fun enterParentMode() {
        _currentChild = null
        _parentMode = true
        lastActivity = System.currentTimeMillis()
        resetSessionTimer()
        _events.tryEmit(Allow2Event.ParentMode)
    }

    private fun resetSessionTimer() {
        stopSessionTimer()
        if (sessionTimeoutMs <= 0) return
        sessionJob = scope.launch {
            delay(sessionTimeoutMs)
            onSessionTimeout()
        }
    }

    private fun stopSessionTimer() {
        sessionJob?.cancel()
        sessionJob = null
    }

    private fun onSessionTimeout() {
        sessionJob = null
        _currentChild = null
        _parentMode = false
        lastActivity = 0
        _events.tryEmit(Allow2Event.SessionTimeout)
        _events.tryEmit(Allow2Event.ChildSelectRequired(getChildren()))
    }

    private fun getAttemptRecord(key: String): AttemptRecord {
        return attempts.getOrPut(key) { AttemptRecord() }
    }

    private fun isLockedOut(key: String): Boolean {
        val record = getAttemptRecord(key)
        if (record.lockoutUntil > 0 && System.currentTimeMillis() < record.lockoutUntil) {
            return true
        }
        if (record.lockoutUntil > 0 && System.currentTimeMillis() >= record.lockoutUntil) {
            record.failed = 0
            record.lockoutUntil = 0
        }
        return false
    }

    private fun lockoutRemaining(key: String): Long {
        val record = getAttemptRecord(key)
        val remaining = record.lockoutUntil - System.currentTimeMillis()
        return if (remaining > 0) remaining else 0
    }

    private fun recordFailedAttempt(key: String) {
        val record = getAttemptRecord(key)
        record.failed++
        if (record.failed >= MAX_PIN_ATTEMPTS) {
            record.lockoutUntil = System.currentTimeMillis() + LOCKOUT_DURATION_MS
            _events.tryEmit(Allow2Event.ChildLockedOut(
                key.toLongOrNull() ?: 0,
                (LOCKOUT_DURATION_MS / 1000).toInt()
            ))
        } else {
            _events.tryEmit(Allow2Event.ChildPinFailed(
                key.toLongOrNull() ?: 0,
                MAX_PIN_ATTEMPTS - record.failed
            ))
        }
    }

    private fun clearAttempts(key: String) {
        attempts.remove(key)
    }

    companion object {
        private const val MAX_PIN_ATTEMPTS = 5
        private const val LOCKOUT_DURATION_MS = 300_000L

        internal fun hashPin(pin: String, salt: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest((pin + salt).toByteArray())
            return bytes.joinToString("") { "%02x".format(it) }
        }

        internal fun safeCompare(a: String, b: String): Boolean {
            val bytesA = a.toByteArray()
            val bytesB = b.toByteArray()
            return MessageDigest.isEqual(bytesA, bytesB)
        }
    }
}
