package io.arcorescan

import java.nio.ByteBuffer

/** Copy only valid samples, skipping padding and interleaving. No dependence on host endian. */
object PlaneCopy {
    fun packed(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int, bytesPerPixel: Int): ByteArray {
        require(width > 0 && height > 0 && pixelStride >= bytesPerPixel)
        val source = buffer.duplicate()
        val base = source.position()
        val out = ByteArray(width * height * bytesPerPixel)
        for (y in 0 until height) for (x in 0 until width) {
            val index = base + y * rowStride + x * pixelStride
            for (b in 0 until bytesPerPixel) out[(y * width + x) * bytesPerPixel + b] = source.get(index + b)
        }
        return out
    }
}
