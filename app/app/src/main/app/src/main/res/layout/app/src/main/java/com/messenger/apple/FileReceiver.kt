package com.messenger.apple

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

object FileReceiver {

    fun receive(context: Context, input: InputStream, name: String, size: Long): String {
        val safeName = sanitize(name)
        val dir = targetDir()
        dir.mkdirs()
        var file = File(dir, safeName)
        var counter = 1
        while (file.exists()) {
            val base = safeName.substringBeforeLast('.', safeName)
            val ext = safeName.substringAfterLast('.', "")
            val suffix = if (ext.isEmpty()) "" else ".$ext"
            file = File(dir, "$base($counter)$suffix")
            counter++
        }
        FileOutputStream(file).use { output ->
            val buf = ByteArray(8192)
            var remaining = size
            while (remaining > 0) {
                val want = minOf(buf.size.toLong(), remaining).toInt()
                val n = input.read(buf, 0, want)
                if (n <= 0) break
                output.write(buf, 0, n)
                remaining -= n
            }
            output.flush()
        }
        return file.absolutePath
    }

    private fun targetDir(): File {
        val shared = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(shared, "AppleGram")
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return if (cleaned.isEmpty()) "file.bin" else cleaned
    }
}
