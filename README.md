# Emby Kotlin Client Library

A Kotlin client library for controlling an Emby media server on the local network. Implements the Emby REST API and WebSocket protocol for automatic server discovery, authentication, session targeting, and full playback control.

## Architecture

```
emby-client/src/main/kotlin/com/emby/client/
├── model/
│   └── Models.kt              # Data models (sessions, playback, auth, discovery, etc.)
├── transport/
│   ├── EmbyHttpClient.kt      # HTTP REST transport (auth, commands, progress)
│   └── EmbyWebSocket.kt       # WebSocket transport (real-time events)
├── EmbyServerDiscovery.kt     # Multi-strategy network discovery
├── EmbyController.kt          # High-level controller state machine
├── Main.kt                    # Interactive CLI (auto-discovers by default)
└── Demo.kt                    # Non-interactive demo (auto-discovers)
```

### Layers

| Layer | Class | Purpose |
|-------|-------|---------|
| **Models** | `Models.kt` | Serializable data classes for all Emby API types + `DiscoveredServer` |
| **Discovery** | `EmbyServerDiscovery` | Multi-strategy server discovery: UDP broadcast, TCP scan + API probe, SSDP |
| **HTTP Transport** | `EmbyHttpClient` | REST calls: auth, session discovery, playstate commands, general commands, progress reporting |
| **WebSocket Transport** | `EmbyWebSocket` | Persistent WS connection for real-time server-pushed events |
| **Controller** | `EmbyController` | State machine managing the full lifecycle: discovery → auth → session targeting → playback control |

## Quick Start

### Zero-config auto-discovery

New users can start with zero configuration — the library automatically finds Emby servers on the local network:

```kotlin
// One-liner: discover, connect, authenticate, and control
val controller = EmbyServerDiscovery.discoverAndConnect()
    ?: error("No Emby servers found on the network")
controller.authenticate("TV", "")
controller.targetPlayingSession()
controller.pause()
```

Or via the `EmbyController` convenience method:

```kotlin
val controller = EmbyController.discoverAndConnect()
    ?: error("No Emby servers found")
controller.authenticate("TV")
```

### Auto-Discovery with Details

```kotlin
// Discover all Emby servers with progress reporting
val servers = EmbyServerDiscovery.discover(
    timeoutMs = 3000,
    onProgress = { println(it) }
)

servers.forEach { server ->
    println("${server.serverName} @ ${server.url} (v${server.version})")
    println("  Discovered via: ${server.discoveredVia}")
    println("  Server ID: ${server.serverId}")
}

// Connect to the first one
val controller = EmbyController.create(servers.first().url)
```

### Discovery Strategies

`EmbyServerDiscovery` uses three concurrent strategies for maximum reliability:

| Strategy | Method | Port | Speed | Reliability |
|----------|--------|------|-------|-------------|
| **UDP Broadcast** | `"who is EmbyServer?"` | 7359 | ⚡ Fast | Medium (may be blocked) |
| **Network Scan** | TCP port scan + `/System/Info/Public` API probe | 8096 | ~3s for /24 | ✅ High |
| **SSDP/UPnP** | M-SEARCH multicast | 1900 | Medium | Low (supplementary) |

All strategies run concurrently and results are merged. Each `DiscoveredServer` tracks which method(s) found it:

```kotlin
val servers = EmbyServerDiscovery.discover()
servers.forEach { server ->
    println("${server.serverName}: ${server.discoveredVia}")
    // e.g., "TOWER: [NETWORK_SCAN, UDP_BROADCAST]"
}
```

### Manual connection (known server)

```kotlin
val controller = EmbyController.create("http://192.168.68.61:8096")
controller.authenticate("TV", "")

// Find and target the playing session
controller.targetPlayingSession()

// Control playback
controller.pause()
controller.unpause()
controller.nextTrack()
controller.seekToSeconds(60.0)
controller.setVolume(75)
controller.stop()

controller.close()
```

### Interactive CLI

```bash
# Auto-discover (no arguments needed!)
./gradlew run

# Or specify server directly
./gradlew run --args="192.168.68.61:8096"
./gradlew run --args="192.168.68.61:8096 TV"
./gradlew run --args="192.168.68.61:8096 TV password"
```

### Demo (non-interactive)

```bash
# Auto-discovers server, pauses, resumes, skips track
./gradlew run -PmainClass=com.emby.client.DemoKt -q
```

## API Reference

### EmbyServerDiscovery

| Method | Description |
|--------|-------------|
| `discover(timeoutMs, onProgress)` | Find all Emby servers using all strategies concurrently |
| `discoverOne(timeoutMs)` | Find the first Emby server |
| `discoverAndConnect(timeoutMs, ...)` | Discover + create an `EmbyController` (not yet authenticated) |
| `discoverAll(timeoutMs)` | Discover all + create controllers for each |
| `scanSubnet(subnet, prefixLength)` | Scan a specific subnet (TCP + API probe) |
| `scanSubnetRange(subnet, start, end)` | Scan a custom host range |
| `detectLocalSubnets()` | Auto-detect local network interfaces |

### DiscoveredServer

| Property | Type | Description |
|----------|------|-------------|
| `host` | `String` | IP address of the server |
| `port` | `Int` | HTTP API port (typically 8096) |
| `url` | `String` | Full URL (e.g., `http://192.168.68.61:8096`) |
| `serverName` | `String?` | Display name (e.g., "TOWER") |
| `version` | `String?` | Emby version (e.g., "4.9.3.0") |
| `serverId` | `String?` | Unique server ID |
| `localAddresses` | `List<String>` | Addresses advertised by the server |
| `discoveredVia` | `Set<DiscoveryMethod>` | `UDP_BROADCAST`, `NETWORK_SCAN`, `SSDP` |

### EmbyController

| Method | Description |
|--------|-------------|
| `create(serverUrl)` | Factory — create a controller for a known server |
| `discoverAndConnect(timeoutMs)` | Factory — auto-discover and create controller |
| `discoverServers(timeoutMs)` | Discover all servers on the network |
| `authenticate(user, pass)` | Authenticate and obtain token |
| `getSessions()` | List all active sessions |
| `targetPlayingSession()` | Auto-target the playing session |
| `targetSessionById(id)` | Target a specific session |
| `pause()` / `unpause()` / `togglePause()` | Pause control |
| `stop()` | Stop playback |
| `nextTrack()` / `previousTrack()` | Track navigation |
| `seek(ticks)` / `seekToSeconds(s)` | Absolute seek |
| `setVolume(0-100)` | Volume control |
| `mute()` / `unmute()` / `toggleMute()` | Mute control |
| `play(itemIds)` | Start playing items |
| `getNowPlayingInfo()` | Formatted now-playing string |
| `refreshSession()` | Refresh state from server |
| `connectWebSocket()` | Open WebSocket for events |
| `startProgressReporting()` | Auto-report every 10s |

### Tick Units

Emby uses 100-nanosecond ticks. Helper extensions:
- `Long.ticksToSeconds()` — convert ticks to seconds
- `Long.ticksToFormattedTime()` — format as "M:SS"
- `Double.secondsToTicks()` — convert seconds to ticks
- 1 second = 10,000,000 ticks

## Dependencies

- **OkHttp 4.12** — HTTP client & WebSocket
- **kotlinx-serialization-json 1.8.1** — JSON parsing
- **kotlinx-coroutines-core 1.10.2** — Async support
- **Kotlin 2.2.10** / JVM 17
