package com.emby.client.transport

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BuildGeneralCommandJsonTest {

    @Test
    fun setVolume_usesNumericVolumeAndPostsStyleName() {
        val raw = buildGeneralCommandJson("SetVolume", mapOf("Volume" to "51"))
        val el = Json.parseToJsonElement(raw).jsonObject
        assertEquals("SetVolume", el["Name"]!!.jsonPrimitive.content)
        val args = el["Arguments"]!!.jsonObject
        assertEquals(51, args["Volume"]!!.jsonPrimitive.int)
    }

    @Test
    fun mute_hasEmptyArgumentsObject() {
        val raw = buildGeneralCommandJson("Mute", emptyMap())
        val el = Json.parseToJsonElement(raw).jsonObject
        assertEquals("Mute", el["Name"]!!.jsonPrimitive.content)
        assertTrue(el["Arguments"]!!.jsonObject.isEmpty())
    }

    @Test
    fun setAudioStreamIndex_usesNumericIndex() {
        val raw = buildGeneralCommandJson("SetAudioStreamIndex", mapOf("Index" to "2"))
        val args = Json.parseToJsonElement(raw).jsonObject["Arguments"]!!.jsonObject
        assertEquals(2, args["Index"]!!.jsonPrimitive.int)
    }
}
