package com.trackferry.nativeapp.player

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import com.trackferry.nativeapp.MainActivity
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.model.ArtworkPalette
import okhttp3.Request
import java.util.concurrent.Executors

/**
 * 真实后台媒体播放服务：
 * - Media3 `MediaLibraryService` + 全进程唯一 `ExoPlayer`；
 * - 通过 `SessionForwardingPlayer` 完整代理锁屏、通知栏、蓝牙耳机与车载方向盘的「上一首 / 下一首 / 进度拖动 / 播放暂停」；
 * - 通过 `TrackFerryArtworkBitmapLoader` 携带 Bearer Token 加载高清真实封面（无图或离线自动生成 TrackFerry 水花艺术封面）；
 * - 耳机拔出自动暂停（`setHandleAudioBecomingNoisy(true)`）与音频焦点自动管理；
 * - Android Auto 媒体库浏览回调。
 */
@OptIn(UnstableApi::class)
class TrackFerryPlaybackService : MediaLibraryService() {

    private var player: ExoPlayer? = null
    private var mediaLibrarySession: MediaLibrarySession? = null
    private val bitmapExecutor: ListeningExecutorService =
        MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())

    override fun onCreate() {
        super.onCreate()
        val app = application as TrackFerryApp
        // 直接复用 PlaybackController 持有的全进程唯一 ExoPlayer，杜绝双实例幽灵声道
        val exo = app.playbackController.getOrCreatePlayer()
        player = exo
        val sessionPlayer = SessionForwardingPlayer(exo, app)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, sessionPlayer, LibraryCallback(app))
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(TrackFerryArtworkBitmapLoader(app, bitmapExecutor))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val exo = player
        // 仅在未播放或无曲目时划掉卡片自动结束服务；正在播放时保留后台通知持续出声
        if (exo == null || !exo.playWhenReady || exo.mediaItemCount == 0) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mediaLibrarySession?.release()
        mediaLibrarySession = null
        bitmapExecutor.shutdownNow()
        // 共享 ExoPlayer 由 PlaybackController 托管，Service 销毁时仅解绑引用并允许下次播放重拉起服务
        player = null
        (application as? TrackFerryApp)?.playbackController?.onServiceDestroyed()
        super.onDestroy()
    }

    /**
     * 锁屏 / 通知栏 / 蓝牙耳机 / 车载播控代理：
     * 由于底层 ExoPlayer 按需加载单条流媒体，此处向系统声明完整队列切歌能力，
     * 并将上一首、下一首、拖动进度条、播放/暂停统一路由回 `PlaybackController`。
     */
    private class SessionForwardingPlayer(
        exo: ExoPlayer,
        private val app: TrackFerryApp,
    ) : ForwardingPlayer(exo) {

        override fun getAvailableCommands(): Player.Commands {
            val base = super.getAvailableCommands()
            val hasQueue = app.playbackStore.state.value.queue.isNotEmpty()
            return base.buildUpon()
                .add(COMMAND_PLAY_PAUSE)
                .add(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .apply {
                    if (hasQueue) {
                        add(COMMAND_SEEK_TO_PREVIOUS)
                        add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                        add(COMMAND_SEEK_TO_NEXT)
                        add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    }
                }
                .build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            return when (command) {
                COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                COMMAND_SEEK_TO_NEXT,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                -> app.playbackStore.state.value.queue.isNotEmpty()
                COMMAND_PLAY_PAUSE,
                COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                -> true
                else -> super.isCommandAvailable(command)
            }
        }

        override fun hasNextMediaItem(): Boolean = app.playbackStore.state.value.queue.size > 1

        override fun hasPreviousMediaItem(): Boolean = app.playbackStore.state.value.queue.size > 1

        override fun seekToNext() {
            app.playbackController.nextTrack()
        }

        override fun seekToNextMediaItem() {
            app.playbackController.nextTrack()
        }

        override fun seekToPrevious() {
            app.playbackController.prevTrack()
        }

        override fun seekToPreviousMediaItem() {
            app.playbackController.prevTrack()
        }

        override fun seekTo(positionMs: Long) {
            app.playbackController.seekTo(positionMs)
        }

        override fun play() {
            app.playbackController.playFromSession()
        }

        override fun pause() {
            app.playbackController.pauseFromSession()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) {
                app.playbackController.playFromSession()
            } else {
                app.playbackController.pauseFromSession()
            }
        }
    }

    /**
     * 锁屏与通知栏高清封面加载器：
     * - 真实 HTTP(S) 封面自动附带 `Authorization: Bearer <token>` 并按 512px 限幅解码；
     * - 无封面或离线时自动生成对应曲目的 TrackFerry 水花渐变艺术封面，杜绝锁屏空白。
     */
    private class TrackFerryArtworkBitmapLoader(
        private val app: TrackFerryApp,
        private val executor: ListeningExecutorService,
    ) : BitmapLoader {

        override fun supportsMimeType(mimeType: String): Boolean = true

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
            return executor.submit<Bitmap> {
                BitmapFactory.decodeByteArray(data, 0, data.size)
                    ?: renderFallbackArtwork(app.playbackStore.state.value.currentTrack?.artwork)
            }
        }

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            return executor.submit<Bitmap> {
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme == "http" || scheme == "https") {
                    val fetched = fetchRemoteBitmap(uri.toString())
                    if (fetched != null) return@submit fetched
                }
                val trackId = uri.lastPathSegment?.let { Uri.decode(it) }
                val track = app.playbackStore.state.value.currentTrack
                    ?.takeIf { trackId.isNullOrBlank() || it.id == trackId }
                    ?: app.repository.library.value.tracks.firstOrNull { it.id == trackId }
                renderFallbackArtwork(track?.artwork)
            }
        }

        private fun fetchRemoteBitmap(url: String): Bitmap? = runCatching {
            val token = app.serverConfig.value.deviceToken
            val reqBuilder = Request.Builder().url(url).get()
            if (token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            app.apiService.okHttpClient().newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                decodeBoundedBitmap(bytes, maxDim = 512)
            }
        }.getOrNull()

        private fun decodeBoundedBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxDim * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }

        private fun renderFallbackArtwork(art: ArtworkPalette?): Bitmap {
            val size = 512
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val p1 = art?.primary?.toArgb() ?: 0xFF17323A.toInt()
            val p2 = art?.secondary?.toArgb() ?: 0xFF0B1C22.toInt()
            val accent = art?.accent?.toArgb() ?: 0xFF56C2C9.toInt()

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), p1, p2, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    size * 0.68f,
                    size * 0.30f,
                    size * 0.65f,
                    intArrayOf((accent and 0x00FFFFFF) or 0x7A000000, 0x00000000),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(size * 0.68f, size * 0.30f, size * 0.65f, glowPaint)

            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 6f
                color = (accent and 0x00FFFFFF) or 0x55000000
            }
            canvas.drawCircle(size * 0.5f, size * 0.5f, size * 0.24f, ringPaint)
            canvas.drawCircle(size * 0.5f, size * 0.5f, size * 0.36f, ringPaint)
            return bmp
        }
    }

    private class LibraryCallback(
        private val app: TrackFerryApp,
    ) : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = MediaItem.Builder()
                .setMediaId("root")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("TrackFerry")
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val tracks = app.repository.library.value.tracks
            val items = tracks.map { t ->
                val artUri = if (!t.coverUrl.isNullOrBlank()) {
                    Uri.parse(t.coverUrl)
                } else {
                    Uri.parse("trackferry://artwork/${Uri.encode(t.id)}")
                }
                MediaItem.Builder()
                    .setMediaId(t.id)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(t.title)
                            .setDisplayTitle(t.title)
                            .setArtist(t.artist)
                            .setSubtitle(t.artist)
                            .setAlbumTitle(t.album)
                            .setArtworkUri(artUri)
                            .setIsBrowsable(false)
                            .setIsPlayable(true)
                            .build()
                    )
                    .build()
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
        }
    }
}
