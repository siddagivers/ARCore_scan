package io.arcorescan

import com.google.ar.core.exceptions.NotYetAvailableException

internal data class FrameImages<T>(val rgb: T, val raw: T?, val confidence: T?, val dense: T?)

/** Call each provider on the same ARCore Frame, before the next Session.update(). */
internal fun <T : Any> readFrameImages(
    rgb: () -> T, raw: () -> T, confidence: () -> T, dense: () -> T,
    onWait: (String) -> Unit
): FrameImages<T>? {
    fun read(name: String, acquire: () -> T): T? = try {
        acquire()
    } catch (_: NotYetAvailableException) {
        onWait(name)
        null
    }

    val color = read("RGB", rgb) ?: return null
    return FrameImages(color, read("raw", raw), read("confidence", confidence), read("dense", dense))
}
