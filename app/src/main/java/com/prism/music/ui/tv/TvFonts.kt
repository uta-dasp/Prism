package com.prism.music.ui.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.IntentCompat
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.prism.music.R
import com.prism.music.container
import com.prism.music.tr
import com.prism.music.ui.theme.LanguageFonts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep the name in Prism's font and preview only the Bangla sample in the prospective face. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
internal fun banglaPreview(label: String, choice: LanguageFonts.Bangla): androidx.compose.ui.text.AnnotatedString? {
    val face = when {
        choice.resource != 0 -> Font(choice.resource)
        else -> LanguageFonts.current.downloads[choice]?.let { Font(it) } ?: return null
    }
    return buildAnnotatedString {
        append(label)
        val start = label.indexOfFirst { it in '\u0980'..'\u09ff' }
        if (start >= 0) addStyle(SpanStyle(fontFamily = FontFamily(face)), start, label.length)
    }
}

/** A shared font needs confirmation. A document explicitly picked in Settings is already confirmed. */
internal object TvFontImport {
    // Manifest flags cannot depend on TV mode. Enable just this alias on the first
    // supported TV launch. File picking still works on TVs that restrict aliases.
    fun enableSharing(context: Context) {
        val pm = context.packageManager
        val receiver = android.content.ComponentName(context.packageName, "com.prism.music.TvLanguageFont")
        runCatching {
            if (pm.getComponentEnabledSetting(receiver) == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
                pm.setComponentEnabledSetting(receiver, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            }
        }
    }

    val types = arrayOf(
        "font/ttf", "font/otf", "font/sfnt", "application/x-font-ttf", "application/x-font-otf",
        "application/font-sfnt", "application/vnd.ms-opentype", "application/x-font-truetype", "application/x-font-opentype",
    )

    /** Use only the intent here. Even a display-name query would contact an untrusted provider. */
    fun sharedUri(intent: Intent): Uri? {
        if (Build.VERSION.SDK_INT < 29 || intent.type !in types) return null
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> runCatching { IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }.getOrNull()
            else -> null
        }
        return uri?.takeIf(::content)
    }

    private fun content(uri: Uri) = uri.scheme == "content" && !uri.authority.isNullOrBlank()

    fun confirm(activity: Activity, uri: Uri): AlertDialog =
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(tr(R.string.tv_font_confirm))
            .setMessage(tr(R.string.tv_language_fonts_info))
            .setNegativeButton(tr(R.string.cancel), null)
            .setPositiveButton(tr(R.string.add)) { _, _ -> add(activity, uri) }
            .show()

    fun add(context: Context, uri: Uri) = change(context, R.string.that_font_couldn_t_be_used) { app ->
        require(content(uri))
        tr(R.string.tv_font_added, LanguageFonts.add(app, uri))
    }

    fun moveUp(context: Context, id: String) = change(context) { LanguageFonts.moveUp(id); null }
    fun remove(context: Context, id: String) = change(context) { LanguageFonts.remove(id); null }
    fun removeDownload(context: Context, choice: LanguageFonts.Bangla) = change(context) {
        LanguageFonts.removeDownload(choice)
        null
    }

    fun selectBangla(context: Context, choice: LanguageFonts.Bangla) {
        val source = choice.download
        if (source == null || choice in LanguageFonts.current.downloads) {
            val request = LanguageFonts.requestBangla()
            change(context) { LanguageFonts.selectBangla(choice, request); null }
            return
        }
        // Only a deliberate download after the publisher's terms have been shown may contact Lipighor.
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(tr(R.string.tv_font_download_title, choice.displayName))
            .setMessage(tr(R.string.tv_lipighor_notice))
            .setNegativeButton(tr(R.string.cancel), null)
            .setPositiveButton(tr(R.string.tv_font_agree)) { _, _ ->
                val request = LanguageFonts.requestBangla()
                Toast.makeText(context, tr(R.string.tv_font_downloading), Toast.LENGTH_SHORT).show()
                change(context, R.string.tv_font_download_failed) { app ->
                    source.download(app.container.http, app.noBackupFilesDir)
                    LanguageFonts.selectBangla(choice, request)
                    tr(R.string.tv_font_added, choice.displayName)
                }
            }.show()
    }

    /** Keep imports alive when leaving Settings, without retaining the Activity or exposing provider errors. */
    private fun change(context: Context, error: Int = R.string.couldn_t_save_the_font, action: (Context) -> String?) {
        val app = context.applicationContext
        app.container.scope.launch(Dispatchers.IO) {
            val message = try {
                LanguageFonts.load(app)
                action(app)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                tr(error)
            }
            if (message != null) withContext(Dispatchers.Main) { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        }
    }
}
