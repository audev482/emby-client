package com.emby.client

import com.emby.client.model.*

/**
 * Non-interactive demo that auto-discovers the Emby server,
 * discovers sessions, and demonstrates playback control.
 *
 * Run with:
 *   ./gradlew run -PmainClass=com.emby.client.DemoKt -q
 */
fun main() {
    println("╔══════════════════════════════════════════════╗")
    println("║     Emby Kotlin Client — Control Demo       ║")
    println("╚══════════════════════════════════════════════╝")
    println()

    // ── 1. Auto-discover Emby server ───────────────────────
    println("🔍 Auto-discovering Emby servers on the local network...")

    val servers = EmbyServerDiscovery.discover(
        timeoutMs = 3000,
        onProgress = { msg -> println("   $msg") }
    )

    if (servers.isEmpty()) {
        println("❌ No Emby servers found on the network.")
        return
    }

    println()
    println("📡 Discovered ${servers.size} server(s):")
    servers.forEach { println("   • $it") }
    println()

    val server = servers.first()
    val controller = EmbyController.create(
        serverUrl = server.url,
        clientName = "EmbyKotlinDemo",
        deviceName = "KotlinDemo",
        deviceId = "emby-kotlin-demo-001",
        clientVersion = "1.0.0"
    )

    try {
        // ── 2. Server Info ─────────────────────────────────
        val info = controller.getServerInfo()
        println("✅ Server: ${info.serverName} v${info.version} (ID: ${info.id})")
        println()

        // ── 3. Authenticate ────────────────────────────────
        val loginUser = controller.suggestLoginUsername()
            ?: throw IllegalStateException("No users from /Users/Public — finish server setup")
        println("🔐 Authenticating as '$loginUser'...")
        val auth = controller.authenticate(loginUser, "")
        println("✅ Token: ${auth.accessToken}")
        println()

        // ── 4. List Sessions ───────────────────────────────
        val sessions = controller.getSessions()
        println("📺 Active Sessions (${sessions.size}):")
        sessions.forEach { s ->
            val np = s.nowPlayingItem
            val status = when {
                np != null && s.playState?.isPaused == true -> "⏸ ${np.name}"
                np != null -> "▶ ${np.name} by ${np.albumArtist}"
                else -> "idle"
            }
            println("  • ${s.deviceName} (${s.client}) — $status")
            println("    Session ID: ${s.id}")
            if (np != null) {
                val pos = s.playState?.positionTicks?.ticksToFormattedTime() ?: "?"
                val dur = np.runTimeTicks.ticksToFormattedTime()
                println("    Position: $pos / $dur | Vol: ${s.playState?.volumeLevel ?: "?"}%")
            }
        }
        println()

        // ── 5. Target playing session ──────────────────────
        val playing = controller.targetPlayingSession()
        if (playing == null) {
            println("⚠️  No session is currently playing.")
            return
        }

        println("🎯 Controlling: ${playing.deviceName}")
        println(controller.getNowPlayingInfo())

        // ── 6. Demo: Pause → Wait → Resume ────────────────
        println("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
        println("⏸  Pausing playback...")
        controller.pause()
        Thread.sleep(500)
        controller.refreshSession()
        println("   State: ${controller.state}")
        println(controller.getNowPlayingInfo())

        println()
        println("⏳ Waiting 3 seconds...")
        Thread.sleep(3000)

        println("▶  Resuming playback...")
        controller.unpause()
        Thread.sleep(500)
        controller.refreshSession()
        println("   State: ${controller.state}")
        println(controller.getNowPlayingInfo())

        // ── 7. Demo: Next Track ────────────────────────────
        println()
        println("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
        println("⏭  Skipping to next track...")
        controller.nextTrack()
        Thread.sleep(2000)
        controller.refreshSession()
        println(controller.getNowPlayingInfo())

        println()
        println("✅ Demo complete! Playback continues.")

    } catch (e: Exception) {
        println("❌ Error: ${e.message}")
        e.printStackTrace()
    } finally {
        controller.close()
    }
}
