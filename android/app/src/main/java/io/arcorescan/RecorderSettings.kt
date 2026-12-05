package io.arcorescan

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.*
import com.google.ar.core.CameraConfig

internal data class RecorderOptions(val profile: String, val fps: Int, val prefix: String)
internal val captureRates = listOf(3, 5, 10, 15, 30)

internal fun CameraConfig.profileKey() = listOf(cameraId, imageSize, textureSize, fpsRange.lower,
    fpsRange.upper, depthSensorUsage.name, stereoCameraUsage.name).joinToString("|")

internal fun CameraConfig.profileLabel() = "Rear $cameraId · RGB $imageSize · preview $textureSize · " +
    "${fpsRange.lower}–${fpsRange.upper} fps · ${if (depthSensorUsage == CameraConfig.DepthSensorUsage.REQUIRE_AND_USE) "depth sensor" else "software depth"}" +
    (if (stereoCameraUsage == CameraConfig.StereoCameraUsage.REQUIRE_AND_USE) " · stereo" else "")

internal enum class Destination { ASK, KEEP, CHOOSE }

internal fun Activity.showRecorderSettings(
    profiles: List<CameraConfig>, default: CameraConfig?, options: RecorderOptions,
    folder: String?, receipt: String?, checkUpdates: ()->Unit, save: (RecorderOptions, Destination) -> Boolean
) {
    val form = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val inset = (16 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset, inset, inset)
    }
    fun label(value: String) = form.addView(TextView(this).apply { text = value })
    fun choices(items: List<String>, index: Int) = Spinner(this, Spinner.MODE_DIALOG).apply {
        adapter = ArrayAdapter(this@showRecorderSettings, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(index.coerceAtLeast(0))
        form.addView(this)
    }
    label("Rear camera and resolution")
    val keys = listOf("") + profiles.map { it.profileKey() }
    val automatic = default?.let { "Automatic · rear ${it.cameraId} · RGB ${it.imageSize}" } ?: "Automatic"
    val profile = choices(listOf(automatic) + profiles.map { it.profileLabel() }, keys.indexOf(options.profile))
    val largest=profiles.maxWithOrNull(compareBy<CameraConfig> { it.imageSize.width.toLong()*it.imageSize.height }
        .thenBy { it.depthSensorUsage==CameraConfig.DepthSensorUsage.REQUIRE_AND_USE }.thenBy { it.fpsRange.upper })
    if(largest!=null) {
        form.addView(Button(this).apply {
            text=getString(R.string.highest_rgb,largest.imageSize.toString())
            setOnClickListener { profile.setSelection(keys.indexOf(largest.profileKey())) }
        })
    }
    label("RGB is the saved camera image. ARCore supplies depth at a separate resolution.")
    label("Saved frames per second")
    val rate = choices(captureRates.map { "$it FPS" }, captureRates.indexOf(options.fps))
    label("Target rate. Saved frames and queue drops show whether storage keeps up.")
    label("Scan name prefix")
    val prefix = EditText(this).apply { setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; setText(options.prefix) }
    form.addView(prefix)
    label(getString(R.string.scan_time_suffix))
    label("ZIP destination")
    val destinations = if (folder == null) listOf(Destination.ASK, Destination.CHOOSE)
        else listOf(Destination.KEEP, Destination.ASK, Destination.CHOOSE)
    val destination = choices(destinations.map { when (it) {
        Destination.KEEP -> "Current folder · $folder"
        Destination.ASK -> "Ask for filename and folder each time"
        Destination.CHOOSE -> "Choose a default folder…"
    } }, 0)
    if (receipt != null) form.addView(Button(this).apply {
        setText(R.string.last_export)
        setOnClickListener {
            val details = TextView(this@showRecorderSettings).apply { text = receipt; setTextIsSelectable(true) }
            AlertDialog.Builder(this@showRecorderSettings).setTitle("Last export").setView(details)
                .setPositiveButton("Close", null).show()
        }
    })
    val dialog = AlertDialog.Builder(this).setTitle("Recorder settings")
        .setView(ScrollView(this).apply { addView(form) }).setPositiveButton("Save", null)
        .setNegativeButton("Cancel", null).create()
    dialog.setOnShowListener {
        form.addView(Button(this).apply {
            setText(R.string.check_updates); setOnClickListener { dialog.dismiss(); checkUpdates() }
        })
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = prefix.text.toString().trim()
            if (!ScanNames.valid(name) || name.length > 48) {
                prefix.error = "Use 1–48 characters without path separators or filename punctuation"
                return@setOnClickListener
            }
            if (save(RecorderOptions(keys[profile.selectedItemPosition], captureRates[rate.selectedItemPosition], name),
                    destinations[destination.selectedItemPosition])) dialog.dismiss()
        }
    }
    dialog.show()
}
