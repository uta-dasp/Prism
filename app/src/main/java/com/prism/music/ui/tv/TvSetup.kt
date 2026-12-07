package com.prism.music.ui.tv

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.ui.screens.QrCode
import com.prism.music.ui.theme.PrismIcons

/**
 * First run (TV): welcome, then "Sign in with your phone" (the phone's Prism sends the account over the encrypted
 * home-network link, after the listener confirms on the phone) or "Continue without an account". The TV's language
 * is Prism's. Focus opens on "Sign in with your phone".
 */
@Composable
fun TvWelcomeScreen(onPhone: () -> Unit, onSkip: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.fillMaxSize().background(scheme.background).padding(TvSafe).testTag(TAG_WELCOME), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 800.dp).fillMaxWidth().tvGlass(TvShapes.panel, scheme.surface).padding(32.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(152.dp).background(scheme.surfaceVariant, TvShapes.card), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(132.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr(R.string.welcome_to_prism),
                        style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = scheme.onSurface,
                    )
                    Text(tr(R.string.tv_welcome_line), style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(26.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton(
                    tr(R.string.tv_sign_in_with_phone), onPhone, Modifier.weight(1f).tvItem("$TAG_WELCOME/phone", entry = true),
                    icon = PrismIcons.Phone, primary = true,
                )
                TvButton(tr(R.string.tv_continue_without_account), onSkip, Modifier.weight(1f).tvItem("$TAG_WELCOME/skip"))
            }
        }
    }
}

/**
 * Pairing a phone (TV): the code the phone enters (and a QR code the phone's camera can read instead), with the
 * steps beside it. Used for signing in with the phone and for "Use your phone as a remote". Focus is on Cancel; the
 * screen moves on by itself when the phone confirms.
 */
@Composable
fun TvPairScreen(
    title: String, code: String, link: String, tvName: String, status: String, onCancel: () -> Unit, modifier: Modifier = Modifier,
    /** Signing in: what to tap on the phone once paired, and how the library comes over too. */
    signIn: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxSize().background(scheme.background).padding(TvSafe).testTag(TAG_PAIR)) {
        Text(title, style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold), color = scheme.onBackground)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Step(1, tr(R.string.tv_pair_step_open))
                Step(2, tr(R.string.tv_pair_step_where, tvName))
                Step(3, tr(R.string.tv_pair_step_code))
                if (signIn) Step(4, tr(R.string.tv_pair_step_sign_in))
            }
            Box(
                Modifier.width(256.dp).fillMaxHeight().tvGlass(TvShapes.panel, scheme.surface).padding(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        code.chunked(3).joinToString(" "),
                        style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 4.sp),
                        color = scheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("$TAG_PAIR/code"),
                    )
                    Box(
                        Modifier.weight(1f, fill = false).sizeIn(maxWidth = 194.dp, maxHeight = 194.dp).aspectRatio(1f)
                            .background(Color.White, TvShapes.card).padding(8.dp),
                    ) {
                        QrCode(link, Modifier.fillMaxSize())
                    }
                    Text(tr(R.string.tv_pair_qr), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(status, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = scheme.primary)
            TvButton(tr(R.string.cancel), onCancel, Modifier.tvItem("$TAG_PAIR/cancel", entry = true))
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(30.dp).background(scheme.primary.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelLarge, color = scheme.primary)
        }
        Text(text, modifier = Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
    }
}

const val TAG_WELCOME = "tv_welcome"
const val TAG_PAIR = "tv_pair"
