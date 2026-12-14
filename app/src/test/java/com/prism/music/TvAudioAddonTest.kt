package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.tv.LocalTvFocusMemory
import com.prism.music.ui.tv.LocalTvScreen
import com.prism.music.ui.tv.TAG_AUDIO_ADDON
import com.prism.music.ui.tv.TAG_SEARCH
import com.prism.music.ui.tv.TvAudioAddonPanel
import com.prism.music.ui.tv.TvFocusMemory
import com.prism.music.ui.tv.TvSearchAddonSource
import com.prism.music.ui.tv.TvSearchScreen
import com.prism.music.ui.tv.TvSong
import com.prism.music.ui.tv.TvTheme
import com.prism.music.ui.tv.audioAddonLabel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = TvComposeTestApplication::class)
class TvAudioAddonTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var focus: FocusManager
    private val songs = (0..11).map { TvSong("addon-$it", "Track $it", "An artist", "1:00") }

    @Composable
    private fun screen(content: @Composable () -> Unit) {
        focus = LocalFocusManager.current
        TvTheme(AppSettings()) {
            CompositionLocalProvider(
                LocalTvFocusMemory provides remember { TvFocusMemory() },
                LocalTvScreen provides "section:SEARCH",
            ) { content() }
        }
    }

    private fun node(tag: String) = compose.onNode(hasTestTag(tag), useUnmergedTree = true)

    private fun awaitFocus(tag: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(tag) and isFocused(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun voiceIsStillImmediatelyToTheRightOfTheSearchField() {
        var opened = false
        compose.setContent {
            screen {
                TvSearchScreen(
                    "", {}, {}, emptyList(), {}, null, emptyList(), emptyList(), {}, {},
                    addonSource = TvSearchAddonSource("YouTube Music", false, remember { FocusRequester() }, { opened = true }),
                )
            }
        }
        awaitFocus("$TAG_SEARCH/field")
        compose.runOnIdle { focus.moveFocus(FocusDirection.Right) }
        awaitFocus("$TAG_SEARCH/voice")
        compose.runOnIdle { focus.moveFocus(FocusDirection.Right) }
        awaitFocus("$TAG_SEARCH/source")
        node("$TAG_SEARCH/source").performClick()
        compose.runOnIdle { assertEquals(true, opened) }
    }

    @Test fun failedAddonSearchCanBeRetriedAndResultsBeyondFiveAreReachable() {
        var retried by mutableStateOf(false)
        compose.setContent {
            screen {
                val source = TvSearchAddonSource(
                    "music.example", true, remember { FocusRequester() }, {},
                    status = if (retried) null else "The add-on could not be reached.",
                    onRetry = if (retried) null else {{ retried = true }},
                )
                TvSearchScreen(
                    "Track", {}, {}, emptyList(), {}, null, if (retried) songs else emptyList(), emptyList(), {}, {},
                    addonSource = source,
                )
            }
        }
        node("$TAG_SEARCH/addon_status").assertTextEquals("The add-on could not be reached.")
        node("$TAG_SEARCH/addon_retry").performClick()
        node("$TAG_SEARCH").performScrollToNode(hasTestTag("$TAG_SEARCH/song/10"))
        compose.runOnIdle { assertEquals(true, retried) }
    }

    @Test fun returningFromThePlayerFocusesTheSameAddonResult() {
        var resultId by mutableStateOf(songs[8].id)
        compose.setContent {
            screen {
                val source = TvSearchAddonSource(
                    "music.example", true, remember { FocusRequester() }, {},
                    restoreSongId = resultId, onRestoreFinished = { resultId = "" },
                )
                TvSearchScreen(
                    "Track", {}, {}, emptyList(), {}, null, songs, emptyList(), {}, {},
                    addonSource = source,
                )
            }
        }
        awaitFocus("$TAG_SEARCH/song/8")
        compose.runOnIdle { assertEquals("", resultId) }
    }

    @Test fun testingAnAddonDoesNotSaveUntilSaveIsPressed() {
        val configured = "https://music.example/catalog/manifest.json"
        var saved: String? = null
        var removed = false
        compose.setContent {
            screen {
                Box(Modifier.fillMaxSize()) {
                    TvAudioAddonPanel(configured, { it to "Music Example" }, { saved = it }, { removed = true }, {})
                }
            }
        }
        awaitFocus("$TAG_AUDIO_ADDON/url")
        compose.runOnIdle { focus.moveFocus(FocusDirection.Down) }
        awaitFocus("$TAG_AUDIO_ADDON/save")
        node("$TAG_AUDIO_ADDON/test").performClick()
        compose.runOnIdle {
            assertEquals(null, saved)
            assertEquals("music.example/catalog", audioAddonLabel(configured))
        }
        node("$TAG_AUDIO_ADDON/save").performClick()
        compose.runOnIdle { assertEquals(configured, saved) }
        node("$TAG_AUDIO_ADDON/remove").performClick()
        compose.runOnIdle { assertEquals(true, removed) }
    }
}
