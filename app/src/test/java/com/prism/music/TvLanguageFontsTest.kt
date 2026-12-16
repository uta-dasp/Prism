package com.prism.music

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import com.prism.music.ui.theme.AppFonts
import com.prism.music.ui.theme.LanguageFonts
import com.prism.music.ui.theme.LanguageFonts.Bangla
import com.prism.music.ui.tv.TvFontImport
import com.prism.music.ui.tv.banglaPreview
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TvLanguageFontsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val sample = "বাংলাসংগীতক্ষশ্রদৃষ্টি১২৩"
    private val uri = Uri.parse("content://test/fonts/song.ttf")

    @Before fun setup() {
        AppFonts.init(app)
        LanguageFonts.load(app)
    }

    private fun render(face: Typeface, text: String = sample): Bitmap {
        val bitmap = Bitmap.createBitmap(1100, 140, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawText(text, 8f, 92f, Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textSize = 52f })
        return bitmap
    }

    private fun normal(axis: Boolean = false): Typeface {
        val family = if (axis) AppFonts.prismAxis else AppFonts.prism
        return createFontFamilyResolver(app).resolve(family, FontWeight.Normal).value as Typeface
    }

    private fun importFace(choice: Bangla) {
        shadowOf(app.contentResolver).registerInputStream(uri, app.resources.openRawResource(choice.resource))
        LanguageFonts.add(app, uri)
    }

    @Test fun allThreeBanglaFacesReachTheUiLyricAxisAndKineticCanvas() {
        val original = render(normal(), "Prism Music 123")
        val samples = mutableListOf<Bitmap>()
        for (font in listOf(Bangla.HIND, Bangla.TIRO, Bangla.GALADA)) {
            LanguageFonts.selectBangla(font)
            val expected = render(app.resources.getFont(font.resource))
            assertFalse(samples.any { it.sameAs(expected) })
            samples.add(expected)
            val kinetic = requireNotNull(LanguageFonts.withFallback(app.resources, R.font.kinetic_anton))
            assertSame(kinetic, LanguageFonts.withFallback(app.resources, R.font.kinetic_anton))
            for (face in listOf(normal(), normal(true), kinetic, requireNotNull(LanguageFonts.serif()))) {
                assertTrue("Language mismatch for $font", render(face).sameAs(expected))
            }
            assertTrue("Latin changed for $font", render(normal(), "Prism Music 123").sameAs(original))
            assertEquals(font.name, app.getSharedPreferences("tv_language_fonts", 0).getString("bangla", null))
            val styled = createFontFamilyResolver(app).resolve(
                AppFonts.prism, FontWeight.Bold, FontStyle.Italic,
            ).value as Typeface
            assertEquals(700, styled.weight)
            assertTrue(styled.isItalic)
            assertFalse(render(styled, "Prism Music 123").sameAs(original))
            val preview = requireNotNull(banglaPreview(font.displayName + " · আমার বাংলা", font))
            assertEquals("আমার বাংলা", preview.text.substring(preview.spanStyles.single().start))
        }
        LanguageFonts.selectBangla(Bangla.NORMAL)
        assertNull(LanguageFonts.current.faces)
        assertNull(LanguageFonts.withFallback(app.resources, R.font.kinetic_anton))
    }

    @Test fun priorityRemovalAndDuplicateProtection() {
        val first = render(app.resources.getFont(R.font.tiro_bangla_regular))
        val second = render(app.resources.getFont(R.font.galada_regular))
        importFace(Bangla.TIRO)
        importFace(Bangla.GALADA)
        importFace(Bangla.TIRO)
        val entries = LanguageFonts.current.fonts
        assertEquals(2, entries.size)
        assertTrue(render(normal()).sameAs(first))
        LanguageFonts.moveUp(entries.last().id)
        assertEquals(entries.reversed(), LanguageFonts.current.fonts)
        assertTrue(render(normal()).sameAs(second))
        LanguageFonts.selectBangla(Bangla.TIRO)
        assertTrue(render(normal()).sameAs(first))
        LanguageFonts.selectBangla(Bangla.NORMAL)
        assertTrue(render(normal()).sameAs(second))
        LanguageFonts.remove(entries.last().id)
        assertTrue(render(normal()).sameAs(first))
        LanguageFonts.remove(entries.first().id)
        assertTrue(LanguageFonts.current.fonts.isEmpty())
        assertNull(LanguageFonts.current.faces)
        assertEquals("", app.getSharedPreferences("tv_language_fonts", 0).getString("order", null))
        // Robolectric on Windows keeps mappings until the test JVM exits. Android can unlink mapped files.
        if (File.separatorChar == '/') assertTrue(File(app.filesDir, "fonts/languages").listFiles().orEmpty().isEmpty())
    }

    @Test fun badFilesLeaveBothThePrimaryFaceAndExistingListAlone() {
        importFace(Bangla.HIND)
        val saved = LanguageFonts.current
        val primary = AppFonts.customFile(AppFonts.FontSlot.APP)
        for (bytes in listOf(byteArrayOf(0), byteArrayOf(0, 1, 0, 0), ByteArray(2048), "not a font".toByteArray())) {
            shadowOf(app.contentResolver).registerInputStream(uri, bytes.inputStream())
            assertTrue(runCatching { LanguageFonts.add(app, uri) }.isFailure)
        }
        LanguageFonts.remove("../app")
        assertSame(saved, LanguageFonts.current)
        assertEquals(primary, AppFonts.customFile(AppFonts.FontSlot.APP))
        assertEquals(1, File(app.filesDir, "fonts/languages").listFiles().orEmpty().size)
    }

    @Test fun slowDownloadCannotUndoANewerChoiceEvenWhenResetToDefault() {
        val delayed = LanguageFonts.requestBangla()
        LanguageFonts.selectBangla(Bangla.GALADA)
        LanguageFonts.selectBangla(Bangla.TIRO, delayed)
        assertEquals(Bangla.GALADA, LanguageFonts.current.bangla)
        LanguageFonts.selectBangla(Bangla.NORMAL)
        LanguageFonts.selectBangla(Bangla.HIND, delayed)
        assertEquals(Bangla.NORMAL, LanguageFonts.current.bangla)
    }

    @Test fun unverifiedArchiveCannotInstallOrReplaceASelection() {
        LanguageFonts.selectBangla(Bangla.TIRO)
        val source = requireNotNull(Bangla.MAHFUJ.download)
        val target = source.local(app.noBackupFilesDir)
        val archive = File(app.cacheDir, "test.zip")
        target.parentFile!!.mkdirs()
        java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry(source.entry))
            app.resources.openRawResource(Bangla.TIRO.resource).use { it.copyTo(zip) }
        }
        assertTrue(runCatching { source.install(archive, app.noBackupFilesDir) }.exceptionOrNull() is IllegalStateException)
        assertTrue(target.parentFile!!.listFiles().orEmpty().isEmpty())
        target.writeBytes(byteArrayOf(0, 1, 0, 0))
        source.checkCache(app.noBackupFilesDir)
        assertFalse(target.exists())
        assertEquals(Bangla.TIRO, LanguageFonts.current.bangla)
        assertTrue(LanguageFonts.current.downloads.isEmpty())
    }

    @Test fun sharedFontDoesNotCaptureWebLinksAudioOrArbitraryFiles() {
        fun view(source: Uri, type: String) = Intent(Intent.ACTION_VIEW).setDataAndType(source, type)
        assertEquals(uri, TvFontImport.sharedUri(view(uri, "font/ttf")))
        assertEquals(uri, TvFontImport.sharedUri(Intent(Intent.ACTION_SEND).setType("font/otf").putExtra(Intent.EXTRA_STREAM, uri)))
        assertNull(TvFontImport.sharedUri(view(uri, "audio/mpeg")))
        assertNull(TvFontImport.sharedUri(view(uri, "application/octet-stream")))
        assertNull(TvFontImport.sharedUri(view(Uri.parse("file:///data/foo.ttf"), "font/ttf")))
        assertNull(TvFontImport.sharedUri(view(Uri.parse("https://music.youtube.com/watch?v=x"), "font/ttf")))
        assertNull(TvFontImport.sharedUri(Intent(Intent.ACTION_SEND).setType("font/ttf")))
    }

    @Test @Config(sdk = [28]) fun olderTvKeepsItsExistingTypeface() {
        assertNull(TvFontImport.sharedUri(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "font/ttf")))
        assertNull(LanguageFonts.withFallback(app.resources, R.font.outfit))
        assertNotNull(AppFonts.prism)
    }
}
