package com.prism.music.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.theme.PrismIcons

/*
 * Shared remote controls use a crisp outline and a quiet surface for focus. Artwork stays the main visual on shelves.
 */

/**
 * A row of cards' padding: the screen's 48 dp margin inside the row (so the first card's focus growth isn't cut off
 * at the row's edge), and room above and below for it.
 */
val TvRowPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 10.dp, bottom = 10.dp)

/** How much a focused card grows. */
private const val FOCUS_SCALE = 1.04f

/** A row's title (Quick picks, Your mixes…), above its cards. */
@Composable
fun TvRowTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(bottom = 6.dp),
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * A song, album, playlist, mix or artist in a row: its picture (round for artists), with the title and a quiet second
 * line below. Focused, it grows with the split light round it. OK opens or plays it; holding OK is [onLongClick].
 */
@Composable
fun TvCard(
    art: String?,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    round: Boolean = false,
    width: Dp = 132.dp,
    onLongClick: (() -> Unit)? = null,
) {
    val shape = if (round) CircleShape else TvShapes.card
    val interaction = remember { MutableInteractionSource() }
    val pressed = interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val focusBorder = if (focused) Modifier.border(TV_RING, tvRing(), shape) else Modifier
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.width(width)) {
        // Apply the focus scale to the artwork layer without animating the card's placement or clipping it twice.
        Box(
            modifier.fillMaxWidth().aspectRatio(1f)
                .graphicsLayer {
                    val scale = if (focused && !pressed.value) FOCUS_SCALE else 1f
                    scaleX = scale
                    scaleY = scale
                }
                .then(focusBorder)
                .onFocusChanged { focused = it.isFocused }
                // Preserve TV focus on entry even when a pointer was used last.
                .focusProperties { canFocus = true }
                .combinedClickable(
                    interactionSource = interaction, indication = null, role = Role.Button,
                    onLongClick = onLongClick, onClick = onClick,
                ),
        ) {
            Artwork(art, Modifier.fillMaxSize(), shape = shape, size = 360)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (focused) scheme.primary else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A labeled button such as Play or Shuffle. [primary] gives the screen's main action its accent fill.
 */
@Composable
fun TvButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
    primary: Boolean = false, preview: androidx.compose.ui.text.AnnotatedString? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = TvShapes.card
    Button(
        onClick = onClick,
        modifier = modifier,
        scale = ButtonDefaults.scale(focusedScale = 1f),
        shape = ButtonDefaults.shape(shape),
        colors = ButtonDefaults.colors(
            containerColor = if (primary) scheme.primaryContainer else scheme.surfaceVariant,
            contentColor = if (primary) scheme.onPrimaryContainer else scheme.onSurface,
            focusedContainerColor = scheme.onSurface,
            focusedContentColor = scheme.surface,
        ),
        border = ButtonDefaults.border(focusedBorder = tvFocusBorder(shape, TV_RING_THIN)),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        if (preview != null) Text(preview, style = MaterialTheme.typography.titleSmall)
        else Text(text, style = MaterialTheme.typography.titleSmall)
    }
}

/**
 * A round icon button (the player's controls); [big] is play/pause, with the phone's play ring round
 * it (Settings → the ring on the play button). Focused, it fills white with the split light round it. [label] is what
 * TalkBack reads.
 */
@Composable
fun TvIconButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, big: Boolean = false, on: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val size = if (big) 72.dp else 52.dp
    val ring = big && com.prism.music.ui.theme.LocalAppSettings.current.view.playRing
    val light = tvRing()
    IconButton(
        onClick = onClick,
        modifier = modifier.size(size).then(if (ring) Modifier.border(TV_RING_THIN, light, CircleShape) else Modifier),
        scale = IconButtonDefaults.scale(focusedScale = 1f),
        colors = IconButtonDefaults.colors(
            containerColor = if (big) scheme.primaryContainer else if (on) scheme.surfaceVariant else Color.Transparent,
            contentColor = if (big) scheme.onPrimaryContainer else if (on) scheme.primary else scheme.onSurface,
            focusedContainerColor = scheme.onSurface, focusedContentColor = scheme.surface,
        ),
        border = IconButtonDefaults.border(focusedBorder = tvFocusBorder(CircleShape, TV_RING_THIN)),
    ) {
        Icon(icon, label, Modifier.size(if (big) 36.dp else 26.dp))
    }
}

/**
 * One song in a list (an album, a playlist, the queue, search results): number or picture, title, artist, length. The
 * song playing has its number turned into the playing mark and its title in the split light, as on the phone.
 */
@Composable
fun TvSongRow(
    title: String,
    artist: String,
    length: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    number: Int? = null,
    art: String? = null,
    playing: Boolean = false,
    onLongClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = tvLight()
    ListItem(
        selected = playing,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        interactionSource = interaction,
        scale = ListItemDefaults.scale(focusedScale = 1f),
        shape = ListItemDefaults.shape(TvShapes.card),
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            selectedContainerColor = scheme.primaryContainer,
            selectedContentColor = scheme.onPrimaryContainer,
            focusedContainerColor = scheme.surfaceVariant,
            focusedContentColor = scheme.onSurface,
            focusedSelectedContainerColor = scheme.primaryContainer,
            focusedSelectedContentColor = scheme.onPrimaryContainer,
        ),
        border = ListItemDefaults.border(focusedBorder = tvFocusBorder(TvShapes.card, TV_RING_THIN)),
        leadingContent = when {
            art != null -> { { Artwork(art, Modifier.size(44.dp), shape = RoundedCornerShape(6.dp), size = 120) } }
            number != null && playing -> { { Box(Modifier.width(28.dp).testTag(TAG_PLAYING_MARK), contentAlignment = Alignment.Center) { Icon(PrismIcons.Equalizer, tr(R.string.now_playing), Modifier.size(20.dp)) } } }
            number != null -> { { Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { Text("$number", style = MaterialTheme.typography.titleSmall) } } }
            else -> null
        },
        headlineContent = {
            val style = MaterialTheme.typography.titleMedium
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = if (playing && !focused) style.copy(brush = light) else style)
        },
        supportingContent = { Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = length?.let { { Text(it, style = MaterialTheme.typography.bodyMedium) } },
    )
}

/** How far the song is: a thin line in the split light, with the time played and the song's length under it. */
@Composable
fun TvProgress(fraction: Float, played: String, total: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val light = tvLight()
    Column(modifier) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(scheme.onSurface.copy(alpha = 0.18f))) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(light))
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(played, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            Text(total, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
        }
    }
}
/** Test tag: the playing mark on the song playing in a list. */
const val TAG_PLAYING_MARK = "tv_playing_mark"
