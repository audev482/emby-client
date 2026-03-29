package com.emby.client.transport

import com.emby.client.PublicLoginUser
import com.emby.client.PublicUsersCodec
import com.emby.client.SessionListJsonCodec
import com.emby.client.SessionPlayingSelector
import com.emby.client.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * HTTP transport layer for the Emby REST API.
 *
 * Handles authentication, session discovery, playstate commands,
 * general commands, seek, volume, progress reporting, image URLs,
 * library browsing, and server reachability.
 */
class EmbyHttpClient(
    private val serverUrl: String,
    private val clientName: String = "EmbyKotlinClient",
    private val deviceName: String = "KotlinController",
    private val deviceId: String = "emby-kotlin-${System.currentTimeMillis()}",
    private val clientVersion: String = "1.0.0"
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private var accessToken: String? = null
    private var userId: String? = null

    val baseUrl: String get() = serverUrl
    val token: String? get() = accessToken
    val currentUserId: String? get() = userId
    val currentDeviceId: String get() = deviceId

    // ── Emby authorization header ──────────────────────────

    private fun embyAuthHeader(): String =
        """MediaBrowser Client="$clientName", Device="$deviceName", DeviceId="$deviceId", Version="$clientVersion""""

    // ── Request helpers ────────────────────────────────────

    private fun buildRequest(url: String): Request.Builder {
        val builder = Request.Builder().url(url)
        builder.addHeader("X-Emby-Authorization", embyAuthHeader())
        accessToken?.let { builder.addHeader("X-Emby-Token", it) }
        return builder
    }

    private fun executeRequest(request: Request): String {
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful && response.code != 204) {
                throw EmbyApiException(response.code, body)
            }
            return body
        }
    }

    private fun post(url: String, jsonBody: String = ""): String {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val body = jsonBody.toRequestBody(mediaType)
        val request = buildRequest(url).post(body).build()
        return executeRequest(request)
    }

    private fun get(url: String): String {
        val request = buildRequest(url).get().build()
        return executeRequest(request)
    }

    // ── Public Server Info (no auth needed) ────────────────

    fun getPublicInfo(): PublicServerInfo {
        val request = Request.Builder()
            .url("$serverUrl/System/Info/Public")
            .get()
            .build()
        val body = executeRequest(request)
        return json.decodeFromString(body)
    }

    // ── Authentication ─────────────────────────────────────

    /**
     * Authenticate by username and password.
     * POST /Users/AuthenticateByName
     */
    fun authenticate(username: String, password: String = ""): AuthResponse {
        val authReq = AuthRequest(username, password)
        val body = json.encodeToString(authReq)
        val response = post("$serverUrl/Users/AuthenticateByName", body)
        val authResponse = json.decodeFromString<AuthResponse>(response)
        accessToken = authResponse.accessToken
        userId = authResponse.user.id
        return authResponse
    }

    /**
     * Set a pre-existing access token (skip auth flow).
     */
    fun setToken(token: String) {
        accessToken = token
    }

    /**
     * Set user ID (for library browsing without re-authenticating).
     */
    fun setUserId(id: String) {
        userId = id
    }

    // ── Public users (no access token) ─────────────────────

    /**
     * Jellyfin `GET /Users/Public` — users shown on the login screen. Does not send [accessToken].
     * Returns empty on failure (unsupported server, wizard, network).
     */
    fun fetchPublicLoginUsers(): List<PublicLoginUser> {
        return runCatching {
            val url = serverUrl.trimEnd('/') + "/Users/Public"
            val body = getWithoutAccessToken(url)
            PublicUsersCodec.parseLoginUsers(body)
        }.getOrElse { emptyList() }
    }

    private fun getWithoutAccessToken(fullUrl: String): String {
        val request = Request.Builder()
            .url(fullUrl)
            .header("X-Emby-Authorization", embyAuthHeader())
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful && response.code != 204) {
                throw EmbyApiException(response.code, body)
            }
            return body
        }
    }

    // ── Session Discovery ──────────────────────────────────

    /**
     * GET /Sessions — returns active sessions visible to the authenticated user.
     *
     * **Jellyfin** may hide other users' clients unless the account is an administrator or has
     * *Remote control of other users*. This method merges:
     *  - `GET /Sessions`
     *  - `GET /Sessions?ControllableByUserId=` / `controllableByUserId=` for the current user (both casings)
     *  - When `GET /Users` succeeds, the same for **each** other user id (helps when the server
     *    only exposes household sessions through per-user controllable queries).
     *
     * Failing requests are skipped. Arrays are decoded per element with a **loose fallback** when
     * strict parsing fails (some TV clients send nested DTOs that break [SessionInfo] decoding).
     */
    fun getSessions(): List<SessionInfo> {
        val merged = LinkedHashMap<String, SessionInfo>()
        fun ingest(list: List<SessionInfo>) {
            for (s in list) {
                merged.putIfAbsent(SessionListJsonCodec.sessionKey(s), s)
            }
        }
        fun tryIngest(url: String) {
            runCatching { ingest(SessionListJsonCodec.decodeSessionsArrayLenient(get(url))) }
        }

        val sessionsPath = "$serverUrl/Sessions"
        tryIngest(sessionsPath)

        val uid = userId
        if (!uid.isNullOrBlank()) {
            val httpBase = sessionsPath.toHttpUrlOrNull()
            fun sessionsUrl(param: String, value: String): String =
                httpBase?.newBuilder()
                    ?.addQueryParameter(param, value)
                    ?.build()
                    ?.toString()
                    ?: "$sessionsPath?$param=$value"

            tryIngest(sessionsUrl("ControllableByUserId", uid))
            tryIngest(sessionsUrl("controllableByUserId", uid))

            runCatching { get("$serverUrl/Users") }.onSuccess { usersBody ->
                val others = SessionListJsonCodec.parseUserIdsFromUsersResponse(usersBody)
                    .filterNot { it.equals(uid, ignoreCase = true) }
                    .take(25)
                for (other in others) {
                    tryIngest(sessionsUrl("ControllableByUserId", other))
                    tryIngest(sessionsUrl("controllableByUserId", other))
                }
            }
        }

        return merged.values.toList()
    }

    /**
     * Find the best session to control (active playback and remote control preferred).
     */
    fun getPlayingSession(): SessionInfo? =
        SessionPlayingSelector.selectBestPlayingSession(getSessions())

    /**
     * Find a session by its device name (case-insensitive partial match).
     */
    fun findSessionByDevice(deviceNameQuery: String): SessionInfo? =
        getSessions().firstOrNull {
            it.deviceName.contains(deviceNameQuery, ignoreCase = true)
        }

    // ── Playstate Commands ─────────────────────────────────

    /**
     * POST /Sessions/{id}/Playing?ItemIds=...&PlayCommand=PlayNow
     */
    fun play(sessionId: String, itemIds: List<String>, playCommand: String = "PlayNow", startPositionTicks: Long = 0) {
        val ids = itemIds.joinToString(",")
        var url = "$serverUrl/Sessions/$sessionId/Playing?ItemIds=$ids&PlayCommand=$playCommand"
        if (startPositionTicks > 0) {
            url += "&StartPositionTicks=$startPositionTicks"
        }
        post(url)
    }

    /**
     * POST /Sessions/{id}/Playing/Pause
     */
    fun pause(sessionId: String) {
        post("$serverUrl/Sessions/$sessionId/Playing/Pause")
    }

    /**
     * POST /Sessions/{id}/Playing/Unpause
     */
    fun unpause(sessionId: String) {
        post("$serverUrl/Sessions/$sessionId/Playing/Unpause")
    }

    /**
     * POST /Sessions/{id}/Playing/PlayPause (toggle)
     */
    fun togglePause(sessionId: String) {
        post("$serverUrl/Sessions/$sessionId/Playing/PlayPause")
    }

    /**
     * POST /Sessions/{id}/Playing/Stop
     */
    fun stop(sessionId: String) {
        post("$serverUrl/Sessions/$sessionId/Playing/Stop")
    }

    /**
     * POST /Sessions/{id}/Playing/Seek?SeekPositionTicks={ticks}
     * Position is absolute (not relative).
     */
    fun seek(sessionId: String, positionTicks: Long) {
        post("$serverUrl/Sessions/$sessionId/Playing/Seek?SeekPositionTicks=$positionTicks")
    }

    /**
     * POST /Sessions/{id}/Playing/NextTrack
     */
    fun nextTrack(sessionId: String) {
        post("$serverUrl/Sessions/$sessionId/Playing/NextTrack")
    }

    /**
     * POST /Sessions/{id}/Playing/PreviousTrack
     */
    fun previousTrack(sessionId: String) {
        post("$serverUrl/Sessions/$sessionId/Playing/PreviousTrack")
    }

    // ── General Commands (volume, audio, subtitles, etc.) ──

    /**
     * Sends a general remote-control command with arguments.
     *
     * Uses **POST /Sessions/{id}/Command** with a JSON body `{ "Name", "Arguments" }`.
     * Jellyfin/Emby’s **POST .../Command/{name}** route ignores the body and cannot carry
     * `Volume`, `Index`, etc., so volume never changed when only the path variant was used.
     */
    fun sendGeneralCommand(sessionId: String, commandName: String, arguments: Map<String, String> = emptyMap()) {
        val body = buildGeneralCommandJson(commandName, arguments)
        post("$serverUrl/Sessions/$sessionId/Command", body)
    }

    /**
     * Set volume (0-100).
     */
    fun setVolume(sessionId: String, volume: Int) {
        sendGeneralCommand(sessionId, "SetVolume", mapOf("Volume" to volume.toString()))
    }

    /**
     * Mute the session.
     */
    fun mute(sessionId: String) {
        sendGeneralCommand(sessionId, "Mute")
    }

    /**
     * Unmute the session.
     */
    fun unmute(sessionId: String) {
        sendGeneralCommand(sessionId, "Unmute")
    }

    /**
     * Toggle mute.
     */
    fun toggleMute(sessionId: String) {
        sendGeneralCommand(sessionId, "ToggleMute")
    }

    /**
     * Set audio stream index.
     */
    fun setAudioStream(sessionId: String, index: Int) {
        sendGeneralCommand(sessionId, "SetAudioStreamIndex", mapOf("Index" to index.toString()))
    }

    /**
     * Set subtitle stream index (-1 to disable).
     */
    fun setSubtitleStream(sessionId: String, index: Int) {
        sendGeneralCommand(sessionId, "SetSubtitleStreamIndex", mapOf("Index" to index.toString()))
    }

    /**
     * Set playback rate.
     */
    fun setPlaybackRate(sessionId: String, rate: Double) {
        sendGeneralCommand(sessionId, "SetPlaybackRate", mapOf("PlaybackRate" to rate.toString()))
    }

    // ── Progress Reporting ─────────────────────────────────

    /**
     * POST /Sessions/Playing/Progress
     * Must be sent every 10 seconds and immediately after user interaction.
     */
    fun reportProgress(report: PlaybackProgressReport) {
        val body = json.encodeToString(report)
        post("$serverUrl/Sessions/Playing/Progress", body)
    }

    /**
     * POST /Sessions/Playing/Stopped
     */
    fun reportPlaybackStopped(report: PlaybackStoppedReport) {
        val body = json.encodeToString(report)
        post("$serverUrl/Sessions/Playing/Stopped", body)
    }

    // ── Image URLs ─────────────────────────────────────────

    /**
     * Build a URL for an item's image (album art, poster, etc.).
     *
     * Example: /Items/{id}/Images/Primary?maxHeight=200&api_key={token}
     *
     * @param itemId The item ID (use albumId for album art, or item id for track art).
     * @param imageType Image type: "Primary", "Backdrop", "Thumb", "Logo", etc.
     * @param maxHeight Maximum height in pixels (Emby will scale proportionally).
     * @param maxWidth Maximum width in pixels (optional, use instead of or with maxHeight).
     */
    fun buildImageUrl(
        itemId: String,
        imageType: String = "Primary",
        maxHeight: Int? = 200,
        maxWidth: Int? = null
    ): String {
        val params = buildList {
            maxHeight?.let { add("maxHeight=$it") }
            maxWidth?.let { add("maxWidth=$it") }
            accessToken?.let { add("api_key=$it") }
        }
        val query = if (params.isNotEmpty()) "?${params.joinToString("&")}" else ""
        return "$serverUrl/Items/$itemId/Images/$imageType$query"
    }

    /**
     * Build album art URL for a [NowPlayingItem].
     * Prefers albumId (higher quality album art), falls back to item id.
     */
    fun buildAlbumArtUrl(item: NowPlayingItem, maxHeight: Int = 200): String {
        val id = item.albumId.ifEmpty { item.id }
        return buildImageUrl(id, maxHeight = maxHeight)
    }

    // ── Library Browsing ───────────────────────────────────

    /**
     * Browse user's media library.
     *
     * GET /Users/{userId}/Items
     *
     * @param userId The user ID.
     * @param includeItemTypes Comma-separated types: "Audio", "MusicAlbum", "Playlist", "MusicArtist", etc.
     * @param parentId Filter to items within a specific parent folder/collection.
     * @param sortBy Sort field: "SortName", "Random", "DateCreated", "PlayCount", etc.
     * @param sortOrder "Ascending" or "Descending".
     * @param limit Maximum number of items to return.
     * @param startIndex For pagination — skip this many items.
     * @param searchTerm Free-text search filter.
     * @param recursive Whether to search recursively into sub-folders.
     * @param fields Additional fields to include (comma-separated).
     */
    fun getItems(
        userId: String,
        includeItemTypes: String? = null,
        parentId: String? = null,
        sortBy: String? = null,
        sortOrder: String? = null,
        limit: Int? = null,
        startIndex: Int? = null,
        searchTerm: String? = null,
        recursive: Boolean = true,
        fields: String? = null
    ): ItemsResponse {
        val params = buildList {
            includeItemTypes?.let { add("IncludeItemTypes=$it") }
            parentId?.let { add("ParentId=$it") }
            sortBy?.let { add("SortBy=$it") }
            sortOrder?.let { add("SortOrder=$it") }
            limit?.let { add("Limit=$it") }
            startIndex?.let { add("StartIndex=$it") }
            searchTerm?.let { add("SearchTerm=$it") }
            if (recursive) add("Recursive=true")
            fields?.let { add("Fields=$it") }
        }
        val query = if (params.isNotEmpty()) "?${params.joinToString("&")}" else ""
        val body = get("$serverUrl/Users/$userId/Items$query")
        return json.decodeFromString(body)
    }

    /**
     * Get recently added items for a user.
     *
     * GET /Users/{userId}/Items/Latest
     */
    fun getLatestItems(userId: String, includeItemTypes: String? = "Audio", limit: Int = 20): List<LibraryItem> {
        val params = buildList {
            includeItemTypes?.let { add("IncludeItemTypes=$it") }
            add("Limit=$limit")
        }
        val query = "?${params.joinToString("&")}"
        val body = get("$serverUrl/Users/$userId/Items/Latest$query")
        return json.decodeFromString(body)
    }

    /**
     * Get a single random audio track from the user's library.
     * Useful for "shuffle" / "shake to play random" features.
     */
    fun getRandomTrack(userId: String): LibraryItem? {
        val response = getItems(
            userId = userId,
            includeItemTypes = "Audio",
            sortBy = "Random",
            limit = 1
        )
        return response.items.firstOrNull()
    }

    /**
     * Search the media library.
     */
    fun searchItems(userId: String, searchTerm: String, includeItemTypes: String? = null, limit: Int = 20): ItemsResponse {
        return getItems(
            userId = userId,
            searchTerm = searchTerm,
            includeItemTypes = includeItemTypes,
            limit = limit
        )
    }

    /**
     * Get playlists for a user.
     */
    fun getPlaylists(userId: String): ItemsResponse {
        return getItems(
            userId = userId,
            includeItemTypes = "Playlist"
        )
    }

    /**
     * Get items in a playlist.
     */
    fun getPlaylistItems(userId: String, playlistId: String): ItemsResponse {
        val body = get("$serverUrl/Playlists/$playlistId/Items?UserId=$userId")
        return json.decodeFromString(body)
    }

    // ── Server Reachability ────────────────────────────────

    /**
     * Check if the server is reachable by hitting the public info endpoint.
     * Returns true if the server responds, false on any error.
     *
     * Uses a short timeout to avoid blocking.
     */
    fun isReachable(timeoutMs: Long = 3000): Boolean {
        return try {
            val client = OkHttpClient.Builder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            val request = Request.Builder()
                .url("$serverUrl/System/Info/Public")
                .get()
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Get the server's display name, or null if unreachable.
     * Non-throwing wrapper around [getPublicInfo].
     */
    fun getServerName(): String? {
        return try {
            getPublicInfo().serverName
        } catch (_: Exception) {
            null
        }
    }

    // ── WebSocket URL builder ──────────────────────────────

    /**
     * Build the WebSocket URL for this server + credentials.
     * ws://{host}/embywebsocket?api_key={token}&deviceId={deviceId}
     */
    fun buildWebSocketUrl(): String {
        val wsBase = serverUrl.replace("http://", "ws://").replace("https://", "wss://")
        return "$wsBase/embywebsocket?api_key=${accessToken}&deviceId=$deviceId"
    }

    // ── Cleanup ────────────────────────────────────────────

    fun close() {
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }
}

private val jsonForGeneralCommands = Json { encodeDefaults = false }

/**
 * Builds the JSON body for [EmbyHttpClient.sendGeneralCommand].
 * Exposed for tests; encodes `Volume`, `Index`, and `PlaybackRate` as JSON numbers.
 */
internal fun buildGeneralCommandJson(commandName: String, arguments: Map<String, String>): String {
    val root = buildJsonObject {
        put("Name", commandName)
        putJsonObject("Arguments") {
            arguments.forEach { (key, value) ->
                when (key) {
                    "Volume", "Index" -> put(key, JsonPrimitive(value.toInt()))
                    "PlaybackRate" -> put(key, JsonPrimitive(value.toDouble()))
                    else -> put(key, JsonPrimitive(value))
                }
            }
        }
    }
    return jsonForGeneralCommands.encodeToString(root)
}

class EmbyApiException(val statusCode: Int, val body: String) :
    IOException("Emby API error $statusCode: $body")
