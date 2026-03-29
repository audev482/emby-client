package com.emby.client

import com.emby.client.model.SessionInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionListJsonCodecTest {

    @Test
    fun decodeSessionsArrayLenient_validArray_returnsAll() {
        val body = """
            [
              {"Id":"a","DeviceName":"Watch","Client":"Emby for Android","UserName":"TV"},
              {"Id":"b","DeviceName":"Cube","Client":"Emby for Android","UserName":"Morgan"}
            ]
        """.trimIndent()
        val list = SessionListJsonCodec.decodeSessionsArrayLenient(body)
        assertEquals(2, list.size)
        assertEquals("Cube", list.single { it.id == "b" }.deviceName)
    }

    @Test
    fun decodeSessionsArrayLenient_oneBadElement_keepsGoodOnes() {
        val body = """
            [
              {"Id":"good","DeviceName":"OK","Client":"Emby for Android"},
              {"Id":null,"DeviceName":"Broken"},
              {"Id":"tv","DeviceName":"Morgan's Fire TV Cube","Client":"Emby for Android","UserName":"Morgan"}
            ]
        """.trimIndent()
        val list = SessionListJsonCodec.decodeSessionsArrayLenient(body)
        assertEquals(2, list.size)
        assertTrue(list.any { it.deviceName == "Morgan's Fire TV Cube" })
    }

    @Test
    fun decodeSessionsArrayLenient_supportsRemoteControlNull_coercedOrSkipped() {
        val body = """
            [
              {"Id":"fire","DeviceName":"Morgan's Fire TV Cube","Client":"Emby for Android","SupportsRemoteControl":null}
            ]
        """.trimIndent()
        val list = SessionListJsonCodec.decodeSessionsArrayLenient(body)
        assertEquals(1, list.size)
        assertEquals("Morgan's Fire TV Cube", list[0].deviceName)
    }

    @Test
    fun decodeSessionsArrayLenient_invalidJson_returnsEmpty() {
        assertTrue(SessionListJsonCodec.decodeSessionsArrayLenient("not json").isEmpty())
    }

    @Test
    fun mergeDistinctBySessionId_prefersFirstOccurrenceOrder() {
        val a = SessionInfo(id = "1", deviceName = "First")
        val b = SessionInfo(id = "2", deviceName = "B")
        val b2 = SessionInfo(id = "2", deviceName = "B-dup")
        val merged = SessionListJsonCodec.mergeDistinctBySessionId(listOf(a, b), listOf(b2))
        assertEquals(2, merged.size)
        assertEquals("B", merged.single { it.id == "2" }.deviceName)
    }

    @Test
    fun decodeSessionsArrayLenient_camelCase_fields() {
        val body = """
            [{"id":"c1","deviceName":"Fire TV","client":"Emby for Android","supportsRemoteControl":true}]
        """.trimIndent()
        val list = SessionListJsonCodec.decodeSessionsArrayLenient(body)
        assertEquals(1, list.size)
        assertEquals("Fire TV", list[0].deviceName)
        assertEquals("c1", list[0].id)
    }

    @Test
    fun decodeSessionsArrayLenient_badNowPlayingItem_usesLooseTopLevel() {
        val body = """
            [
              {"Id":"ftv","DeviceName":"Cube","Client":"Emby for Android",
               "NowPlayingItem":"not-an-object"}
            ]
        """.trimIndent()
        val list = SessionListJsonCodec.decodeSessionsArrayLenient(body)
        assertEquals(1, list.size)
        assertEquals("Cube", list[0].deviceName)
        assertEquals("ftv", list[0].id)
        assertEquals(null, list[0].nowPlayingItem)
    }

    @Test
    fun parseUserIdsFromUsersResponse_readsPascalAndCamel() {
        val body = """[{"Id":"aaa"},{"id":"bbb"}]"""
        val ids = SessionListJsonCodec.parseUserIdsFromUsersResponse(body)
        assertEquals(listOf("aaa", "bbb"), ids)
    }
}
