package com.prism.music.playback

import android.content.ContentProvider
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import com.prism.music.AppContainer
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.CarLyricsStyle
import com.prism.music.ui.tv.kinetic.KineticMood
import com.prism.music.ui.tv.kinetic.buildTimeline
import com.prism.music.ui.tv.kinetic.detectMood
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DAY = 86_400_000L

/** Prepare Prism's exact word boundaries once. A line-only track has a mood but no word stamps. */
internal class DasTrack private constructor(val id: String, val mood: KineticMood, private val data: Bundle) {
    companion object {
        fun prepare(id: String, lines: List<LyricLine>, genre: String?): DasTrack? {
            if (id.isBlank() || id.length > 500 || lines.size !in 1..4096) return null
            // Bound even malformed input before syllable joining and row balancing.
            var pieces = 0
            var chars = 0
            var pieceChars = 0
            for (line in lines) {
                pieces += line.words.size
                chars += line.text.length
                if (pieces > 8192 || chars > 65536) return null
                for (piece in line.words) {
                    pieceChars += piece.text.length
                    if (pieceChars > 65536) return null
                }
            }
            val timeline = buildTimeline(lines)
            val words = timeline.words
            val n = words.size
            if (n !in 1..4096) return null
            val data = Bundle()
            if (!timeline.lineOnly) {
                var total = 0
                for (word in words) {
                    total += word.text.length
                    if (word.text.length !in 1..400 || word.text.isBlank() || total > 32768 ||
                        word.startMs < 0 || word.endMs <= word.startMs || word.endMs > DAY) return null
                }
                data.putStringArray("text", Array(n) { words[it].text })
                data.putLongArray("startMs", LongArray(n) { words[it].startMs })
                data.putLongArray("endMs", LongArray(n) { words[it].endMs })
                data.putIntArray("line", IntArray(n) { words[it].line })
                data.putByteArray("flags", ByteArray(n) {
                    ((if (words[it].first) 1 else 0) + (if (words[it].last) 2 else 0)).toByte()
                })
            }
            return DasTrack(id, detectMood(words, genre), data)
        }
    }

    fun response(requested: String, selected: KineticMood, shift: Long): Bundle? {
        if (requested != id || shift !in -DAY..DAY) return null
        return Bundle(data).apply {
            putString("id", id)
            putString("mood", selected.name)
            putLong("offsetMs", shift)
        }
    }
}

/** One immutable snapshot per active session. Only the request from the signed launcher carries data. */
internal class DasTiming(private val c: AppContainer, private val scope: CoroutineScope) {
    private data class Snapshot(val owner: Any, val track: DasTrack, val mood: KineticMood, val shift: Long)

    companion object {
        const val DEV = "com.prism.music.dev"
        internal const val ROOM = "io.freemytv.personal"
        private const val CERT = "8cdb6879e6aae03b4c000a4cbb367aca013871ec0e8577b6bd79d177c7dfbbfb"
        private val pin = CERT.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        @Volatile private var current: Snapshot? = null

        internal fun roomSigned(pm: PackageManager): Boolean = Build.VERSION.SDK_INT >= 28 &&
            pm.hasSigningCertificate(ROOM, pin, PackageManager.CERT_INPUT_SHA256)

        internal fun allowed(host: String, caller: String?, uid: Int, owner: Int, signed: Boolean) =
            host == DEV && caller == ROOM && uid >= 0 && uid == owner && signed

        internal fun eligible(id: String?, currentId: String?, synced: Boolean, keepTitle: Boolean, textOnly: Boolean) =
            !id.isNullOrBlank() && id == currentId && synced && (!keepTitle || textOnly)

        fun reply(provider: ContentProvider, id: String): Bundle? {
            val context = provider.context ?: return null
            if (context.packageName != DEV || Build.VERSION.SDK_INT < 28) return null
            try {
                val caller = provider.callingPackage
                if (caller != ROOM) return null
                val pm = context.packageManager
                if (!allowed(context.packageName, caller, Binder.getCallingUid(), pm.getPackageUid(ROOM, 0),
                        roomSigned(pm))) return null
            } catch (_: PackageManager.NameNotFoundException) {
                return null
            } catch (_: SecurityException) {
                return null
            }
            val state = current ?: return null
            return state.track.response(id, state.mood, state.shift)
        }
    }

    private val owner = Any()
    private var observing: Job? = null
    private var preparing: Job? = null
    private var input: Lyrics? = null
    private var key: String? = null
    private var prepared: DasTrack? = null
    private var recheck: (() -> Unit)? = null

    fun start(refresh: () -> Unit) {
        recheck = refresh
        observing = scope.launch {
            combine(c.settings.flow, c.player.lyricShift, c.player.currentSong) { _, _, _ -> Unit }
                .collect { refresh() }
        }
    }

    fun stop() {
        recheck = null
        observing?.cancel()
        observing = null
        clear()
    }

    fun clear() {
        preparing?.cancel()
        preparing = null
        key = null
        input = null
        prepared = null
        if (current?.owner === owner) publish(null)
    }

    // Called on the player thread on song, settings or lyric-source changes, never on the 90 ms tick.
    fun update(song: Song?, lyrics: Lyrics?) {
        if (observing == null) return
        val settings = c.settings.current
        if (song == null || lyrics == null || !eligible(song.id, c.player.currentSong.value?.id, lyrics.synced,
                settings.carLyricsKeepTitle, settings.carLyricsStyle == CarLyricsStyle.TEXT)) {
            clear()
            return
        }
        if (song.id != key || input !== lyrics) {
            clear()
            key = song.id
            input = lyrics
            preparing = scope.launch {
                val track = withContext(Dispatchers.Default) {
                    val genre = runCatching { c.meta.cachedGenres(listOf(song))[song.id] }.getOrNull()
                    runCatching { DasTrack.prepare(song.id, lyrics.lines, genre) }.getOrNull()
                }
                if (!isActive || key != song.id || input !== lyrics) return@launch
                prepared = track
                recheck?.invoke() // Confirm the overlay and the player's item again after the suspension.
            }
            return
        }
        val track = prepared ?: return
        val override = settings.tv.kinetic.moods[song.id]
        val mood = KineticMood.entries.firstOrNull { it.name == override } ?: track.mood
        publish(Snapshot(owner, track, mood, c.player.lyricShift.value))
    }

    private fun publish(next: Snapshot?) {
        if (next == current) return
        current = next
        c.scope.launch {
            // No song identifier or lyrics in notifications. Do not trigger sync adapters.
            runCatching { c.app.contentResolver.notifyChange(Uri.parse("content://$DEV.artwork/das/timing"), null, 0) }
        }
    }
}
