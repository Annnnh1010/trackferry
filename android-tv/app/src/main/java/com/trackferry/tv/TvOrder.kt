package com.trackferry.tv

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder

/**
 * Shuffle is a real order on the TV, as on the web, the speakers and the phone: turning it on puts the
 * song playing first and the rest at random, turning it off puts the list back as it was, and at the end
 * of a round the list is shuffled again. So 「接下来」 shows what really plays next.
 *
 * ExoPlayer's own shuffle is kept as the mode flag only (remotes and the session still see it), with a
 * play order that never jumps about.
 */
internal object TvOrder {
    /** Song ids as they stood before shuffling; null: not shuffled, or the order before is not known. */
    private var before: List<String>? = null
    private var shuffled = false

    /** The play order follows the list, whatever the shuffle flag says. */
    fun keepListOrder(player: ExoPlayer) = player.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(player.mediaItemCount))

    /** A new list was just put on. arranged: it is already in the order to play, as one restored is. */
    fun started(player: Player, mode: String, arranged: Boolean = false) {
        before = null
        shuffled = false
        player.applyMode(mode)
        if (mode == "shuffle") {
            if (arranged) shuffled = true else arrange(player, true)
        }
    }

    /** The mode changed: repeating one song leaves the order alone; shuffle shuffles, order and loop put it back. */
    fun changed(player: Player, mode: String) {
        player.applyMode(mode)
        if (mode != "one" && (mode == "shuffle") != shuffled) arrange(player, mode == "shuffle")
    }

    /** Next by hand: at the end of a shuffled round, shuffle again with this song first and go on to the second. */
    fun next(player: Player) {
        val count = player.mediaItemCount
        if (player.shuffleModeEnabled && count > 2 && player.currentMediaItemIndex == count - 1) {
            arrange(player, true)
            player.seekToDefaultPosition(1)
        } else player.seekToNextMediaItem()
    }

    /** A shuffled round ran out and play went on to the first song: shuffle again, the song just over first. */
    fun roundOver(player: Player, last: Int) {
        val count = player.mediaItemCount
        if (!player.shuffleModeEnabled || count <= 2 || last != count - 1 || player.currentMediaItemIndex != 0) return
        val items = List(count, player::getMediaItemAt)
        val rest = items.subList(1, last).shuffled()
        reorder(player, listOf(items[last], items[0]) + rest, 1)
    }

    private fun arrange(player: Player, shuffle: Boolean) {
        val count = player.mediaItemCount
        val items = List(count, player::getMediaItemAt)
        val on = player.currentMediaItemIndex.coerceIn(0, (count - 1).coerceAtLeast(0))
        if (shuffle) {
            if (!shuffled) before = items.map(MediaItem::mediaId)
            shuffled = true
            if (count < 2) return
            reorder(player, listOf(items[on]) + items.filterIndexed { i, _ -> i != on }.shuffled(), 0)
            return
        }
        shuffled = false
        val was = before ?: return
        before = null
        // Each song goes back where it stood; one added while shuffled stays right after the song before it
        val left = HashMap<String, ArrayDeque<Int>>()
        was.forEachIndexed { at, id -> left.getOrPut(id, ::ArrayDeque).addLast(at) }
        var key = -1.0
        val keys = items.map { item ->
            key = left[item.mediaId]?.removeFirstOrNull()?.toDouble() ?: (key + 1.0 / (count + 1))
            key
        }
        val order = items.indices.sortedBy { keys[it] }
        reorder(player, order.map(items::get), order.indexOf(on))
    }

    /** Puts target in place around the song playing (target[at]), which plays on untouched. */
    private fun reorder(player: Player, target: List<MediaItem>, at: Int) {
        val count = player.mediaItemCount
        val on = player.currentMediaItemIndex
        if (count != target.size || on !in 0 until count || at !in target.indices) return
        if (on + 1 < count) player.removeMediaItems(on + 1, count)
        if (on > 0) player.removeMediaItems(0, on)
        if (at > 0) player.addMediaItems(0, target.subList(0, at))
        if (at + 1 < target.size) player.addMediaItems(target.subList(at + 1, target.size))
    }

    private fun Player.applyMode(name: String) {
        repeatMode = when (name) { "one" -> Player.REPEAT_MODE_ONE; "order" -> Player.REPEAT_MODE_OFF; else -> Player.REPEAT_MODE_ALL }
        shuffleModeEnabled = name == "shuffle"
    }
}
