package com.trackferry.tv

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    companion object {
        // Activity and service share a process. Large catalogs stay out of Binder bundles.
        internal var playCatalog: ((List<NasTrack>, Int, Boolean, ListeningQueue?, Long) -> Boolean)? = null
            private set
        internal var stopPlayback: (() -> Unit)? = null
            private set
    }

    private var session: MediaSession? = null
    private var remote: TvRemote? = null
    private var drift: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val sources = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(NasPlayback.calls))
        SoundSettings.load(this)
        val player = ExoPlayer.Builder(this, SoundRenderers(this))
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(sources))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        TvOrder.keepListOrder(player)
        scope.launch { NasPlayback.relocated.collect { player.refreshRates() } }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = player.refreshRates()
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    val last = old.mediaItemIndex
                    scope.launch(Dispatchers.Main) { TvOrder.roundOver(player, last) }
                }
            }
        })
        remote = TvRemote(applicationContext, player, scope) { automatic ->
            drift?.cancel()
            val nas = NasPlayback.connection
            if (automatic && nas != null && player.mediaItemCount > 0) {
                val first = player.getMediaItemAt(0).mediaId
                drift = scope.launch { goOn(player, nas, first) }
            }
        }.also { it.begin() }
        session = MediaSession.Builder(this, player).setCallback(Controls()).build()
        stopPlayback = { player.pause(); player.stop() }
        playCatalog = { tracks, index, goesOn, listening, position ->
            val nas = NasPlayback.connection
            if (nas == null || tracks.size > MAX_QUEUE || index !in tracks.indices) false
            else {
                val media = tracks.map { it.mediaItem(true) }
                player.setMediaItems(media, index, position)
                player.startMode(if (listening?.ordered == true) "order" else player.modeName())
                remote?.setContinuation(goesOn, listening?.title.orEmpty(), listening?.playlist.orEmpty(), System.currentTimeMillis())
                player.prepare()
                player.play()
                true
            }
        }
    }

    /** A song put on alone has ListRules.FOLLOW random songs follow it, at once and only once, as on
     *  every output (design/list-rules.json); a slow or unreachable server is tried again. */
    private suspend fun goOn(player: ExoPlayer, nas: NasConnection, first: String) {
        var fails = 0
        while (true) {
            if (NasPlayback.connection !== nas || player.mediaItemCount != 1 || player.getMediaItemAt(0).mediaId != first) return
            try {
                val more = withContext(Dispatchers.IO) { nas.drift() }
                if (player.mediaItemCount != 1 || player.getMediaItemAt(0).mediaId != first) return
                val had = hashSetOf(mediaRef(first))
                val add = more.map { it.mediaItem(true) }.filter { had.add(mediaRef(it.mediaId)) }
                if (add.isNotEmpty()) {
                    if (player.repeatMode == Player.REPEAT_MODE_OFF) player.setMode("loop")
                    player.addMediaItems(add.take(MAX_QUEUE - player.mediaItemCount))
                }
                return
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fails++; delay(3_000L * minOf(fails, 10)) }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        playCatalog = null
        stopPlayback = null
        drift?.cancel()
        remote?.close()
        scope.cancel()
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        super.onDestroy()
    }

    private inner class Controls : MediaSession.Callback {
        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val items = mediaItems.mapNotNull { item ->
                val local = Tracks.firstOrNull { it.id == item.mediaId }
                val track = item.identity
                when {
                    local != null -> local.mediaItem(packageName)
                    track != null -> item.buildUpon().setUri(mediaUri(track,item.mediaMetadata.title?.toString().orEmpty(),item.mediaMetadata.artist?.toString().orEmpty())).build()
                    else -> null
                }
            }
            if (items.size != mediaItems.size) return Futures.immediateFailedFuture(IllegalArgumentException("Unknown track"))
            return Futures.immediateFuture(items.toMutableList())
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (controller.packageName == packageName) {
                return super.onConnect(session, controller)
            }
            if (!controller.isTrusted) return MediaSession.ConnectionResult.reject()
            val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .remove(Player.COMMAND_SET_MEDIA_ITEM)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(commands)
                .build()
        }
    }
}
