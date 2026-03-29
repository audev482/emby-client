package com.emby.client

import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Reusable helpers for Jellyfin/Emby JSON: APIs mix **PascalCase** and **camelCase**, and sometimes
 * send booleans as strings. Used by [SessionListJsonCodec], [PublicUsersCodec], and any future
 * lenient decoders in this module.
 */
internal fun JsonObject.firstNonBlankString(vararg keys: String): String? {
    for (k in keys) {
        val p = this[k] as? JsonPrimitive ?: continue
        p.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return null
}

internal fun JsonObject.firstNonBlankStringOrEmpty(vararg keys: String): String =
    firstNonBlankString(*keys) ?: ""

/** First matching boolean primitive, or `"true"` / `"false"` strings (case-insensitive). */
internal fun JsonObject.firstBooleanLenient(vararg keys: String): Boolean? {
    for (k in keys) {
        val p = this[k] as? JsonPrimitive ?: continue
        p.booleanOrNull?.let { return it }
        p.contentOrNull?.lowercase(Locale.ROOT)?.let { s ->
            when (s) {
                "true" -> return true
                "false" -> return false
            }
        }
    }
    return null
}

internal fun JsonObject.firstBooleanOrFalse(vararg keys: String): Boolean =
    firstBooleanLenient(*keys) ?: false

internal fun JsonObject.firstIntLenient(vararg keys: String): Int? {
    for (k in keys) {
        val p = this[k] as? JsonPrimitive ?: continue
        p.contentOrNull?.toIntOrNull()?.let { return it }
    }
    return null
}
