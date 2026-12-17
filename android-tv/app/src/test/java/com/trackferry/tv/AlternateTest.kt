package com.trackferry.tv

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class AlternateTest {
    private val home = Server("https://192.168.1.10:18562".toHttpUrl(), "demo", "pin")
    private val away = Server("https://music.example.com".toHttpUrl(), "demo", "pin", web = true)

    @Test fun homeAddressUsesReportedPort() {
        val link = TvLink(away, "t")
        assertEquals("https://192.168.1.10:19000/", link.nextAlternate(TvNetworkInfo("http://192.168.1.10:18561", "", tvPort = 19000))?.address.toString())
        assertEquals(null, link.nextAlternate(TvNetworkInfo("http://192.168.1.10:18561", "", tvPort = 0)))
        // 配对时用的端口能连，不被换掉
        assertEquals(home, TvLink(away, "t", home).nextAlternate(TvNetworkInfo("http://192.168.1.10:18561", "", tvPort = 19000)))
    }

    @Test fun emptyServerAddressKeepsTheSavedOne() {
        val link = TvLink(home, "t", away)
        assertEquals(away, link.nextAlternate(TvNetworkInfo("", "")))
        assertEquals(away, link.nextAlternate(TvNetworkInfo("", "http://music.example.com")))
        assertEquals(null, link.nextAlternate(TvNetworkInfo("", "", listOf("https://music.example.com"))))
        assertEquals("https://new.example.com/", link.nextAlternate(TvNetworkInfo("", "https://new.example.com"))?.address.toString())
    }
}
