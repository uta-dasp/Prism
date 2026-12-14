package com.prism.music.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.prism.music.R
import com.prism.music.data.addon.AddonError
import com.prism.music.data.addon.AddonException
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.net.URI

internal const val TAG_AUDIO_ADDON = "tv_audio_addon"

/** Show enough of the installed URL to tell providers apart, omitting query and fragment. */
internal fun audioAddonLabel(url: String): String {
    val uri = runCatching { URI(url) }.getOrNull()
    val host = uri?.host ?: return tr(R.string.audio_addon)
    val port = uri.port.takeIf { it > 0 && it != 443 }?.let { ":$it" }.orEmpty()
    return host + port + uri.rawPath.orEmpty().trimEnd('/').removeSuffix("/manifest.json")
}

internal fun audioAddonError(error: Exception): String = tr(when ((error as? AddonException)?.kind) {
    AddonError.INVALID_URL -> R.string.audio_addon_needs_https
    AddonError.INCOMPATIBLE, AddonError.AUTH_REQUIRED -> R.string.audio_addon_invalid_manifest
    AddonError.BITCHORD_AUTH_REQUIRED -> R.string.audio_addon_requires_bit_chord
    else -> R.string.audio_addon_unavailable
})

internal data class TvAudioAddonPriority(val index: Int, val count: Int, val onMove: (Int) -> Unit)

@Composable
internal fun BoxScope.TvAudioAddonPanel(
    configured: String,
    inspect: suspend (String) -> Pair<String, String>,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
    priority: TvAudioAddonPriority? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var url by rememberSaveable(configured) { mutableStateOf(configured) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val editField = remember { FocusRequester() }
    val displayField = remember { FocusRequester() }
    val saveButton = remember { FocusRequester() }
    var returnToField by remember { mutableStateOf(false) }
    val stopEditing = {
        keyboard?.hide()
        editing = false
        returnToField = true
    }
    LaunchedEffect(editing, returnToField) {
        if (editing) {
            editField.requestFocus()
            keyboard?.show()
        } else if (returnToField) {
            displayField.requestFocus()
            returnToField = false
        }
    }
    if (editing) {
        HoldsAmbient()
        BackHandler(onBack = stopEditing)
    }
    fun validate(save: Boolean) {
        if (busy) return
        val input = url.trim()
        if (input.isEmpty()) {
            status = tr(R.string.audio_addon_needs_https)
            return
        }
        busy = true
        status = null
        scope.launch {
            try {
                val (canonical, name) = inspect(input)
                if (url.trim() == input) {
                    if (save) onSave(canonical)
                    else status = tr(R.string.audio_addon_connected, name)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (url.trim() == input) status = audioAddonError(e)
            } finally {
                busy = false
            }
        }
    }
    Box(Modifier.fillMaxSize().background(scheme.scrim.copy(alpha = 0.54f)))
    Column(
        Modifier.align(Alignment.Center).padding(TvSafe).widthIn(max = 660.dp).fillMaxWidth()
            .background(scheme.surface, TvShapes.panel).border(1.dp, scheme.borderVariant, TvShapes.panel)
            .padding(24.dp).testTag(TAG_AUDIO_ADDON),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr(R.string.audio_addon), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = scheme.onSurface)
            if (priority != null) Text(
                tr(R.string.audio_addon_priority_position, priority.index + 1, priority.count),
                Modifier.testTag("$TAG_AUDIO_ADDON/priority"), style = MaterialTheme.typography.labelLarge, color = scheme.primary,
            )
        }
        Text(tr(R.string.audio_addon_manifest_url), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
        if (editing) {
            BasicTextField(
                value = url,
                onValueChange = {
                    Idle.touched()
                    url = it
                    status = null
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { stopEditing() }),
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
                    .background(scheme.surfaceVariant, TvShapes.card).border(TV_RING_THIN, tvRing(), TvShapes.card)
                    .focusRequester(editField).testTag("$TAG_AUDIO_ADDON/input"),
                decorationBox = { inner -> Box(Modifier.fillMaxWidth().padding(14.dp)) { inner() } },
            )
        } else {
            Surface(
                onClick = { editing = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
                    .focusRequester(displayField).focusProperties { down = saveButton }
                    .tvItem("$TAG_AUDIO_ADDON/url", entry = true),
                shape = ClickableSurfaceDefaults.shape(TvShapes.card),
                colors = ClickableSurfaceDefaults.colors(
                    containerColor = scheme.surfaceVariant,
                    contentColor = scheme.onSurface,
                    focusedContainerColor = scheme.onSurface,
                    focusedContentColor = scheme.surface,
                ),
                border = ClickableSurfaceDefaults.border(focusedBorder = tvFocusBorder(TvShapes.card, TV_RING_THIN)),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
            ) {
                Text(
                    url.ifBlank { tr(R.string.audio_addon_manifest_url) },
                    Modifier.padding(14.dp), style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val message = if (busy) tr(R.string.loading) else status
        if (message != null) Text(
            message, Modifier.testTag("$TAG_AUDIO_ADDON/status"),
            style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvButton(
                tr(R.string.save), { validate(save = true) },
                Modifier.focusRequester(saveButton).tvItem("$TAG_AUDIO_ADDON/save"),
                icon = PrismIcons.Check, primary = true,
            )
            TvButton(tr(R.string.audio_addon_test), { validate(save = false) }, Modifier.tvItem("$TAG_AUDIO_ADDON/test"))
            if (configured.isNotEmpty()) TvButton(tr(R.string.remove), onRemove, Modifier.tvItem("$TAG_AUDIO_ADDON/remove"))
            TvButton(tr(R.string.cancel), onClose, Modifier.tvItem("$TAG_AUDIO_ADDON/cancel"))
        }
        if (priority != null) TvAudioAddonMoves(priority)
    }
}

@Composable
private fun TvAudioAddonMoves(priority: TvAudioAddonPriority) {
    val up = remember { FocusRequester() }
    val down = remember { FocusRequester() }
    val canMoveUp = priority.index > 0
    val canMoveDown = priority.index < priority.count - 1
    var restoreDirection by remember { mutableIntStateOf(0) }
    // At an edge the pressed button disappears. Focus the only remaining direction so Back still closes this panel.
    LaunchedEffect(priority.index, priority.count) {
        when {
            restoreDirection == 1 && !canMoveUp && canMoveDown -> down.requestFocus()
            restoreDirection == -1 && !canMoveDown && canMoveUp -> up.requestFocus()
            else -> return@LaunchedEffect
        }
        restoreDirection = 0
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canMoveUp) TvButton(
            tr(R.string.move_up),
            {
                restoreDirection = 1
                priority.onMove(-1)
            },
            Modifier.focusRequester(up).tvItem("$TAG_AUDIO_ADDON/move_up"),
            icon = PrismIcons.ChevronUp,
        )
        if (canMoveDown) TvButton(
            tr(R.string.move_down),
            {
                restoreDirection = -1
                priority.onMove(1)
            },
            Modifier.focusRequester(down).tvItem("$TAG_AUDIO_ADDON/move_down"),
            icon = PrismIcons.ChevronDown,
        )
    }
}
