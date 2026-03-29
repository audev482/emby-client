package com.emby.client

import com.emby.client.model.SessionInfo

/**
 * Live integration test: verifies that **server-reported** volume changes after SDK calls.
 *
 * Prerequisites: Emby playing music on a **remote-controllable** session (same as the Wear app).
 *
 * Run (from `emby-client` directory):
 * ```
 * ./gradlew run -PmainClass=com.emby.client.VolumeLiveTestKt -q
 * ```
 * PowerShell: quote the property so it is not parsed as separate tasks:
 * ```
 * .\gradlew.bat run "-PmainClass=com.emby.client.VolumeLiveTestKt" -q
 * ```
 *
 * Optional environment:
 * - `EMBY_SERVER_URL` — e.g. `http://192.168.1.10:8096`
 * - `EMBY_USERNAME` — if unset, uses `/Users/Public` like the Wear app
 * - `EMBY_PASSWORD` — default empty
 */
fun main() {
    val serverUrl = System.getenv("EMBY_SERVER_URL") ?: "http://192.168.68.61:8096"
    val password = System.getenv("EMBY_PASSWORD") ?: ""

    println("╔══════════════════════════════════════════════════════╗")
    println("║  Emby Client — Live volume integration test           ║")
    println("╚══════════════════════════════════════════════════════╝")
    println("  Server: $serverUrl")
    println()

    val controller = EmbyController.create(
        serverUrl = serverUrl,
        clientName = "VolumeLiveTest",
        deviceName = "VolumeLiveTestRunner",
        deviceId = "volume-live-test",
        clientVersion = "1.0.0"
    )

    try {
        if (!controller.isReachable(5000)) {
            println("❌ Server unreachable. Set EMBY_SERVER_URL or start Emby.")
            return
        }
        println("✅ Server reachable")

        val username = System.getenv("EMBY_USERNAME")?.trim()?.takeIf { it.isNotEmpty() }
            ?: controller.suggestLoginUsername()
            ?: run {
                println("❌ No login user: set EMBY_USERNAME or ensure /Users/Public lists users.")
                return
            }
        println("  User:   $username")
        println()

        controller.authenticate(username, password)
        println("✅ Authenticated as ${controller.userId}")

        var session = controller.targetPlayingSession()
        if (session != null) {
            println("✅ Target session (playing): ${session.deviceName} (${session.client}) id=${session.id}")
        } else {
            println("⚠️  No playing session yet — trying to start playback via playRandomTrack() …")
            val sessions = controller.getSessions().filter { !it.client.contains("VolumeLiveTest", ignoreCase = true) }
            val controllable = SessionPlayingSelector.selectBestRemoteControllableSession(sessions)
            if (controllable != null) {
                controller.targetSessionById(controllable.id)
                val track = controller.playRandomTrack()
                if (track != null) {
                    println("   Started: \"${track.name}\" on ${controllable.deviceName}")
                    Thread.sleep(2500)
                    controller.refreshSession()
                    session = controller.targetSession
                } else {
                    println("   playRandomTrack() returned null (library empty?)")
                }
            }
        }

        if (session == null || controller.nowPlaying == null) {
            session = controller.targetPlayingSession()
        }

        if (session == null) {
            println("❌ No session to target. Start music on a controllable Emby client.")
            dumpSessions(controller)
            return
        }

        if (!session.supportsRemoteControl) {
            println("❌ Session does not support remote control — volume commands may be ignored.")
            dumpSessions(controller)
            return
        }

        controller.refreshSession()
        val np = controller.nowPlaying
        println("   Now playing: ${np?.name ?: "(nothing)"}")
        println("   SupportsRemoteControl: ${session.supportsRemoteControl}")

        val baseline = pollVolume(controller, timeoutMs = 8000, label = "baseline")
        if (baseline == null) {
            println("❌ Server never reported VolumeLevel for this session (null).")
            println("   Many browsers/TV apps do not report session volume to the server — try Android/iOS Emby app.")
            dumpSessions(controller)
            return
        }
        println("📊 Baseline volume from server: $baseline%")

        // Keep adjustments inside 0..100
        val step = 5
        val targetUp = (baseline + step).coerceAtMost(100)
        val actualDeltaUp = targetUp - baseline
        if (actualDeltaUp == 0) {
            println("⚠️  Already at 100% — testing step down first, then up.")
            val targetDown = (baseline - step).coerceAtLeast(0)
            controller.setVolume(targetDown)
            val afterDown = waitForVolume(controller, targetDown, timeoutMs = 5000)
            println(if (afterDown == targetDown) "✅ setVolume($targetDown) — server reads $afterDown%" else "❌ Expected $targetDown% after setVolume, server still $afterDown%")
            controller.setVolume(baseline)
            waitForVolume(controller, baseline, timeoutMs = 5000)
            println("   Restored baseline $baseline%")
            return
        }

        println()
        println("━━━ Test A: setVolume($targetUp) (absolute) ━━━")
        controller.setVolume(targetUp)
        val afterSet = waitForVolume(controller, targetUp, timeoutMs = 5000)
        if (afterSet == targetUp) {
            println("✅ Server reports $afterSet% (matches setVolume)")
        } else {
            println("❌ setVolume($targetUp) — server still reports ${afterSet ?: "null"}%")
        }

        controller.setVolume(baseline)
        val restored1 = waitForVolume(controller, baseline, timeoutMs = 5000)
        println(if (restored1 == baseline) "✅ Restored baseline $baseline%" else "⚠️  After restore, server reports $restored1% (expected $baseline%)")

        println()
        println("━━━ Test B: volumeUp($actualDeltaUp) / volumeDown($actualDeltaUp) (SDK steps) ━━━")
        controller.refreshSession()
        val beforeStep = pollVolume(controller, timeoutMs = 3000, label = "before step") ?: baseline
        controller.volumeUp(actualDeltaUp)
        val afterUp = waitForVolume(controller, beforeStep + actualDeltaUp, timeoutMs = 5000)
        val expectedAfterUp = (beforeStep + actualDeltaUp).coerceIn(0, 100)
        if (afterUp == expectedAfterUp) {
            println("✅ volumeUp($actualDeltaUp) — server $beforeStep% → $afterUp%")
        } else {
            println("❌ volumeUp($actualDeltaUp) — expected $expectedAfterUp%, server reports ${afterUp ?: "null"}%")
        }

        controller.volumeDown(actualDeltaUp)
        val afterDown = waitForVolume(controller, beforeStep, timeoutMs = 5000)
        if (afterDown == beforeStep) {
            println("✅ volumeDown($actualDeltaUp) — back to $afterDown%")
        } else {
            println("❌ volumeDown($actualDeltaUp) — expected $beforeStep%, server reports ${afterDown ?: "null"}%")
        }

        println()
        println("Done. If tests failed, the HTTP command may not match your Emby build,")
        println("or this client does not apply remote volume (app/OS mix).")
    } catch (e: Exception) {
        println("💥 ${e::class.simpleName}: ${e.message}")
        e.printStackTrace()
    } finally {
        controller.close()
    }
}

private fun dumpSessions(controller: EmbyController) {
    println()
    println("── Sessions from GET /Sessions (for debugging) ──")
    try {
        controller.getSessions().forEach { s ->
            val vol = s.playState?.volumeLevel
            val np = s.nowPlayingItem?.name ?: "—"
            println(
                "  • ${s.deviceName} | ${s.client} | remote=${s.supportsRemoteControl} | vol=$vol | now=$np"
            )
        }
    } catch (e: Exception) {
        println("  (could not list sessions: ${e.message})")
    }
}

private fun sessionActivityRank(s: SessionInfo): Int {
    var score = 0
    if (s.nowPlayingItem != null) score += 10
    if (s.supportsRemoteControl) score += 5
    if (s.playState?.isPaused == false) score += 3
    return score
}

/** Single read after refresh. */
private fun readServerVolume(controller: EmbyController): Int? {
    controller.refreshSession()
    return controller.currentPlayState?.volumeLevel
}

/**
 * Poll until [volumeLevel] is non-null or timeout.
 */
private fun pollVolume(controller: EmbyController, timeoutMs: Long, label: String): Int? {
    val deadline = System.currentTimeMillis() + timeoutMs
    var last: Int? = null
    while (System.currentTimeMillis() < deadline) {
        last = readServerVolume(controller)
        if (last != null) {
            return last
        }
        Thread.sleep(250)
    }
    println("   (poll $label timed out, last volume was null)")
    return last
}

/**
 * Poll until server reports [expected] or timeout.
 */
private fun waitForVolume(controller: EmbyController, expected: Int, timeoutMs: Long): Int? {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        val v = readServerVolume(controller)
        if (v == expected) return v
        Thread.sleep(200)
    }
    return readServerVolume(controller)
}
