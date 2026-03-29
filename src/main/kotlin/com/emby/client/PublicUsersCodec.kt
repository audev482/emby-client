package com.emby.client

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Jellyfin / Emby-style **GET /Users/Public** entry (passwordless login screen).
 */
data class PublicLoginUser(
    val loginName: String,
    /** Null if the server did not send a flag (treat as unknown). */
    val hasPassword: Boolean? = null,
)

object PublicUsersCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseLoginUsers(body: String): List<PublicLoginUser> {
        return runCatching {
            when (val root = json.parseToJsonElement(body)) {
                is JsonArray ->
                    root.mapNotNull { el ->
                        val o = el as? JsonObject ?: return@mapNotNull null
                        val name = o.firstNonBlankString("Name", "name")
                        val username = o.firstNonBlankString("Username", "username")
                        val login = username ?: name ?: return@mapNotNull null
                        val hasPw =
                            o.firstBooleanLenient("HasConfiguredPassword", "hasConfiguredPassword")
                                ?: o.firstBooleanLenient("HasPassword", "hasPassword")
                        PublicLoginUser(loginName = login, hasPassword = hasPw)
                    }
                else -> emptyList()
            }
        }.getOrElse { emptyList() }
    }
}

/**
 * Picks which name to pass to **AuthenticateByName** when the household is assumed to use one
 * passwordless (empty string) account.
 */
object LoginUsernameSelector {

    /** Null when the server returned no public users (caller should show an error, not guess a name). */
    fun select(users: List<PublicLoginUser>): String? {
        if (users.isEmpty()) return null
        val noPw = users.filter { it.hasPassword == false }
        return when {
            noPw.size == 1 -> noPw.first().loginName
            users.size == 1 -> users.first().loginName
            noPw.isNotEmpty() -> noPw.minBy { it.loginName.lowercase(Locale.ROOT) }.loginName
            else -> users.minBy { it.loginName.lowercase(Locale.ROOT) }.loginName
        }
    }
}
