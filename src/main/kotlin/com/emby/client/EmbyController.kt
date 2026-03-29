package com.emby.client

import com.emby.client.model.*
import com.emby.client.transport.EmbyHttpClient
import com.emby.client.transport.EmbyWebSocket
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * High-level Emby Cast controller that manages the full lifecycle:
 *
 *   Disconnected → Authenticating → SessionDiscovery → Connected (Idle/Playing/Paused)
 *
 * Wraps [EmbyHttpClient] (REST) and [EmbyWebSocket] (WebSocket) transports.
 */
class EmbyController private constructor(
    private val http: EmbyHttpClient
) {
    private var ws: EmbyWebSocket? = null
    private var _state: ControllerState = ControllerState.DISCONNECTED
    private var progressJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // ── Current state ──────────────────────────────────────

    val state: ControllerState get() = _state

    enum class ControllerState {
        DISCONNECTED, AUTHENTICATED, CONNECTED, PLAYING, PAUSED
    }

    // ── Session tracking ───────────────────────────────────

    var targetSession: SessionInfo? = null
        private set

    var nowPlaying: NowPlayingItem? = null
        private set

    var currentPlayState: PlayState? = null
        private set

    val serverUrl: String get() = http.baseUrl

    /** The authenticated user ID (set after [authenticate]). */
    val userId: String? get() = http.currentUserId

    // ── Builder / factory ──────────────────────────────────

    companion object {
        /**
         * Create a controller connected to a known server URL.
         */
        fun create(
            serverUrl: String,
            clientName: String = "EmbyKotlinClient",
            deviceName: String = "KotlinController",
            deviceId: String = "emby-kotlin-${System.currentTimeMillis()}",
            clientVersion: String = "1.0.0"
        ): EmbyController {
            val http = EmbyHttpClient(serverUrl, clientName, deviceName, deviceId, clientVersion)
            return EmbyController(http)
        }

        /**
         * Auto-discover an Emby server on the local network and create a controller.
         *
         * Uses [EmbyServerDiscovery] to find servers via UDP broadcast, TCP port
         * scanning with API probing, and SSDP multicast — all concurrently.
         *
         * The returned controller is **not yet authenticated** — call
         * [authenticate] on it after receiving it.
         *
         * @param timeoutMs Timeout for discovery probes (default 3000ms).
         * @param onProgress Optional progress callback (e.g., for UI updates).
         * @return An [EmbyController] connected to the first server found, or null.
         * @see EmbyServerDiscovery.discoverAndConnect
         */
        fun discoverAndConnect(
            timeoutMs: Long = 3000,
            clientName: String = "EmbyKotlinClient",
            deviceName: String = "KotlinController",
            deviceId: String = "emby-kotlin-${System.currentTimeMillis()}",
            clientVersion: String = "1.0.0",
            onProgress: ((String) -> Unit)? = null
        ): EmbyController? {
            return EmbyServerDiscovery.discoverAndConnect(
                timeoutMs = timeoutMs,
                clientName = clientName,
                deviceName = deviceName,
                deviceId = deviceId,
                clientVersion = clientVersion,
                onProgress = onProgress
            )
        }

        /**
         * Discover all Emby servers on the local network.
         *
         * Delegates to [EmbyServerDiscovery.discover].
         *
         * @param timeoutMs Timeout for discovery probes (default 3000ms).
         * @param onProgress Optional progress callback.
         * @return A list of [DiscoveredServer] instances found on the network.
         * @see EmbyServerDiscovery.discover
         */
        fun discoverServers(
            timeoutMs: Long = 3000,
            onProgress: ((String) -> Unit)? = null
        ): List<DiscoveredServer> {
            return EmbyServerDiscovery.discover(timeoutMs = timeoutMs, onProgress = onProgress)
        }
    }

    // ── Authentication ─────────────────────────────────────

    /**
     * Resolve login name for empty-password setups using [EmbyHttpClient.fetchPublicLoginUsers]
     * (Jellyfin `/Users/Public`). Null when the list is empty or the request fails.
     */
    fun suggestLoginUsername(): String? =
        LoginUsernameSelector.select(http.fetchPublicLoginUsers())

    /**
     * Authenticate with username and password.
     */
    fun authenticate(username: String, password: String = ""): AuthResponse {
        val response = http.authenticate(username, password)
        _state = ControllerState.AUTHENTICATED
        return response
    }

    /**
     * Use an existing access token.
     */
    fun useToken(token: String) {
        http.setToken(token)
        _state = ControllerState.AUTHENTICATED
    }

    // ── Server Info & Reachability ─────────────────────────

    /**
     * Get public server info (server name, version, etc.).
     * Throws on network error — use [isReachable] or [getServerName] for non-throwing alternatives.
     */
    fun getServerInfo(): PublicServerInfo = http.getPublicInfo()

    /**
     * Check if the server is reachable.
     * Returns true if the server responds within the timeout, false otherwise.
     * Never throws.
     */
    fun isReachable(timeoutMs: Long = 3000): Boolean = http.isReachable(timeoutMs)

    /**
     * Get the server's display name, or null if unreachable.
     * Never throws.
     */
    fun getServerName(): String? = http.getServerName()

    // ── Session Discovery ──────────────────────────────────

    /**
     * Get all active sessions.
     */
    fun getSessions(): List<SessionInfo> = http.getSessions()

    /**
     * Auto-discover and target the session that is currently playing.
     */
    fun targetPlayingSession(): SessionInfo? {
        val session = http.getPlayingSession()
        if (session != null) {
            targetSession = session
            nowPlaying = session.nowPlayingItem
            currentPlayState = session.playState
            _state = if (session.playState?.isPaused == true) ControllerState.PAUSED else ControllerState.PLAYING
        }
        return session
    }

    /**
     * Target a specific session by ID.
     */
    fun targetSessionById(sessionId: String): SessionInfo? {
        val session = getSessions().firstOrNull { it.id == sessionId }
        if (session != null) {
            targetSession = session
            nowPlaying = session.nowPlayingItem
            currentPlayState = session.playState
            _state = when {
                session.nowPlayingItem != null && session.playState?.isPaused == true -> ControllerState.PAUSED
                session.nowPlayingItem != null -> ControllerState.PLAYING
                else -> ControllerState.CONNECTED
            }
        }
        return session
    }

    /**
     * Target a session by device name.
     */
    fun targetSessionByDevice(deviceName: String): SessionInfo? {
        val session = http.findSessionByDevice(deviceName)
        if (session != null) {
            targetSession = session
            nowPlaying = session.nowPlayingItem
            currentPlayState = session.playState
            _state = ControllerState.CONNECTED
        }
        return session
    }

    // ── Refresh current session state ──────────────────────

    /**
     * Refresh the current target session's state from the server.
     */
    fun refreshSession(): SessionInfo? {
        val sid = targetSession?.id ?: return null
        val session = getSessions().firstOrNull { it.id == sid }
        if (session != null) {
            targetSession = session
            nowPlaying = session.nowPlayingItem
            currentPlayState = session.playState
            _state = when {
                session.nowPlayingItem == null -> ControllerState.CONNECTED
                session.playState?.isPaused == true -> ControllerState.PAUSED
                else -> ControllerState.PLAYING
            }
        }
        return session
    }

    // ── WebSocket ──────────────────────────────────────────

    /**
     * Open a WebSocket connection for real-time event streaming.
     */
    fun connectWebSocket(): EmbyWebSocket {
        val url = http.buildWebSocketUrl()
        val socket = EmbyWebSocket(url)
        socket.connect()
        ws = socket
        return socket
    }

    fun disconnectWebSocket() {
        ws?.disconnect()
        ws = null
    }

    // ── Playback Commands (require targetSession) ──────────

    private fun requireSession(): String =
        targetSession?.id ?: throw IllegalStateException("No target session. Call targetPlayingSession() first.")

    /**
     * Start playing items on the target session.
     */
    fun play(itemIds: List<String>, playCommand: String = "PlayNow", startPositionTicks: Long = 0) {
        val sid = requireSession()
        http.play(sid, itemIds, playCommand, startPositionTicks)
        _state = ControllerState.PLAYING
    }

    /**
     * Pause playback.
     */
    fun pause() {
        val sid = requireSession()
        http.pause(sid)
        _state = ControllerState.PAUSED
    }

    /**
     * Resume (unpause) playback.
     */
    fun unpause() {
        val sid = requireSession()
        http.unpause(sid)
        _state = ControllerState.PLAYING
    }

    /**
     * Toggle pause/unpause.
     */
    fun togglePause() {
        val sid = requireSession()
        http.togglePause(sid)
        _state = if (_state == ControllerState.PAUSED) ControllerState.PLAYING else ControllerState.PAUSED
    }

    /**
     * Stop playback.
     */
    fun stop() {
        val sid = requireSession()
        http.stop(sid)
        _state = ControllerState.CONNECTED
        nowPlaying = null
    }

    /**
     * Seek to an absolute position (in ticks). 1 second = 10,000,000 ticks.
     */
    fun seek(positionTicks: Long) {
        val sid = requireSession()
        http.seek(sid, positionTicks)
    }

    /**
     * Seek to a position in seconds.
     */
    fun seekToSeconds(seconds: Double) {
        seek(seconds.secondsToTicks())
    }

    /**
     * Skip to the next track.
     */
    fun nextTrack() {
        val sid = requireSession()
        http.nextTrack(sid)
    }

    /**
     * Go to the previous track.
     */
    fun previousTrack() {
        val sid = requireSession()
        http.previousTrack(sid)
    }

    // ── Volume & General Commands ──────────────────────────

    /**
     * Set volume (0-100).
     */
    fun setVolume(volume: Int) {
        val sid = requireSession()
        http.setVolume(sid, volume.coerceIn(0, 100))
    }

    /**
     * Increase volume by [step] units (default 5).
     * Reads current volume from cached play state, adds step, clamps to 0-100.
     * @return The new volume level.
     */
    fun volumeUp(step: Int = 5): Int {
        val current = currentPlayState?.volumeLevel ?: 50
        val newVol = (current + step).coerceIn(0, 100)
        setVolume(newVol)
        return newVol
    }

    /**
     * Decrease volume by [step] units (default 5).
     * Reads current volume from cached play state, subtracts step, clamps to 0-100.
     * @return The new volume level.
     */
    fun volumeDown(step: Int = 5): Int {
        val current = currentPlayState?.volumeLevel ?: 50
        val newVol = (current - step).coerceIn(0, 100)
        setVolume(newVol)
        return newVol
    }

    /**
     * Mute the session.
     */
    fun mute() {
        val sid = requireSession()
        http.mute(sid)
    }

    /**
     * Unmute the session.
     */
    fun unmute() {
        val sid = requireSession()
        http.unmute(sid)
    }

    /**
     * Toggle mute.
     */
    fun toggleMute() {
        val sid = requireSession()
        http.toggleMute(sid)
    }

    /**
     * Set audio stream index.
     */
    fun setAudioStream(index: Int) {
        val sid = requireSession()
        http.setAudioStream(sid, index)
    }

    /**
     * Set subtitle stream index (-1 to disable).
     */
    fun setSubtitleStream(index: Int) {
        val sid = requireSession()
        http.setSubtitleStream(sid, index)
    }

    /**
     * Set playback rate.
     */
    fun setPlaybackRate(rate: Double) {
        val sid = requireSession()
        http.setPlaybackRate(sid, rate)
    }

    /**
     * Send an arbitrary general command.
     */
    fun sendGeneralCommand(commandName: String, arguments: Map<String, String> = emptyMap()) {
        val sid = requireSession()
        http.sendGeneralCommand(sid, commandName, arguments)
    }

    // ── Image URLs ─────────────────────────────────────────

    /**
     * Build a URL for any item's image.
     *
     * @param itemId The Emby item ID.
     * @param imageType "Primary", "Backdrop", "Thumb", "Logo", etc.
     * @param maxHeight Max height in pixels.
     * @param maxWidth Max width in pixels.
     */
    fun buildImageUrl(
        itemId: String,
        imageType: String = "Primary",
        maxHeight: Int? = 200,
        maxWidth: Int? = null
    ): String = http.buildImageUrl(itemId, imageType, maxHeight, maxWidth)

    /**
     * Get album art URL for the currently playing item.
     * Returns null if nothing is playing.
     *
     * @param maxHeight Maximum image height in pixels (default 200 for WearOS).
     */
    fun getAlbumArtUrl(maxHeight: Int = 200): String? {
        val item = nowPlaying ?: return null
        return http.buildAlbumArtUrl(item, maxHeight)
    }

    // ── Library Browsing ───────────────────────────────────

    private fun requireUserId(): String =
        http.currentUserId ?: throw IllegalStateException("No user ID. Call authenticate() first.")

    /**
     * Browse the user's media library.
     *
     * @param includeItemTypes Filter by type: "Audio", "MusicAlbum", "Playlist", "MusicArtist", etc.
     * @param parentId Browse within a specific folder/collection.
     * @param sortBy Sort field: "SortName", "Random", "DateCreated", "PlayCount", etc.
     * @param sortOrder "Ascending" or "Descending".
     * @param limit Maximum results.
     * @param startIndex Offset for pagination.
     * @param searchTerm Free-text search.
     * @param recursive Search sub-folders recursively.
     */
    fun browseLibrary(
        includeItemTypes: String? = null,
        parentId: String? = null,
        sortBy: String? = null,
        sortOrder: String? = null,
        limit: Int? = null,
        startIndex: Int? = null,
        searchTerm: String? = null,
        recursive: Boolean = true
    ): ItemsResponse {
        return http.getItems(
            userId = requireUserId(),
            includeItemTypes = includeItemTypes,
            parentId = parentId,
            sortBy = sortBy,
            sortOrder = sortOrder,
            limit = limit,
            startIndex = startIndex,
            searchTerm = searchTerm,
            recursive = recursive
        )
    }

    /**
     * Search the media library.
     */
    fun searchLibrary(searchTerm: String, includeItemTypes: String? = null, limit: Int = 20): ItemsResponse {
        return http.searchItems(requireUserId(), searchTerm, includeItemTypes, limit)
    }

    /**
     * Get a random audio track from the user's library.
     * Useful for "shake to shuffle" or random play features.
     */
    fun getRandomTrack(): LibraryItem? {
        return http.getRandomTrack(requireUserId())
    }

    /**
     * Get a random track and immediately play it on the target session.
     * Combines library browsing (G4) with playback (existing).
     *
     * @return The [LibraryItem] that was played, or null if library is empty.
     */
    fun playRandomTrack(): LibraryItem? {
        val track = getRandomTrack() ?: return null
        play(listOf(track.id))
        return track
    }

    /**
     * Get recently added audio items.
     */
    fun getLatestTracks(limit: Int = 20): List<LibraryItem> {
        return http.getLatestItems(requireUserId(), includeItemTypes = "Audio", limit = limit)
    }

    /**
     * Get user's playlists.
     */
    fun getPlaylists(): ItemsResponse {
        return http.getPlaylists(requireUserId())
    }

    /**
     * Get items in a specific playlist.
     */
    fun getPlaylistItems(playlistId: String): ItemsResponse {
        return http.getPlaylistItems(requireUserId(), playlistId)
    }

    /**
     * Play all items from a playlist on the target session.
     */
    fun playPlaylist(playlistId: String) {
        val items = getPlaylistItems(playlistId)
        val ids = items.items.map { it.id }
        if (ids.isNotEmpty()) {
            play(ids)
        }
    }

    // ── Progress Reporting ─────────────────────────────────

    /**
     * Send a one-shot progress report.
     */
    fun reportProgress(eventName: String = "TimeUpdate") {
        val item = nowPlaying ?: return
        val ps = currentPlayState ?: return
        http.reportProgress(
            PlaybackProgressReport(
                itemId = item.id,
                positionTicks = ps.positionTicks ?: 0,
                isPaused = ps.isPaused,
                isMuted = ps.isMuted,
                volumeLevel = ps.volumeLevel ?: 100,
                eventName = eventName
            )
        )
    }

    /**
     * Start periodic progress reporting every 10 seconds.
     */
    fun startProgressReporting() {
        stopProgressReporting()
        progressJob = scope.launch {
            while (isActive) {
                try {
                    refreshSession()
                    reportProgress("TimeUpdate")
                } catch (e: Exception) {
                    println("[Progress] Error: ${e.message}")
                }
                delay(10_000)
            }
        }
    }

    /**
     * Stop periodic progress reporting.
     */
    fun stopProgressReporting() {
        progressJob?.cancel()
        progressJob = null
    }

    /**
     * Report playback stopped.
     */
    fun reportPlaybackStopped() {
        val item = nowPlaying ?: return
        val ps = currentPlayState
        http.reportPlaybackStopped(
            PlaybackStoppedReport(
                itemId = item.id,
                positionTicks = ps?.positionTicks ?: 0
            )
        )
    }

    // ── Convenience: display now playing info ──────────────

    fun getNowPlayingInfo(): String {
        refreshSession()
        val np = nowPlaying ?: return "Nothing playing"
        val ps = currentPlayState
        val position = ps?.positionTicks?.ticksToFormattedTime() ?: "?"
        val duration = np.runTimeTicks.ticksToFormattedTime()
        val status = if (ps?.isPaused == true) "⏸ Paused" else "▶ Playing"
        val vol = ps?.volumeLevel?.let { "Vol: $it%" } ?: ""
        val artUrl = getAlbumArtUrl()
        return buildString {
            appendLine("$status: ${np.name}")
            if (np.albumArtist.isNotEmpty()) appendLine("  Artist: ${np.albumArtist}")
            if (np.album.isNotEmpty()) appendLine("  Album: ${np.album}")
            appendLine("  Position: $position / $duration")
            if (vol.isNotEmpty()) appendLine("  $vol")
            if (artUrl != null) appendLine("  Art: $artUrl")
            appendLine("  Type: ${np.type} | Session: ${targetSession?.id}")
        }
    }

    // ── Cleanup ────────────────────────────────────────────

    fun close() {
        stopProgressReporting()
        disconnectWebSocket()
        http.close()
        scope.cancel()
        _state = ControllerState.DISCONNECTED
    }
}
