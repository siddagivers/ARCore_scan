package io.arcorescan

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScanArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private fun scan(): File = folder.newFolder("scan").apply {
        resolve("metadata.json").writeText("{}")
        resolve("frames.jsonl").writeText("{}\n")
        resolve("000001").mkdir()
        resolve("000001/raw.bin").writeBytes(byteArrayOf(1, 0, 2, 0))
        resolve("metadata.json.tmp").writeText("in progress")
    }

    @Test fun deliveredArchiveOpensWithCentralDirectoryAndOriginalBytes() {
        val zip = folder.newFile()
        val receipt = ScanArchive.write(scan(), zip.outputStream())
        assertEquals(zip.length(), receipt.bytes)
        assertEquals(receipt, ScanArchive.fingerprint(zip.inputStream()))
        ZipFile(zip).use {
            assertEquals(3, it.size())
            val bytes = it.getInputStream(it.getEntry("000001/raw.bin")).use { stream -> stream.readBytes() }
            assertArrayEquals(byteArrayOf(1, 0, 2, 0), bytes)
        }
    }

    @Test fun truncatedFooterAndSameLengthCorruptionFailVerification() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ScanArchive.fingerprint("abc".byteInputStream()).sha256)
        val out = ByteArrayOutputStream()
        val expected = ScanArchive.write(scan(), out)
        val bytes = out.toByteArray()
        val cut = ScanArchive.fingerprint(bytes.copyOf(bytes.size - 22).inputStream())
        assertNotEquals(expected, cut)
        bytes[64] = bytes[64].inc()
        val corrupt = ScanArchive.fingerprint(bytes.inputStream())
        assertEquals(expected.bytes, corrupt.bytes)
        assertNotEquals(expected.sha256, corrupt.sha256)
    }

    @Test fun closeFailureCannotProduceSuccessReceipt() {
        val broken = object : ByteArrayOutputStream() {
            override fun close() { throw IOException("provider failed while closing") }
        }
        assertThrows(IOException::class.java) { ScanArchive.write(scan(), broken) }
    }

    @Test fun scanAndExportNamesArePortable() {
        assertTrue(Regex("Room A_[0-9]{8}_[0-9]{6}_[0-9]{3}").matches(ScanNames.directory("Room A", Date(0))))
        assertEquals("Room A.zip", ScanNames.zip("Room A.ZIP"))
        for (invalid in listOf("../room", "bad:name", "CON", ".zip", "bad.")) {
            assertThrows(IllegalArgumentException::class.java) { ScanNames.zip(invalid) }
        }
    }
}
