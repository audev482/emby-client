package com.emby.client

import com.emby.client.model.*

/**
 * Live integration test for all gap fixes (G1, G3, G4-G7).
 * Connects to the live Emby server and exercises every new feature.
 *
 * Run with:
 *   ./gradlew run -PmainClass=com.emby.client.GapTestKt -q
 */
fun main() {
    println("╔══════════════════════════════════════════════╗")
    println("║   Emby Client — Gap Fix Integration Test    ║")
    println("╚══════════════════════════════════════════════╝")
    println()

    var passed = 0
    var failed = 0

    fun pass(name: String, detail: String = "") {
        passed++
        println("  ✅ $name${if (detail.isNotEmpty()) " — $detail" else ""}")
    }

    fun fail(name: String, error: String) {
        failed++
        println("  ❌ $name — $error")
    }

    // ── G6: Server Reachability ────────────────────────────
    println("━━━ G6: Server Reachability ━━━━━━━━━━━━━━━━━━")

    val controller = EmbyController.create(
        serverUrl = "http://192.168.68.61:8096",
        clientName = "GapTest",
        deviceName = "GapTestRunner",
        deviceId = "gap-test-001",
        clientVersion = "1.0.0"
    )

    try {
        // Test isReachable
        val reachable = controller.isReachable(3000)
        if (reachable) pass("isReachable()", "server is up") else fail("isReachable()", "server unreachable")

        // Test unreachable server
        val badController = EmbyController.create("http://192.168.68.254:9999")
        val notReachable = badController.isReachable(1000)
        if (!notReachable) pass("isReachable() on bad host", "correctly returns false") else fail("isReachable() on bad host", "should have returned false")
        badController.close()

        // ── G7: Server Name (non-throwing) ─────────────────
        println()
        println("━━━ G7: Server Name (non-throwing) ━━━━━━━━━━")

        val serverName = controller.getServerName()
        if (serverName != null) pass("getServerName()", "\"$serverName\"") else fail("getServerName()", "returned null")

        // Test against bad server
        val badController2 = EmbyController.create("http://192.168.68.254:9999")
        val badName = badController2.getServerName()
        if (badName == null) pass("getServerName() on bad host", "correctly returns null") else fail("getServerName() on bad host", "should have returned null")
        badController2.close()

        // ── Authenticate ───────────────────────────────────
        println()
        println("━━━ Authentication ━━━━━━━━━━━━━━━━━━━━━━━━━━")

        val loginUser = controller.suggestLoginUsername()
        if (loginUser == null) {
            fail("suggestLoginUsername()", "/Users/Public returned no users")
            return
        }
        val auth = controller.authenticate(loginUser, "")
        pass("authenticate()", "user=$loginUser, userId=${controller.userId}, token=${auth.accessToken.take(12)}...")

        // ── G1: Album Art URL ──────────────────────────────
        println()
        println("━━━ G1: Album Art URL Builder ━━━━━━━━━━━━━━━")

        // Target playing session — or start playback if nothing is playing
        var session = controller.targetPlayingSession()
        if (session == null) {
            println("  ⚠️  No active playback — using playRandomTrack() to start one...")
            // We need a session to target. Find any controllable session first.
            val sessions = controller.getSessions()
            val controllable = sessions.firstOrNull { it.supportsRemoteControl && it.deviceName != "GapTestRunner" }
            if (controllable != null) {
                controller.targetSessionById(controllable.id)
                println("  🎯 Targeting session: ${controllable.deviceName} (${controllable.client})")
                val track = controller.playRandomTrack()
                if (track != null) {
                    pass("playRandomTrack()", "Started: \"${track.name}\" by ${track.artists.joinToString()}")
                    Thread.sleep(2000) // give it time to start
                    controller.refreshSession()
                    session = controller.targetSession
                } else {
                    fail("playRandomTrack()", "no tracks in library")
                }
            } else {
                println("  ⚠️  No controllable sessions found — skipping G1 and G3")
            }
        }
        if (session != null && controller.nowPlaying != null) {
            pass("targetPlayingSession()", "${session.deviceName} — ${controller.nowPlaying?.name ?: "unknown"}")

            // Test getAlbumArtUrl
            val artUrl = controller.getAlbumArtUrl()
            if (artUrl != null) {
                pass("getAlbumArtUrl()", artUrl)

                // Test with custom size
                val artUrl300 = controller.getAlbumArtUrl(maxHeight = 300)
                if (artUrl300 != null && artUrl300.contains("maxHeight=300")) {
                    pass("getAlbumArtUrl(300)", artUrl300)
                } else {
                    fail("getAlbumArtUrl(300)", "unexpected: $artUrl300")
                }
            } else {
                fail("getAlbumArtUrl()", "returned null (nothing playing?)")
            }

            // Test buildImageUrl for arbitrary items
            val np = controller.nowPlaying
            if (np != null) {
                val url = controller.buildImageUrl(np.id, "Primary", 150)
                if (url.contains("/Items/") && url.contains("maxHeight=150")) {
                    pass("buildImageUrl()", url)
                } else {
                    fail("buildImageUrl()", "malformed: $url")
                }
            }

            // ── Now Playing info (with art URL) ────────────
            println()
            println("━━━ Now Playing Info (enhanced) ━━━━━━━━━━━━━")
            val info = controller.getNowPlayingInfo()
            println(info)
            if (info.contains("Art:")) pass("getNowPlayingInfo() includes art URL") else fail("getNowPlayingInfo()", "no art URL in output")

            // ── G3: Volume Step ────────────────────────────
            println()
            println("━━━ G3: Volume Step Up/Down ━━━━━━━━━━━━━━━━")

            controller.refreshSession()
            val originalVol = controller.currentPlayState?.volumeLevel
            println("  📊 Current volume: $originalVol%")

            // Volume up by 3
            val upVol = controller.volumeUp(3)
            pass("volumeUp(3)", "→ $upVol%")
            Thread.sleep(500)

            // Volume down by 3 (back to original)
            val downVol = controller.volumeDown(3)
            pass("volumeDown(3)", "→ $downVol%")
            Thread.sleep(500)

            // Restore original volume
            if (originalVol != null) {
                controller.setVolume(originalVol)
                pass("setVolume($originalVol)", "restored original")
            }

        } else {
            println("  ⚠️  No playing session found — skipping G1 and G3 tests")
            println("  (Start playing music on Emby and re-run this test)")
        }

        // ── G4+G5: Library Browsing ────────────────────────
        println()
        println("━━━ G4+G5: Library Browsing ━━━━━━━━━━━━━━━━━")

        // Browse all audio tracks
        val audioTracks = controller.browseLibrary(includeItemTypes = "Audio", limit = 5, sortBy = "SortName")
        if (audioTracks.items.isNotEmpty()) {
            pass("browseLibrary(Audio, limit=5)", "${audioTracks.totalRecordCount} total, got ${audioTracks.items.size}")
            audioTracks.items.forEachIndexed { i, item ->
                val art = controller.buildImageUrl(item.albumId.ifEmpty { item.id })
                println("    [$i] ${item.name} — ${item.albumArtist} (${item.album}) [${item.id}]")
                println("        Art: $art")
            }
        } else {
            fail("browseLibrary(Audio)", "no audio tracks found")
        }

        // Get random track
        println()
        val random = controller.getRandomTrack()
        if (random != null) {
            pass("getRandomTrack()", "\"${random.name}\" by ${random.artists.joinToString()} [${random.id}]")
        } else {
            fail("getRandomTrack()", "returned null")
        }

        // Browse albums
        val albums = controller.browseLibrary(includeItemTypes = "MusicAlbum", limit = 5, sortBy = "SortName")
        if (albums.items.isNotEmpty()) {
            pass("browseLibrary(MusicAlbum)", "${albums.totalRecordCount} total, got ${albums.items.size}")
            albums.items.forEach { println("    • ${it.name} — ${it.albumArtist} (${it.productionYear ?: "?"})") }
        } else {
            fail("browseLibrary(MusicAlbum)", "no albums found")
        }

        // Browse artists
        println()
        val artists = controller.browseLibrary(includeItemTypes = "MusicArtist", limit = 5, sortBy = "SortName")
        if (artists.items.isNotEmpty()) {
            pass("browseLibrary(MusicArtist)", "${artists.totalRecordCount} total, got ${artists.items.size}")
            artists.items.forEach { println("    • ${it.name}") }
        } else {
            fail("browseLibrary(MusicArtist)", "no artists found")
        }

        // Search
        println()
        val search = controller.searchLibrary("love", includeItemTypes = "Audio", limit = 5)
        pass("searchLibrary('love')", "${search.totalRecordCount} results, showing ${search.items.size}")
        search.items.forEach { println("    • ${it.name} — ${it.artists.joinToString()}") }

        // Get playlists
        println()
        val playlists = controller.getPlaylists()
        if (playlists.items.isNotEmpty()) {
            pass("getPlaylists()", "${playlists.totalRecordCount} playlist(s)")
            playlists.items.forEach { pl ->
                println("    • ${pl.name} [${pl.id}]")
                // Get items in first playlist
                val plItems = controller.getPlaylistItems(pl.id)
                println("      ${plItems.totalRecordCount} items")
                plItems.items.take(3).forEach { println("        - ${it.name}") }
            }
        } else {
            pass("getPlaylists()", "0 playlists (none created)")
        }

        // Latest tracks
        println()
        val latest = controller.getLatestTracks(limit = 5)
        pass("getLatestTracks(5)", "${latest.size} items")
        latest.forEach { println("    • ${it.name} — ${it.artists.joinToString()}") }

    } catch (e: Exception) {
        failed++
        println()
        println("  💥 EXCEPTION: ${e.message}")
        e.printStackTrace()
    } finally {
        controller.close()
    }

    // ── Summary ────────────────────────────────────────────
    println()
    println("══════════════════════════════════════════════")
    println("  Results: $passed passed, $failed failed")
    println("══════════════════════════════════════════════")
}
