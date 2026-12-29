# Kinetic Lyrics on Android TV

Turn on **Settings → Lyrics → Kinetic Lyrics (Experimental)** or open a song’s **Lyrics** page and go right past **Lyrics timing** to **Kinetic Lyrics**. The feature starts off. It applies to the full-page audio lyrics view. Sing, lyrics over video, the phone and the regular list keep their existing presentation.

| Remote | While watching | In the Kinetic Lyrics panel |
| --- | --- | --- |
| Up or Down | Pick a line in the ordinary list | Move between settings |
| Left or Right | Right reveals the controls | Change a value, with a live preview |
| OK | Play or pause, or seek to a picked line | Cycle or toggle. On Beat timing, reset to zero |
| Back | Stop picking a line, then leave Lyrics | Close the panel |

**Auto** chooses Edit for Hip hop, Rock and Sufi, Lens for Pop, Electronic and Desi, Fade for Romantic and Typewriter for Indie. The panel also offers Dust and Cascade. Style and motion settings follow you across songs. A manual mood applies to one song. Cycle the mood back to Auto to remove that override. Auto uses cached genres and lyric delivery, with no extra online lookup.

Word timing unlocks every style. Songs with line timing use Dust and keep your style for the next song. Untimed lyrics stay in the ordinary list. A catalog song retains its lyrics when the audio switches to an add-on. Entries opened directly from an add-on still use Prism’s existing availability rules.

Beat sync uses Prism’s visualizer while the lyrics are on screen and playing. It never records the microphone. Beat timing adjusts the visual pulse in 10 ms steps, up to 150 ms earlier or later. **Lyrics timing** adjusts the words independently. Reduce motion takes precedence over Lively and Beat sync.

While Kinetic Lyrics is visible, Prism holds its ambient timer so you can watch a whole song without pressing a key. The normal timer resumes when you leave.

## Implementation

The timing, camera, typography, line grouping and mood rules are adapted from [Dot-Play at 0c73d0cf](https://github.com/ansh-logics/Dot-Play/tree/0c73d0cf1b36acb223d7b8f40cd6896204e22b8d) under the [MIT license](../app/src/main/assets/licenses/dot-play.txt). Android Canvas draws the effects, using small bitmap meshes for Lens, custom outline icons and capped particle batches for Dust. These differ from the desktop WebGL shaders. Beat accents are estimated locally from the audio spectrum. The playback clock is the sole time source for words and seeking.

The bundled additional typefaces come from the [Google Fonts repository at 99c71a05](https://github.com/google/fonts/tree/99c71a05dd6b9e1224bd42d3ecef52ad91f72f65/ofl). Each family has its own OFL notice under [assets/licenses](../app/src/main/assets/licenses/).

## Playback in the TV lyrics viewer

Press **Left** from the words to focus Play/Pause. Left or Right selects Previous or Next. Press OK to activate, or Up or Back to return to the lyrics. The buttons hide after two seconds without input and also work while lyrics are loading. Previous uses Prism's usual restart or skip behavior. Up and Down on the words still select a line, and Right still opens the top controls. Video and Sing keep their own controls.

## Glow in the TV lyrics viewer

On the full-screen audio **Lyrics** page, press Right to reach the buttons, then move to **Glow**. Use Left or Right to preview an option, OK to cycle, and Back to return to the words. These settings work with both scrolling and Kinetic lyrics. The lights start off. Your choices persist across songs.

- **Edge glow** offers Soft for a wash of light or Immersive for the wave contours and drifting dots from Listening Room. Off leaves the lyrics unchanged. Reduce motion keeps a static wash.
- **Color** follows the album cover. Tide blends in cyan and Ember blends in orange.
- **Background** keeps the original Album art or replaces it with OLED black (#000000), Midnight or Ember. Solid backgrounds work even when both lights are off. The lighting color and brightness are independent of this choice.
- **LED sync** in Prism Dev controls the physical strip independently. Pair the strip with LED Studio and use the matching signed DAS TV launcher, build 154 or later. The panel reports the connection. Pausing or leaving the lyrics viewer releases the lights. The on-screen effect works without either companion.

The lights use the same local spectrum as Prism's beat accents. The renderer keeps the lyric clock and original text effects. Only a color and strength go to the verified launcher, at most once every 83 ms. No microphone or Bluetooth permission is added to Prism. Performance mode can pause the visualizer. The edge renderer is adapted from DAS TV under its [MIT license](../app/src/main/assets/licenses/das-tv.txt).

## Listening Room in DAS TV

The side-by-side Prism Dev build can supply timing to **Edit** in Listening Room. Enable the existing media-session lyric display so the current lyric is available as text. The signed launcher requests only the active media ID. The regular Prism package, disabled session lyrics and artwork-only lyrics with the title retained do not share timing.

The launcher and Prism Dev check package names and signing certificates. The artwork provider's `das.timing.v1` call returns the current mood, lyric shift and, when available, the grouped words used by the TV animation. A line-only source sends no transcript. Changes invalidate a single in-memory snapshot. Timing never goes into public media metadata. The companion needs no account or new permissions.

## Verification

Run the JVM suite with the repository wrapper. The renderer tests write a synthetic preview sheet under `app/build/kinetic-previews/`.

```sh
./gradlew :app:testDebugUnitTest -PsideBySide --tests '*Kinetic*' --tests '*TvLyrics*' --tests '*TvGlow*'
```

For timing and frame measurements use a disposable Android TV test device with matching app and Android test APKs. The probe changes playback, creates local test audio and sets up test preferences. It uses the same playhead for every sample and reverses the style order on alternating runs.

```sh
adb shell am instrument -w -e annotation com.prism.music.TvTest -e tvperf 1 -e kinetic 1 -e kineticSeconds 15 -e kineticReps 3 -e class com.prism.music.TvLyricsFramesProbe com.prism.music.dev.test/com.prism.music.PrismTestRunner
adb logcat -d -s PrismTvPerf
```
