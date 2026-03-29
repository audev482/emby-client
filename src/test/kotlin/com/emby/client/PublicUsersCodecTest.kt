package com.emby.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PublicUsersCodecTest {

    @Test
    fun parseLoginUsers_pascalCase() {
        val body = """[{"Name":"Theater","HasPassword":false,"Id":"x"}]"""
        val list = PublicUsersCodec.parseLoginUsers(body)
        assertEquals(1, list.size)
        assertEquals("Theater", list[0].loginName)
        assertEquals(false, list[0].hasPassword)
    }

    @Test
    fun parseLoginUsers_prefersUsernameOverName() {
        val body = """[{"Name":"Display","Username":"loginacct","HasPassword":false}]"""
        val list = PublicUsersCodec.parseLoginUsers(body)
        assertEquals("loginacct", list.single().loginName)
    }

    @Test
    fun parseLoginUsers_camelCase() {
        val body = """[{"name":"bob","hasPassword":false}]"""
        val list = PublicUsersCodec.parseLoginUsers(body)
        assertEquals("bob", list.single().loginName)
    }

    @Test
    fun parseLoginUsers_usernameOnly() {
        val body = """[{"Username":"solo","HasPassword":false}]"""
        val list = PublicUsersCodec.parseLoginUsers(body)
        assertEquals("solo", list.single().loginName)
    }

    @Test
    fun select_singleUser_usesIt() {
        val u = listOf(PublicLoginUser("Only", hasPassword = true))
        assertEquals("Only", LoginUsernameSelector.select(u))
    }

    @Test
    fun select_singlePasswordless_prefers() {
        val u = listOf(
            PublicLoginUser("A", hasPassword = true),
            PublicLoginUser("Guest", hasPassword = false),
        )
        assertEquals("Guest", LoginUsernameSelector.select(u))
    }

    @Test
    fun select_empty_null() {
        assertNull(LoginUsernameSelector.select(emptyList()))
    }

    @Test
    fun select_multiplePasswordless_picksLexicographic() {
        val u = listOf(
            PublicLoginUser("zebra", hasPassword = false),
            PublicLoginUser("alpha", hasPassword = false),
        )
        assertEquals("alpha", LoginUsernameSelector.select(u))
    }

    @Test
    fun select_allHavePassword_picksLexicographic() {
        val u = listOf(
            PublicLoginUser("m", hasPassword = true),
            PublicLoginUser("a", hasPassword = null),
        )
        assertEquals("a", LoginUsernameSelector.select(u))
    }
}
