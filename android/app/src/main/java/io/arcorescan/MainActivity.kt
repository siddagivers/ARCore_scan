package io.arcorescan

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.Image
import android.opengl.GLSurfaceView
import android.opengl.GLES20
import android.os.Bundle
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.*
import com.google.ar.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.*
import kotlin.math.max
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class MainActivity : Activity(), GLSurfaceView.Renderer {
    private lateinit var surface: GLSurfaceView
    private lateinit var info: TextView
    private lateinit var preview: ScanPreview
    private var session: Session? = null
    private val background = CameraBackground()
    private val cloudRenderer = CloudRenderer()
    private var captureSize = ""
    @Volatile private var writer: ScanWriter? = null
    @Volatile private var paused = false
    @Volatile private var fps = 5
    private lateinit var exports: ScanExport
    private lateinit var updater: ReleaseUpdate
    private val prefs by lazy { getSharedPreferences("recorder", MODE_PRIVATE) }
    private var defaultCamera: CameraConfig? = null
    private var cameraProfiles = emptyList<CameraConfig>()
    @Volatile private var saving = false
    @Volatile private var starting = false
    @Volatile private var destroyed = false
    @Volatile private var pendingWriter: ScanWriter? = null
    @Volatile private var cameraOff = false
    @Volatile private var cameraAuto = false
    private var cameraBtn: Button? = null
    private var lastTimestamp = 0L
    private var lastRaw = 0L
    private var frameId = 0
    private var width = 1; private var height = 1
    private var installRequested = false
    private var lastInfo = 0L
    private var lastBadSeen = 0
    private var motionStreak = 0
    private val waits = mutableMapOf<String, Int>()
    private var textureBound = false
    private var untracked = 0
    private fun status(text: String) { runOnUiThread { info.text = text } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exports = ScanExport(this, ::status)
        updater = ReleaseUpdate(this, ::status)
        exports.restore(savedInstanceState)
        updater.restore(savedInstanceState)
        fps = prefs.getInt("fps", 5)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (Build.VERSION.SDK_INT >= 35) layout.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        surface = GLSurfaceView(this).apply { setEGLContextClientVersion(2); preserveEGLContextOnPause = true; setRenderer(this@MainActivity) }
        val viewport=FrameLayout(this)
        preview=ScanPreview(this)
        viewport.addView(surface); viewport.addView(preview)
        layout.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        info = TextView(this).apply { text = getString(R.string.app_intro); maxLines = 5 }; layout.addView(info)
        val controls = LinearLayout(this)
        fun button(label: String, action: () -> Unit) { controls.addView(Button(this).apply { text = label; setOnClickListener { action() } }, LinearLayout.LayoutParams(0,-2,1f)) }
        button("Start") { startScan() }
        button("Pause") { paused = !paused; status(if (paused) "Paused" else "Resumed") }
        button("Stop") { stopScan() }
        button("Export") { selectExport() }
        layout.addView(controls)
        val options = LinearLayout(this)
        val views=Spinner(this).apply { adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,arrayOf("Camera","Raw depth","Dense depth","Raw confidence","Stitch preview","Scan coverage")); setSelection(0) }
        views.onItemSelectedListener=object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) { preview.mode=position; preview.invalidate() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        options.addView(views, LinearLayout.LayoutParams(0,-2,1f))
        val veilBtn=Button(this).apply { text="Veil: On" }
        veilBtn.setOnClickListener { preview.veilOn=!preview.veilOn; veilBtn.text=if(preview.veilOn) "Veil: On" else "Veil: Off"; preview.invalidate() }
        options.addView(veilBtn)
        cameraBtn = Button(this).apply { text = "Camera: On" }
        cameraBtn!!.setOnClickListener { toggleCamera() }
        options.addView(cameraBtn)
        options.addView(Button(this).apply { setText(R.string.send_scan); setOnClickListener {
            if(writer!=null || exports.busy || starting || saving) status("Finish recording or exporting first")
            else exports.selectScan(share=true)
        } })
        options.addView(Button(this).apply { setText(R.string.settings); setOnClickListener { settings() } })
        layout.addView(options)
        setContentView(layout)
        cameraGuard()
    }
    override fun onResume() {
        super.onResume()
        // A manually switched-off camera stays off across activity resumes.
        if (cameraOff && !cameraAuto) { surface.onPause(); return }
        cameraOff = false
        runOnUiThread { cameraBtn?.text = "Camera: On" }
        resumeArCore()
    }
    private fun resumeArCore() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.CAMERA),1); return }
        try {
            if (session == null) {
                if (ArCoreApk.getInstance().requestInstall(this,!installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) { installRequested = true; return }
                val newSession = Session(this)
                try {
                    defaultCamera = newSession.cameraConfig
                    cameraProfiles = newSession.getSupportedCameraConfigs(CameraConfigFilter(newSession)
                        .setFacingDirection(CameraConfig.FacingDirection.BACK)).distinctBy { it.profileKey() }
                    val key = prefs.getString("profile", "").orEmpty()
                    val saved = cameraProfiles.find { it.profileKey() == key }
                    if (key.isEmpty()) configureDepth(newSession)
                    else try {
                        newSession.cameraConfig = requireNotNull(saved)
                        configureDepth(newSession)
                    } catch (e: Exception) {
                        newSession.cameraConfig = requireNotNull(defaultCamera)
                        configureDepth(newSession)
                        prefs.edit().remove("profile").apply()
                        status("Saved camera unavailable. Using the default rear camera.")
                    }
                    preview.reset()
                    session = newSession
                } catch (e: Exception) { newSession.close(); throw e }
            }
            val active = session ?: return
            try { active.resume() } catch (e: Exception) {
                if (prefs.getString("profile", "").isNullOrEmpty() || writer != null) throw e
                active.pause()
                active.cameraConfig = requireNotNull(defaultCamera)
                configureDepth(active)
                active.resume()
                prefs.edit().remove("profile").apply()
                status("Saved camera could not start. Using the default rear camera.")
            }
            textureBound = false
            surface.onResume()
        } catch (e: Exception) { status("ARCore unavailable: ${e.message}") }
    }
    private fun configureDepth(active: Session) {
        require(active.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) { "This camera profile does not support ARCore Depth" }
        active.configure(Config(active).apply { depthMode = Config.DepthMode.AUTOMATIC; focusMode = Config.FocusMode.AUTO })
    }

    private fun settings() {
        if (writer != null || starting || saving || exports.busy) { status("Finish recording or exporting before changing settings"); return }
        val current = RecorderOptions(prefs.getString("profile", "").orEmpty(), fps, prefs.getString("prefix", "Scan") ?: "Scan")
        showRecorderSettings(cameraProfiles, defaultCamera, current, exports.folderLabel, exports.receipt, updater::check) { next, destination ->
            val changed = next.profile != current.profile
            if (changed && !switchCamera(next.profile)) return@showRecorderSettings false
            prefs.edit().putString("profile", next.profile).putInt("fps", next.fps).putString("prefix", next.prefix).apply()
            fps = next.fps
            status("Settings saved · $fps FPS")
            exports.setDestination(destination)
            true
        }
    }

    private fun switchCamera(key: String): Boolean {
        val active = session ?: return false
        val target = if (key.isEmpty()) defaultCamera else cameraProfiles.find { it.profileKey() == key }
        if (target == null) { status("This camera profile is unavailable"); return false }
        surface.onPause()
        val previous = active.cameraConfig
        try {
            active.pause()
            preview.reset()
            active.cameraConfig = target
            configureDepth(active)
            active.resume()
            textureBound = false
            return true
        } catch (e: Exception) {
            try {
                active.pause()
                active.cameraConfig = previous
                configureDepth(active)
                active.resume()
                textureBound = false
            } catch (restore: Exception) {
                session = null; active.close()
                status("Camera unavailable: ${restore.message}")
                return false
            }
            android.app.AlertDialog.Builder(this).setMessage("Could not use that camera profile: ${e.message}")
                .setPositiveButton("OK", null).show()
            return false
        } finally { if (session != null) surface.onResume() }
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if (code == 1 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) { resumeArCore() }
        else status("Camera permission is required")
    }
    override fun onPause() {
        paused = true
        surface.onPause(); session?.pause(); super.onPause()
    }
    override fun onDestroy() {
        destroyed=true; writer?.finish(); pendingWriter?.finish(); session?.close(); super.onDestroy()
    }
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) { background.create(); cloudRenderer.resetContext(); textureBound = false }
    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { width = w; height = h; GLES20.glViewport(0,0,w,h) }
    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val active = session ?: return
        try {
            if (!textureBound) {
                active.setCameraTextureName(background.texture)
                textureBound = true
            }
            @Suppress("DEPRECATION") val rotation = windowManager.defaultDisplay.rotation
            active.setDisplayGeometry(rotation, width, height)
            val frame = active.update()
            if (frame.timestamp == 0L) return
            if (preview.mode == 4) cloudRenderer.draw(preview.cloud(),width,height,preview.yaw,preview.pitch,preview.zoom)
            else background.draw(frame)
            val output = writer
            if (output != null && !paused && frame.timestamp-lastTimestamp >= 1_000_000_000L/fps) {
                lastTimestamp = frame.timestamp
                if (frame.camera.trackingState == TrackingState.TRACKING) capture(frame, output, rotation) else untracked++
            }
            preview.liveCoverage(frame, output != null && !paused && output.failure == null)
            if (frame.timestamp-lastInfo > 500_000_000L) {
                lastInfo=frame.timestamp
                val bad = untracked + (output?.dropped?.get() ?: 0)
                motionStreak = if (bad > lastBadSeen) motionStreak + (bad - lastBadSeen) else max(0, motionStreak - 1)
                lastBadSeen = bad
                preview.motionBad = motionStreak
                if (output != null && output.failure == null) {
                    val counts = "Saved ${output.count.get()} · raw ${output.rawCount.get()} · dense ${output.denseCount.get()}"
                    val reasons = waits.entries.joinToString { "${it.key} ${it.value}" }
                    val tracking = if (frame.camera.trackingState == TrackingState.TRACKING) "Tracking" else "Tracking paused (${frame.camera.trackingFailureReason})"
                    status("$tracking · ${if (paused) "paused" else "recording"}\n$counts $captureSize\nWaits: ${reasons.ifEmpty { "none" }} · untracked $untracked · queue drops ${output.dropped.get()}")
                }
            }
        } catch (e: Exception) { status("Capture error: ${e.message}") }
    }
    private fun intrinsics(k: CameraIntrinsics): JSONObject {
        val f=k.focalLength; val c=k.principalPoint; val d=k.imageDimensions
        return JSONObject().put("fx",f[0]).put("fy",f[1]).put("cx",c[0]).put("cy",c[1]).put("width",d[0]).put("height",d[1])
    }
    private fun plane(image: Image, index: Int, bytes: Int): ByteArray {
        val p=image.planes[index]; val divisor=if(index==0) 1 else 2
        return PlaneCopy.packed(p.buffer,(image.width+divisor-1)/divisor,(image.height+divisor-1)/divisor,p.rowStride,p.pixelStride,bytes)
    }
    private data class Payload(val width: Int, val height: Int, val timestamp: Long, val bytes: ByteArray)
    private fun copied(image: Image, yuv: Boolean = false): Payload = image.use {
        Payload(it.width,it.height,it.timestamp,if(yuv) plane(it,0,1)+plane(it,1,1)+plane(it,2,1) else plane(it,0,2))
    }
    private fun capture(frame: Frame, output: ScanWriter, rotation: Int) {
        // Copy and release each image before acquiring the next source.
        val (rgb, raw, confidence, dense) = readFrameImages(
            rgb = { copied(frame.acquireCameraImage(), true) },
            raw = { copied(frame.acquireRawDepthImage16Bits()) },
            confidence = {
                frame.acquireRawDepthConfidenceImage().use {
                    Payload(it.width, it.height, it.timestamp, plane(it, 0, 1))
                }
            },
            dense = { copied(frame.acquireDepthImage16Bits()) },
            onWait = { name -> waits[name] = (waits[name] ?: 0) + 1 }
        ) ?: return
        val size = raw ?: dense ?: confidence
        require(listOfNotNull(raw, dense, confidence).all { it.width == size?.width && it.height == size.height })
        // Live light-quality signal: mean luma of the captured Y plane. ARCore does
        // not expose shutter/exposure time, so brightness is the practical proxy.
        val yb = rgb.bytes; val yLen = rgb.width*rgb.height
        var sum = 0L; var n = 0; var i = 0
        while (i < yLen) { sum += yb[i].toInt() and 255; n++; i += 61 }
        if (n > 0) preview.luma = (sum/n).toInt()
        val corners=FloatArray(6)
        frame.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED,floatArrayOf(0f,0f,1f,0f,0f,1f),Coordinates2d.IMAGE_PIXELS,corners)
        val pose=FloatArray(16); frame.camera.pose.toMatrix(pose,0)
        val id=String.format(Locale.US,"%06d",frameId)
        val record=JSONObject().put("id",id).put("frame_timestamp_ns",frame.timestamp).put("rgb_timestamp_ns",rgb.timestamp)
            .put("android_camera_timestamp_ns",frame.androidCameraTimestamp)
            .put("raw_depth_new",raw != null && raw.timestamp != lastRaw).put("tracking","TRACKING")
            .put("pose_arcore_column_major",JSONArray(pose.toList())).put("translation_m",JSONArray(frame.camera.pose.translation.toList()))
            .put("quaternion_xyzw",JSONArray(frame.camera.pose.rotationQuaternion.toList()))
            .put("texture_intrinsics",intrinsics(frame.camera.textureIntrinsics)).put("image_intrinsics",intrinsics(frame.camera.imageIntrinsics))
            .put("texture_to_image_pixels",JSONArray((0..2).map { listOf(corners[it*2],corners[it*2+1]) }))
            .put("rgb_size",JSONArray(listOf(rgb.width,rgb.height)))
            .put("depth_size",size?.let { JSONArray(listOf(it.width,it.height)) } ?: JSONObject.NULL)
            .put("display_rotation",rotation)
        for ((key, payload) in listOf("raw" to raw, "dense" to dense, "confidence" to confidence)) {
            record.put(key, payload?.let { "$id/$key.bin" } ?: JSONObject.NULL)
            record.put("${key}_timestamp_ns", payload?.timestamp ?: JSONObject.NULL)
        }
        record.put("rgb", "$id/rgb.jpg").put("yuv", "$id/rgb.yuv")
        if (output.offer(Capture(record, raw?.bytes, dense?.bytes, confidence?.bytes, rgb.bytes))) {
            captureSize = "· RGB ${rgb.width}×${rgb.height}" + (size?.let { " · depth ${it.width}×${it.height}" } ?: "")
            frameId++
            if (raw != null) lastRaw=raw.timestamp
        }
    }
    private fun startScan() {
        val active=session
        if (active==null) { status("ARCore must be ready first"); return }
        if (writer!=null || exports.busy || saving || starting) return
        val camera = active.cameraConfig
        val settings = JSONObject().put("camera_id", camera.cameraId).put("capture_fps", fps)
            .put("cpu_rgb_size", JSONArray(listOf(camera.imageSize.width, camera.imageSize.height)))
            .put("preview_size", JSONArray(listOf(camera.textureSize.width, camera.textureSize.height)))
            .put("camera_fps_range", JSONArray(listOf(camera.fpsRange.lower, camera.fpsRange.upper)))
            .put("depth_sensor_usage", camera.depthSensorUsage.name).put("stereo_usage", camera.stereoCameraUsage.name)
        val prefix = prefs.getString("prefix", "Scan") ?: "Scan"
        starting=true
        Thread {
            val directory=File(File(getExternalFilesDir(null),"scans"), ScanNames.directory(prefix, Date()))
            try {
                preview.reset()
                val created=ScanWriter(directory,settings,::status,preview::consume)
                pendingWriter=created
                if(destroyed) { created.finish(); pendingWriter=null; starting=false; return@Thread }
                surface.queueEvent {
                    if(destroyed) { created.finish() } else {
                        captureSize=""; frameId=0; lastRaw=-1; lastTimestamp=0; waits.clear(); untracked=0; paused=false; lastBadSeen=0; motionStreak=0; writer=created
                    }
                    pendingWriter=null; starting=false
                }
            } catch (e: Exception) { starting=false; status("Cannot create scan: ${e.message}") }
        }.start()
    }
    private fun stopScan() {
        surface.queueEvent {
            val old=writer ?: return@queueEvent
            saving=true; writer=null
            old.finish(JSONObject(waits.toMap()).put("untracked", untracked))
            Thread { old.await(); saving=false; status(if(old.failure==null) "Saved ${old.count.get()} frames to ${old.directory.name}" else "Interrupted: ${old.failure}") }.start()
        }
    }
    private fun selectExport() {
        if (writer != null || exports.busy || saving || starting) { status("Finish recording or exporting first"); return }
        exports.selectScan()
    }

    /** Turns the camera (and GL rendering) off to save battery/heat; blocked while recording. */
    private fun toggleCamera() {
        val active = session ?: return
        if (writer != null || starting) { status("Stop recording before turning the camera off"); return }
        if (cameraOff) {
            cameraOff = false; cameraAuto = false
            runOnUiThread { cameraBtn?.text = "Camera: On" }
            resumeArCore()
        } else {
            cameraAuto = false; cameraOff = true
            runOnUiThread { cameraBtn?.text = "Camera: Off" }
            surface.onPause()
            active.pause()
            status("Camera off · tap Camera: On to resume")
        }
    }

    /** Auto-pauses the camera while a ZIP export/share or stop-flush runs, then resumes it. */
    private fun cameraGuard() {
        Thread({
            var was = false
            while (!destroyed) {
                val busy = exports.busy || saving
                if (busy && !was && !cameraOff && writer == null) {
                    cameraAuto = true; cameraOff = true
                    runOnUiThread { cameraBtn?.text = "Camera: Off (working)" }
                    surface.onPause(); session?.pause()
                } else if (!busy && was && cameraOff && cameraAuto && writer == null && !isFinishing) {
                    cameraAuto = false; cameraOff = false
                    runOnUiThread { cameraBtn?.text = "Camera: On"; resumeArCore() }
                }
                was = busy
                try { Thread.sleep(250) } catch (_: InterruptedException) { return@Thread }
            }
        }, "camera-guard").start()
    }
    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        exports.saveState(state)
        updater.saveState(state)
    }
    @Deprecated("Storage Access Framework picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        exports.result(requestCode, resultCode, data)
        updater.returned(requestCode)
    }
}
