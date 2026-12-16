package com.prism.music.ui.theme

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.net.Uri
import android.os.Build
import androidx.annotation.FontRes
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.prism.music.R
import java.io.File
import java.security.MessageDigest

/**
 * TV language fonts, inspired by hossain-murad/Prism (8d50bdcc, 9692b62a).
 * Keep the primary face first, then an optional Bangla face, user files in
 * priority order and finally Android. Android shapes a complete run, including conjuncts.
 * File imports and downloads run on workers. An empty selection needs no font builds.
 */
internal object LanguageFonts {
    enum class Bangla(val displayName: String, @FontRes val resource: Int = 0, val download: Lipighor? = null) {
        NORMAL("", 0),
        HIND("Hind Siliguri", R.font.hind_siliguri_medium),
        TIRO("Tiro Bangla", R.font.tiro_bangla_regular),
        GALADA("Galada", R.font.galada_regular),
        MAHFUJ("Mahfuj AK", download = Lipighor.MAHFUJ),
        SHOBUJ("Shobuj Nolua", download = Lipighor.SHOBUJ),
        SHAMIM("Shamim Cholontika", download = Lipighor.SHAMIM),
    }

    data class Entry(val id: String, val name: String)
    class Selection(
        val bangla: Bangla = Bangla.NORMAL,
        val fonts: List<Entry> = emptyList(),
        val faces: FallbackFaces? = null,
        val downloads: Map<Bangla, File> = emptyMap(),
    )

    var current by mutableStateOf(Selection())
        private set

    private lateinit var app: Context
    private val dir get() = File(app.filesDir, "fonts/languages")
    private val prefs get() = app.getSharedPreferences("tv_language_fonts", Context.MODE_PRIVATE)
    private val idPattern = Regex("[0-9a-f]{64}")
    private fun file(id: String) = File(dir, "$id.font")

    @Synchronized
    fun load(context: Context) {
        if (Build.VERSION.SDK_INT < 29 || (::app.isInitialized && app === context.applicationContext)) return
        app = context.applicationContext
        val choice = Bangla.entries.firstOrNull { it.name == prefs.getString("bangla", null) } ?: Bangla.NORMAL
        val entries = prefs.getString("order", "").orEmpty().split(',').distinct()
            .filter { idPattern.matches(it) && file(it).isFile }.take(limit()).map { entry(it) }
        Lipighor.entries.forEach { it.checkCache(app.noBackupFilesDir) }
        current = resolve(choice, entries)
    }

    private fun entry(id: String): Entry {
        val name = AppFonts.fontFamilyName(file(id))?.filterNot(Char::isISOControl)?.trim()?.take(80)
        return Entry(id, name?.takeIf { it.isNotBlank() } ?: app.getString(R.string.your_font_2))
    }

    @RequiresApi(29)
    private fun limit() = Typeface.CustomFallbackBuilder.getMaxCustomFallbackCount() - 2

    @RequiresApi(29)
    private fun resolve(choice: Bangla, entries: List<Entry>): Selection {
        val downloads = Bangla.entries.mapNotNull { option ->
            option.download?.local(app.noBackupFilesDir)?.takeIf { it.isFile }?.let { option to it }
        }.toMap()
        val preferred = if (choice == Bangla.NORMAL) null else runCatching {
            val face = if (choice.download == null) Font.Builder(app.resources, choice.resource)
                else Font.Builder(downloads.getValue(choice))
            FontFamily.Builder(face.build()).build()
        }.getOrNull()
        val selected = if (preferred == null) Bangla.NORMAL else choice
        val fallbacks = buildList {
            if (preferred != null) add(preferred)
            // Ignore a broken restored file without losing the remaining fonts or crashing on start.
            for (entry in entries) runCatching {
                add(FontFamily.Builder(Font.Builder(file(entry.id)).build()).build())
            }
        }
        val faces = if (fallbacks.isEmpty()) null else FallbackFaces(app.resources, fallbacks)
        return Selection(selected, entries, faces, downloads)
    }

    @RequiresApi(29)
    private fun save(choice: Bangla, entries: List<Entry>) {
        val next = resolve(choice, entries)
        check(prefs.edit().putString("order", entries.joinToString(",") { it.id })
            .putString("bangla", choice.name).commit())
        current = next
    }

    // Record clicks on the main thread. Older downloads may finish later and still become
    // available in the picker, but only the most recent request may change the active font.
    private val latest = java.util.concurrent.atomic.AtomicLong()
    fun requestBangla(): Long = latest.incrementAndGet()

    @Synchronized
    fun selectBangla(choice: Bangla, request: Long = requestBangla()) {
        if (Build.VERSION.SDK_INT < 29) return
        if (request == latest.get() && choice != current.bangla) save(choice, current.fonts)
        else if (choice.download != null && choice !in current.downloads) {
            current = resolve(current.bangla, current.fonts)
        }
    }

    @Synchronized
    fun removeDownload(choice: Bangla) {
        if (Build.VERSION.SDK_INT < 29) return
        val file = current.downloads[choice] ?: return
        check(file.delete())
        save(if (current.bangla == choice) Bangla.NORMAL else current.bangla, current.fonts)
    }

    /** Content hashes also prevent duplicate entries when a transfer app sends a file twice. */
    @Synchronized
    fun add(context: Context, uri: Uri): String {
        require(Build.VERSION.SDK_INT >= 29 && uri.scheme == "content")
        dir.mkdirs()
        val tmp = File.createTempFile("import-", ".tmp", dir)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                input.copyLimited(tmp, 32 * 1024 * 1024, hash)
            }
            val id = hash.digest().joinToString("") { "%02x".format(it) }
            current.fonts.firstOrNull { it.id == id }?.let { return it.name }
            require(current.fonts.size < limit())
            // Reject collections and renamed non-font files before handing them to the system.
            require(tmp.length() >= 1024)
            val header = tmp.inputStream().use { java.io.DataInputStream(it).readInt() }
            require(header == 0x00010000 || header == 0x4f54544f || header == 0x74727565)
            // Android can keep a font memory-mapped. Move it before opening it and
            // publish it in preferences only after the system has accepted the file.
            val out = file(id)
            check(tmp.renameTo(out))
            try {
                Font.Builder(out).build()
                val added = entry(id)
                save(current.bangla, current.fonts + added)
                return added.name
            } catch (e: Exception) {
                out.delete()
                throw e
            }
        } finally {
            tmp.delete()
        }
    }

    @Synchronized
    fun remove(id: String) {
        if (Build.VERSION.SDK_INT < 29 || current.fonts.none { it.id == id }) return
        save(current.bangla, current.fonts.filterNot { it.id == id })
        file(id).delete()
    }

    @Synchronized
    fun moveUp(id: String) {
        val at = current.fonts.indexOfFirst { it.id == id }
        if (Build.VERSION.SDK_INT < 29 || at <= 0) return
        val order = current.fonts.toMutableList()
        order.add(at - 1, order.removeAt(at))
        save(current.bangla, order)
    }

    fun withFallback(resources: Resources, @FontRes resId: Int): Typeface? =
        if (Build.VERSION.SDK_INT >= 29) current.faces?.resource(resources, resId) else null

    fun serif(): Typeface? =
        if (Build.VERSION.SDK_INT >= 29) current.faces?.system(serif = true) else null
}

/** One cache per selection. Replacing it also invalidates language faces in the TV lyric renderers. */
@RequiresApi(29)
internal class FallbackFaces(val resources: Resources, private val extra: List<FontFamily>) {
    private val cache = mutableMapOf<Any, Typeface?>()
    private val families = mutableMapOf<Typeface, androidx.compose.ui.text.font.FontFamily>()

    @Synchronized
    fun compose(face: Typeface, create: () -> androidx.compose.ui.text.font.FontFamily) =
        families.getOrPut(face, create)

    @Synchronized
    fun build(key: Any, main: () -> FontFamily): Typeface? {
        if (key in cache) return cache[key]
        return runCatching {
            val builder = Typeface.CustomFallbackBuilder(main())
            for (family in extra) builder.addCustomFallback(family)
            builder.setSystemFallback("sans-serif").build()
        }.getOrNull().also { cache[key] = it }
    }

    fun resource(res: Resources, @FontRes id: Int) = build(id) {
        FontFamily.Builder(Font.Builder(res, id).build()).build()
    }

    fun system(serif: Boolean): Typeface? = build(serif) {
        // Keep the system's primary shape. On older or vendor devices an absent face falls back to the original.
        val paint = android.graphics.Paint().apply { typeface = if (serif) Typeface.SERIF else Typeface.DEFAULT }
        if (Build.VERSION.SDK_INT >= 31) {
            val family = FontFamily.Builder(systemFont(paint))
            paint.typeface = Typeface.create(paint.typeface, Typeface.BOLD)
            val bold = systemFont(paint)
            if (bold.style.weight != 400) runCatching { family.addFont(bold) }
            family.build()
        } else {
            val name = if (serif) "NotoSerif" else "Roboto"
            FontFamily.Builder(Font.Builder(File("/system/fonts/$name-Regular.ttf")).build()).build()
        }
    }

    @RequiresApi(31)
    private fun systemFont(paint: android.graphics.Paint) =
        android.graphics.text.TextRunShaper.shapeTextRun("a", 0, 1, 0, 1, 0f, 0f, false, paint).getFont(0)
}
