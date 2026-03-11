# Allow2 SDK for Kotlin/JVM

[![Maven Central](https://img.shields.io/maven-central/v/com.allow2/allow2-sdk.svg?style=flat-square)](https://central.sonatype.com/artifact/com.allow2/allow2-sdk)
[![CI](https://img.shields.io/github/actions/workflow/status/Allow2/allow2kotlin/ci.yml?style=flat-square)](https://github.com/Allow2/allow2kotlin/actions)

Official Allow2 Parental Freedom SDK for Kotlin and JVM platforms.

| | |
|---|---|
| **Package** | `com.allow2:allow2-sdk` |
| **Targets** | JVM 17+, Android API 26+ |
| **Dependencies** | OkHttp 4.12, kotlinx-serialization 1.6, kotlinx-coroutines 1.8 |
| **Language** | Kotlin 1.9 (coroutines, sealed classes, SharedFlow) |

## Installation

### Gradle (Kotlin DSL)

```kotlin
dependencies {
    implementation("com.allow2:allow2-sdk:2.0.0-alpha.1")
}
```

### Gradle (Groovy)

```groovy
dependencies {
    implementation 'com.allow2:allow2-sdk:2.0.0-alpha.1'
}
```

### Maven

```xml
<dependency>
    <groupId>com.allow2</groupId>
    <artifactId>allow2-sdk</artifactId>
    <version>2.0.0-alpha.1</version>
</dependency>
```

## Quick Start

```kotlin
import com.allow2.sdk.*
import com.allow2.sdk.credentials.FileCredentialStore
import com.allow2.sdk.models.Activity

val daemon = Allow2Daemon(
    deviceName = "Living Room PC",
    activities = listOf(Activity(id = 1), Activity(id = 8)),  // Internet + Screen Time
    credentialStore = FileCredentialStore(),
    childResolver = object : ChildResolver {
        override suspend fun resolve(children: List<Child>): ChildMatch? = null  // interactive selection
    }
)

// Kotlin Flow-based event handling
launch {
    daemon.events.collect { event ->
        when (event) {
            is Allow2Event.PairingRequired -> println("Enter PIN: ${event.info.pin}")
            is Allow2Event.ChildSelectRequired -> println("Select child: ${event.children.map { it.name }}")
            is Allow2Event.Warning -> println("Warning: ${event.warning.level}, ${event.warning.remaining}s left")
            is Allow2Event.SoftLock -> println("Time is up!")
            else -> {}
        }
    }
}

// Or use the listener interface
daemon.addListener(object : Allow2Listener {
    override fun onPairingRequired(info: PairingInfo) { println("PIN: ${info.pin}") }
    override fun onSoftLock(reason: String) { println("Blocked: $reason") }
})

daemon.start()
daemon.openApp()  // triggers pairing if unpaired
```

## Modules

| Module | File | Purpose |
|--------|------|---------|
| **Allow2Daemon** | `Allow2Daemon.kt` | Main orchestrator managing the full device lifecycle |
| **Allow2Api** | `Allow2Api.kt` | OkHttp-based REST client for all Allow2 endpoints |
| **Allow2Pairing** | `Allow2Pairing.kt` | QR code and PIN code device pairing flows |
| **Allow2ChildShield** | `Allow2ChildShield.kt` | PIN hashing (SHA-256 + salt), rate limiting, session timeout |
| **Allow2Checker** | `Allow2Checker.kt` | Permission check loop with per-activity enforcement and stacking |
| **Allow2Warnings** | `Allow2Warnings.kt` | Configurable progressive warning scheduler |
| **Allow2Offline** | `Allow2Offline.kt` | Response cache, grace period, deny-by-default fallback |
| **Allow2Request** | `Allow2Request.kt` | Request flow (more time, day type change, ban lift) with polling |
| **Allow2Updates** | `Allow2Updates.kt` | Poll for children, quota, ban, and day type changes |
| **Allow2Feedback** | `Allow2Feedback.kt` | Submit/load/reply to feedback discussions |
| **Allow2Event** | `Allow2Event.kt` | Sealed class with 28 event types + Allow2State enum |
| **Credentials** | `credentials/` | `FileCredentialStore` default + pluggable `CredentialStore` interface |

## Permission Checks

```kotlin
// The check loop runs automatically once a child is selected.
// Listen via Flow:
launch {
    daemon.events.filterIsInstance<Allow2Event.CheckResult>().collect { event ->
        for ((id, activity) in event.activities) {
            println("$id: allowed=${activity.allowed}, remaining=${activity.remaining}s")
        }
        println("Today: ${event.dayTypeToday}, Tomorrow: ${event.dayTypeTomorrow}")
    }
}
```

## Request More Time

```kotlin
// Child requests 30 more minutes of gaming
val result = daemon.requestMoreTime(RequestParams(
    activity = 3,       // Gaming
    duration = 30,      // minutes
    message = "Can I please have more time? Almost done with this level."
))

// Poll until parent responds
val status = daemon.pollRequestStatus(result.requestId, result.statusSecret)

when (status.status) {
    "approved" -> println("Approved! ${status.duration} extra minutes.")
    "denied" -> println("Request denied.")
}
```

## Feedback

```kotlin
// Submit feedback
val result = daemon.submitFeedback(FeedbackParams(
    category = FeedbackCategory.NOT_WORKING,
    message = "The block screen appears even when time is remaining."
))

// Load feedback threads
val feedback = daemon.loadDeviceFeedback()

// Reply to a thread
daemon.replyToFeedback(result.discussionId, "This happens every Tuesday.")
```

## Warnings

The SDK fires progressive warnings as time runs out:

```
15 min -> 5 min -> 1 min -> 30 sec -> 10 sec -> BLOCKED
```

```kotlin
launch {
    daemon.warnings.collect { event ->
        showWarningBanner("${event.warning.remaining} seconds remaining")
    }
}
```

## Credential Storage

The SDK uses a pluggable `CredentialStore` interface. The default `FileCredentialStore` writes to `~/.allow2/credentials.json`.

For production, implement the interface with platform-specific secure storage:

```kotlin
class SecureCredentialStore : CredentialStore {
    override suspend fun load(): Credentials? {
        // Return stored credentials or null
    }
    override suspend fun store(credentials: Credentials) {
        // Persist credentials (Android Keystore, macOS Keychain, etc.)
    }
    override suspend fun clear() {
        // Remove stored credentials
    }
    override suspend fun loadLastUsed(): Map<String, String> = emptyMap()
    override suspend fun updateLastUsed(childId: Long) {}
}
```

## Target Platforms

| Platform | Notes |
|----------|-------|
| **Android** | API 26+ (Android 8.0+), Kotlin coroutines |
| **Desktop JVM** | Compose Desktop, JavaFX, Swing |
| **Server JVM** | Ktor, Spring Boot, Micronaut |
| **Kotlin Multiplatform** | JVM target (JS/Native targets planned) |

## Architecture

The SDK follows the Allow2 Device Operational Lifecycle:

1. **Pairing** (one-time) -- QR code or 6-digit PIN, parent never enters credentials on device
2. **Child Identification** (every session) -- OS account mapping, child selector with PIN, or verification via the child's Allow2 app (iOS/Android) or web portal
3. **Parent Access** -- parent verifies via their Allow2 app (iOS/Android), web portal, or locally with PIN for unrestricted mode
4. **Permission Checks** (continuous) -- POST to service URL every 30-60s with `log: true`
5. **Warnings & Countdowns** -- progressive alerts before blocking
6. **Requests** -- child requests changes (more time, day type change, ban lift), parent approves/denies from their phone (also works offline via voice codes)
7. **Feedback** -- bug reports and feature requests sent directly to you, the developer

Events are delivered via Kotlin SharedFlow (reactive) and an optional Allow2Listener callback interface (imperative). The daemon manages all state transitions through the Allow2State enum: `UNPAIRED -> PAIRING -> PAIRED -> ENFORCING | PARENT`.

Environment overrides via `ALLOW2_API_URL`, `ALLOW2_VID`, and `ALLOW2_TOKEN` environment variables.

## Offline Operation

Once a device is paired, Allow2 remains fully configurable even when the device is offline. The parent can still manage the child's limits, approve requests, and change settings from their Allow2 app or the web portal -- changes are synchronised the next time the device connects.

On the device side:

- **Cached permissions** -- the last successful check result is cached locally. During a configurable grace period (default 5 minutes), the device continues to enforce the cached result.
- **Deny-by-default** -- after the grace period expires without connectivity, all activities are blocked. This prevents children from bypassing controls by disabling Wi-Fi or enabling airplane mode.
- **Requests (offline)** -- children can still submit all request types (more time, day type change, ban lift) even when the device is offline. The request is presented to the parent via their app or a voice code that can be read over the phone. The parent approves or denies from their end, and the device applies the result when connectivity resumes (or immediately via a voice code response entered locally).
- **Automatic resync** -- when the device comes back online, it immediately fetches the latest permissions, processes any queued requests, and resumes normal check polling.

This means a paired device is never "unmanageable" -- the parent always has control, regardless of the device's network state.

## License

See [LICENSE](LICENSE) for details.
