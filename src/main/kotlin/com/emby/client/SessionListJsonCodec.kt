package com.emby.client

import com.emby.client.model.NowPlayingItem
import com.emby.client.model.PlayState
import com.emby.client.model.SessionInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Decodes **GET /Sessions** payloads defensively: one bad array element does not drop the whole list.
 * If strict [SessionInfo] decoding fails (common on TV clients with odd nested DTOs), falls back to
 * a loose parse of top-level fields so the device still appears in the UI.
 *
 * Merges primary and supplemental session lists (e.g. Jellyfin with and without
 * `ControllableByUserId`) by a stable session key.
 */
object SessionListJsonCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun decodeSessionsArrayLenient(body: String): List<SessionInfo> {
        return runCatching {
            when (val root = json.parseToJsonElement(body)) {
                is JsonArray ->
                    root.mapNotNull { el -> decodeSessionElement(el) }
                else -> emptyList()
            }
        }.getOrElse { emptyList() }
    }

    internal fun decodeSessionElement(el: JsonElement): SessionInfo? {
        runCatching { json.decodeFromJsonElement(SessionInfo.serializer(), el) }
            .onSuccess { return it }
        val obj = el as? JsonObject ?: return null
        return decodeSessionLoose(obj)
    }

    private fun decodeSessionLoose(o: JsonObject): SessionInfo? {
        var id = o.firstNonBlankStringOrEmpty("Id", "id")
        val deviceId = o.firstNonBlankStringOrEmpty("DeviceId", "deviceId")
        if (id.isBlank() && deviceId.isNotBlank()) {
            id = "device:$deviceId"
        }
        if (id.isBlank()) return null

        val npEl = o["NowPlayingItem"] ?: o["nowPlayingItem"]
        val nowPlaying = npEl?.let { nested ->
            runCatching { json.decodeFromJsonElement(NowPlayingItem.serializer(), nested) }.getOrNull()
        }

        val psEl = o["PlayState"] ?: o["playState"]
        val playState = psEl?.let { nested ->
            runCatching { json.decodeFromJsonElement(PlayState.serializer(), nested) }.getOrNull()
        }

        return SessionInfo(
            id = id,
            serverId = o.firstNonBlankStringOrEmpty("ServerId", "serverId"),
            deviceId = deviceId,
            deviceName = o.firstNonBlankStringOrEmpty("DeviceName", "deviceName"),
            client = o.firstNonBlankStringOrEmpty("Client", "client"),
            userName = o.firstNonBlankStringOrEmpty("UserName", "userName"),
            userId = o.firstNonBlankStringOrEmpty("UserId", "userId"),
            applicationVersion = o.firstNonBlankStringOrEmpty("ApplicationVersion", "applicationVersion"),
            playState = playState,
            nowPlayingItem = nowPlaying,
            supportsRemoteControl = o.firstBooleanOrFalse("SupportsRemoteControl", "supportsRemoteControl"),
            playableMediaTypes = emptyList(),
            playlistIndex = o.firstIntLenient("PlaylistIndex", "playlistIndex") ?: 0,
            playlistLength = o.firstIntLenient("PlaylistLength", "playlistLength") ?: 0,
        )
    }

    fun mergeDistinctBySessionId(primary: List<SessionInfo>, secondary: List<SessionInfo>): List<SessionInfo> =
        (primary + secondary).distinctBy { sessionKey(it) }

    fun sessionKey(s: SessionInfo): String =
        s.id.ifBlank { "device:${s.deviceId}" }.ifBlank { "${s.client}|${s.deviceName}" }

    /** Jellyfin `GET /Users` — extracts user ids (PascalCase or camelCase). */
    fun parseUserIdsFromUsersResponse(body: String): List<String> {
        return runCatching {
            when (val root = json.parseToJsonElement(body)) {
                is JsonArray ->
                    root.mapNotNull { el ->
                        val o = el as? JsonObject ?: return@mapNotNull null
                        o.firstNonBlankString("Id", "id")
                    }
                else -> emptyList()
            }
        }.getOrElse { emptyList() }
    }
}
