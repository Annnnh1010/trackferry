package com.trackferry.nativeapp.core

import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SourceCatalogTest {

    @Before
    fun setUp() {
        SourceCatalog.resetForTest()
    }

    @After
    fun tearDown() {
        SourceCatalog.resetForTest()
    }

    @Test
    fun learnsSubsonicMetadataAndResolvesOriginDisplay() {
        val arr = JSONArray(
            """
            [
              {
                "source": "subsonic-srv01",
                "label": "家里的聚合服",
                "brand": "navidrome",
                "badge": "data:image/png;base64,iVBORw0KGgo=",
                "enabled": true
              },
              {
                "source": "kuwo",
                "enabled": false
              }
            ]
            """.trimIndent(),
        )
        SourceCatalog.learnFromSourcesJson(arr, whole = true)

        assertTrue(SourceCatalog.isServer("subsonic-srv01"))
        assertFalse(SourceCatalog.isServer("kuwo"))
        assertEquals("navidrome", SourceCatalog.brandOf("subsonic-srv01"))
        assertEquals("data:image/png;base64,iVBORw0KGgo=", SourceCatalog.badgeOf("subsonic-srv01"))

        // 无 origin 时展示服务器真名，不再退回硬编码「自建音源」
        assertEquals("家里的聚合服", SourceCatalog.sourceDisplayName("subsonic-srv01"))
        assertEquals("来源：家里的聚合服", SourceCatalog.sourceTooltip("subsonic-srv01"))

        // 有标准上游 origin 时优先展示上游名称，提示语同时指明经由的服务器
        assertEquals("QQ 音乐", SourceCatalog.sourceDisplayName("subsonic-srv01", "qq"))
        assertEquals("汽水音乐", SourceCatalog.sourceDisplayName("subsonic-srv01", "qishui"))
        assertEquals("QQ 音乐（经 家里的聚合服）", SourceCatalog.sourceTooltip("subsonic-srv01", "qq"))
        assertNull(SourceCatalog.resolveOrigin("unknown-platform"))

        // 未登记的服务器兜底「我的服务器」
        assertEquals("我的服务器", SourceCatalog.sourceDisplayName("subsonic-other"))
    }

    @Test
    fun notifySourcesChangedBumpsRevisionAndUpdatesEnabledState() {
        val before = SourceCatalog.state.value.revision
        SourceCatalog.notifySourcesChanged("kuwo", false)
        val after = SourceCatalog.state.value
        assertEquals(before + 1, after.revision)
        assertEquals(false, after.entries["kuwo"]?.enabled)
    }

    @Test
    fun onlineFromExtractsSourceAndSkipsByName() {
        assertEquals("subsonic-abc", SourceCatalog.onlineFrom("subsonic-abc:tx_001"))
        assertEquals("netease", SourceCatalog.onlineFrom("online:netease:12345"))
        assertEquals("", SourceCatalog.onlineFrom("name:晴天/周杰伦"))
    }
}
