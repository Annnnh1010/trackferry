package com.trackferry.nativeapp

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.trackferry.nativeapp.data.AppPreferences
import com.trackferry.nativeapp.model.RouteKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xxhdpi", sdk = [34])
class ConnectGateTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<TrackFerryApp>()

    @Test
    fun firstLaunchAsksForAServerInsteadOfShowingDemoData() {
        rule.onNodeWithText("连接服务端").performScrollTo().assertIsDisplayed()
        assertFalse(app.serverConfig.value.isSandboxMode)
        assertEquals("", app.serverConfig.value.lanUrl)
        assertEquals(RouteKind.Offline, app.routeStatus.value.kind)
        assertTrue(app.repository.library.value.tracks.isEmpty())
        assertTrue(app.playbackStore.state.value.queue.isEmpty())
    }

    @Test
    fun leavingDemoClearsItsQueueAndReturnsToConnect() {
        rule.runOnUiThread { app.updateServerConfig(app.serverConfig.value.copy(isSandboxMode = true)) }
        assertTrue(app.playbackStore.state.value.queue.isNotEmpty())
        rule.runOnUiThread { app.signOut() }
        rule.waitForIdle()
        assertTrue(app.playbackStore.state.value.queue.isEmpty())
        rule.onNodeWithText("连接服务端").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun oldDefaultsAreForgottenButRealServersAreKept() {
        val prefs = app.getSharedPreferences("trackferry_native_prefs", 0)
        prefs.edit().clear()
            .putString("lan_url", "http://192.168.1.10:18561").putString("wan_url", "https://music.example.com")
            .putString("server_id", "tf-sandbox-01").putBoolean("is_sandbox_mode", true).commit()
        AppPreferences(app).loadServerConfig().run {
            assertEquals("", lanUrl)
            assertEquals("", wanUrl)
            assertEquals("", serverId)
            assertFalse(isSandboxMode)
        }
        prefs.edit().putString("server_id", "srv-real").commit()
        assertEquals("http://192.168.1.10:18561", AppPreferences(app).loadServerConfig().lanUrl)
    }
}
