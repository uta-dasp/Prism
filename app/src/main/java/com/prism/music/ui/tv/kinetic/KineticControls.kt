package com.prism.music.ui.tv.kinetic

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.prism.music.R
import com.prism.music.data.prefs.TvKineticPrefs
import com.prism.music.tr
import com.prism.music.ui.tv.TAG_LYRICS
import com.prism.music.ui.tv.TvShapes

internal fun KineticStyle.label() = when (this) {
    KineticStyle.AUTO -> tr(R.string.auto)
    KineticStyle.EDIT -> "Edit"
    KineticStyle.LENS -> "Lens"
    KineticStyle.DUST -> "Dust"
    KineticStyle.TYPEWRITER -> "Typewriter"
    KineticStyle.FADE -> "Fade"
    KineticStyle.CASCADE -> "Cascade"
}

private fun KineticMood.label() = if (this == KineticMood.HIPHOP) "Hip hop" else name.lowercase().replaceFirstChar { it.titlecase() }

private fun onOff(on: Boolean) = tr(if (on) R.string.on_2 else R.string.off)

/** A remote-friendly panel. Changes are live so the current phrase provides a preview. */
@Composable
fun KineticControls(session: KineticSession, dismiss: () -> Unit) {
    var prefs by remember(session.songId) { mutableStateOf(session.prefs) }
    val scheme = MaterialTheme.colorScheme
    fun update(next: TvKineticPrefs) {
        if (next != prefs) {
            prefs = next
            session.save(next)
        }
    }
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp), contentAlignment = Alignment.CenterEnd) {
            Column(
                Modifier.width(384.dp).background(scheme.surface, TvShapes.panel).padding(18.dp)
                    .verticalScroll(rememberScrollState()).testTag("$TAG_LYRICS/kinetic-panel"),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(tr(R.string.tv_kinetic_experiment), color = scheme.onSurface, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                Choice("enabled", "Kinetic Lyrics", onOff(prefs.enabled), Modifier.focusRequester(first)) {
                    update(prefs.copy(enabled = !prefs.enabled))
                }
                if (prefs.enabled) {
                    if (session.timeline?.lineOnly == true) {
                        Text("Dust · " + tr(R.string.line_by_line), color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    } else {
                        val choices = KineticStyle.entries
                        val selected = session.chosen
                        val label = if (selected == KineticStyle.AUTO) tr(R.string.automatic, session.style.label()) else selected.label()
                        Choice("style", tr(R.string.style), label) { step ->
                            val index = choices.indexOfFirst { it.name == prefs.style }.coerceAtLeast(0)
                            update(prefs.copy(style = choices[(index + step).mod(choices.size)].name))
                        }
                    }
                    val moods = KineticMood.entries
                    val mood = moods.firstOrNull { it.name == prefs.moods[session.songId] }
                    Choice("mood", tr(R.string.tv_kinetic_mood), mood?.label() ?: tr(R.string.automatic, session.mood.label())) { step ->
                        val index = (moods.indexOfFirst { it == mood } + 1 + step).mod(moods.size + 1)
                        val map = if (index == 0) prefs.moods - session.songId else prefs.moods + (session.songId to moods[index - 1].name)
                        update(prefs.copy(moods = map))
                    }
                    Choice("motion", tr(R.string.motion), tr(if (prefs.lively) R.string.lively else R.string.calm)) {
                        update(prefs.copy(lively = !prefs.lively))
                    }
                    Choice("beat", tr(R.string.tv_kinetic_beat), onOff(prefs.beatSync)) {
                        update(prefs.copy(beatSync = !prefs.beatSync))
                    }
                    if (prefs.beatSync) Choice("offset", tr(R.string.tv_kinetic_calibration), "${prefs.beatOffsetMs} ms") {
                        update(prefs.copy(beatOffsetMs = if (it == 0) 0 else (prefs.beatOffsetMs + it * 10).coerceIn(-150, 150)))
                    }
                    Choice("still", tr(R.string.reduce_motion), onOff(prefs.reduceMotion)) {
                        update(prefs.copy(reduceMotion = !prefs.reduceMotion))
                    }
                }
                LaunchedEffect(Unit) { first.requestFocus() }
            }
        }
    }
}

@Composable
private fun Choice(id: String, title: String, value: String, modifier: Modifier = Modifier, change: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val ink = if (focused) scheme.surface else scheme.onSurface
    Row(
        modifier.fillMaxWidth().testTag("$TAG_LYRICS/kinetic-$id")
            .background(if (focused) scheme.onSurface else scheme.surfaceVariant, TvShapes.card)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                val delta = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (id == "offset") 0 else 1
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown && (event.nativeKeyEvent.repeatCount == 0 || id == "offset" && delta != 0)) change(delta)
                true
            }
            .focusable().padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = ink, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(if (focused) "‹  $value  ›" else value, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 192.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
