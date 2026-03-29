package com.emby.client

import com.emby.client.model.SessionInfo

/**
 * Chooses which Emby session to target when several clients have [SessionInfo.nowPlayingItem] set.
 *
 * Prefers sessions that are **actually playing** (not paused) and that **support remote control**,
 * then sessions that report [com.emby.client.model.PlayState.volumeLevel] (real playback endpoints),
 * and finally deprioritises **browser/Web** clients when ties remain (idle tabs often keep sessions).
 */
object SessionPlayingSelector {

    fun selectBestPlayingSession(sessions: List<SessionInfo>): SessionInfo? {
        val candidates = sessions.filter { it.nowPlayingItem != null }
        if (candidates.isEmpty()) return null
        return candidates.minWith(sessionComparator)
    }

    /**
     * Best session to send remote play/volume when nothing is playing yet (or for live tests).
     * Prefers an already-active playback session, then clients that report volume, then non-browser apps.
     */
    fun selectBestRemoteControllableSession(sessions: List<SessionInfo>): SessionInfo? {
        val rc = sessions.filter { it.supportsRemoteControl }
        if (rc.isEmpty()) return null
        return rc.minWith(remoteControllableComparator)
    }

    private val sessionComparator =
        compareBy<SessionInfo>({ preferenceTier(it) })
            .thenByDescending { it.supportsRemoteControl }
            .thenByDescending { it.playState?.volumeLevel != null }
            .thenBy { webOrBrowserPenalty(it) }
            .thenBy { it.deviceName }

    private val remoteControllableComparator =
        compareBy<SessionInfo>({ remoteTargetTier(it) })
            .thenByDescending { it.playState?.volumeLevel != null }
            .thenBy { webOrBrowserPenalty(it) }
            .thenBy { it.deviceName }

    /** Lower is better. */
    internal fun preferenceTier(session: SessionInfo): Int {
        val paused = session.playState?.isPaused == true
        val remote = session.supportsRemoteControl
        return when {
            !paused && remote -> 0
            !paused -> 1
            paused && remote -> 2
            else -> 3
        }
    }

    /** Lower is better for “who gets the remote play command”. */
    internal fun remoteTargetTier(session: SessionInfo): Int {
        val np = session.nowPlayingItem != null
        val paused = session.playState?.isPaused == true
        return when {
            np && !paused -> 0
            np -> 1
            else -> 2
        }
    }

    /** Higher = worse; browser sessions often sit idle but stay connected. */
    internal fun webOrBrowserPenalty(session: SessionInfo): Int {
        val c = session.client
        return when {
            c.contains("web", ignoreCase = true) -> 2
            c.contains("chrome", ignoreCase = true) -> 2
            c.contains("firefox", ignoreCase = true) -> 2
            c.contains("edge", ignoreCase = true) -> 2
            c.contains("safari", ignoreCase = true) -> 1
            else -> 0
        }
    }
}
