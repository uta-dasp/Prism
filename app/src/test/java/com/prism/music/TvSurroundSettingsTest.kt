package com.prism.music

import androidx.datastore.preferences.core.stringPreferencesKey
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.SurroundMode
import com.prism.music.playback.NerdStats
import com.prism.music.playback.ObservedAudio
import com.prism.music.playback.SurroundOutput
import com.prism.music.ui.tv.TvAudioDetails
import com.prism.music.ui.tv.TvSettingAction
import com.prism.music.ui.tv.tvAudioDetails
import com.prism.music.ui.tv.tvSoundRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TvSurroundSettingsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), scope) }

    @Before fun start() = runBlocking { repo.editNow { it.clear() } }

    @After fun finish() {
        runBlocking { repo.editNow { it.clear() } }
        scope.cancel()
    }

    private fun row(settings: AppSettings) = tvSoundRows(settings, repo).single { it.setting.title == "Surround audio" }
    private fun stored(mode: SurroundMode) = runBlocking {
        withTimeout(5_000) { repo.stored.first { it.surroundMode == mode } }
    }

    @Test fun soundPanelPersistsEachModeIndependentlyOfAddons() {
        val start = stored(SurroundMode.ORIGINAL)
        assertTrue("tv_surround_mode" in repo.notLookNames)
        assertEquals("Original", row(start).setting.value)
        val menu = row(start).action as TvSettingAction.Choose
        val labels = listOf("Original", "Dolby Auto", "Surround Upmix", "Smart Surround")
        assertEquals(labels, menu.options.map { it.first })
        assertEquals(listOf(false, true, false, true), SurroundMode.entries.map { it.prefersSource })
        assertEquals(listOf(false, false, true, true), SurroundMode.entries.map { it.upmix })
        for (index in listOf(1, 2, 3, 0)) {
            menu.options[index].second()
            val selected = stored(SurroundMode.entries[index])
            assertEquals(labels[index], row(selected).setting.value)
            assertEquals(start.audioAddonManifests, selected.audioAddonManifests)
            assertEquals(start.preferAudioAddons, selected.preferAudioAddons)
        }
    }

    @Test fun unknownStoredModeReturnsToOriginalPlayback() {
        repo.setSurroundMode(SurroundMode.SMART)
        stored(SurroundMode.SMART)
        runBlocking { repo.editNow { it[stringPreferencesKey("tv_surround_mode")] = "UNKNOWN_MODE" } }
        assertEquals("Original", row(stored(SurroundMode.ORIGINAL)).setting.value)
    }

    @Test fun upmixAndFallbackDescribeTheOutputAndKeepInputDetails() {
        val song = Song("test", "A song")
        val stats = NerdStats(
            videoId = song.id, source = "Streaming", addonProvider = "Library",
            observedAudio = ObservedAudio("mp4a.40.2", 48_000, 0, 2, 256),
        )
        val upmix = tvAudioDetails(song, stats, SurroundOutput.UPMIX_51)
        assertEquals(TvAudioDetails("Library", "AAC 256 kbps · 2 ch", "Dolby Digital 5.1 · Surround Upmix"), upmix)
        assertEquals("Stereo fallback", tvAudioDetails(song, stats, SurroundOutput.STEREO_FALLBACK)?.output)
        assertEquals(TvAudioDetails("Library", "AAC 256 kbps"), tvAudioDetails(song, stats))
        assertNull(tvAudioDetails(song.copy(id = "new"), stats, SurroundOutput.UPMIX_51))
        assertNull(tvAudioDetails(song, stats.copy(observedAudio = null), SurroundOutput.UPMIX_51)?.output)
    }

    @Test fun anAtmosSourceDoesNotClaimAtmosAtTheReceiver() {
        val song = Song("test", "A song")
        val stats = NerdStats(
            videoId = song.id, source = "Streaming", addonProvider = "Library",
            observedAudio = ObservedAudio("audio/eac3-joc", 48_000, 0, 6, 768),
        )
        val direct = tvAudioDetails(song, stats, SurroundOutput.DIRECT_ATMOS)
        assertEquals(TvAudioDetails("Library", "Dolby Atmos 768 kbps · 6 ch", "E-AC-3 JOC"), direct)
        assertEquals("Dolby Digital 5.1", tvAudioDetails(song, stats, SurroundOutput.SURROUND_51)?.output)
    }
}
