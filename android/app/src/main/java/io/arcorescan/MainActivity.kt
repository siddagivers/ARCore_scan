package io.arcorescan

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.Image
import android.opengl.GLSurfaceView
import android.opengl.GLES20
import android.os.Bundle
import android.view.Surface
import android.view.WindowManager
import android.widget.*
import com.google.ar.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class MainActivity : Activity(), GLSurfaceView.Renderer {
    private lateinit var surface: GLSurfaceView
    private lateinit var info: TextView
    private lateinit var preview: ScanPreview
    private var session: Session? = null
    private val background = CameraBackground()
    @Volatile private var writer: ScanWriter? = null
    @Volatile private var paused = false
    @Volatile private var fps = 5
    @Volatile private var exporting = false
    @Volatile private var saving = false
    @Volatile private var starting = false
    @Volatile private var destroyed = false
    @Volatile private var pendingWriter: ScanWriter? = null
    private var lastTimestamp = 0L
    private var lastRaw = 0L
    private var frameId = 0
    private var width = 1; private var height = 1
    private var installRequested = false
    private var lastInfo = 0L
    private val waits = mutableMapOf<String, Int>()
    private var textureBound = false
    private var untracked = 0
    private var exportDirectory: File? = null
    private fun status(text: String) { runOnUiThread { info.text = text } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        surface = GLSurfaceView(this).apply { setEGLContextClientVersion(2); preserveEGLContextOnPause = true; setRenderer(this@MainActivity) }
        val viewport=FrameLayout(this)
        preview=ScanPreview(this)
        viewport.addView(surface); viewport.addView(preview)
        layout.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        info = TextView(this).apply { text = getString(R.string.app_intro) }; layout.addView(info)
        val controls = LinearLayout(this)
        fun button(label: String, action: () -> Unit) { controls.addView(Button(this).apply { text = label; setOnClickListener { action() } }, LinearLayout.LayoutParams(0,-2,1f)) }
        button("Start") { startScan() }
        button("Pause") { paused = !paused; status(if (paused) "Paused" else "Resumed") }
        button("Stop") { stopScan() }
        button("Export") { selectExport() }
        layout.addView(controls)
        val presets = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("Room · 5 FPS", "Object · 10 FPS", "Large · 3 FPS")) }
        presets.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) { fps = intArrayOf(5,10,3)[position] }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        layout.addView(presets); setContentView(layout)
        val views=Spinner(this).apply { adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,arrayOf("Camera","Raw depth","Dense depth","Raw confidence","3D preview")) }
        views.onItemSelectedListener=object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) { preview.mode=position; preview.invalidate() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        layout.addView(views)
    }
    override fun onResume() {
        super.onResume()
        resumeArCore()
    }
    private fun resumeArCore() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.CAMERA),1); return }
        try {
            if (session == null) {
                if (ArCoreApk.getInstance().requestInstall(this,!installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) { installRequested = true; return }
                val newSession = Session(this)
                if (!newSession.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) { newSession.close(); status("This device does not support ARCore Depth"); return }
                val config = Config(newSession).apply { depthMode = Config.DepthMode.AUTOMATIC; focusMode = Config.FocusMode.AUTO }
                newSession.configure(config); session = newSession
            }
            session?.resume(); surface.onResume()
        } catch (e: Exception) { status("ARCore unavailable: ${e.message}") }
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
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) { background.create(); textureBound = false }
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
            background.draw(frame)
            val output = writer
            if (output != null && !paused && frame.timestamp-lastTimestamp >= 1_000_000_000L/fps) {
                lastTimestamp = frame.timestamp
                if (frame.camera.trackingState == TrackingState.TRACKING) capture(frame, output, rotation) else untracked++
            }
            if (frame.timestamp-lastInfo > 500_000_000L) {
                lastInfo=frame.timestamp
                if (output != null && output.failure == null) {
                    val counts = "Saved ${output.count.get()} · raw ${output.rawCount.get()} · dense ${output.denseCount.get()}"
                    val reasons = waits.entries.joinToString { "${it.key} ${it.value}" }
                    val tracking = if (frame.camera.trackingState == TrackingState.TRACKING) "Tracking" else "Tracking paused (${frame.camera.trackingFailureReason})"
                    status("$tracking · ${if (paused) "paused" else "recording"}\n$counts\nWaits: ${reasons.ifEmpty { "none" }} · untracked $untracked · queue drops ${output.dropped.get()}")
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
            frameId++
            if (raw != null) lastRaw=raw.timestamp
        }
    }
    private fun startScan() {
        if (session==null) { status("ARCore must be ready first"); return }
        if (writer!=null || exporting || saving || starting) return
        starting=true
        Thread {
            val directory=File(getExternalFilesDir(null),"scans/Scan_"+SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(Date()))
            try {
                preview.reset()
                val created=ScanWriter(directory,::status,preview::consume)
                pendingWriter=created
                if(destroyed) { created.finish(); pendingWriter=null; starting=false; return@Thread }
                surface.queueEvent {
                    if(destroyed) { created.finish() } else {
                        frameId=0; lastRaw=-1; lastTimestamp=0; waits.clear(); untracked=0; paused=false; writer=created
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
        if (writer!=null || exporting || saving || starting) { status("Stop recording and wait for saving before export"); return }
        val scans=File(getExternalFilesDir(null),"scans").listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name } ?: emptyList()
        if(scans.isEmpty()) { status("No scans stored"); return }
        android.app.AlertDialog.Builder(this).setTitle("Export stored scan").setItems(scans.map { it.name }.toTypedArray()) { _,i ->
            exportDirectory=scans[i]
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="application/zip"; putExtra(Intent.EXTRA_TITLE,scans[i].name+".zip") },2)
        }.show()
    }
    @Deprecated("Legacy activity result used to keep MVP dependencies small")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        val uri=data?.data ?: return; val directory=exportDirectory ?: return
        if(requestCode!=2 || resultCode!=RESULT_OK) return
        exporting=true
        Thread {
            try {
                contentResolver.openOutputStream(uri,"w").use { stream ->
                    requireNotNull(stream)
                    ZipOutputStream(stream.buffered()).use { zip ->
                        directory.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { file ->
                            zip.putNextEntry(ZipEntry(file.relativeTo(directory).invariantSeparatorsPath))
                            file.inputStream().use { it.copyTo(zip,1024*1024) }; zip.closeEntry()
                        }
                    }
                }
                status("Export complete — original local scan retained")
            } catch(e: Exception) { status("Export failed: ${e.message}") }
            finally { exporting=false }
        }.start()
    }
}
