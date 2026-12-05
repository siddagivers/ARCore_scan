package io.arcorescan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException

/** Bounded preview only; original recordings are independent of this display cache. */
class ScanPreview(context: Context) : View(context) {
    @Volatile var mode = 0
    private val paint=Paint()
    private val imageRect=android.graphics.Rect()
    private var dirtyCloud = true
    private var snapshot = PointCloud(FloatArray(0), FloatArray(3))
    @Volatile private var pointCount = 0
    @Synchronized internal fun cloud(): PointCloud {
        if (!dirtyCloud) return snapshot
        val coords = FloatArray(voxels.size*3)
        val center = FloatArray(3)
        if (coords.isNotEmpty()) {
            val lo = FloatArray(3) { Float.POSITIVE_INFINITY }
            val hi = FloatArray(3) { Float.NEGATIVE_INFINITY }
            var i = 0
            for (p in voxels.values) for (a in 0..2) {
                coords[i++] = p[a]
                lo[a] = min(lo[a],p[a])
                hi[a] = max(hi[a],p[a])
            }
            for (a in 0..2) center[a] = (lo[a]+hi[a])/2
        }
        snapshot = PointCloud(coords,center)
        dirtyCloud = false
        return snapshot
    }
    private var image: Bitmap? = null
    private val voxels=LinkedHashMap<Long,FloatArray>()
    private val coverage = CoverageMap()
    private val columns = 33
    private val rows = 49
    private val displayGrid = FloatArray(columns*rows*2) { i ->
        if (i%2 == 0) ((i/2)%columns).toFloat()/(columns-1) else ((i/2)/columns).toFloat()/(rows-1)
    }
    @Volatile private var overlay: Bitmap? = null
    @Volatile private var hasEvidence = false
    @Volatile private var guidance = "Start recording to see coverage"
    private var lastCoverage = -1L
    @Volatile var yaw=.3f
    @Volatile var pitch=-.2f
    @Volatile var zoom=100f
    private var lastX=0f; private var lastY=0f
    @Synchronized fun reset() { synchronized(coverage) { coverage.clear() }; overlay=null; hasEvidence=false; voxels.clear(); pointCount=0; dirtyCloud=true; image=null; postInvalidate() }
    private fun rememberCoverage(c: Capture, w: Int, h: Int) {
        val f = c.metadata
        val source = c.dense ?: c.raw ?: return
        val depth = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val raw = c.raw?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer() }
        val fresh = f.getBoolean("raw_depth_new")
        val stamp = f.getLong(if (c.dense != null) "dense_timestamp_ns" else "raw_timestamp_ns")
        val k = f.getJSONObject("texture_intrinsics")
        val sx = w.toFloat()/k.getInt("width"); val sy = h.toFloat()/k.getInt("height")
        val transform = f.getJSONArray("pose_arcore_column_major")
        val pose = FloatArray(16) { transform.getDouble(it).toFloat() }
        val project = DepthProjector(pose, k.getDouble("fx").toFloat()*sx, k.getDouble("fy").toFloat()*sy,
            k.getDouble("cx").toFloat()*sx, k.getDouble("cy").toFloat()*sy)
        val p = FloatArray(3)
        for (v in 0 until h step 3) for (u in 0 until w step 3) {
            val i = v*w+u
            val mm = depth.get(i).toInt() and 65535
            if (mm !in 200..5000) continue
            val confident = fresh && raw != null && c.confidence != null && (c.confidence[i].toInt() and 255) >= 128 &&
                abs((raw.get(i).toInt() and 65535)-mm) < 70 + mm*.02f
            project.world(u.toFloat(), v.toFloat(), mm*.001f, p)
            coverage.observe(p[0],p[1],p[2],pose,stamp,confident)
            hasEvidence=true
        }
    }
    // Sample current visible surfaces so a wall behind a foreground object cannot paint that object green.
    fun liveCoverage(frame: Frame, recording: Boolean) {
        val selected = mode
        if (selected != 0 && selected != 5) return
        if (!hasEvidence || frame.camera.trackingState != TrackingState.TRACKING) {
            guidance = when {
                frame.camera.trackingState != TrackingState.TRACKING -> "Tracking paused · move slowly"
                recording -> "Recording · waiting for saved depth"
                else -> "Start recording to see saved surfaces"
            }
            overlay = null
            postInvalidate()
            return
        }
        if (frame.timestamp-lastCoverage in 0 until 65_000_000L) return
        lastCoverage = frame.timestamp
        val uv = FloatArray(displayGrid.size)
        frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED, displayGrid, Coordinates2d.TEXTURE_NORMALIZED, uv)
        val marks = IntArray(columns*rows)
        val depths = IntArray(marks.size)
        try {
            frame.acquireDepthImage16Bits().use { img ->
                val k = frame.camera.textureIntrinsics
                val sx = img.width.toFloat()/k.imageDimensions[0]; val sy = img.height.toFloat()/k.imageDimensions[1]
                val focal = k.focalLength; val center = k.principalPoint
                val pose = FloatArray(16); frame.camera.pose.toMatrix(pose,0)
                val project = DepthProjector(pose,focal[0]*sx,focal[1]*sy,center[0]*sx,center[1]*sy)
                val plane = img.planes[0]; val buffer = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)
                val p = FloatArray(3)
                synchronized(coverage) {
                    for (i in marks.indices) {
                        val u = floor(uv[2*i]*img.width).toInt(); val v = floor(uv[2*i+1]*img.height).toInt()
                        if (u !in 0 until img.width || v !in 0 until img.height) continue
                        val mm = buffer.getShort(buffer.position()+v*plane.rowStride+u*plane.pixelStride).toInt() and 65535
                        if (mm !in 200..5000) continue
                        project.world(u.toFloat(),v.toFloat(),mm*.001f,p)
                        depths[i] = mm
                        marks[i] = coverage.evidence(p[0],p[1],p[2])
                    }
                }
            }
            val colors = coverageTiles(marks,depths,columns,rows,selected == 5)
            overlay = Bitmap.createBitmap(colors,columns-1,rows-1,Bitmap.Config.ARGB_8888)
            guidance = if (selected == 5) "Green covered · Blue saved · Amber needs frames"
                       else "Green covered · Blue saved, revisit from the side"
        } catch (_: NotYetAvailableException) { overlay = null; guidance = "Waiting for depth · move sideways slowly" }
        postInvalidate()
    }
    @Synchronized fun consume(c: Capture) {
        val f=c.metadata
        val size=f.optJSONArray("depth_size")
        if (size == null) { image=null; postInvalidate(); return }
        val w=size.getInt(0); val h=size.getInt(1)
        synchronized(coverage) { rememberCoverage(c,w,h) }
        val source=if(mode==2) c.dense else c.raw
        val depth=source?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer() }
        if(mode in 1..3) {
            image=null
        }
        if ((mode in 1..2 && depth != null) || (mode == 3 && c.confidence != null)) {
            val pixels=IntArray(w*h) { i ->
                val value=if(mode==3) c.confidence!![i].toInt() and 255 else min(255,(depth!!.get(i).toInt() and 65535)*255/5000)
                if(value==0) Color.BLACK else Color.rgb(value,255-value,128)
            }
            image=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
        }
        if(c.raw != null && c.confidence != null && f.getBoolean("raw_depth_new")) {
            val raw=ByteBuffer.wrap(c.raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val k=f.getJSONObject("texture_intrinsics")
            val sx=w.toFloat()/k.getInt("width"); val sy=h.toFloat()/k.getInt("height")
            val fx=k.getDouble("fx").toFloat()*sx; val fy=k.getDouble("fy").toFloat()*sy
            val cx=k.getDouble("cx").toFloat()*sx; val cy=k.getDouble("cy").toFloat()*sy
            val t=f.getJSONArray("pose_arcore_column_major")
            val project = DepthProjector(FloatArray(16) { t.getDouble(it).toFloat() },fx,fy,cx,cy)
            val world = FloatArray(3)
            fun cell(value: Float) = floor(value/.03f).toLong() and 0x1fffffL
            for(v in 0 until h step 3) for(u in 0 until w step 3) {
                val i=v*w+u; val z=(raw.get(i).toInt() and 65535)/1000f
                if(z !in .2f..5f || (c.confidence[i].toInt() and 255)<128) continue
                project.world(u.toFloat(),v.toFloat(),z,world)
                val key = (cell(world[0]) shl 42) or (cell(world[1]) shl 21) or cell(world[2])
                if(voxels.size<30000 && !voxels.containsKey(key)) {
                    voxels[key]=world.copyOf()
                    dirtyCloud=true
                }
            }
            pointCount=voxels.size
        }
        postInvalidate()
    }
    @Synchronized override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if(mode==0 || mode==5) {
            overlay?.let {
                imageRect.set(0,0,width,height)
                canvas.drawBitmap(it,null,imageRect,null)
            }
            val scale = resources.displayMetrics.density
            paint.style = Paint.Style.FILL
            paint.textSize = 13*scale
            val label = guidance
            paint.color = Color.argb(200,20,28,32); canvas.drawRect(0f,0f,width.toFloat(),28*scale,paint)
            paint.color = Color.WHITE; canvas.drawText(label,6*scale,19*scale,paint)
            return
        }
        if(mode != 4) canvas.drawColor(Color.rgb(15,25,35))
        if(mode in 1..3) {
            image?.let {
                // Calibration orientation: intentionally no display-rotation resampling.
                imageRect.set(0,0,width,height)
                canvas.drawBitmap(it,null,imageRect,paint)
            }
        }
        paint.color=Color.WHITE; paint.textSize=30f
        canvas.drawText(if(mode==4) "$pointCount preview points · drag to orbit" else "Sensor orientation · depth 0–5 m",15f,40f,paint)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if(mode!=4) return false
        if(event.action==MotionEvent.ACTION_MOVE) {
            if(event.pointerCount>1) zoom=(zoom+(event.y-lastY)).coerceIn(10f,1000f)
            else { yaw+=(event.x-lastX)*.01f; pitch+=(event.y-lastY)*.01f }
            invalidate()
        }
        lastX=event.x; lastY=event.y
        if(event.action==MotionEvent.ACTION_UP) performClick()
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
