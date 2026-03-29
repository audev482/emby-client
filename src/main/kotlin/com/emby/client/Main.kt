package com.emby.client

import com.emby.client.model.*

/**
 * Interactive CLI for controlling an Emby server on the local network.
 *
 * Usage:
 *   ./gradlew run                              # auto-discover server
 *   ./gradlew run --args="192.168.68.61:8096"  # specify server
 *   ./gradlew run --args="192.168.68.61:8096 myuser"       # server + explicit user
 *   ./gradlew run --args="192.168.68.61:8096 myuser secret" # + password
 *   (omit user to use /Users/Public, same as the Wear app)
 */
fun main(args: Array<String>) {
    println("╔══════════════════════════════════════════════╗")
    println("║        Emby Kotlin Controller v1.0.0        ║")
    println("╚══════════════════════════════════════════════╝")
    println()

    // ── Step 1: Find the server ────────────────────────────

    val controller: EmbyController

    if (args.isNotEmpty()) {
        // User provided a server address
        val host = args[0]
        val serverUrl = if (host.startsWith("http")) host else "http://$host"
        println("🔗 Using server: $serverUrl")
        controller = EmbyController.create(
            serverUrl = serverUrl,
            clientName = "EmbyKotlinCLI",
            deviceName = "KotlinTerminal",
            deviceId = "emby-kotlin-cli-001",
            clientVersion = "1.0.0"
        )
    } else {
        // Auto-discover using EmbyServerDiscovery
        println("🔍 Discovering Emby servers on the local network...")
        println("   (UDP broadcast + network scan + SSDP — all running concurrently)")
        println()

        val servers = EmbyServerDiscovery.discover(
            timeoutMs = 3000,
            onProgress = { msg -> println("   $msg") }
        )

        if (servers.isEmpty()) {
            println()
            println("❌ No Emby servers found on the network.")
            println("   Pass the server address as an argument:")
            println("   ./gradlew run --args=\"192.168.68.61:8096\"")
            return
        }

        println()
        println("📡 Discovered ${servers.size} Emby server(s):")
        servers.forEachIndexed { i, server ->
            println("  [$i] $server")
        }
        println()

        val selectedServer = if (servers.size == 1) {
            println("🎯 Auto-selecting: ${servers[0]}")
            servers[0]
        } else {
            print("Select server [0-${servers.size - 1}]: ")
            val idx = readlnOrNull()?.trim()?.toIntOrNull() ?: 0
            servers[idx.coerceIn(servers.indices)]
        }

        controller = EmbyController.create(
            serverUrl = selectedServer.url,
            clientName = "EmbyKotlinCLI",
            deviceName = "KotlinTerminal",
            deviceId = "emby-kotlin-cli-001",
            clientVersion = "1.0.0"
        )
    }

    try {
        val info = controller.getServerInfo()
        println("✅ Connected to: ${info.serverName} (v${info.version})")
        println()

        // ── Step 2: Authenticate ───────────────────────────

        val username = if (args.size > 1) {
            args[1]
        } else {
            controller.suggestLoginUsername() ?: run {
                println("❌ No users from /Users/Public. Pass username as second argument.")
                return
            }
        }
        val password = if (args.size > 2) args[2] else ""
        println("🔐 Authenticating as '$username'...")
        val auth = controller.authenticate(username, password)
        println("✅ Authenticated. Token: ${auth.accessToken.take(8)}...")
        println()

        // ── Step 3: List sessions and target playing one ───

        val sessions = controller.getSessions()
        println("📺 Active sessions (${sessions.size}):")
        sessions.forEachIndexed { i, s ->
            val playing = s.nowPlayingItem?.let { "▶ ${it.name}" } ?: "idle"
            println("  [$i] ${s.deviceName} (${s.client}) — $playing")
        }
        println()

        val playingSession = controller.targetPlayingSession()
        if (playingSession != null) {
            println("🎯 Targeted playing session: ${playingSession.deviceName}")
            println()
            println(controller.getNowPlayingInfo())
        } else {
            println("⚠️  No session currently playing. Targeting first available...")
            if (sessions.isNotEmpty()) {
                controller.targetSessionById(sessions.first().id)
                println("🎯 Targeted: ${sessions.first().deviceName}")
            } else {
                println("❌ No sessions available.")
                return
            }
        }

        // ── Step 4: Interactive control loop ───────────────

        println()
        printHelp()

        while (true) {
            print("\nemby> ")
            val input = readlnOrNull()?.trim() ?: break
            if (input.isEmpty()) continue

            val parts = input.split(" ", limit = 2)
            val cmd = parts[0].lowercase()
            val arg = parts.getOrNull(1)?.trim()

            try {
                when (cmd) {
                    "help", "h", "?" -> printHelp()

                    "status", "s", "now" -> {
                        println(controller.getNowPlayingInfo())
                    }

                    "pause", "p" -> {
                        controller.pause()
                        println("⏸  Paused")
                    }

                    "play", "resume", "r" -> {
                        controller.unpause()
                        println("▶  Resumed")
                    }

                    "toggle", "t" -> {
                        controller.togglePause()
                        println("⏯  Toggled pause (state: ${controller.state})")
                    }

                    "stop" -> {
                        controller.stop()
                        println("⏹  Stopped")
                    }

                    "next", "n" -> {
                        controller.nextTrack()
                        println("⏭  Next track")
                        Thread.sleep(1000)
                        println(controller.getNowPlayingInfo())
                    }

                    "prev", "back", "b" -> {
                        controller.previousTrack()
                        println("⏮  Previous track")
                        Thread.sleep(1000)
                        println(controller.getNowPlayingInfo())
                    }

                    "seek" -> {
                        if (arg == null) {
                            println("Usage: seek <seconds>")
                        } else {
                            val seconds = arg.toDoubleOrNull()
                            if (seconds != null) {
                                controller.seekToSeconds(seconds)
                                println("⏩ Seeked to ${seconds}s (${(seconds * TICKS_PER_SECOND).toLong().ticksToFormattedTime()})")
                            } else {
                                println("Invalid number: $arg")
                            }
                        }
                    }

                    "vol", "volume" -> {
                        if (arg == null) {
                            controller.refreshSession()
                            println("🔊 Volume: ${controller.currentPlayState?.volumeLevel ?: "?"}%")
                        } else {
                            val vol = arg.toIntOrNull()
                            if (vol != null) {
                                controller.setVolume(vol)
                                println("🔊 Volume set to $vol%")
                            } else {
                                println("Invalid volume: $arg")
                            }
                        }
                    }

                    "mute" -> {
                        controller.mute()
                        println("🔇 Muted")
                    }

                    "unmute" -> {
                        controller.unmute()
                        println("🔊 Unmuted")
                    }

                    "sessions" -> {
                        val sess = controller.getSessions()
                        println("📺 Sessions (${sess.size}):")
                        sess.forEachIndexed { i, s ->
                            val np = s.nowPlayingItem?.let { "▶ ${it.name}" } ?: "idle"
                            val paused = if (s.playState?.isPaused == true) " (paused)" else ""
                            println("  [$i] ${s.deviceName} (${s.client}) — $np$paused [${s.id}]")
                        }
                    }

                    "target" -> {
                        if (arg == null) {
                            println("Current target: ${controller.targetSession?.deviceName} [${controller.targetSession?.id}]")
                        } else {
                            val idx = arg.toIntOrNull()
                            val sess = controller.getSessions()
                            if (idx != null && idx in sess.indices) {
                                controller.targetSessionById(sess[idx].id)
                                println("🎯 Targeted: ${sess[idx].deviceName}")
                            } else {
                                // Try by name
                                val found = controller.targetSessionByDevice(arg)
                                if (found != null) {
                                    println("🎯 Targeted: ${found.deviceName}")
                                } else {
                                    println("❌ Session not found: $arg")
                                }
                            }
                        }
                    }

                    "refresh" -> {
                        controller.refreshSession()
                        println("🔄 Refreshed session state")
                        println(controller.getNowPlayingInfo())
                    }

                    "discover" -> {
                        println("🔍 Scanning for Emby servers...")
                        val servers = EmbyServerDiscovery.discover(
                            timeoutMs = 3000,
                            onProgress = { msg -> println("   $msg") }
                        )
                        if (servers.isEmpty()) {
                            println("   No servers found.")
                        } else {
                            println("📡 Found ${servers.size} server(s):")
                            servers.forEach { println("   • $it") }
                        }
                    }

                    "playitem" -> {
                        if (arg == null) {
                            println("Usage: playitem <itemId>")
                        } else {
                            controller.play(listOf(arg))
                            println("▶  Playing item $arg")
                        }
                    }

                    "quit", "q", "exit" -> {
                        println("👋 Disconnecting...")
                        break
                    }

                    else -> println("Unknown command: $cmd (type 'help' for commands)")
                }
            } catch (e: Exception) {
                println("❌ Error: ${e.message}")
            }
        }
    } finally {
        controller.close()
        println("Goodbye!")
    }
}

private fun printHelp() {
    println("""
        ┌─────────────────────────────────────────────┐
        │  Emby Controller Commands                   │
        ├─────────────────────────────────────────────┤
        │  status / s      Show now playing info      │
        │  pause / p       Pause playback             │
        │  play / resume   Resume playback            │
        │  toggle / t      Toggle pause               │
        │  stop            Stop playback              │
        │  next / n        Next track                 │
        │  prev / b        Previous track             │
        │  seek <secs>     Seek to position           │
        │  vol [0-100]     Get/set volume             │
        │  mute            Mute                       │
        │  unmute          Unmute                     │
        │  sessions        List all sessions          │
        │  target [n/name] Target a session           │
        │  refresh         Refresh session state      │
        │  discover        Re-scan for servers        │
        │  playitem <id>   Play item by ID            │
        │  quit / q        Exit                       │
        └─────────────────────────────────────────────┘
    """.trimIndent())
}
