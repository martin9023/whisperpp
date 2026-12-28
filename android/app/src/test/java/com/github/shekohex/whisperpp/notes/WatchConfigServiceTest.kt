package com.github.shekohex.whisperpp.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchConfigServiceTest {
    @Test
    fun `watch gets the address and token of the own server`() {
        val json = JSONObject(
            WatchConfigService.watchConfigJson(" https://diktafon.example/v1/audio/transcriptions/ ", "dkt_x ")!!
        )
        assertEquals("https://diktafon.example/v1/audio/transcriptions", json.getString("url"))
        assertEquals("dkt_x", json.getString("token"))
    }

    @Test
    fun `other providers and missing tokens are never handed over`() {
        assertNull(WatchConfigService.watchConfigJson("https://api.openai.com/v1/audio/transcriptions", "sk"))
        assertNull(WatchConfigService.watchConfigJson("http://diktafon.example/v1/audio/transcriptions", "dkt_x"))
        assertNull(WatchConfigService.watchConfigJson("https://diktafon.example/v1/audio/transcriptions", " "))
    }
}
