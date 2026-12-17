package com.trackferry.nativeapp.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.trackferry.nativeapp.MainActivity
import com.trackferry.nativeapp.TrackFerryApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class WidgetPlaybackState(
    val title: String = "未播放",
    val artist: String = "TrackFerry",
    val lyric: String = "",
    val isPlaying: Boolean = false,
    val qualityLabel: String = "FLAC",
)

object WidgetStateStore {
    private const val PREFS_NAME = "trackferry_widget_state"
    private const val KEY_TITLE = "title"
    private const val KEY_ARTIST = "artist"
    private const val KEY_LYRIC = "lyric"
    private const val KEY_IS_PLAYING = "is_playing"
    private const val KEY_QUALITY = "quality"

    fun save(context: Context, state: WidgetPlaybackState) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TITLE, state.title)
            .putString(KEY_ARTIST, state.artist)
            .putString(KEY_LYRIC, state.lyric)
            .putBoolean(KEY_IS_PLAYING, state.isPlaying)
            .putString(KEY_QUALITY, state.qualityLabel)
            .apply()
    }

    fun load(context: Context): WidgetPlaybackState {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val app = context.applicationContext as? TrackFerryApp
        val snapshot = app?.playbackStore?.state?.value
        val track = snapshot?.currentTrack

        val defaultTitle = track?.title ?: "未播放"
        val defaultArtist = track?.artist ?: "TrackFerry"
        val defaultLyric = track?.let { app.repository.getLyrics(it.id).firstOrNull()?.text }
            ?: ""
        val defaultQuality = snapshot?.qualityTier?.shortLabel?.substringBefore(" · ")
            ?: track?.qualityLabel?.substringBefore(" · ")
            ?: "FLAC"

        return WidgetPlaybackState(
            title = prefs.getString(KEY_TITLE, null)?.takeIf { it.isNotBlank() } ?: defaultTitle,
            artist = prefs.getString(KEY_ARTIST, null)?.takeIf { it.isNotBlank() } ?: defaultArtist,
            lyric = prefs.getString(KEY_LYRIC, null)?.takeIf { it.isNotBlank() } ?: defaultLyric,
            isPlaying = if (prefs.contains(KEY_IS_PLAYING)) {
                prefs.getBoolean(KEY_IS_PLAYING, false)
            } else {
                snapshot?.isPlaying ?: false
            },
            qualityLabel = prefs.getString(KEY_QUALITY, null)?.takeIf { it.isNotBlank() } ?: defaultQuality,
        )
    }
}

object TrackFerryWidgetUpdater {
    @Volatile
    private var lastPushed: WidgetPlaybackState? = null

    suspend fun syncAndRefresh(context: Context, state: WidgetPlaybackState, force: Boolean = false) {
        if (!force && lastPushed == state) return
        lastPushed = state
        WidgetStateStore.save(context, state)
        runCatching {
            val manager = GlanceAppWidgetManager(context.applicationContext)
            if (manager.getGlanceIds(TrackFerryMiniWidget::class.java).isNotEmpty()) {
                TrackFerryMiniWidget().updateAll(context.applicationContext)
            }
            if (manager.getGlanceIds(TrackFerryLyricWidget::class.java).isNotEmpty()) {
                TrackFerryLyricWidget().updateAll(context.applicationContext)
            }
        }
    }

    suspend fun syncFromApp(context: Context, force: Boolean = true) {
        val app = context.applicationContext as? TrackFerryApp ?: return
        val snapshot = app.playbackStore.state.value
        val track = snapshot.currentTrack
        val lyrics = track?.let { app.repository.getLyrics(it.id) }.orEmpty()
        val pos = snapshot.displayPositionMs + snapshot.lyricOffsetMs
        val currentLyric = lyrics.lastOrNull { it.startMs <= pos }?.text
            ?: lyrics.firstOrNull()?.text
            ?: if (track?.isInstrumental == true) "纯音乐，请静心聆听" else ""

        val state = WidgetPlaybackState(
            title = track?.title ?: "未播放",
            artist = track?.artist ?: "TrackFerry",
            lyric = currentLyric,
            isPlaying = snapshot.isPlaying,
            qualityLabel = snapshot.qualityTier.shortLabel.substringBefore(" · "),
        )
        syncAndRefresh(context, state, force = force)
    }
}

class WidgetPrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? TrackFerryApp ?: return
        withContext(Dispatchers.Main.immediate) {
            app.playbackController.prevTrack()
        }
        TrackFerryWidgetUpdater.syncFromApp(context, force = true)
    }
}

class WidgetPlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? TrackFerryApp ?: return
        withContext(Dispatchers.Main.immediate) {
            app.playbackController.togglePlayPause()
        }
        TrackFerryWidgetUpdater.syncFromApp(context, force = true)
    }
}

class WidgetNextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? TrackFerryApp ?: return
        withContext(Dispatchers.Main.immediate) {
            app.playbackController.nextTrack()
        }
        TrackFerryWidgetUpdater.syncFromApp(context, force = true)
    }
}

/**
 * 4×1 桌面迷你播控小组件（支持真播控双向联动）。
 */
class TrackFerryMiniWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val state = WidgetStateStore.load(context)
        provideContent {
            MiniWidgetContent(state = state)
        }
    }
}

@Composable
private fun MiniWidgetContent(state: WidgetPlaybackState) {
    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(24.dp)
            .background(Color(0xFF17323A))
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = state.title,
                style = TextStyle(
                    color = ColorProvider(Color(0xFFF6F3EC)),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Text(
                text = "${state.artist} · ${state.qualityLabel}",
                style = TextStyle(
                    color = ColorProvider(Color(0xBDF6F3EC)),
                    fontSize = 12.sp,
                ),
                maxLines = 1,
            )
        }
        Spacer(GlanceModifier.width(8.dp))
        WidgetControlPill(
            symbol = "⏮",
            tint = Color(0xD9F6F3EC),
            onClick = actionRunCallback<WidgetPrevAction>(),
        )
        Spacer(GlanceModifier.width(6.dp))
        WidgetControlPill(
            symbol = if (state.isPlaying) "❚❚" else "▶",
            tint = Color(0xFFF4C95D),
            onClick = actionRunCallback<WidgetPlayPauseAction>(),
        )
        Spacer(GlanceModifier.width(6.dp))
        WidgetControlPill(
            symbol = "⏭",
            tint = Color(0xD9F6F3EC),
            onClick = actionRunCallback<WidgetNextAction>(),
        )
    }
}

/**
 * 4×2 桌面封面与实时歌词小组件（支持实时歌词与真播控双向联动）。
 */
class TrackFerryLyricWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val state = WidgetStateStore.load(context)
        provideContent {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(24.dp)
                    .background(Color(0xFF11262D))
                    .clickable(actionStartActivity<MainActivity>())
                    .padding(16.dp),
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Text(
                            text = state.title,
                            style = TextStyle(
                                color = ColorProvider(Color(0xFFFFFFFF)),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                        )
                        Text(
                            text = "${state.artist} · TrackFerry",
                            style = TextStyle(
                                color = ColorProvider(Color(0xBDF6F3EC)),
                                fontSize = 12.sp,
                            ),
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = state.qualityLabel,
                        style = TextStyle(
                            color = ColorProvider(Color(0xFF8FD3D6)),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
                Spacer(GlanceModifier.height(10.dp))
                Text(
                    text = state.lyric,
                    style = TextStyle(
                        color = ColorProvider(Color(0xFFF4C95D)),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 2,
                )
                Spacer(GlanceModifier.height(10.dp))
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WidgetControlPill(
                        symbol = "⏮",
                        tint = Color(0xD9F6F3EC),
                        onClick = actionRunCallback<WidgetPrevAction>(),
                    )
                    Spacer(GlanceModifier.width(12.dp))
                    WidgetControlPill(
                        symbol = if (state.isPlaying) "❚❚" else "▶",
                        tint = Color(0xFFF4C95D),
                        onClick = actionRunCallback<WidgetPlayPauseAction>(),
                    )
                    Spacer(GlanceModifier.width(12.dp))
                    WidgetControlPill(
                        symbol = "⏭",
                        tint = Color(0xD9F6F3EC),
                        onClick = actionRunCallback<WidgetNextAction>(),
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetControlPill(
    symbol: String,
    tint: Color,
    onClick: androidx.glance.action.Action,
) {
    Text(
        text = symbol,
        modifier = GlanceModifier
            .cornerRadius(12.dp)
            .background(Color(0x22FFFFFF))
            .clickable(onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        style = TextStyle(
            color = ColorProvider(tint),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        ),
    )
}

class TrackFerryMiniWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrackFerryMiniWidget()
}

class TrackFerryLyricWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrackFerryLyricWidget()
}
