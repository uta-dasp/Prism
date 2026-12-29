package com.prism.music

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.TvKineticPrefs
import com.prism.music.ui.tv.*
import com.prism.music.ui.tv.kinetic.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = TvComposeTestApplication::class)
class TvKineticTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val clock = mutableLongStateOf(4_100L)
    private val lines = List(6) { i ->
        val ms = i * 4000L
        LyricLine(ms, "Morning sky", ms + 3900, listOf(LyricWord(ms, ms + 1500, "Morning "), LyricWord(ms + 1500, ms + 3900, "sky")))
    }
    private val prefs = TvKineticPrefs(enabled = true)
    private val session = KineticSession("song", prefs, KineticMood.INDIE, buildTimeline(lines, KineticMood.INDIE)) {}
    private var seek = -1L
    private var pauses = 0

    private fun show() {
        compose.setContent {
            TvTheme(AppSettings()) {
                val memory = remember { TvFocusMemory() }
                CompositionLocalProvider(LocalTvFocusMemory provides memory, LocalTvScreen provides "lyrics") {
                    TvLyricsPlace(
                        TvNow("Sky", "River", null, null, .25f, "0:04", "0:24", playing = true),
                        lines, 1, clock, loading = false, unavailable = false, source = null, accent = null,
                        onPlayPause = { pauses++ }, kinetic = session,
                    ) { seek = it }
                }
            }
        }
        compose.mainClock.advanceTimeBy(3000)
        compose.waitForIdle()
    }

    private fun node(id: String) = compose.onNodeWithTag("$TAG_LYRICS/$id", useUnmergedTree = true)
    private fun press(key: Key) {
        node("lines").assertIsFocused().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test fun playbackBrowseSeekAndFollowRetainFocus() {
        show()
        node("kinetic/TYPEWRITER").assertExists()
        val before = TvLyricsCounts.lists
        repeat(15) { clock.longValue += 33; compose.mainClock.advanceTimeBy(33) }
        assertEquals(before, TvLyricsCounts.lists)
        press(Key.DirectionCenter)
        assertEquals(1, pauses)
        press(Key.DirectionDown)
        node("list").assertExists()
        press(Key.DirectionCenter)
        assertEquals(8000L, seek)
        node("kinetic/TYPEWRITER").assertExists()
        press(Key.DirectionUp)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        node("kinetic/TYPEWRITER").assertExists()
        press(Key.DirectionDown)
        compose.mainClock.advanceTimeBy(TV_PICK_RETURN_MS + 200)
        node("kinetic/TYPEWRITER").assertExists()
        node("lines").assertIsFocused()
    }

    @Test fun rightWakesTimingThenReachesKinetic() {
        show()
        press(Key.DirectionRight)
        node("timing").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        node("kinetic").assertIsFocused()
    }

    @Test fun beatListenerStopsWhileBrowsingPausedAndHidden() {
        val active = androidx.compose.runtime.mutableStateOf(true)
        val visible = androidx.compose.runtime.mutableStateOf(true)
        val reader = com.prism.music.playback.VisualizerTap
        val previousHolds = Idle.holds
        val synced = session.copy(prefs = prefs.copy(beatSync = true))
        compose.setContent {
            TvTheme(AppSettings()) {
                val memory = remember { TvFocusMemory() }
                CompositionLocalProvider(LocalTvFocusMemory provides memory, LocalTvScreen provides "lyrics") {
                    if (visible.value) TvLyricsPlace(
                        TvNow("Song", "Artist", null, null, .25f, "0:04", "0:24", playing = active.value),
                        lines, 1, clock, loading = false, unavailable = false, source = null, accent = null, kinetic = synced,
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        assertTrue(reader.listening)
        assertEquals(previousHolds + 1, Idle.holds)
        press(Key.DirectionDown)
        assertFalse(reader.listening)
        assertEquals(previousHolds, Idle.holds)
        press(Key.DirectionCenter)
        assertTrue(reader.listening)
        active.value = false
        compose.waitForIdle()
        assertFalse(reader.listening)
        active.value = true
        compose.waitForIdle()
        assertTrue(reader.listening)
        visible.value = false
        compose.waitForIdle()
        assertFalse(reader.listening)
        assertEquals(previousHolds, Idle.holds)
    }

    // The legacy Robolectric bitmap shadow cannot copy single-channel alpha masks.
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun glowPanelKeepsTheStyleAndReleasesAudioWhenDisabled() {
        val state = androidx.compose.runtime.mutableStateOf(prefs.copy(style = "EDIT"))
        val playing = androidx.compose.runtime.mutableStateOf(true)
        val reader = com.prism.music.playback.VisualizerTap
        compose.setContent {
            TvTheme(AppSettings()) {
                val memory = remember { TvFocusMemory() }
                CompositionLocalProvider(LocalTvFocusMemory provides memory, LocalTvScreen provides "lyrics") {
                    TvLyricsPlace(
                        TvNow("Song", "Artist", null, null, .25f, "0:04", "0:24", playing = playing.value),
                        lines, 1, clock, loading = false, unavailable = false, source = null, accent = null,
                        kinetic = session.copy(prefs = state.value, save = { state.value = it }),
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        fun key(id: String, k: Key) {
            node(id).assertIsFocused().performKeyInput { pressKey(k) }
            compose.waitForIdle()
        }
        assertFalse(reader.listening)
        key("lines", Key.DirectionRight)
        key("timing", Key.DirectionRight)
        key("kinetic", Key.DirectionRight)
        key("glow", Key.DirectionCenter)
        key("glow-edge", Key.DirectionLeft)
        assertEquals(2, state.value.edgeGlow)
        assertTrue(reader.listening)
        node("glow-layer").assertExists()
        node("kinetic/EDIT").assertExists()
        playing.value = false
        compose.waitForIdle()
        assertFalse(reader.listening)
        playing.value = true
        compose.waitForIdle()
        assertTrue(reader.listening)
        key("glow-edge", Key.DirectionRight)
        assertFalse(reader.listening)
        key("glow-edge", Key.DirectionDown)
        key("glow-color", Key.DirectionLeft)
        assertEquals(2, state.value.glowColor)
        key("glow-color", Key.DirectionDown)
        for (mode in listOf(1, 2, 3, 0)) {
            key("glow-background", Key.DirectionRight)
            assertEquals(mode, state.value.lyricsBackground)
            if (mode == 0) node("solid").assertDoesNotExist() else node("solid").assertExists()
            assertFalse(reader.listening)
        }
        assertEquals("EDIT", state.value.style)
        assertFalse(state.value.syncLights)
    }

    @Test fun controlsChangeStylesSongMoodAndBeatDelay() {
        val settings = androidx.compose.runtime.mutableStateOf(prefs.copy(enabled = false))
        compose.setContent {
            TvTheme(AppSettings()) {
                KineticControls(session.copy(prefs = settings.value, save = { settings.value = it })) {}
            }
        }
        fun key(id: String, key: Key) {
            node("kinetic-$id").assertIsFocused().performKeyInput { pressKey(key) }
            compose.waitForIdle()
        }
        key("enabled", Key.DirectionCenter)
        key("enabled", Key.DirectionDown)
        key("style", Key.DirectionRight)
        assertEquals("EDIT", settings.value.style)
        key("style", Key.DirectionLeft)
        assertEquals("AUTO", settings.value.style)
        key("style", Key.DirectionDown)
        key("mood", Key.DirectionLeft)
        assertEquals(mapOf("song" to "SUFI"), settings.value.moods)
        key("mood", Key.DirectionRight)
        assertTrue(settings.value.moods.isEmpty())
        key("mood", Key.DirectionDown)
        key("motion", Key.DirectionRight)
        key("motion", Key.DirectionDown)
        key("beat", Key.DirectionCenter)
        key("beat", Key.DirectionDown)
        key("offset", Key.DirectionLeft)
        assertEquals(-10, settings.value.beatOffsetMs)
        key("offset", Key.DirectionCenter)
        assertEquals(prefs.copy(beatSync = true, lively = true), settings.value)
    }

    @Test fun lineTimingPreservesStyleAndUntimedDataStaysReadable() {
        assertFalse(AppSettings().tv.kinetic.enabled)
        val manual = session.copy(prefs = prefs.copy(style = "CASCADE"))
        val lineOnly = manual.copy(timeline = buildTimeline(lines.map { it.copy(words = emptyList()) }))
        assertEquals(KineticStyle.DUST, lineOnly.style)
        assertEquals(KineticStyle.CASCADE, lineOnly.chosen)
        assertEquals(KineticStyle.CASCADE, manual.style)
        assertFalse(manual.copy(timeline = null).ready)
        assertFalse(manual.copy(prefs = TvKineticPrefs()).ready)
        assertEquals(KineticStyle.TYPEWRITER, manual.copy(prefs = prefs.copy(style = "unknown")).style)
    }
}
