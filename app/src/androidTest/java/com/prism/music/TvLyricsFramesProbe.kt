package com.prism.music

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.prefs.LyricsStyle
import com.prism.music.data.prefs.TvKineticPrefs
import com.prism.music.playback.AudioDiagnostics
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.playback.VisualizerTap
import com.prism.music.ui.tv.TvLyricsCounts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The TV lyrics' frames while lines are sung (1.8.0, the owner: "they should flow smoother"): not a pass or fail, a
 * measurement, so it runs only when asked (`-e tvperf 1`). Two silent songs with lyrics saved for them, one timed word
 * by word, one line by line; the lyrics page open and playing, `dumpsys gfxinfo` over [SECONDS] for each, in the
 * default look (Prism) and in Glow. The numbers go to logcat (PrismTvPerf).
 *
 * Use disposable TV test data (the fixtures set preferences and replace the queue).
 * Also pass `-e kinetic 1` to compare ordinary lyrics and all six
 * styles against a synthetic 120 BPM track. Optional arguments are kineticSeconds (15),
 * kineticWarmup (4), kineticReps (3) and kineticCases (comma-separated case names).
 */
@TvTest
@Measurement
@RunWith(AndroidJUnit4::class)
class TvLyricsFramesProbe {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val tones = ArrayList<android.net.Uri>()
    private val player get() = Fixture.container.player
    private val args get() = InstrumentationRegistry.getArguments()
    private val kinetic get() = args.getString("kinetic") == "1"

    @Before fun setUp() {
        TvFixture.assumeTv()
        Fixture.ready()
    }

    @After fun cleanUp() {
        if (kinetic && tones.isEmpty()) return
        runCatching { instrumentation.runOnMainSync { player.stop() } }
        tones.forEach { runCatching { Fixture.context.contentResolver.delete(it, null, null) } }
    }

    private fun shell(cmd: String): String =
        instrumentation.uiAutomation.executeShellCommand(cmd).use { java.io.FileInputStream(it.fileDescriptor).readBytes().toString(Charsets.UTF_8) }

    private fun position(): Long { var p = 0L; instrumentation.runOnMainSync { p = player.position }; return p }

    private fun measure(label: String, seconds: Int = SECONDS): String {
        val pkg = Fixture.context.packageName
        val underruns = AudioDiagnostics.session.snapshot().underruns
        val heard = VisualizerTap.framesHeard
        shell("dumpsys gfxinfo $pkg reset")
        val from = position()
        Thread.sleep(seconds * 1000L)
        val moved = position() - from
        val playing = player.isPlaying.value
        val g = shell("dumpsys gfxinfo $pkg")
        fun num(name: String) = Regex("$name\\s*:\\s*([\\d.]+)ms").find(g)?.groupValues?.get(1) ?: "?"
        val frames = Regex("Total frames rendered:\\s*(\\d+)").find(g)?.groupValues?.get(1)?.toInt() ?: 0
        val janky = Regex("Janky frames:\\s*(\\d+)\\s*\\(([\\d.]+)%\\)").find(g)?.let { "${it.groupValues[1]} (${it.groupValues[2]}%)" } ?: "?"
        val summary = "%-14s frames %4d  (%.1f fps)  p50 %s  p90 %s  p95 %s  janky %s  (played %.1f s, playing %s)".format(
            Locale.US, label, frames, frames / seconds.toFloat(), num("50th percentile"), num("90th percentile"), num("95th percentile"), janky, moved / 1000f, playing,
        )
        if (!kinetic) return summary
        val missed = Regex("Number Frame deadline missed:\\s*(\\d+)").find(g)?.groupValues?.get(1)?.toIntOrNull()
        val pct = if (missed != null && frames > 0) "%.2f%%".format(Locale.US, missed * 100.0 / frames) else "?"
        val tap = VisualizerTap.framesHeard - heard
        val underrunDelta = AudioDiagnostics.session.snapshot().underruns - underruns
        return "$summary  missed ${missed ?: "?"}/$frames ($pct)  pssKiB ${android.os.Debug.getPss()}" +
            "  underruns $underrunDelta  pcmFrames $tap  startMs $from  renderer ${TvLyricsCounts.kinetic ?: "PRISM"}"
    }

    @Test fun framesWhileLinesAreSung() {
        val perm = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE
        instrumentation.uiAutomation.grantRuntimePermission(Fixture.context.packageName, perm)
        for (title in listOf("Prism TV frames words", "Prism TV frames lines")) {
            tones += Fixture.tone(title, 180)
            if (kinetic) addPulses(tones.last())
        }
        val local = Fixture.container.localMusic
        runBlocking { local.scan() }
        if (kinetic) await("both local tracks") {
            val titles = local.tracks.value.map { it.song.title }
            if ("Prism TV frames words" in titles && "Prism TV frames lines" in titles) true
            else {
                runBlocking { local.scan() }
                false
            }
        }
        val words = local.tracks.value.first { it.song.title == "Prism TV frames words" }.song
        val lines = local.tracks.value.first { it.song.title == "Prism TV frames lines" }.song
        // Five words per line, one line every 3 s. Kinetic exercises short and held words.
        val qrc = (0 until 50).joinToString("\n") { i ->
            val t = 1_000L + i * 3_000L
            if (kinetic) {
                val offsets = listOf(0, 300, 700, 1000, 1900, 2750)
                val phrase = phrases[i % phrases.size].split(' ')
                "[$t,2800]" + phrase.indices.joinToString("") { w ->
                    "${phrase[w]} (${t + offsets[w]},${offsets[w + 1] - offsets[w] - 25})"
                }
            } else "[$t,2800]" + (0 until 5).joinToString("") { w -> "Word${w + 1} (${t + w * 500},500)" }
        }
        val lrc = (0 until 50).joinToString("\n") { i ->
            val text = if (kinetic) phrases[i % phrases.size] else "Line number ${i + 1} of the tone"
            "[%02d:%02d.00]".format(Locale.US, (1 + i * 3) / 60, (1 + i * 3) % 60) + text
        }
        runBlocking {
            Fixture.container.db.lyrics().put(LyricsEntity(words.id, "LRCLIB", true, "WORDS-QRC\n$qrc", System.currentTimeMillis()))
            Fixture.container.db.lyrics().put(LyricsEntity(lines.id, "LRCLIB", true, lrc, System.currentTimeMillis()))
        }
        instrumentation.runOnMainSync { player.playQueue(listOf(words, lines), 0, QueueSource(QueueKind.OTHER, "TV frames probe")) }
        val end0 = System.currentTimeMillis() + 20_000
        while (!player.isPlaying.value && System.currentTimeMillis() < end0) Thread.sleep(100)
        // No Compose test rule here: it drives the app's frames itself, only while a test waits on it, so with one the
        // screen stood still while measured (0 frames). Home opens on "Now playing"; Right is its Lyrics button.
        instrumentation.runOnMainSync { player.setPlaying(false) }
        val initialLists = TvLyricsCounts.lists
        TvFixture.launch()
        Thread.sleep(15_000)
        TvFixture.right(); Thread.sleep(1_500)
        TvFixture.ok(); Thread.sleep(8_000)
        if (kinetic) {
            kineticRuns(initialLists)
            return
        }
        val out = ArrayList<String>()
        fun run(label: String, song: Int) {
            instrumentation.runOnMainSync { if (player.currentIndex.value != song) player.skipTo(song) }
            Thread.sleep(1_000)
            instrumentation.runOnMainSync { player.seekTo(4_000); player.setPlaying(true) }
            val end = System.currentTimeMillis() + 10_000
            while (!player.isPlaying.value && System.currentTimeMillis() < end) Thread.sleep(100)
            Thread.sleep(1_000)
            out += measure(label)
            // What was measured, for a look (/sdcard/prism-tests/tvperf-<label>.png).
            Fixture.screenshot("tvperf-" + label.replace(' ', '-'))
        }
        val settings = Fixture.container.settings
        for (style in listOf(LyricsStyle.PRISM, LyricsStyle.GLOW)) {
            settings.setLyricsStyle(style)
            Thread.sleep(1_000)
            run("${style.name} words", 0)
            run("${style.name} lines", 1)
        }
        instrumentation.runOnMainSync { player.setPlaying(false) }
        settings.setLyricsStyle(LyricsStyle.PRISM)
        val report = "${android.os.Build.MODEL} (API ${android.os.Build.VERSION.SDK_INT})\n" + out.joinToString("\n")
        report.lines().forEach { android.util.Log.i("PrismTvPerf", it) }
    }

    // Fixture.tone writes a 44-byte WAV header and mono 16-bit PCM at 8 kHz. Give all cases
    // identical bass transients every half second, with a quiet sustained note between them.
    private fun addPulses(uri: android.net.Uri) {
        val beat = java.nio.ByteBuffer.allocate(8_000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4_000) {
            val t = i / 8000.0
            val kick = 2600 * kotlin.math.exp(-20 * t) * kotlin.math.sin(2 * Math.PI * 80 * t)
            val note = 220 * kotlin.math.sin(2 * Math.PI * 220 * t)
            beat.putShort((kick + note).toInt().toShort())
        }
        Fixture.context.contentResolver.openFileDescriptor(uri, "rw")!!.use { fd ->
            java.io.FileOutputStream(fd.fileDescriptor).use { out ->
                out.channel.position(44L)
                repeat(360) { out.write(beat.array()) }
            }
        }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        while (!condition()) {
            if (SystemClock.elapsedRealtime() - start >= 15_000L) {
                Fixture.screenshot("tvperf-kinetic-failure")
                error("Timed out waiting for $what. Active style ${TvLyricsCounts.kinetic}")
            }
            Thread.sleep(100)
        }
    }

    private fun kineticRuns(initialLists: Int) {
        val seconds = args.getString("kineticSeconds")?.toInt()?.coerceIn(1, 120) ?: SECONDS
        val warmup = args.getString("kineticWarmup")?.toInt()?.coerceIn(1, 15) ?: 4
        val reps = args.getString("kineticReps")?.toInt()?.coerceIn(1, 20) ?: 3
        val cases = listOf("PRISM", "EDIT", "LENS", "DUST", "TYPEWRITER", "FADE", "CASCADE", "EDIT_BEAT", "PRISM_LINES", "DUST_LINES")
        val selected = args.getString("kineticCases")?.split(',')?.map { it.trim().uppercase() } ?: cases
        require(selected.all { it in cases }) { "Unknown kineticCases. Choose from $cases" }
        val settings = Fixture.container.settings
        val previous = settings.stored.value
        try {
            // The ordinary comparison list allows ambient mode. Keep it visible for long runs.
            settings.setTvAmbientMinutes(com.prism.music.ui.tv.AMBIENT_KEEP_PLAYER)
            settings.setTvKinetic(TvKineticPrefs())
            settings.setLyricsStyle(LyricsStyle.PRISM)
            await("ordinary TV lyrics") { TvLyricsCounts.lists > initialLists && TvLyricsCounts.kinetic == null }
            Log.i("PrismTvPerf", "Kinetic lyrics seconds=$seconds warmup=$warmup reps=$reps cases=$selected")
            for (rep in 1..reps) {
                // Counterbalance cache heating by reversing the order on alternate rounds.
                for (name in if (rep % 2 == 1) selected else selected.reversed()) {
                    val song = if (name.endsWith("_LINES")) 1 else 0
                    val style = name.substringBefore('_').takeUnless { it == "PRISM" }
                    // Select Edit for line timing to verify the automatic Dust fallback.
                    val prefs = TvKineticPrefs(
                        enabled = style != null,
                        style = if (song == 1) "EDIT" else style ?: "AUTO",
                        beatSync = name.endsWith("_BEAT"),
                    )
                    Log.i("PrismTvPerf", "Preparing $name round=$rep")
                    instrumentation.runOnMainSync {
                        player.setPlaying(false)
                        if (player.currentIndex.value != song) player.skipTo(song)
                    }
                    settings.setTvKinetic(prefs)
                    await("$name settings and track") {
                        settings.current.tv.kinetic == prefs && player.currentIndex.value == song
                    }
                    instrumentation.runOnMainSync {
                        player.seekTo(4_000)
                        player.setPlaying(true)
                    }
                    await("$name playback") { player.isPlaying.value && TvLyricsCounts.kinetic == style }
                    Thread.sleep(warmup * 1_000L)
                    check(TvLyricsCounts.kinetic == style) { "Unexpected renderer for $name" }
                    val result = measure("$name-$rep", seconds)
                    Log.i("PrismTvPerf", result)
                    Fixture.screenshot("tvperf-kinetic-$name-$rep")
                    check(player.isPlaying.value && player.currentIndex.value == song && TvLyricsCounts.kinetic == style) {
                        "Playback or renderer changed during $name"
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { player.setPlaying(false) }
            settings.setTvKinetic(previous.tv.kinetic)
            settings.setTvAmbientMinutes(previous.tv.ambientMinutes)
            settings.setLyricsStyle(previous.lyricsStyle)
            runBlocking { settings.editNow { } }
        }
    }

    private val phrases = listOf(
        "Copper clouds catch evening light",
        "Quiet stars paint midnight rivers",
        "Carry the old lantern home",
        "Sunrise climbs through silver mountains",
    )

    private companion object { const val SECONDS = 15 }
}
