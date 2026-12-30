package com.prism.music

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.prism.music.data.lyrics.LyricLine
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
class TvLyricsTransportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val lines = List(6) { i -> LyricLine(i * 4000L, "Line number $i", (i + 1) * 4000L) }
    private var playing by mutableStateOf(true)
    private var previous = 0
    private var next = 0
    private var toggles = 0
    private var seek = -1L

    private fun show(kinetic: Boolean = false, overVideo: Boolean = false, empty: Boolean = false) {
        val session = if (kinetic) KineticSession("song", TvKineticPrefs(enabled = true),
            KineticMood.INDIE, buildTimeline(lines, KineticMood.INDIE)) {} else null
        compose.setContent {
            TvTheme(AppSettings()) {
                CompositionLocalProvider(LocalTvFocusMemory provides remember { TvFocusMemory() }, LocalTvScreen provides "lyrics") {
                    TvLyricsPlace(
                        TvNow("Sky", "River", null, null, .25f, "0:04", "0:24", playing = playing),
                        if (empty) emptyList() else lines, 1, remember { mutableLongStateOf(4100L) },
                        loading = false, unavailable = empty, source = null, accent = null,
                        onPlayPause = { playing = !playing; toggles++ }, kinetic = session, overVideo = overVideo,
                        onPrevious = { previous++ }, onNext = { next++ },
                    ) { seek = it }
                }
            }
        }
        idle()
    }

    private fun idle() {
        compose.mainClock.advanceTimeBy(TV_LYRICS_CHROME_MS + 1000L)
        compose.waitForIdle()
    }

    private fun node(id: String) = compose.onNodeWithTag("$TAG_LYRICS/$id", useUnmergedTree = true)
    private fun key(id: String, key: Key) {
        node(id).assertIsFocused().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test fun firstRemotePressOnlyRevealsPlayPause() {
        show(kinetic = true)
        for (wake in listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionRight, Key.DirectionLeft,
            Key.DirectionCenter, Key.Enter, Key.Back, Key.MediaNext, Key.MediaPlayPause)) {
            node("playpause").assertDoesNotExist()
            key("lines", wake)
            node("playpause").assertIsFocused()
            node("title").assertDoesNotExist()
            node("timing").assertDoesNotExist()
            assertEquals(0, toggles + next + previous)
            assertEquals(-1L, seek)
            idle()
        }
    }

    @Test fun holdingOkThroughFocusChangeDoesNotPause() {
        show(kinetic = true)
        node("lines").performKeyInput { keyDown(Key.DirectionCenter) }
        compose.waitForIdle()
        node("playpause").assertIsFocused().performKeyInput {
            advanceEventTime(800L)
            keyUp(Key.DirectionCenter)
        }
        compose.waitForIdle()
        assertEquals(0, toggles)
        key("playpause", Key.DirectionCenter)
        assertEquals(1, toggles)
        node("title").assertDoesNotExist()
        key("playpause", Key.DirectionUp)
        node("title").assertExists()
        key("lines", Key.DirectionRight)
        node("timing").assertIsFocused()
    }

    @Test fun volumeLeavesTransportHiddenAndSystemBackWakesIt() {
        show(kinetic = true)
        key("lines", Key.VolumeDown)
        key("lines", Key.VolumeUp)
        node("playpause").assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        node("playpause").assertIsFocused()
        node("title").assertDoesNotExist()
    }

    @Test fun leftRevealsTransportAndPausedIdleReturnsToKinetic() {
        show(kinetic = true)
        node("playpause").assertDoesNotExist()
        key("lines", Key.DirectionLeft)
        key("playpause", Key.DirectionCenter)
        assertFalse(playing)
        idle()
        node("playpause").assertDoesNotExist()
        key("lines", Key.DirectionLeft)
        key("playpause", Key.DirectionCenter)
        assertTrue(playing)
        key("playpause", Key.DirectionRight)
        key("next", Key.DirectionCenter)
        key("next", Key.DirectionLeft)
        key("playpause", Key.DirectionLeft)
        key("previous", Key.DirectionCenter)
        key("previous", Key.DirectionUp)
        assertEquals(1, next)
        assertEquals(1, previous)
        assertEquals(2, toggles)
        key("lines", Key.DirectionRight)
        node("timing").assertIsFocused()
    }

    @Test fun backReturnsToPickedLineAndOkStillSeeks() {
        show()
        key("lines", Key.DirectionDown)
        key("playpause", Key.DirectionUp)
        key("lines", Key.DirectionDown)
        key("lines", Key.DirectionLeft)
        node("playpause").assertIsFocused()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        key("lines", Key.DirectionCenter)
        assertEquals(8000L, seek)
        assertEquals(0, toggles)
    }

    @Test fun maySkipWhileNoLyricsAreAvailable() {
        show(empty = true)
        key("lines", Key.DirectionLeft)
        key("playpause", Key.DirectionRight)
        key("next", Key.DirectionCenter)
        assertEquals(1, next)
        idle()
        node("lines").assertIsFocused()
        node("next").assertDoesNotExist()
    }

    @Test fun controlsStayOutOfVideo() {
        show(overVideo = true)
        key("lines", Key.DirectionLeft)
        node("playpause").assertDoesNotExist()
        node("lines").assertIsFocused()
        assertEquals(0, toggles)
    }
}
