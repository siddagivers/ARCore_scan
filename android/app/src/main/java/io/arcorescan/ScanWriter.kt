package io.arcorescan

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.StatFs
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicInteger

data class Capture(val metadata: JSONObject, val raw: ByteArray?, val dense: ByteArray?, val confidence: ByteArray?, val yuv: ByteArray)

/** One consumer owns disk I/O. Manifest is committed only after all frame payloads are synced. */
class ScanWriter(val directory: File, private val settings: JSONObject, private val status: (String) -> Unit, private val preview: (Capture) -> Unit = {}) {
    private val queue = ArrayBlockingQueue<Capture>(4)
    @Volatile private var accepting = true
    @Volatile private var closing = false
    @Volatile var failure: String? = null
        private set
    val count = AtomicInteger(0)
    val rawCount = AtomicInteger(0)
    val denseCount = AtomicInteger(0)
    private var waits = JSONObject()
    val dropped = AtomicInteger(0)
    val queued: Int get() = queue.size
    private val worker: Thread
    init {
        check(directory.mkdirs()) { "Could not create a new scan directory" }
        metadata(false)
        File(directory, "frames.jsonl").createNewFile()
        worker = Thread({
            try {
                FileOutputStream(File(directory, "frames.jsonl"), true).use { manifest ->
                    while (!closing || queue.isNotEmpty()) {
                        val capture = queue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                        if (StatFs(directory.path).availableBytes < 256L * 1024 * 1024) throw java.io.IOException("Storage nearly full; recording stopped")
                        write(capture)
                        manifest.write((capture.metadata.toString() + "\n").toByteArray(Charsets.UTF_8))
                        manifest.flush(); manifest.fd.sync()
                        count.incrementAndGet()
                        if (capture.raw != null) rawCount.incrementAndGet()
                        if (capture.dense != null) denseCount.incrementAndGet()
                        // Display is best effort and must never fail the recording.
                        try { preview(capture) } catch (_: Exception) { }
                    }
                }
                metadata(true)
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
                accepting = false; closing = true; queue.clear()
                status("Storage error: $failure. Committed frames can be recovered.")
            }
        }, "scan-writer").apply { start() }
    }
    @Synchronized fun offer(c: Capture): Boolean {
        if (!accepting || !queue.offer(c)) { dropped.incrementAndGet(); return false }
        return true
    }
    @Synchronized fun finish(diagnostics: JSONObject? = null) {
        if (diagnostics != null) waits = diagnostics
        accepting = false
        closing = true
    }
    fun await() { worker.join() }
    private fun metadata(complete: Boolean) {
        val value = JSONObject().put("schema", "arcore-scan/2").put("complete", complete).put("frame_count", count.get())
            .put("capture_settings", settings)
            .put("raw_frames", rawCount.get()).put("dense_frames", denseCount.get()).put("capture_waits", waits)
            .put("device", android.os.Build.MODEL).put("created", directory.name).put("dropped_queue", dropped.get())
        val temporary = File(directory, "metadata.json.tmp")
        synced(temporary, value.toString(2).toByteArray())
        java.nio.file.Files.move(temporary.toPath(), File(directory, "metadata.json").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
    private fun synced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { it.write(bytes); it.flush(); it.fd.sync() }
    }
    private fun write(c: Capture) {
        val f = c.metadata
        val folder = File(directory, f.getString("id")).apply { mkdirs() }
        for ((key, bytes) in listOf("raw" to c.raw, "dense" to c.dense, "confidence" to c.confidence, "yuv" to c.yuv)) {
            if (bytes != null) synced(File(directory, f.getString(key)), bytes)
        }
        val size = f.getJSONArray("rgb_size"); val w = size.getInt(0); val h = size.getInt(1)
        // Original I420 remains byte-exact. NV21 is built only to make a JPEG derivative.
        val ySize = w * h; val chroma = ((w + 1) / 2) * ((h + 1) / 2)
        val nv21 = ByteArray(ySize + 2 * chroma)
        System.arraycopy(c.yuv, 0, nv21, 0, ySize)
        for (i in 0 until chroma) { nv21[ySize + i * 2] = c.yuv[ySize + chroma + i]; nv21[ySize + i * 2 + 1] = c.yuv[ySize + i] }
        FileOutputStream(File(folder, "rgb.jpg")).use {
            check(YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 95, it))
            it.flush(); it.fd.sync()
        }
    }
}
