package com.emby.client

import com.emby.client.model.NowPlayingItem
import com.emby.client.model.PlayState
import com.emby.client.model.SessionInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionPlayingSelectorTest {

    @Test
    fun `empty list returns null`() {
        assertNull(SessionPlayingSelector.selectBestPlayingSession(emptyList()))
    }

    @Test
    fun `no now playing returns null`() {
        val s = session("tv", np = null, paused = false, remote = true)
        assertNull(SessionPlayingSelector.selectBestPlayingSession(listOf(s)))
    }

    @Test
    fun `prefers active remote over paused remote`() {
        val idleTv = session("TV", np = item(), paused = true, remote = true)
        val phone = session("Phone", np = item(), paused = false, remote = true)
        val picked = SessionPlayingSelector.selectBestPlayingSession(listOf(idleTv, phone))
        assertEquals("Phone", picked?.deviceName)
    }

    @Test
    fun `prefers active playback over paused when neither has remote`() {
        val a = session("A", np = item(), paused = true, remote = false)
        val b = session("B", np = item(), paused = false, remote = false)
        val picked = SessionPlayingSelector.selectBestPlayingSession(listOf(a, b))
        assertEquals("B", picked?.deviceName)
    }

    @Test
    fun `prefers active without remote over paused with remote`() {
        val pausedRc = session("Idle", np = item(), paused = true, remote = true)
        val activeNoRc = session("Active", np = item(), paused = false, remote = false)
        val picked = SessionPlayingSelector.selectBestPlayingSession(listOf(pausedRc, activeNoRc))
        assertEquals("Active", picked?.deviceName)
    }

    @Test
    fun `tie-breaker supportsRemoteControl then deviceName`() {
        val x = session("Zebra", np = item(), paused = false, remote = false)
        val y = session("Apple", np = item(), paused = false, remote = true)
        val picked = SessionPlayingSelector.selectBestPlayingSession(listOf(x, y))
        assertEquals("Apple", picked?.deviceName)
    }

    @Test
    fun `when tier matches prefers session that reports volume level`() {
        val noVol = session(
            "Web", np = item(), paused = false, remote = true,
            client = "Emby Web", volumeLevel = null
        )
        val withVol = session(
            "Phone", np = item(), paused = false, remote = true,
            client = "Emby for Android", volumeLevel = 40
        )
        val picked = SessionPlayingSelector.selectBestPlayingSession(listOf(noVol, withVol))
        assertEquals("Phone", picked?.deviceName)
    }

    @Test
    fun `when still tied prefers non-web client for active playback`() {
        val web = session(
            "Chrome", np = item(), paused = false, remote = true,
            client = "Emby Web", volumeLevel = 50
        )
        val app = session(
            "Shield", np = item(), paused = false, remote = true,
            client = "Emby for Android TV", volumeLevel = 50
        )
        val picked = SessionPlayingSelector.selectBestPlayingSession(listOf(web, app))
        assertEquals("Shield", picked?.deviceName)
    }

    @Test
    fun `selectBestRemoteControllableSession skips non-remote`() {
        val a = session("A", np = null, paused = false, remote = false)
        assertNull(SessionPlayingSelector.selectBestRemoteControllableSession(listOf(a)))
    }

    @Test
    fun `selectBestRemoteControllableSession prefers app over idle browser`() {
        val chrome = session(
            "PC", np = null, paused = false, remote = true, client = "Emby Web"
        )
        val phone = session(
            "Pixel", np = null, paused = false, remote = true, client = "Emby for Android"
        )
        val picked = SessionPlayingSelector.selectBestRemoteControllableSession(listOf(chrome, phone))
        assertEquals("Pixel", picked?.deviceName)
    }

    @Test
    fun preferenceTier_ordering() {
        assertEquals(0, SessionPlayingSelector.preferenceTier(session("a", item(), false, true)))
        assertEquals(1, SessionPlayingSelector.preferenceTier(session("a", item(), false, false)))
        assertEquals(2, SessionPlayingSelector.preferenceTier(session("a", item(), true, true)))
        assertEquals(3, SessionPlayingSelector.preferenceTier(session("a", item(), true, false)))
    }

    @Test
    fun remoteTargetTier_ordering() {
        assertEquals(0, SessionPlayingSelector.remoteTargetTier(session("a", item(), false, true)))
        assertEquals(1, SessionPlayingSelector.remoteTargetTier(session("a", item(), true, true)))
        assertEquals(2, SessionPlayingSelector.remoteTargetTier(session("a", null, false, true)))
    }

    private fun item() = NowPlayingItem(name = "Track", id = "1")

    private fun session(
        name: String,
        np: NowPlayingItem?,
        paused: Boolean,
        remote: Boolean,
        client: String = "Emby",
        volumeLevel: Int? = null
    ): SessionInfo = SessionInfo(
        id = name,
        deviceName = name,
        client = client,
        nowPlayingItem = np,
        playState = if (np == null) null else PlayState(isPaused = paused, volumeLevel = volumeLevel),
        supportsRemoteControl = remote
    )
}
