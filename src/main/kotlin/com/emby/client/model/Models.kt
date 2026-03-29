package com.emby.client.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ── Authentication ──────────────────────────────────────────

@Serializable
data class AuthRequest(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val password: String
)

@Serializable
data class AuthResponse(
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("ServerId") val serverId: String,
    @SerialName("User") val user: UserInfo,
    @SerialName("SessionInfo") val sessionInfo: SessionInfo
)

@Serializable
data class UserInfo(
    @SerialName("Name") val name: String,
    @SerialName("Id") val id: String,
    @SerialName("ServerId") val serverId: String,
    @SerialName("HasPassword") val hasPassword: Boolean = false
)

// ── Server Info ─────────────────────────────────────────────

@Serializable
data class PublicServerInfo(
    @SerialName("ServerName") val serverName: String,
    @SerialName("Version") val version: String,
    @SerialName("Id") val id: String,
    @SerialName("LocalAddresses") val localAddresses: List<String> = emptyList(),
    @SerialName("RemoteAddresses") val remoteAddresses: List<String> = emptyList()
)

// ── Sessions ────────────────────────────────────────────────

@Serializable
data class SessionInfo(
    @SerialName("Id") val id: String,
    @SerialName("ServerId") val serverId: String = "",
    @SerialName("DeviceId") val deviceId: String = "",
    @SerialName("DeviceName") val deviceName: String = "",
    @SerialName("Client") val client: String = "",
    @SerialName("UserName") val userName: String = "",
    @SerialName("UserId") val userId: String = "",
    @SerialName("ApplicationVersion") val applicationVersion: String = "",
    @SerialName("PlayState") val playState: PlayState? = null,
    @SerialName("NowPlayingItem") val nowPlayingItem: NowPlayingItem? = null,
    @SerialName("SupportsRemoteControl") val supportsRemoteControl: Boolean = false,
    @SerialName("PlayableMediaTypes") val playableMediaTypes: List<String> = emptyList(),
    @SerialName("PlaylistIndex") val playlistIndex: Int = 0,
    @SerialName("PlaylistLength") val playlistLength: Int = 0
)

@Serializable
data class PlayState(
    @SerialName("CanSeek") val canSeek: Boolean = false,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("IsMuted") val isMuted: Boolean = false,
    @SerialName("PositionTicks") val positionTicks: Long? = null,
    @SerialName("VolumeLevel") val volumeLevel: Int? = null,
    @SerialName("RepeatMode") val repeatMode: String = "RepeatNone",
    @SerialName("Shuffle") val shuffle: Boolean = false,
    @SerialName("PlaybackRate") val playbackRate: Double = 1.0
)

@Serializable
data class NowPlayingItem(
    @SerialName("Name") val name: String = "",
    @SerialName("Id") val id: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("Album") val album: String = "",
    @SerialName("AlbumArtist") val albumArtist: String = "",
    @SerialName("AlbumId") val albumId: String = "",
    @SerialName("Artists") val artists: List<String> = emptyList(),
    @SerialName("RunTimeTicks") val runTimeTicks: Long = 0,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("MediaType") val mediaType: String = "",
    @SerialName("ServerId") val serverId: String = ""
)

// ── Playback Progress ───────────────────────────────────────

@Serializable
data class PlaybackProgressReport(
    @SerialName("ItemId") val itemId: String,
    @SerialName("PositionTicks") val positionTicks: Long = 0,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("IsMuted") val isMuted: Boolean = false,
    @SerialName("VolumeLevel") val volumeLevel: Int = 100,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay",
    @SerialName("EventName") val eventName: String = "TimeUpdate",
    @SerialName("CanSeek") val canSeek: Boolean = true
)

@Serializable
data class PlaybackStoppedReport(
    @SerialName("ItemId") val itemId: String,
    @SerialName("PositionTicks") val positionTicks: Long = 0
)

// ── WebSocket Messages ──────────────────────────────────────

@Serializable
data class WebSocketMessage(
    @SerialName("MessageType") val messageType: String,
    @SerialName("Data") val data: kotlinx.serialization.json.JsonElement? = null
)

@Serializable
data class WebSocketOutbound(
    @SerialName("MessageType") val messageType: String,
    @SerialName("Data") val data: String = ""
)

// ── General Command ─────────────────────────────────────────

/**
 * Shape of **POST /Sessions/{id}/Command** body (Jellyfin/Emby).
 * The client builds this in [com.emby.client.transport.buildGeneralCommandJson]; do not use
 * **POST .../Command/{name}** with a body — that route ignores arguments such as `Volume`.
 */
@Serializable
data class GeneralCommand(
    @SerialName("Name") val name: String,
    @SerialName("Arguments") val arguments: Map<String, String> = emptyMap()
)

// ── Play Request ────────────────────────────────────────────

@Serializable
data class PlayRequest(
    val sessionId: String,
    val itemIds: List<String>,
    val playCommand: String = "PlayNow",
    val startPositionTicks: Long = 0
)

// ── Convenience: tick conversion ────────────────────────────

/** 1 second = 10,000,000 ticks (100-nanosecond units) */
const val TICKS_PER_SECOND = 10_000_000L
const val TICKS_PER_MILLISECOND = 10_000L

fun Long.ticksToSeconds(): Double = this.toDouble() / TICKS_PER_SECOND
fun Long.ticksToFormattedTime(): String {
    val totalSeconds = (this / TICKS_PER_SECOND).toInt()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}

fun Double.secondsToTicks(): Long = (this * TICKS_PER_SECOND).toLong()

// ── Library Items ───────────────────────────────────────────

/**
 * Response from /Users/{id}/Items and similar endpoints.
 */
@Serializable
data class ItemsResponse(
    @SerialName("Items") val items: List<LibraryItem> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0
)

/**
 * An item from the Emby media library (audio track, album, playlist, etc.).
 */
@Serializable
data class LibraryItem(
    @SerialName("Name") val name: String = "",
    @SerialName("Id") val id: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("Album") val album: String = "",
    @SerialName("AlbumArtist") val albumArtist: String = "",
    @SerialName("AlbumId") val albumId: String = "",
    @SerialName("Artists") val artists: List<String> = emptyList(),
    @SerialName("RunTimeTicks") val runTimeTicks: Long = 0,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("MediaType") val mediaType: String = "",
    @SerialName("ServerId") val serverId: String = "",
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("CollectionType") val collectionType: String = "",
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap()
)

// ── Discovered Server ───────────────────────────────────────

/**
 * Represents an Emby server discovered on the local network.
 *
 * Contains server metadata retrieved from the Emby public API endpoint,
 * along with the host/port used to reach it and which discovery methods found it.
 */
data class DiscoveredServer(
    /** The IP address or hostname of the server. */
    val host: String,
    /** The HTTP API port (typically 8096). */
    val port: Int,
    /** The server's display name (e.g., "TOWER"). */
    val serverName: String? = null,
    /** The Emby server version (e.g., "4.9.3.0"). */
    val version: String? = null,
    /** The unique server ID. */
    val serverId: String? = null,
    /** Local addresses advertised by the server. */
    val localAddresses: List<String> = emptyList(),
    /** Which discovery method(s) found this server. */
    val discoveredVia: Set<DiscoveryMethod> = emptySet()
) {
    /** The full HTTP URL for this server. */
    val url: String get() = "http://$host:$port"

    override fun toString(): String = buildString {
        append(serverName ?: host)
        append(" @ $url")
        version?.let { append(" (v$it)") }
        if (discoveredVia.isNotEmpty()) append(" [${discoveredVia.joinToString(",")}]")
    }
}

/** How a server was discovered. */
enum class DiscoveryMethod {
    /** Emby UDP broadcast on port 7359. */
    UDP_BROADCAST,
    /** TCP port scan + Emby API probe. */
    NETWORK_SCAN,
    /** SSDP/UPnP multicast. */
    SSDP
}
