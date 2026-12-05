package io.arcorescan

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class Fingerprint(val bytes: Long, val sha256: String) {
    fun description() = "$bytes bytes\nSHA-256 $sha256"
}

internal object ScanArchive {
    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    // Hash the complete ZIP byte stream, including its central directory and end record.
    // Returning from write means the destination stream has also closed successfully.
    fun write(directory: File, output: OutputStream, progress: (Int) -> Unit = {}): Fingerprint {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val measured = object : OutputStream() {
            override fun write(b: Int) { output.write(b); digest.update(b.toByte()); size++ }
            override fun write(b: ByteArray, off: Int, len: Int) {
                output.write(b, off, len)
                digest.update(b, off, len)
                size += len
            }
            override fun flush() = output.flush()
            override fun close() = output.close()
        }
        ZipOutputStream(measured.buffered(128 * 1024)).use { zip ->
            require(File(directory, "metadata.json").isFile && File(directory, "frames.jsonl").isFile) {
                "Scan metadata or manifest is missing"
            }
            val files = directory.walkTopDown().onFail { _, cause -> throw cause }
                .filter { it.isFile && !it.name.endsWith(".tmp") }
            var count = 0
            for (file in files) {
                zip.putNextEntry(ZipEntry(file.relativeTo(directory).invariantSeparatorsPath).apply { time = file.lastModified() })
                file.inputStream().use { it.copyTo(zip, 64 * 1024) }
                zip.closeEntry()
                progress(++count)
            }
        }
        return Fingerprint(size, digest.hex())
    }

    fun fingerprint(input: InputStream, progress: (Long) -> Unit = {}): Fingerprint {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        input.use {
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                size += count
                progress(size)
            }
        }
        return Fingerprint(size, digest.hex())
    }
}
