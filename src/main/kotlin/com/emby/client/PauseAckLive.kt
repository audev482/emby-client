package com.emby.client

/**
 * One-shot: reach server, authenticate, target a remote-controllable playing session, **pause** it.
 *
 * Run from `emby-client`:
 * ```
 * .\gradlew.bat run "-PmainClass=com.emby.client.PauseAckLiveKt" -q
 * ```
 *
 * Environment (optional):
 * - `EMBY_SERVER_URL` — e.g. `http://192.168.68.61:8096`
 * - `EMBY_USERNAME` — if unset, uses `/Users/Public` (same as the Wear app)
 * - `EMBY_PASSWORD` — default empty
 *
 * If `EMBY_SERVER_URL` is unset, tries LAN discovery (8s).
 */
fun main() {
    val password = System.getenv("EMBY_PASSWORD") ?: ""

    val serverUrl = System.getenv("EMBY_SERVER_URL")?.trim()?.takeIf { it.isNotEmpty() }
        ?: run {
            println("🔍 EMBY_SERVER_URL not set — discovering (8s)…")
            val found = EmbyServerDiscovery.discover(timeoutMs = 8000, onProgress = { println("   $it") })
            if (found.isEmpty()) {
                println("❌ No server found. Set EMBY_SERVER_URL=http://HOST:8096")
                return
            }
            println("✅ Using ${found.first()}")
            found.first().url
        }

    val controller = EmbyController.create(
        serverUrl = serverUrl,
        clientName = "PauseAckLive",
        deviceName = "PauseAckLiveRunner",
        deviceId = "pause-ack-live",
        clientVersion = "1.0.0",
    )

    try {
        if (!controller.isReachable(5000)) {
            println("❌ Unreachable: $serverUrl")
            return
        }
        val username = System.getenv("EMBY_USERNAME")?.trim()?.takeIf { it.isNotEmpty() }
            ?: controller.suggestLoginUsername()
            ?: run {
                println("❌ No login user: set EMBY_USERNAME or expose users on /Users/Public")
                return
            }
        println("🔗 $serverUrl  user=$username")
        controller.authenticate(username, password)
        println("✅ Authenticated")

        val others = controller.getSessions().filter { !it.client.contains("PauseAckLive", ignoreCase = true) }

        val playing = SessionPlayingSelector.selectBestPlayingSession(others)
        if (playing != null) {
            controller.targetSessionById(playing.id)
        } else {
            val idleRemote = SessionPlayingSelector.selectBestRemoteControllableSession(others)
            if (idleRemote != null) {
                controller.targetSessionById(idleRemote.id)
            }
        }

        var session = controller.targetSession
        if (session == null) {
            println("❌ No session to target.")
            others.forEach { s ->
                println("   • ${s.deviceName} | ${s.client} | rc=${s.supportsRemoteControl} | np=${s.nowPlayingItem?.name ?: "—"}")
            }
            return
        }

        controller.refreshSession()
        session = controller.targetSession ?: session
        val np = session.nowPlayingItem
        val paused = session.playState?.isPaused == true

        println("🎯 ${session.deviceName} (${session.client}) remote=${session.supportsRemoteControl} np=${np?.name ?: "—"} paused=$paused")

        if (!session.supportsRemoteControl) {
            println("❌ Session does not support remote control — cannot pause.")
            return
        }

        if (np == null) {
            val startIfIdle = System.getenv("EMBY_PAUSE_ACK_START_IF_IDLE")?.equals("false", ignoreCase = true) != true
            if (!startIfIdle) {
                println("⚠️  Nothing playing — unset EMBY_PAUSE_ACK_START_IF_IDLE or use default to start then pause.")
                return
            }
            println("⚠️  Nothing playing — starting a random track on a non-DLNA controllable client, then pausing…")
            val nonDlna = others.filter {
                it.supportsRemoteControl &&
                    !it.client.contains("DLNA", ignoreCase = true) &&
                    !it.client.contains("PauseAckLive", ignoreCase = true) &&
                    !it.client.contains("VolumeLiveTest", ignoreCase = true)
            }
            val idleTarget = SessionPlayingSelector.selectBestRemoteControllableSession(nonDlna)
                ?: SessionPlayingSelector.selectBestRemoteControllableSession(others)
            if (idleTarget == null) {
                println("❌ No controllable client to start playback.")
                return
            }
            controller.targetSessionById(idleTarget.id)
            controller.refreshSession()
            val track = controller.playRandomTrack()
            if (track == null) {
                println("❌ Library empty or play failed — cannot pause.")
                return
            }
            println("   ▶ Started \"${track.name}\" on ${idleTarget.deviceName} — waiting 2.5s…")
            Thread.sleep(2500)
            controller.refreshSession()
            session = controller.targetSession ?: return
        }

        val np2 = session.nowPlayingItem
        val paused2 = session.playState?.isPaused == true
        if (np2 == null) {
            println("❌ Still nothing playing after start attempt.")
            return
        }
        if (paused2) {
            println("ℹ️  Already paused — done.")
            return
        }

        controller.pause()
        controller.refreshSession()
        println("⏸️  Pause sent. Done.")
    } finally {
        controller.close()
    }
}
