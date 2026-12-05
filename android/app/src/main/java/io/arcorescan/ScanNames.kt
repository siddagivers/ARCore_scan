package io.arcorescan

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object ScanNames {
    fun valid(value: String): Boolean = value.isNotBlank() && value.length <= 80 && value.toByteArray().size <= 240 &&
        value == value.trim() && !value.endsWith('.') &&
        value.none { it.code < 32 || it in "/\\:*?\"<>|" }

    fun directory(prefix: String, date: Date): String {
        require(valid(prefix))
        return prefix + "_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(date)
    }

    fun zip(value: String): String {
        val stem = if (value.endsWith(".zip", ignoreCase = true)) value.dropLast(4) else value
        require(valid(stem) && !Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?").matches(stem)) {
            "Enter a valid filename"
        }
        return "$stem.zip"
    }
}
