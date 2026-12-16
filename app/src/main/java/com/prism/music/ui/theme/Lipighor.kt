package com.prism.music.ui.theme

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * These files are not distributed with Prism. A TV user can request one from the
 * publisher after reading its notice. Only the verified Unicode face is installed.
 * Keep it in private, non-backed-up storage, outside the app's exported looks.
 */
internal enum class Lipighor(private val archiveName: String, val entry: String, val digest: String) {
    MAHFUJ("MahfujAK.zip", "Unicode/Li Mahfuj AK Unicode.ttf",
        "8909f1badfb9608897c4dbba31e0f100659ee2a9fd638230c93bd1e155018c88"),
    SHOBUJ("ShobujNolua.zip", "Unicode/Li Shobuj Nolua Unicode.ttf",
        "56bbccb1324e9531551a9d82e33cfd6e511920aa85b30bba525f7c07b2173b88"),
    SHAMIM("ShamimCholontika.zip", "Shamim Cholontika/Unicode/LiShamimCholontikaUnicode-Regular.ttf",
        "f2753c84691e6cbf1fbb624227a7af78d3f474d5e854952016b7720032432b47");

    fun local(root: File) = File(root, "language-fonts/$digest.ttf")

    private fun verified(file: File): Boolean {
        if (!file.isFile || file.length() !in 1..1024L * 1024) return false
        val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        return actual.joinToString("") { "%02x".format(it) } == digest
    }

    /** Verify cached files once at launch before offering any of them as previews. */
    fun checkCache(root: File) {
        val file = local(root)
        if (file.isFile && !runCatching { verified(file) }.getOrDefault(false)) file.delete()
    }

    @Synchronized
    fun download(client: OkHttpClient, root: File) {
        val target = local(root)
        if (verified(target)) return
        val folder = requireNotNull(target.parentFile)
        folder.mkdirs()
        val archive = File.createTempFile("font-", ".zip", folder)
        try {
            val request = Request.Builder().url("https://lipighor.com/download/$archiveName").build()
            client.newBuilder().followRedirects(false).callTimeout(40, TimeUnit.SECONDS).build()
                .newCall(request).execute().use { response ->
                    check(response.isSuccessful && response.request.url.host == "lipighor.com")
                    requireNotNull(response.body).byteStream().copyLimited(archive, 8 * 1024 * 1024)
                }
            install(archive, root)
        } finally {
            archive.delete()
        }
    }

    fun install(archive: File, root: File) {
        val target = local(root)
        val folder = requireNotNull(target.parentFile)
        folder.mkdirs()
        val temp = File.createTempFile("verified-", ".tmp", folder)
        try {
            ZipFile(archive).use { zip ->
                val face = requireNotNull(zip.getEntry(entry))
                zip.getInputStream(face).use { it.copyLimited(temp, 1024 * 1024) }
            }
            check(verified(temp))
            check(temp.renameTo(target))
        } finally {
            temp.delete()
        }
    }
}

internal fun InputStream.copyLimited(target: File, limit: Int, digest: MessageDigest? = null) {
    target.outputStream().use { out ->
        val bytes = ByteArray(32 * 1024)
        var size = 0
        while (true) {
            val n = read(bytes)
            if (n < 0) break
            size += n
            require(size <= limit)
            out.write(bytes, 0, n)
            digest?.update(bytes, 0, n)
        }
    }
}
