package de.schlauch.protokoll

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

object ModelInstaller {

    private const val BASE = "https://alphacephei.com/vosk/models/"

    private val MODELS = mapOf(
        "de" to "vosk-model-small-de-0.15",
        "en" to "vosk-model-small-en-us-0.15",
    )

    fun ensureModel(ctx: Context, lang: String, onProgress: (Int) -> Unit): String {
        val name = MODELS[lang] ?: throw IllegalArgumentException("Sprache $lang nicht unterstuetzt")
        val dir = File(ctx.filesDir, "models/$name")
        if (File(dir, "am").isDirectory) return dir.absolutePath

        val zip = File(ctx.cacheDir, "$name.zip")
        if (!zip.exists() || zip.length() < 1_000_000) {
            download(BASE + name + ".zip", zip, onProgress)
        }
        unzip(zip, dir)
        zip.delete()
        if (!File(dir, "am").isDirectory) throw IllegalStateException("Modell-Archiv unerwartet")
        return dir.absolutePath
    }

    private fun download(urlStr: String, dest: File, onProgress: (Int) -> Unit) {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            conn.connect()
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Download fehlgeschlagen: HTTP ${conn.responseCode}")
            }
            val total = conn.contentLengthLong
            var last = -1
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var read = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val pct = (read * 100 / total).toInt()
                            if (pct != last) {
                                last = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun unzip(zip: File, target: File) {
        target.deleteRecursively()
        target.mkdirs()
        val canonicalTarget = target.canonicalPath
        var prefix: String? = null
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (prefix == null) {
                    val idx = entry.name.indexOf('/')
                    prefix = if (idx > 0) entry.name.substring(0, idx + 1) else ""
                }
                var rel = entry.name
                if (prefix!!.isNotEmpty() && rel.startsWith(prefix!!)) rel = rel.substring(prefix!!.length)
                if (rel.isBlank()) continue
                val outFile = File(target, rel)
                if (!outFile.canonicalPath.startsWith(canonicalTarget)) {
                    throw SecurityException("Unerwarteter Zip-Eintrag: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { zis.copyTo(it) }
                }
                zis.closeEntry()
            }
        }
    }
}
