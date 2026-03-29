package com.emby.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class JsonObjectLenientKeysTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun obj(raw: String): JsonObject = json.parseToJsonElement(raw) as JsonObject

    @Test
    fun firstNonBlankString_triesKeyOrder_skipsBlankThenReturnsValue() {
        assertEquals("ok", obj("""{"a":"","b":"ok"}""").firstNonBlankString("a", "b"))
    }

    @Test
    fun firstNonBlankString_camelAndPascal() {
        assertEquals("v", obj("""{"deviceId":"v"}""").firstNonBlankString("DeviceId", "deviceId"))
        assertEquals("w", obj("""{"DeviceId":"w"}""").firstNonBlankString("deviceId", "DeviceId"))
    }

    @Test
    fun firstNonBlankStringOrEmpty_missing() {
        assertEquals("", obj("{}").firstNonBlankStringOrEmpty("Id", "id"))
    }

    @Test
    fun firstBooleanLenient_primitiveAndString() {
        assertEquals(true, obj("""{"x":true}""").firstBooleanLenient("x"))
        assertEquals(false, obj("""{"x":"false"}""").firstBooleanLenient("x"))
        assertNull(obj("{}").firstBooleanLenient("x"))
    }

    @Test
    fun firstBooleanOrFalse_default() {
        assertEquals(false, obj("{}").firstBooleanOrFalse("Flag"))
    }

    @Test
    fun firstIntLenient() {
        assertEquals(42, obj("""{"n":"42"}""").firstIntLenient("n"))
        assertNull(obj("{}").firstIntLenient("n"))
    }
}
