# Allow2 Kotlin/JVM SDK v2 - Design Document

## 1. Overview

This document specifies the design for `com.allow2:allow2-sdk`, a Kotlin/JVM SDK providing functional equivalence with the Node.js SDK v2 (14 files, ~2,850 lines). The SDK targets Android (API 26+, primary), JVM desktop (Java 17+, Minecraft mods and desktop apps), and Android TV.

### Architecture Decision: Pure Kotlin/JVM

**Choice**: Pure Kotlin/JVM (NOT Kotlin Multiplatform).

**Rationale**:
- Android is the primary target; JVM desktop (Minecraft mods) is secondary.
- We already have a Swift SDK for iOS -- KMP adds complexity with no real gain.
- Pure Kotlin/JVM gives us coroutines, sealed classes, null safety, and full Android Keystore access without KMP's expect/actual ceremony.
- Every Android developer already has Kotlin/JVM tooling.

---

## 2. Module Structure

Two Gradle modules in a single repository:

```
sdk/kotlin/
├── build.gradle.kts                  # Root build
├── settings.gradle.kts
├── gradle.properties
├── gradle/
│   └── libs.versions.toml            # Version catalog
│
├── allow2-sdk/                       # Core SDK (pure JVM, no Android deps)
│   ├── build.gradle.kts
│   └── src/
│       ├── main/kotlin/com/allow2/sdk/
│       │   ├── Allow2Daemon.kt            # Main orchestrator
│       │   ├── Allow2Api.kt               # HTTP client
│       │   ├── Allow2Checker.kt           # Check loop + enforcement
│       │   ├── Allow2ChildShield.kt       # PIN + lockout
│       │   ├── Allow2Pairing.kt           # QR/PIN pairing
│       │   ├── Allow2Warnings.kt          # Warning scheduler
│       │   ├── Allow2Offline.kt           # Offline cache + grace
│       │   ├── Allow2Request.kt           # Request More Time
│       │   ├── Allow2Updates.kt           # getUpdates poller
│       │   ├── Allow2Feedback.kt          # Feedback submit/load/reply
│       │   ├── credentials/
│       │   │   ├── CredentialBackend.kt   # Interface
│       │   │   └── PlaintextBackend.kt    # JSON file backend
│       │   ├── childresolver/
│       │   │   ├── ChildResolver.kt       # Interface
│       │   │   └── SelectorResolver.kt    # Always-null (shared devices)
│       │   └── model/
│       │       ├── Allow2State.kt         # State enum
│       │       ├── Child.kt              # Child data class
│       │       ├── CheckResult.kt        # Per-activity check result
│       │       ├── Activity.kt           # Activity descriptor
│       │       ├── PairingInfo.kt        # Pairing session data
│       │       ├── Credentials.kt        # Stored credentials
│       │       ├── Warning.kt            # Warning event data
│       │       ├── FeedbackModels.kt     # Feedback data classes
│       │       ├── RequestModels.kt      # Request More Time data
│       │       └── Allow2Error.kt        # Sealed error hierarchy
│       └── test/kotlin/com/allow2/sdk/
│           ├── Allow2DaemonTest.kt
│           ├── Allow2CheckerTest.kt
│           ├── Allow2ChildShieldTest.kt
│           ├── Allow2WarningsTest.kt
│           ├── Allow2OfflineTest.kt
│           ├── Allow2PairingTest.kt
│           ├── Allow2ApiTest.kt
│           └── FakeApi.kt               # Test double
│
└── allow2-android/                     # Android integration module
    ├── build.gradle.kts
    └── src/
        └── main/
            ├── kotlin/com/allow2/android/
            │   ├── AndroidCredentialBackend.kt   # EncryptedSharedPreferences
            │   ├── AndroidChildResolver.kt       # No-op (selector only)
            │   ├── Allow2Service.kt              # Foreground Service wrapper
            │   ├── NetworkObserver.kt            # ConnectivityManager listener
            │   └── Allow2Initializer.kt          # ContentProvider auto-init
            └── AndroidManifest.xml
```

### Why Two Modules

| Module | Dependencies | Target |
|--------|-------------|--------|
| `allow2-sdk` | OkHttp, kotlinx.serialization, coroutines -- **no Android APIs** | JVM 17+, Android API 26+ |
| `allow2-android` | `allow2-sdk` + AndroidX Security, Lifecycle | Android API 26+ only |

Desktop/Minecraft consumers depend on `allow2-sdk` only. Android consumers depend on `allow2-android` which transitively includes `allow2-sdk`.

---

## 3. Dependency Choices

### Version Catalog (`gradle/libs.versions.toml`)

```toml
[versions]
kotlin = "1.9.22"
coroutines = "1.8.0"
okhttp = "4.12.0"
serialization = "1.6.2"
androidx-security = "1.1.0-alpha06"
androidx-lifecycle = "2.7.0"
junit5 = "5.10.2"
mockk = "1.13.9"
turbine = "1.0.0"
okhttp-mockwebserver = "4.12.0"

[libraries]
kotlinx-coroutines-core = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-core", version.ref = "coroutines" }
kotlinx-coroutines-test = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-test", version.ref = "coroutines" }
kotlinx-serialization-json = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json", version.ref = "serialization" }
okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
okhttp-mockwebserver = { module = "com.squareup.okhttp3:mockwebserver", version.ref = "okhttp-mockwebserver" }
mockk = { module = "io.mockk:mockk", version.ref = "mockk" }
turbine = { module = "app.cash.turbine:turbine", version.ref = "turbine" }
```

### Rationale

| Choice | Why | Over Alternative |
|--------|-----|-----------------|
| **OkHttp** | Already a transitive dependency in almost every Android project. Mature, well-tested, supports timeouts, interceptors. Works on JVM desktop. | Ktor Client (pulls in Netty/CIO, heavier for desktop; less ecosystem penetration on Android) |
| **kotlinx.serialization** | Compile-time safe, no reflection, tiny runtime. If we ever move to KMP it works unchanged. | Gson (reflection-based, no sealed class support, not Kotlin-idiomatic) |
| **Kotlin Coroutines** | Native structured concurrency, cancellation propagation, Flow for event streams. | RxJava (heavier, Java-centric), CompletableFuture (no structured concurrency) |
| **EncryptedSharedPreferences** | AndroidX Security Crypto. Encrypts at rest with Android Keystore master key. | Raw SharedPreferences (insecure), direct Keystore (complex API) |
| **MockK** | Kotlin-native mocking. Supports suspend functions, extension functions, sealed classes. | Mockito (requires `mockito-kotlin` wrapper, worse sealed class support) |
| **Turbine** | First-class Kotlin Flow testing library by Cash App. | Manual `toList()` collection (race-prone, verbose) |

---

## 4. Data Model Design

### 4.1 State Enum

```kotlin
// model/Allow2State.kt
enum class Allow2State {
    UNPAIRED,   // No credentials stored
    PAIRING,    // Pairing wizard active
    PAIRED,     // Paired but no child selected
    ENFORCING,  // Child selected, check loop running
    PARENT      // Parent mode, no enforcement
}
```

### 4.2 Core Data Classes

```kotlin
// model/Credentials.kt
@Serializable
data class Credentials(
    val uuid: String,
    val userId: Long,
    val pairId: Long,
    val pairToken: String,
    val children: List<Child> = emptyList()
)

// model/Child.kt
@Serializable
data class Child(
    val id: Long,
    val name: String,
    val pinHash: String? = null,
    val pinSalt: String? = null,
    val avatarUrl: String? = null,
    val color: String? = null,
    val hasAccount: Boolean = false,
    @SerialName("LinkedUserId")
    val linkedUserId: Long? = null,
    val osUsername: String? = null,
    val lastUsedAt: String? = null       // ISO 8601, populated by resolver
)

// model/Activity.kt
@Serializable
data class Activity(
    val id: Int
)

// model/CheckResult.kt
@Serializable
data class CheckResult(
    val activities: Map<String, ActivityStatus> = emptyMap()
)

@Serializable
data class ActivityStatus(
    val id: Int = 0,
    val activity: String? = null,
    val allowed: Boolean = true,
    val remaining: Int? = null           // seconds, null = unlimited
)

// model/PairingInfo.kt
data class PairingInfo(
    val pin: String,
    val sessionId: String?,
    val qrUrl: String,
    val connected: Boolean
)

// model/Warning.kt
data class Warning(
    val level: WarningLevel,
    val activityId: Int,
    val remaining: Int                   // seconds
)

enum class WarningLevel {
    INFO,       // 15 minutes
    URGENT,     // 5 minutes
    FINAL,      // 1 minute
    COUNTDOWN   // 30 seconds
}

// model/RequestModels.kt
data class RequestParams(
    val duration: Int,                   // minutes
    val activity: Int,                   // activity ID
    val message: String? = null
)

data class RequestResult(
    val requestId: String,
    val statusSecret: String
)

data class RequestStatus(
    val status: String,                  // "pending", "approved", "denied"
    val activityId: Int? = null,
    val duration: Int? = null,
    val reason: String? = null
)

// model/FeedbackModels.kt
enum class FeedbackCategory {
    @SerialName("bypass") BYPASS,
    @SerialName("missing_feature") MISSING_FEATURE,
    @SerialName("not_working") NOT_WORKING,
    @SerialName("question") QUESTION,
    @SerialName("other") OTHER
}

data class FeedbackParams(
    val category: FeedbackCategory,
    val message: String,
    val deviceContext: DeviceContext? = null
)

data class DeviceContext(
    val deviceName: String? = null,
    val platform: String? = null,
    val sdkVersion: String? = null,
    val productName: String? = null
)

data class FeedbackResult(
    val discussionId: String
)

data class FeedbackReplyResult(
    val messageId: String
)
```

### 4.3 Sealed Error Hierarchy

```kotlin
// model/Allow2Error.kt
sealed class Allow2Error : Exception() {

    /** HTTP 401 -- device was unpaired by the controller. */
    data class Unpaired(
        override val message: String = "Device credentials revoked"
    ) : Allow2Error()

    /** API returned a non-2xx response (other than 401). */
    data class ApiError(
        val statusCode: Int,
        val errorCode: String? = null,
        override val message: String
    ) : Allow2Error()

    /** Network unreachable, timeout, DNS failure. */
    data class NetworkError(
        override val message: String,
        override val cause: Throwable? = null
    ) : Allow2Error()

    /** Non-JSON response from API. */
    data class ParseError(
        override val message: String = "Unexpected response format",
        override val cause: Throwable? = null
    ) : Allow2Error()

    /** SDK misuse (e.g., calling check before pairing). */
    data class InvalidState(
        override val message: String
    ) : Allow2Error()

    /** PIN verification failed or locked out. */
    data class PinError(
        val attemptsRemaining: Int,
        val lockedOutSeconds: Int = 0,
        override val message: String = "PIN verification failed"
    ) : Allow2Error()
}
```

---

## 5. Event / Listener API Design

### Design Decision: Kotlin Flow primary + callback interface for Java interop

The SDK exposes events via `SharedFlow` for Kotlin consumers and a `Allow2Listener` callback interface for Java consumers. Both are powered by the same internal mechanism.

### 5.1 Event Sealed Class

```kotlin
sealed class Allow2Event {
    // --- State transitions ---
    data class StateChanged(val state: Allow2State) : Allow2Event()
    data class Paired(val userId: Long, val children: List<Child>) : Allow2Event()
    data class Unpaired(val error: Allow2Error? = null) : Allow2Event()

    // --- Child management ---
    data class ChildSelectRequired(val children: List<Child>) : Allow2Event()
    data class ChildSelected(val childId: Long, val name: String?) : Allow2Event()
    data class ChildPinFailed(val childId: Long, val attemptsRemaining: Int) : Allow2Event()
    data class ChildLockedOut(val childId: Long, val seconds: Int) : Allow2Event()
    data object SessionTimeout : Allow2Event()
    data object ParentMode : Allow2Event()

    // --- Enforcement ---
    data class ActivityBlocked(val activityId: Int, val activityName: String?) : Allow2Event()
    data class SoftLock(val reason: String) : Allow2Event()
    data class HardLock(val reason: String) : Allow2Event()
    data class Unlock(val reason: String, val activityId: Int? = null) : Allow2Event()

    // --- Warnings ---
    data class Warning(val warning: com.allow2.sdk.model.Warning) : Allow2Event()

    // --- Offline ---
    data class OfflineGrace(val since: Long, val graceRemainingMs: Long) : Allow2Event()
    data class OfflineDeny(val since: Long, val offlineDurationMs: Long) : Allow2Event()

    // --- Pairing ---
    data class PairingRequired(val info: PairingInfo) : Allow2Event()
    data class PairingError(val error: Throwable) : Allow2Event()
    data class PairingConnectionStatus(val connected: Boolean) : Allow2Event()

    // --- Requests ---
    data class RequestApproved(val requestId: String, val activityId: Int?, val duration: Int?) : Allow2Event()
    data class RequestDenied(val requestId: String, val reason: String?) : Allow2Event()
    data class RequestTimeout(val requestId: String) : Allow2Event()

    // --- Feedback ---
    data class FeedbackSubmitted(val discussionId: String, val category: FeedbackCategory) : Allow2Event()
    data class FeedbackLoaded(val discussions: List<@Serializable Any>) : Allow2Event()
    data class FeedbackReplySent(val discussionId: String, val messageId: String) : Allow2Event()

    // --- Updates ---
    data class ChildrenUpdated(val children: List<Child>) : Allow2Event()
    data class StatusRequested(
        val state: Allow2State,
        val children: List<Child>,
        val currentChildId: Long?,
        val remaining: Map<Int, ActivityStatus>?
    ) : Allow2Event()
}
```

### 5.2 Flow-Based API (Kotlin consumers)

```kotlin
class Allow2Daemon {
    /** All events as a SharedFlow. Collectors receive events emitted after subscription. */
    val events: SharedFlow<Allow2Event>

    /** Convenience: filtered flows for common event types. */
    val warnings: Flow<Allow2Event.Warning>
        get() = events.filterIsInstance<Allow2Event.Warning>()

    val stateChanges: Flow<Allow2State>
        get() = events.filterIsInstance<Allow2Event.StateChanged>().map { it.state }
}
```

Usage:
```kotlin
// Kotlin coroutines
lifecycleScope.launch {
    daemon.events.collect { event ->
        when (event) {
            is Allow2Event.SoftLock -> showLockScreen()
            is Allow2Event.Warning -> showWarningBanner(event.warning)
            is Allow2Event.ChildSelectRequired -> showChildSelector(event.children)
            else -> { }
        }
    }
}
```

### 5.3 Callback Interface (Java interop)

```kotlin
interface Allow2Listener {
    fun onStateChanged(state: Allow2State) {}
    fun onPaired(userId: Long, children: List<Child>) {}
    fun onUnpaired(error: Allow2Error?) {}
    fun onChildSelectRequired(children: List<Child>) {}
    fun onChildSelected(childId: Long, name: String?) {}
    fun onSoftLock(reason: String) {}
    fun onHardLock(reason: String) {}
    fun onUnlock(reason: String) {}
    fun onWarning(warning: Warning) {}
    fun onOfflineGrace(graceRemainingMs: Long) {}
    fun onOfflineDeny() {}
    fun onPairingRequired(info: PairingInfo) {}
    fun onActivityBlocked(activityId: Int) {}
    fun onRequestApproved(requestId: String) {}
    fun onRequestDenied(requestId: String) {}
}

class Allow2Daemon {
    /** Register a listener (Java-friendly). Returns a Closeable to remove it. */
    fun addListener(listener: Allow2Listener): Closeable

    /** Remove a previously registered listener. */
    fun removeListener(listener: Allow2Listener)
}
```

### 5.4 Internal Event Dispatch

The daemon uses a `MutableSharedFlow<Allow2Event>` internally. When an event is emitted:
1. The SharedFlow delivers to all Flow collectors.
2. A coroutine dispatches to all registered `Allow2Listener` instances on `Dispatchers.Main` (Android) or a configurable dispatcher (desktop).

```kotlin
// Internal
private val _events = MutableSharedFlow<Allow2Event>(
    replay = 0,
    extraBufferCapacity = 64,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
)
val events: SharedFlow<Allow2Event> = _events.asSharedFlow()

internal fun emit(event: Allow2Event) {
    _events.tryEmit(event)
    listeners.forEach { it.dispatch(event) }
}
```

---

## 6. File-by-File Specification

### 6.1 Allow2Api.kt

**Purpose**: Low-level HTTP client for the Allow2 REST API.

**Node equivalent**: `api.js` (302 lines)

```kotlin
class Allow2Api(
    val baseUrl: String = System.getenv("ALLOW2_API_URL") ?: DEFAULT_API_URL,
    val vid: Int = System.getenv("ALLOW2_VID")?.toIntOrNull() ?: DEFAULT_VID,
    val token: String = System.getenv("ALLOW2_TOKEN") ?: DEFAULT_TOKEN,
    val timeoutMs: Long = 15_000,
    val client: OkHttpClient = OkHttpClient()          // injectable for testing
) {

    companion object {
        const val DEFAULT_API_URL = "https://api.allow2.com"
        const val DEFAULT_VID = 0
        const val DEFAULT_TOKEN = ""
    }

    // --- Pairing ---
    suspend fun initPINPairing(uuid: String, deviceName: String, platform: String = "android"): JsonObject
    suspend fun initQRPairing(uuid: String, deviceName: String, platform: String = "android"): JsonObject
    suspend fun checkPairingStatus(pairingSessionId: String): JsonObject

    // --- Check ---
    suspend fun check(
        userId: Long, pairId: Long, pairToken: String,
        childId: Long, activities: Map<Int, Int>,
        tz: String, log: Boolean = true
    ): CheckResult

    // --- Updates ---
    suspend fun getUpdates(
        userId: Long, pairId: Long, pairToken: String,
        timestampMillis: Long? = null
    ): JsonObject

    // --- Requests ---
    suspend fun createRequest(
        userId: Long, pairId: Long, pairToken: String,
        childId: Long, duration: Int, activity: Int, message: String? = null
    ): RequestResult

    suspend fun getRequestStatus(requestId: String, statusSecret: String): RequestStatus

    // --- Feedback ---
    suspend fun submitFeedback(
        userId: Long, pairId: Long, pairToken: String,
        childId: Long?, vid: Int?, category: String,
        message: String, deviceContext: DeviceContext?
    ): FeedbackResult

    suspend fun loadFeedback(userId: Long, pairId: Long, pairToken: String): JsonObject

    suspend fun feedbackReply(
        userId: Long, pairId: Long, pairToken: String,
        discussionId: String, message: String
    ): FeedbackReplyResult

    // --- Usage ---
    suspend fun logUsage(
        userId: Long, pairId: Long, pairToken: String,
        childId: Long, activities: Map<Int, Int>
    ): JsonObject

    // --- Internal ---
    internal suspend fun fetch(path: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap()): String
}
```

**Implementation notes**:
- All methods are `suspend` functions, executing OkHttp calls via `withContext(Dispatchers.IO)`.
- Timeout is applied via `OkHttpClient.Builder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS)`.
- HTTP errors throw `Allow2Error.ApiError`; 401 specifically throws `Allow2Error.Unpaired`.
- Network errors (IOException) throw `Allow2Error.NetworkError`.
- JSON parsing failures throw `Allow2Error.ParseError`.
- The `fetch()` method is a private helper analogous to `_fetch()` in the Node SDK.

### 6.2 Allow2Daemon.kt

**Purpose**: Main orchestrator. Manages full device lifecycle (state machine).

**Node equivalent**: `daemon.js` (769 lines)

```kotlin
class Allow2Daemon(
    val deviceName: String = "Allow2 Device",
    val activities: List<Activity>,
    val credentialBackend: CredentialBackend,
    val childResolver: ChildResolver,
    val checkIntervalSeconds: Int = 60,
    val gracePeriodSeconds: Int = 300,
    val hardLockTimeoutSeconds: Int = 300,
    val warningThresholds: List<WarningThreshold>? = null,
    apiUrl: String? = null,
    vid: Int? = null,
    token: String? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {

    // --- Public state (read-only) ---
    val state: Allow2State                          // current state
    val api: Allow2Api                              // for advanced usage
    val credentials: Credentials?                   // current credentials
    val childId: Long?                              // currently selected child
    val running: Boolean
    val paired: Boolean
    val isParentMode: Boolean

    // --- Event streams ---
    val events: SharedFlow<Allow2Event>
    val warnings: Flow<Allow2Event.Warning>
    val stateChanges: Flow<Allow2State>

    // --- Listener management ---
    fun addListener(listener: Allow2Listener): Closeable
    fun removeListener(listener: Allow2Listener)

    // --- Lifecycle ---
    suspend fun start()                              // Load credentials, begin enforcement or wait
    fun stop()                                       // Stop check loop, pairing wizard, clean up
    suspend fun openApp()                            // Start pairing if unpaired, else emit status
    fun closeApp()                                   // Stop pairing wizard if running

    // --- Child management ---
    suspend fun selectChild(childId: Long, name: String? = null)
    fun enterParentMode()
    fun sessionTimeout()
    fun childPinFailed(childId: Long, attemptsRemaining: Int)

    // --- Pairing ---
    suspend fun onPairingComplete(credentials: Credentials)   // External pairing completion

    // --- Requests ---
    suspend fun requestMoreTime(params: RequestParams): RequestResult
    suspend fun pollRequestStatus(requestId: String, statusSecret: String): RequestStatus

    // --- Feedback ---
    val canSubmitFeedback: Boolean
    suspend fun submitFeedback(params: FeedbackParams): FeedbackResult
    suspend fun loadDeviceFeedback(): JsonObject
    suspend fun replyToFeedback(discussionId: String, message: String): FeedbackReplyResult

    // --- Internal ---
    internal fun emit(event: Allow2Event)
    private suspend fun startPairing()
    private suspend fun onPaired(credentials: Credentials)
    private suspend fun beginEnforcement()
    private suspend fun resolveChild()
    private fun startChecker()
    private fun startHeartbeat()
    private fun stopHeartbeat()
    private fun updateLastUsed(childId: Long)
}
```

**Key implementation details**:

- **CoroutineScope**: The daemon owns a `SupervisorJob`-backed scope. All internal coroutines (check loop, heartbeat, pairing polls) are launched within this scope. `stop()` cancels the scope's job.
- **State machine**: Transitions are guarded. Invalid transitions are no-ops (same as Node SDK).
- **Heartbeat**: When paired but no child selected, a 60s interval coroutine calls `getUpdates` to detect 401 and refresh children. Cancels when checker starts.
- **Thread safety**: `state`, `credentials`, `childId` are backed by `AtomicReference` or use `Mutex` for compound read-write operations. The check loop runs on `Dispatchers.IO`; events dispatch on the caller-specified dispatcher.

### 6.3 Allow2Checker.kt

**Purpose**: Periodic check loop, per-activity state tracking, soft-lock/hard-lock transitions.

**Node equivalent**: `checker.js` (296 lines)

```kotlin
internal class Allow2Checker(
    private val api: Allow2Api,
    private val emit: (Allow2Event) -> Unit,
    private val credentials: Credentials,
    private var childId: Long,
    private val activities: List<Activity>,
    private val checkIntervalMs: Long = 60_000,
    private val hardLockTimeoutMs: Long = 300_000,
    private val gracePeriodMs: Long = 300_000,
    private val warningThresholds: List<WarningThreshold>? = null,
    private val scope: CoroutineScope
) {
    companion object {
        const val SCREEN_TIME_ACTIVITY = 8
    }

    // --- Per-activity state ---
    // Map<activityId, ActivityState>
    private data class ActivityState(val allowed: Boolean, val remaining: Int)
    private val activityStates: MutableMap<Int, ActivityState>

    // --- Soft-lock state ---
    private var softLocked: Boolean
    private var softLockJob: Job?

    // --- Offline state ---
    private var offlineSince: Long?
    private var offlineGraceEmitted: Boolean

    // --- Warning scheduler (composed) ---
    private val warnings: Allow2Warnings

    // --- Control ---
    private var job: Job?

    fun start()                                      // Launch check loop coroutine
    fun stop()                                       // Cancel job, cancel soft-lock timer
    fun onTimeExtended(activityId: Int)              // Reset warnings, cancel soft-lock if active
    fun getRemaining(): Map<Int, ActivityState>?     // Snapshot of all activity states
    fun reset(childId: Long)                         // Clear all state for new child

    // --- Internal ---
    private suspend fun runCheckLoop()               // delay-based loop (not Timer)
    private suspend fun doCheck()                    // API call + processResult
    private fun processResult(result: CheckResult)   // State transitions, emit events
    private fun triggerSoftLock(reason: String)       // Emit soft-lock, start hard-lock countdown
    private fun handleError(error: Throwable)        // 401 → unpaired, network → offline handling
}
```

**Implementation notes**:
- The check loop uses `while(isActive) { doCheck(); delay(checkIntervalMs) }` inside a coroutine, not `Timer`/`setInterval`. This gives automatic cancellation via structured concurrency.
- Soft-lock countdown uses `launch { delay(hardLockTimeoutMs); emit(HardLock) }` stored as a `Job` for cancellation.
- Timezone is obtained via `java.time.ZoneId.systemDefault().id`.

### 6.4 Allow2ChildShield.kt

**Purpose**: PIN verification, progressive lockout, session management.

**Node equivalent**: `child-shield.js` (411 lines)

```kotlin
class Allow2ChildShield(
    children: List<Child>,
    val verificationLevel: VerificationLevel = VerificationLevel.PIN,
    val sessionTimeoutMs: Long = 300_000,
    private val scope: CoroutineScope
) {

    enum class VerificationLevel { HONOUR, PIN, PARENT_ONLY }

    // --- State ---
    val currentChild: Child?
    val isParentMode: Boolean

    // --- Events (via SharedFlow, same pattern as daemon) ---
    val events: SharedFlow<Allow2Event>

    // --- Child selection ---
    fun selectChild(childId: Long, pin: String? = null): Boolean
    fun selectParent(pin: String): Boolean
    fun clearSelection()

    // --- Session ---
    fun recordActivity()                             // Reset session timer
    fun updateChildren(children: List<Child>)        // Refresh list, preserve selection
    fun getChildren(): List<Child>                   // Safe copy (no PINs)
    fun destroy()                                    // Cancel all coroutines

    // --- Internal ---
    private fun hashPin(pin: String, salt: String): String    // SHA-256(pin+salt) as hex
    private fun safeCompare(a: String, b: String): Boolean    // MessageDigest.isEqual
    private fun isLockedOut(key: String): Boolean
    private fun recordFailedAttempt(key: String)
    private fun clearAttempts(key: String)
    private fun activateChild(child: Child)
    private fun enterParentMode()
    private fun resetSessionTimer()                  // launch { delay; onSessionTimeout() }
}
```

**PIN hashing**: `MessageDigest.getInstance("SHA-256")` with `(pin + salt).toByteArray()`, output as lowercase hex via `ByteArray.toHex()` (Kotlin stdlib or manual).

**Constant-time comparison**: `java.security.MessageDigest.isEqual(a, b)` -- this is the JVM equivalent of Node's `timingSafeEqual`.

**Session timer**: A coroutine `Job` with `delay(sessionTimeoutMs)`. Cancelled and relaunched on `recordActivity()`.

### 6.5 Allow2Pairing.kt

**Purpose**: QR/PIN pairing flow. Manages API session creation and polling for parent confirmation.

**Node equivalent**: `pairing.js` (698 lines, including HTML templates)

```kotlin
class Allow2Pairing(
    private val api: Allow2Api,
    private val credentialBackend: CredentialBackend,
    private val deviceName: String = "Allow2 Device",
    private var uuid: String? = null,
    private val scope: CoroutineScope
) {

    // --- State ---
    val pin: String?
    val qrUrl: String?
    val sessionId: String?
    val connected: Boolean
    val paired: Boolean

    // --- Events ---
    val events: SharedFlow<Allow2Event>

    // --- Lifecycle ---
    suspend fun start(): PairingInfo                 // Init session, start polling
    fun stop()                                       // Cancel all coroutines

    // --- External completion ---
    suspend fun completePairing(data: Credentials): Credentials

    // --- Internal ---
    private suspend fun loadOrCreateUuid(): String
    private fun startPolling()                       // coroutine: poll every 5s, max 30min
    private fun startInitRetry()                     // coroutine: retry init every 5s if API unreachable
}
```

**Key difference from Node SDK**: No Express server. The Kotlin SDK does not serve a web UI page. On Android, the PIN/QR code is displayed by the integrating app's own UI. On desktop, the integrating app is responsible for displaying the PIN. The `PairingInfo` data class provides all the data needed.

### 6.6 Allow2Warnings.kt

**Purpose**: Per-activity warning threshold tracker. Fire-once-per-level semantics.

**Node equivalent**: `warnings.js` (87 lines)

```kotlin
data class WarningThreshold(
    val remainingSeconds: Int,
    val level: WarningLevel
)

internal class Allow2Warnings(
    private val emit: (Allow2Event) -> Unit,
    thresholds: List<WarningThreshold>? = null
) {

    companion object {
        val DEFAULT_THRESHOLDS = listOf(
            WarningThreshold(900, WarningLevel.INFO),       // 15 min
            WarningThreshold(300, WarningLevel.URGENT),     // 5 min
            WarningThreshold(60, WarningLevel.FINAL),       // 1 min
            WarningThreshold(30, WarningLevel.COUNTDOWN)    // 30 sec
        )
    }

    // Map<activityId, Set<WarningLevel>>
    private val fired: MutableMap<Int, MutableSet<WarningLevel>>

    fun update(activities: Map<Int, Int>)             // activityId → remaining seconds
    fun resetActivity(activityId: Int)
    fun resetAll()
}
```

This is a direct port. No coroutines needed -- it's purely synchronous state tracking.

### 6.7 Allow2Offline.kt

**Purpose**: Cache last successful check result. Grace period enforcement.

**Node equivalent**: `offline.js` (133 lines)

```kotlin
class Allow2Offline(
    val gracePeriodSeconds: Int = 300,
    private val cachePath: String = defaultCachePath()   // ~/.allow2/cache.json or app-specific
) {

    companion object {
        fun defaultCachePath(): String                   // Platform-specific default
    }

    // --- Cache ---
    suspend fun cacheResult(checkResult: CheckResult)
    suspend fun getCachedResult(): CheckResult?
    suspend fun getGraceElapsed(): Long                  // seconds since last successful check
    suspend fun isInGracePeriod(): Boolean
    suspend fun shouldDeny(): Boolean

    // --- Internal ---
    private var cached: CachedCheck?                     // { result, timestampMs }
    private var loaded: Boolean
    private suspend fun writeDisk(data: CachedCheck)
    private suspend fun loadDisk()
}

@Serializable
internal data class CachedCheck(
    val result: CheckResult,
    val timestamp: Long
)
```

**Platform-specific cache path**:
- JVM desktop: `System.getProperty("user.home") + "/.allow2/cache.json"`
- Android: Provided by `Allow2Initializer` via `context.filesDir.resolve("allow2/cache.json")`

### 6.8 Allow2Request.kt

**Purpose**: Request More Time flow. Create request + poll for approval/denial.

**Node equivalent**: `request.js` (123 lines)

```kotlin
class Allow2Request(
    private val api: Allow2Api,
    private val pollIntervalMs: Long = 5_000,
    private val timeoutMs: Long = 300_000,
    private val scope: CoroutineScope
) {

    val events: SharedFlow<Allow2Event>

    suspend fun createRequest(
        userId: Long, pairId: Long, pairToken: String,
        childId: Long, duration: Int, activity: Int, message: String? = null
    ): RequestResult

    fun startPolling(requestId: String, statusSecret: String)
    fun stopPolling()

    // --- Internal ---
    private var pollingJob: Job?
    private var timeoutJob: Job?
}
```

Polling is a coroutine: `while(isActive) { delay(pollIntervalMs); checkStatus(); }` with a parallel timeout coroutine.

### 6.9 Allow2Updates.kt

**Purpose**: Delta polling for getUpdates. Emits granular events for extensions, day type changes, quota updates, bans.

**Node equivalent**: `updates.js` (179 lines)

```kotlin
internal class Allow2Updates(
    private val api: Allow2Api,
    private val emit: (Allow2Event) -> Unit,
    private val pollIntervalMs: Long = 30_000,
    private val scope: CoroutineScope
) {

    private var lastTimestamp: Long? = null
    private var pollingJob: Job? = null

    fun start(credentials: Credentials)
    fun stop()

    // --- Internal ---
    private suspend fun poll()
    private fun processUpdates(result: JsonObject)   // Emit Extension, DayTypeChanged, etc.
    private fun handleError(error: Throwable)        // 401 → unpaired
}
```

### 6.10 Allow2Feedback.kt

**Purpose**: Feedback submission, loading, and reply functionality. Extracted from daemon.js for clean separation.

**Node equivalent**: Inline in `daemon.js` (lines 369-522) + `api.js` feedback methods

```kotlin
class Allow2Feedback(
    private val api: Allow2Api
) {

    companion object {
        val VALID_CATEGORIES = FeedbackCategory.values().toList()

        fun categoryToLabel(category: FeedbackCategory): String
    }

    suspend fun submit(
        credentials: Credentials,
        childId: Long?,
        category: FeedbackCategory,
        message: String,
        deviceContext: DeviceContext? = null
    ): FeedbackResult

    suspend fun load(credentials: Credentials): JsonObject

    suspend fun reply(
        credentials: Credentials,
        discussionId: String,
        message: String
    ): FeedbackReplyResult

    fun canSubmit(
        state: Allow2State,
        credentials: Credentials?,
        childId: Long?
    ): Boolean
}
```

### 6.11 credentials/CredentialBackend.kt

**Purpose**: Interface for pluggable credential storage.

**Node equivalent**: `credentials/index.js`

```kotlin
interface CredentialBackend {
    suspend fun store(credentials: Credentials)
    suspend fun load(): Credentials?
    suspend fun clear()
    suspend fun loadLastUsed(): Map<String, String>      // childId → ISO timestamp
    suspend fun updateLastUsed(childId: Long)
}
```

### 6.12 credentials/PlaintextBackend.kt

**Purpose**: JSON file credential storage with restrictive permissions.

**Node equivalent**: `credentials/plaintext.js` (97 lines)

```kotlin
class PlaintextBackend(
    private val path: String = defaultPath()
) : CredentialBackend {

    companion object {
        fun defaultPath(): String                        // ~/.allow2/credentials.json
    }

    override suspend fun store(credentials: Credentials)
    override suspend fun load(): Credentials?
    override suspend fun clear()
    override suspend fun loadLastUsed(): Map<String, String>
    override suspend fun updateLastUsed(childId: Long)
}
```

**Implementation**: Uses `java.nio.file.Files` with `PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))` on POSIX systems. On non-POSIX (Windows), sets `File.setReadable(false, false); File.setReadable(true, true)`.

### 6.13 childresolver/ChildResolver.kt

**Purpose**: Interface for automatic child resolution.

**Node equivalent**: `child-resolver/` directory concept

```kotlin
interface ChildResolver {
    /**
     * Attempt automatic child resolution.
     * Returns a match or null (triggering interactive selection).
     */
    suspend fun resolve(children: List<Child>): ChildMatch?
}

data class ChildMatch(
    val childId: Long,
    val childName: String?
)
```

### 6.14 childresolver/SelectorResolver.kt

**Purpose**: Always returns null -- for shared devices requiring interactive selection.

**Node equivalent**: `child-resolver/selector.js`

```kotlin
class SelectorResolver : ChildResolver {
    override suspend fun resolve(children: List<Child>): ChildMatch? = null
}
```

---

## 7. Android Integration Module (`allow2-android`)

### 7.1 AndroidCredentialBackend.kt

Wraps `EncryptedSharedPreferences` from AndroidX Security Crypto.

```kotlin
class AndroidCredentialBackend(
    private val context: Context,
    private val fileName: String = "allow2_credentials"
) : CredentialBackend {

    // Uses MasterKey.Builder(context)
    //   .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
    //   .build()
    // with EncryptedSharedPreferences.create()

    override suspend fun store(credentials: Credentials)   // serialize to JSON, store in prefs
    override suspend fun load(): Credentials?               // read from prefs, deserialize
    override suspend fun clear()                            // prefs.edit().clear().apply()
    override suspend fun loadLastUsed(): Map<String, String>
    override suspend fun updateLastUsed(childId: Long)
}
```

### 7.2 AndroidChildResolver.kt

Maps no automatic child resolution on Android (shared devices). This is just `SelectorResolver` re-exported for discoverability.

```kotlin
class AndroidChildResolver : ChildResolver {
    override suspend fun resolve(children: List<Child>): ChildMatch? = null
}
```

Note: A future enhancement could map Android user profiles to children on multi-user Android devices (tablets).

### 7.3 Allow2Service.kt

A foreground service wrapper for long-running enforcement. Android requires a foreground notification for persistent background work.

```kotlin
class Allow2Service : LifecycleService() {

    companion object {
        fun start(context: Context, config: Allow2Config)
        fun stop(context: Context)
    }

    // Creates and manages the Allow2Daemon instance
    // Runs as a foreground service with notification
    // Handles service lifecycle (onCreate, onStartCommand, onDestroy)
    // Exposes daemon via binder for activity binding
}

data class Allow2Config(
    val deviceName: String,
    val activities: List<Activity>,
    val checkIntervalSeconds: Int = 60,
    val gracePeriodSeconds: Int = 300,
    val hardLockTimeoutSeconds: Int = 300
) : Parcelable
```

### 7.4 NetworkObserver.kt

Monitors network connectivity changes via `ConnectivityManager.NetworkCallback`. Triggers immediate check when connectivity is restored after an offline period.

```kotlin
internal class NetworkObserver(
    private val context: Context,
    private val onConnected: () -> Unit,
    private val onDisconnected: () -> Unit
) {
    fun register()
    fun unregister()
}
```

### 7.5 Allow2Initializer.kt

Uses AndroidX App Startup (`ContentProvider`-based) to auto-initialize the SDK with the application context, without requiring the consumer to call an init method.

```kotlin
class Allow2Initializer : Initializer<Unit> {
    override fun create(context: Context) {
        Allow2Android.init(context.applicationContext)
    }
    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}

object Allow2Android {
    internal lateinit var appContext: Context
    internal fun init(context: Context) { appContext = context }

    /** Convenience builder for Android consumers. */
    fun createDaemon(
        deviceName: String,
        activities: List<Activity>,
        config: (Allow2Daemon.Builder.() -> Unit)? = null
    ): Allow2Daemon
}
```

---

## 8. Gradle Build Configuration

### 8.1 Root `build.gradle.kts`

```kotlin
plugins {
    kotlin("jvm") version libs.versions.kotlin apply false
    kotlin("plugin.serialization") version libs.versions.kotlin apply false
    id("com.android.library") version "8.2.0" apply false
}
```

### 8.2 `allow2-sdk/build.gradle.kts`

```kotlin
plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `maven-publish`
    signing
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(kotlin("test"))
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            groupId = "com.allow2"
            artifactId = "allow2-sdk"
            version = "2.0.0-alpha.1"
            from(components["java"])

            pom {
                name.set("Allow2 SDK")
                description.set("Allow2 Parental Freedom SDK for JVM and Android")
                url.set("https://developer.allow2.com")
                licenses {
                    license {
                        name.set("MIT")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
            }
        }
    }
    repositories {
        maven {
            name = "sonatype"
            url = uri("https://s01.oss.sonatype.org/service/local/staging/deploy/maven2/")
        }
    }
}
```

### 8.3 `allow2-android/build.gradle.kts`

```kotlin
plugins {
    id("com.android.library")
    kotlin("android")
    kotlin("plugin.serialization")
    `maven-publish`
}

android {
    namespace = "com.allow2.android"
    compileSdk = 34
    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":allow2-sdk"))
    implementation(libs.kotlinx.coroutines.core)
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.lifecycle:lifecycle-service:2.7.0")
    implementation("androidx.startup:startup-runtime:1.1.1")

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
}

publishing {
    publications {
        create<MavenPublication>("release") {
            groupId = "com.allow2"
            artifactId = "allow2-android"
            version = "2.0.0-alpha.1"
            afterEvaluate { from(components["release"]) }
        }
    }
}
```

---

## 9. Concurrency Model

### 9.1 CoroutineScope Strategy

```
Allow2Daemon
  └── scope: CoroutineScope(SupervisorJob() + Dispatchers.Default)
       ├── checkerJob (launched in scope)
       │    └── while(isActive) { doCheck(); delay(60s) }
       ├── heartbeatJob (launched in scope)
       │    └── while(isActive) { delay(60s); getUpdates() }
       ├── pairingJob (launched in scope)
       │    └── initSession() + while(isActive) { delay(5s); checkStatus() }
       └── softLockJob (launched in scope)
            └── delay(300s); emit(HardLock)
```

- **SupervisorJob**: Failure in one child job (e.g., a single check throws) does not cancel siblings.
- **Structured concurrency**: `daemon.stop()` cancels the scope's job, which cascades to all child jobs. No leaked timers.
- **Dispatcher injection**: The `scope` parameter defaults to `Dispatchers.Default` but can be overridden (e.g., `Dispatchers.Main` on Android, `TestCoroutineDispatcher` in tests).

### 9.2 Thread Safety

| State | Mechanism |
|-------|-----------|
| `_state` | `AtomicReference<Allow2State>` with CAS |
| `_credentials` | `AtomicReference<Credentials?>` |
| `_childId` | `AtomicReference<Long?>` |
| `activityStates` (Checker) | Accessed only from check loop coroutine (single-writer) |
| `_fired` (Warnings) | Accessed only from check loop coroutine |
| `listeners` list | `CopyOnWriteArrayList<Allow2Listener>` |
| Flow emission | `MutableSharedFlow` is thread-safe by design |

---

## 10. Testing Strategy

### 10.1 Test Architecture

```
tests/
├── unit/
│   ├── Allow2ApiTest.kt           # MockWebServer for HTTP
│   ├── Allow2CheckerTest.kt       # Fake API, verify state transitions
│   ├── Allow2ChildShieldTest.kt   # PIN hashing, lockout, session timeout
│   ├── Allow2WarningsTest.kt      # Threshold crossing, fire-once
│   ├── Allow2OfflineTest.kt       # Grace period, disk cache
│   ├── Allow2PairingTest.kt       # Poll loop, completion
│   ├── Allow2RequestTest.kt       # Create + poll + approve/deny
│   ├── Allow2DaemonTest.kt        # Full lifecycle state machine
│   └── Allow2FeedbackTest.kt      # Submit/load/reply, canSubmit logic
├── integration/
│   └── Allow2DaemonIntegrationTest.kt  # End-to-end with MockWebServer
└── testutil/
    ├── FakeApi.kt                 # In-memory API that returns canned responses
    ├── FakeCredentialBackend.kt   # In-memory credential store
    └── TestDispatchers.kt         # StandardTestDispatcher injection
```

### 10.2 Key Test Scenarios

**Allow2CheckerTest**:
- Check returns all allowed -> no events emitted
- Activity transitions allowed -> blocked -> emits `ActivityBlocked`
- Screen Time (8) exhausted -> emits `SoftLock`
- Soft-lock timeout expires -> emits `HardLock`
- Activity unblocked while soft-locked -> emits `Unlock`, cancels hard-lock timer
- `onTimeExtended()` resets warnings and cancels soft-lock
- Network error within grace -> emits `OfflineGrace`
- Network error past grace -> emits `OfflineDeny`
- HTTP 401 -> emits `Unpaired`, stops loop

**Allow2ChildShieldTest**:
- Correct PIN -> child selected, session timer started
- Wrong PIN -> `PinFailed` event, attempt counter incremented
- 5 wrong PINs -> lockout for 300s, `LockedOut` event
- Lockout expires -> attempts reset, can try again
- Session timeout fires after inactivity -> `SessionTimeout` event
- `recordActivity()` resets session timer
- `updateChildren()` preserves selection if child still exists
- Constant-time comparison is used (verify via `MessageDigest.isEqual`)

**Allow2DaemonTest (state machine)**:
- Start with no credentials -> state = UNPAIRED
- Start with valid credentials -> state = PAIRED -> resolves child -> ENFORCING
- `openApp()` when UNPAIRED -> state = PAIRING
- Pairing completes -> state = PAIRED -> ENFORCING
- `enterParentMode()` -> state = PARENT, checker stopped
- `sessionTimeout()` -> state = PAIRED, childId null
- HTTP 401 during check -> state = UNPAIRED, credentials cleared
- `stop()` -> running = false, all jobs cancelled

**Allow2WarningsTest**:
- Remaining = 899s (just under 900) -> fires INFO
- Same activity, remaining = 299s -> fires URGENT (INFO not re-fired)
- `resetActivity()` clears fired set, next check re-evaluates
- `resetAll()` clears everything

### 10.3 Test Tooling

- **kotlinx-coroutines-test**: `runTest {}`, `StandardTestDispatcher`, `advanceTimeBy()` for timer-dependent tests (soft-lock timeout, check interval, session timeout).
- **Turbine**: `events.test { awaitItem(); cancelAndConsumeRemainingEvents() }` for Flow assertion.
- **MockWebServer**: Verify exact HTTP request bodies, simulate 401, timeouts, malformed JSON.
- **MockK**: Mock `CredentialBackend`, `ChildResolver` interfaces.

---

## 11. Usage Examples

### 11.1 Android App (Kotlin)

```kotlin
class MyApp : Application() {
    lateinit var daemon: Allow2Daemon

    override fun onCreate() {
        super.onCreate()

        daemon = Allow2Android.createDaemon(
            deviceName = "Family Tablet",
            activities = listOf(Activity(1), Activity(3), Activity(8))
        )

        lifecycleScope.launch {
            daemon.events.collect { event ->
                when (event) {
                    is Allow2Event.PairingRequired -> {
                        // Show PIN: event.info.pin
                        // Show QR: event.info.qrUrl
                    }
                    is Allow2Event.ChildSelectRequired -> {
                        // Show child selector with event.children
                    }
                    is Allow2Event.SoftLock -> {
                        // Show lock screen overlay
                    }
                    is Allow2Event.Warning -> {
                        // Show notification/banner
                    }
                    is Allow2Event.Unpaired -> {
                        // Device was released, show pairing screen
                    }
                    else -> {}
                }
            }
        }

        lifecycleScope.launch { daemon.start() }
    }
}

// In Activity, after user selects a child:
daemon.selectChild(childId = 42, name = "Emma")

// Request more time:
val result = daemon.requestMoreTime(
    RequestParams(duration = 15, activity = 3, message = "Can I have 15 more minutes of gaming?")
)
```

### 11.2 Minecraft Mod (Java, JVM Desktop)

```java
public class Allow2Mod {
    private Allow2Daemon daemon;

    public void onEnable() {
        CredentialBackend backend = new PlaintextBackend();
        ChildResolver resolver = new SelectorResolver();

        daemon = new Allow2Daemon(
            /* deviceName */ "Minecraft Server",
            /* activities */ List.of(new Activity(3)),  // Gaming
            /* credentialBackend */ backend,
            /* childResolver */ resolver,
            /* checkIntervalSeconds */ 60,
            /* gracePeriodSeconds */ 300,
            /* hardLockTimeoutSeconds */ 300,
            /* warningThresholds */ null,
            /* apiUrl */ null,
            /* vid */ null,
            /* token */ null,
            /* scope */ GlobalScope.INSTANCE  // or custom scope
        );

        // Java callback interface
        daemon.addListener(new Allow2Listener() {
            @Override
            public void onSoftLock(@NotNull String reason) {
                // Kick player from server or show warning
                getServer().getPlayer("Emma").kickPlayer("Screen time is up!");
            }

            @Override
            public void onWarning(@NotNull Warning warning) {
                getServer().getPlayer("Emma").sendMessage(
                    "You have " + warning.getRemaining() + "s remaining"
                );
            }

            @Override
            public void onChildSelectRequired(@NotNull List<Child> children) {
                // Map Minecraft player name to child
            }
        });

        // Start on IO thread
        CompletableFuture.runAsync(() -> {
            try {
                BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, cont) ->
                    daemon.start(cont)
                );
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
    }

    public void onDisable() {
        daemon.stop();
    }
}
```

### 11.3 Desktop Java App (Kotlin)

```kotlin
fun main() = runBlocking {
    val daemon = Allow2Daemon(
        deviceName = "Living Room PC",
        activities = listOf(Activity(1), Activity(8)),
        credentialBackend = PlaintextBackend(),
        childResolver = SelectorResolver()
    )

    // Collect events in a coroutine
    launch {
        daemon.events.collect { event ->
            when (event) {
                is Allow2Event.PairingRequired -> {
                    println("Please enter PIN ${event.info.pin} in the Allow2 app")
                    println("Or scan QR: ${event.info.qrUrl}")
                }
                is Allow2Event.ChildSelectRequired -> {
                    println("Select a child:")
                    event.children.forEachIndexed { i, c -> println("  ${i+1}. ${c.name}") }
                    // Read selection from stdin, call daemon.selectChild(...)
                }
                is Allow2Event.SoftLock -> {
                    println("TIME'S UP! Save your work.")
                }
                is Allow2Event.HardLock -> {
                    println("Session locked.")
                    // Lock the desktop, kill processes, etc.
                }
                is Allow2Event.Warning -> {
                    val w = event.warning
                    println("[${w.level}] ${w.remaining}s remaining for activity ${w.activityId}")
                }
                else -> {}
            }
        }
    }

    daemon.start()

    // Keep running until interrupted
    awaitCancellation()
}
```

---

## 12. Node SDK v2 Parity Checklist

Every feature in the Node SDK must have a corresponding Kotlin implementation:

| Node SDK Feature | Kotlin File | Status |
|-----------------|-------------|--------|
| State machine (5 states) | `Allow2Daemon.kt` | Designed |
| EventEmitter events (24 event types) | `Allow2Event` sealed class | Designed |
| Check loop with per-activity tracking | `Allow2Checker.kt` | Designed |
| Screen Time (8) as master switch | `Allow2Checker.kt` | Designed |
| Soft-lock -> hard-lock timeout | `Allow2Checker.kt` | Designed |
| Warning scheduler (4 levels, fire-once) | `Allow2Warnings.kt` | Designed |
| PIN verification (SHA-256+salt) | `Allow2ChildShield.kt` | Designed |
| Constant-time PIN comparison | `Allow2ChildShield.kt` | Designed |
| Progressive lockout (5 attempts, 5min) | `Allow2ChildShield.kt` | Designed |
| Session timeout on inactivity | `Allow2ChildShield.kt` | Designed |
| QR/PIN pairing flow | `Allow2Pairing.kt` | Designed |
| Pairing poll (5s, max 30min) | `Allow2Pairing.kt` | Designed |
| API reconnect retry on init failure | `Allow2Pairing.kt` | Designed |
| Connection status tracking | `Allow2Pairing.kt` | Designed |
| Offline cache (memory + disk) | `Allow2Offline.kt` | Designed |
| Grace period (default 300s) | `Allow2Checker.kt` + `Allow2Offline.kt` | Designed |
| Deny-by-default after grace | `Allow2Checker.kt` | Designed |
| Request More Time + poll | `Allow2Request.kt` | Designed |
| Request timeout (5min default) | `Allow2Request.kt` | Designed |
| getUpdates delta polling | `Allow2Updates.kt` | Designed |
| Extension/dayType/quota/ban events | `Allow2Updates.kt` | Designed |
| Feedback submit/load/reply | `Allow2Feedback.kt` | Designed |
| canSubmitFeedback logic | `Allow2Feedback.kt` | Designed |
| feedbackDeviceAuth (userId+pairId+pairToken) | `Allow2Api.kt` | Designed |
| HTTP 401 -> unpaired, clear credentials | `Allow2Checker.kt` + `Allow2Daemon.kt` | Designed |
| Heartbeat when paired, no child selected | `Allow2Daemon.kt` | Designed |
| Pluggable credential backends | `CredentialBackend` interface | Designed |
| Plaintext JSON file backend | `PlaintextBackend.kt` | Designed |
| Pluggable child resolvers | `ChildResolver` interface | Designed |
| Selector resolver (always null) | `SelectorResolver.kt` | Designed |
| VID/Token env var override | `Allow2Api.kt` | Designed |
| onTimeExtended (warning + lock reset) | `Allow2Checker.kt` | Designed |
| Child lastUsedAt tracking + sorting | `Allow2Daemon.kt` + `CredentialBackend` | Designed |
| `openApp()` / `closeApp()` lifecycle | `Allow2Daemon.kt` | Designed |
| `onPairingComplete()` external hook | `Allow2Daemon.kt` | Designed |
| Usage logging | `Allow2Api.logUsage()` | Designed |

### Features NOT ported (intentional):

| Node Feature | Reason |
|-------------|--------|
| Express web server (pairing.js) | Android/desktop apps show PIN in their own UI |
| HTML page templates | No web UI needed |
| Linux username resolver | Android/JVM use different OS user mechanisms |
| `process.env` access | Replaced with `System.getenv()` |
| `node:crypto.randomUUID()` | Replaced with `java.util.UUID.randomUUID()` |

### Features ADDED (Kotlin-specific):

| Feature | Reason |
|---------|--------|
| `Allow2Listener` callback interface | Java interop (no Kotlin Flow in Java) |
| `Allow2Service` (foreground service) | Android requires foreground service for background work |
| `NetworkObserver` | Android connectivity monitoring |
| `Allow2Initializer` (App Startup) | Zero-config initialization on Android |
| `AndroidCredentialBackend` (EncryptedSharedPreferences) | Encrypted at-rest credential storage |
| `Allow2Config` Parcelable | Service intent configuration |
| Sealed `Allow2Error` hierarchy | Type-safe error handling vs Node's untyped errors |
| `Allow2Event` sealed class | Type-safe events vs Node's string-keyed events |

---

## 13. Publishing to Maven Central

### Coordinates

```
com.allow2:allow2-sdk:2.0.0-alpha.1          # JVM core
com.allow2:allow2-android:2.0.0-alpha.1      # Android integration
```

### Consumer dependency

```kotlin
// Android app
dependencies {
    implementation("com.allow2:allow2-android:2.0.0-alpha.1")
}

// Desktop JVM / Minecraft mod
dependencies {
    implementation("com.allow2:allow2-sdk:2.0.0-alpha.1")
}
```

### ProGuard/R8 Rules (bundled in AAR)

```proguard
-keep class com.allow2.sdk.model.** { *; }
-keepclassmembers class com.allow2.sdk.model.** {
    <init>(...);
}
-keep class com.allow2.sdk.Allow2Daemon { *; }
-keep class com.allow2.sdk.Allow2Event$* { *; }
-keep class com.allow2.sdk.Allow2Listener { *; }
```

---

## 14. Migration Path

### For existing Allow2 Android integrations (v1 Java SDK)

The v1 Java SDK (if one existed) was callback-based. Migration:

1. Replace `Allow2.check()` callbacks with `daemon.events.filterIsInstance<SoftLock>()`.
2. Replace manual `Timer`-based check loops with `daemon.start()`.
3. Replace `SharedPreferences` credential storage with `AndroidCredentialBackend`.
4. All methods that were callback-based are now `suspend` functions or Flow-based.

---

## 15. Open Questions for Implementation

1. **Android minimum SDK**: API 26 (Android 8.0) is the floor. This covers 95%+ of active devices as of 2026. Confirm this is acceptable.

2. **OkHttp version pinning**: OkHttp 4.x requires Java 8+ minimum. OkHttp 5.x (alpha) uses Kotlin and may conflict with consumer projects. Recommend pinning to 4.12.x for stability.

3. **Pairing UI on Android**: The SDK provides `PairingInfo` (pin, qrUrl). The consuming app must render the UI. Should we provide a ready-made Compose or Fragment UI in `allow2-android`? (Recommend: NOT in v1, let consumers build their own UI. Provide a sample app instead.)

4. **Android TV specifics**: Android TV apps use Leanback library. The SDK does not depend on Leanback -- TV-specific UI is the consumer's responsibility. The SDK only needs to provide data (PairingInfo, events).

5. **Minecraft mod loader**: Fabric vs Forge have different lifecycle hooks. The SDK is loader-agnostic (pure JVM). The sample should show both.

---

## 16. Implementation Order

Recommended build order, each step producing a testable unit:

| Phase | Files | Depends On | Est. Lines |
|-------|-------|-----------|------------|
| 1 | `model/*` (all data classes) | Nothing | ~250 |
| 2 | `Allow2Api.kt` | models | ~300 |
| 3 | `Allow2Warnings.kt` | models | ~80 |
| 4 | `Allow2Offline.kt` | models | ~120 |
| 5 | `credentials/*` | models | ~150 |
| 6 | `childresolver/*` | models | ~50 |
| 7 | `Allow2ChildShield.kt` | models, events | ~350 |
| 8 | `Allow2Checker.kt` | Api, Warnings, models | ~280 |
| 9 | `Allow2Pairing.kt` | Api, credentials | ~200 |
| 10 | `Allow2Request.kt` | Api, models | ~100 |
| 11 | `Allow2Updates.kt` | Api, models | ~150 |
| 12 | `Allow2Feedback.kt` | Api, models | ~120 |
| 13 | `Allow2Daemon.kt` | All above | ~600 |
| 14 | `allow2-android/*` | allow2-sdk | ~400 |
| **Total** | | | **~3,150** |

---

## 17. Summary

This design achieves full functional parity with the Node.js SDK v2 while being idiomatic Kotlin. Key architectural wins over a naive port:

- **Sealed classes** for events and errors replace stringly-typed `emit('event-name')` with exhaustive `when` matching.
- **Structured concurrency** replaces `setInterval`/`setTimeout` with cancellable coroutine jobs -- no leaked timers.
- **Kotlin Flow** provides backpressure-aware event streams that integrate naturally with Android Lifecycle.
- **Two-module split** keeps the core SDK free of Android dependencies, enabling JVM desktop and Minecraft mod use.
- **EncryptedSharedPreferences** provides at-rest encryption that the Node SDK's plaintext JSON cannot match.
- **Java interop** via `Allow2Listener` callback interface ensures Minecraft mods and legacy Java apps can consume the SDK without Kotlin coroutine knowledge.
