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
        val colors = IntArray(voxels.size)
        val center = FloatArray(3)
        if (coords.isNotEmpty()) {
            val lo = FloatArray(3) { Float.POSITIVE_INFINITY }
            val hi = FloatArray(3) { Float.NEGATIVE_INFINITY }
            var i = 0
            for ((key, p) in voxels) {
                for (a in 0..2) {
                    coords[i*3+a] = p[a]
                    lo[a] = min(lo[a],p[a])
                    hi[a] = max(hi[a],p[a])
                }
                colors[i] = voxelColors[key] ?: 0x33CCFFFF.toInt()
                i++
            }
            for (a in 0..2) center[a] = (lo[a]+hi[a])/2
        }
        snapshot = PointCloud(coords,center,if (voxels.isEmpty()) null else colors)
        dirtyCloud = false
        return snapshot
    }
    private var image: Bitmap? = null
    private val voxels=LinkedHashMap<Long,FloatArray>()
    /** Packed RGB per voxel key, sampled from the captured YUV frame (stitch preview). */
    private val voxelColors=HashMap<Long,Int>()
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
    /** Rolling live quality stats shown as guidance while scanning. */
    @Volatile var luma = -1          // mean Y of the last camera frame (-1 = unknown)
    @Volatile var depthConfidence = -1f  // fraction of confident depth pixels, 0..1
    @Volatile var coveragePct = -1f   // percent of visible tiles with 2+ viewpoints
    @Volatile var motionBad = 0      // consecutive-ish untracked/queue-drop signal
    @Volatile var yaw=.3f
    @Volatile var pitch=-.2f
    @Volatile var zoom=100f
    private var lastX=0f; private var lastY=0f
    /** Live camera pose + texture intrinsics for the per-point coverage veil (refreshed every frame). */
    private val veilPose=FloatArray(16)
    @Volatile private var veilReady=false
    private var veilFx=0f; private var veilFy=0f; private var veilCx=0f; private var veilCy=0f
    private var veilTexW=0; private var veilTexH=0
    /** Projected veil dots in view pixels (x, y, argb colour), rebuilt in updateVeil(). */
    private var veilXs=FloatArray(0)
    private var veilYs=FloatArray(0)
    private var veilCs=IntArray(0)
    @Volatile private var veilN=0
    /** Corner minimap is always shown with data; this toggles the per-point camera veil. */
    @Volatile var veilOn=true
    @Synchronized fun reset() { synchronized(coverage) { coverage.clear() }; overlay=null; hasEvidence=false; voxels.clear(); voxelColors.clear(); pointCount=0; dirtyCloud=true; image=null; veilReady=false; veilN=0; luma=-1; depthConfidence=-1f; coveragePct=-1f; motionBad=0; postInvalidate() }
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
        var valid = 0; var confident = 0
        for (v in 0 until h step 3) for (u in 0 until w step 3) {
            val i = v*w+u
            val mm = depth.get(i).toInt() and 65535
            if (mm !in 200..5000) continue
            valid++
            val ok = fresh && raw != null && c.confidence != null && (c.confidence[i].toInt() and 255) >= 128 &&
                abs((raw.get(i).toInt() and 65535)-mm) < 70 + mm*.02f
            if (ok) confident++
            project.world(u.toFloat(), v.toFloat(), mm*.001f, p)
            coverage.observe(p[0],p[1],p[2],pose,stamp,ok)
            hasEvidence=true
        }
        if (valid > 50) {
            val ratio = confident.toFloat()/valid
            depthConfidence = if (depthConfidence < 0) ratio else .6f*depthConfidence + .4f*ratio
        }
    }
    // Sample current visible surfaces so a wall behind a foreground object cannot paint that object green.
    fun liveCoverage(frame: Frame, recording: Boolean) {
        val selected = mode
        if (selected != 0 && selected != 5) { veilReady=false; return }
        if (selected == 0 && !recording) sampleLuma(frame)
        if (!hasEvidence || frame.camera.trackingState != TrackingState.TRACKING) {
            guidance = (when {
                frame.camera.trackingState != TrackingState.TRACKING -> "Tracking paused · move slowly"
                recording -> "Recording · waiting for saved depth"
                else -> "Start recording to see saved surfaces"
            }) + hintLines()
            overlay = null
            veilReady = false
            postInvalidate()
            return
        }
        // Veil + minimap track the camera every frame; the tile grid stays throttled to ~15 Hz.
        updateVeil(frame)
        if (frame.timestamp-lastCoverage in 0 until 65_000_000L) { postInvalidate(); return }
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
            var valid = 0; var green = 0
            for (i in depths.indices) if (depths[i] > 0) { valid++; if (marks[i] == 2) green++ }
            if (valid > 20) coveragePct = 100f*green/valid
            val colors = coverageTiles(marks,depths,columns,rows,selected == 5)
            overlay = Bitmap.createBitmap(colors,columns-1,rows-1,Bitmap.Config.ARGB_8888)
            guidance = (if (selected == 5) "Green covered · Blue saved · Amber needs frames"
                        else "Green covered · Blue saved, revisit from the side") + hintLines()
        } catch (_: NotYetAvailableException) { overlay = null; guidance = "Waiting for depth · move sideways slowly" + hintLines() }
        postInvalidate()
    }

    /** Mean luma of the current camera frame; ARCore does not expose shutter time,
     *  so brightness is the practical light-quality signal (see hintLines). */
    private fun sampleLuma(frame: Frame) {
        try {
            frame.acquireCameraImage().use { img ->
                val plane = img.planes[0]
                val buf = plane.buffer
                var sum = 0L; var n = 0
                var v = 0
                while (v < img.height) {
                    var u = 0
                    while (u < img.width) {
                        sum += (buf.get(v*plane.rowStride + u).toInt() and 255)
                        n++; u += 16
                    }
                    v += 16
                }
                if (n > 0) luma = (sum/n).toInt()
            }
        } catch (_: Exception) { }
    }

    /** Human-readable quality hints appended to the guidance banner. */
    private fun hintLines(): String {
        val out = StringBuilder()
        fun add(s: String) { out.append("\n").append(s) }
        when (luma) {
            in 0..45 -> add("⚠ Light VERY low (Y=$luma) — add light; depth will fail")
            in 46..70 -> add("⚠ Light low (Y=$luma) — exposure likely longer than 1/200 s")
            in 236..Int.MAX_VALUE -> add("⚠ Very bright scene — glare can break depth")
        }
        if (depthConfidence in 0f..0.45f) add("⚠ Depth confidence ${(depthConfidence*100).toInt()}% — more light or texture needed")
        if (coveragePct >= 0) add("Coverage ${coveragePct.toInt()}% green — revisit red areas from another angle")
        if (motionBad > 4) add("⚠ Move slower — tracking/depth is struggling")
        return out.toString()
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
            // Packed I420 of the captured frame gives the point its real colour.
            val rgbSize=f.getJSONArray("rgb_size")
            val rw=rgbSize.getInt(0); val rh=rgbSize.getInt(1)
            val yuv=c.yuv; val chroma=((rw+1)/2)*((rh+1)/2); val yLen=rw*rh
            for(v in 0 until h step 3) for(u in 0 until w step 3) {
                val i=v*w+u; val z=(raw.get(i).toInt() and 65535)/1000f
                if(z !in .2f..5f || (c.confidence[i].toInt() and 255)<128) continue
                project.world(u.toFloat(),v.toFloat(),z,world)
                val key = (cell(world[0]) shl 42) or (cell(world[1]) shl 21) or cell(world[2])
                if(voxels.size<30000 && !voxels.containsKey(key)) {
                    voxels[key]=world.copyOf()
                    val ur=((u.toLong()*rw/w).toInt()).coerceIn(0,rw-1)
                    val vr=((v.toLong()*rh/h).toInt()).coerceIn(0,rh-1)
                    val yy=(yuv[vr*rw+ur].toInt() and 255)
                    val cu=(yuv[yLen+(vr/2)*(rw/2)+ur/2].toInt())-128
                    val cv=(yuv[yLen+chroma+(vr/2)*(rw/2)+ur/2].toInt())-128
                    val r=((yy+1.402f*cv).toInt()).coerceIn(0,255)
                    val g=((yy-0.34414f*cu-0.71414f*cv).toInt()).coerceIn(0,255)
                    val b=((yy+1.772f*cu).toInt()).coerceIn(0,255)
                    voxelColors[key]=0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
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
            if (veilOn) drawVeil(canvas)
            drawMinimap(canvas)
            val scale = resources.displayMetrics.density
            paint.style = Paint.Style.FILL
            paint.textSize = 12f*scale
            val lines = guidance.split('\n')
            val lineH = 15f*scale
            val boxH = 5f*scale + lines.size*lineH
            paint.color = Color.argb(200,20,28,32); canvas.drawRect(0f,0f,width.toFloat(),boxH,paint)
            paint.color = Color.WHITE
            lines.forEachIndexed { i, l -> canvas.drawText(l, 6*scale, 5f*scale + (i+1)*lineH - 3f*scale, paint) }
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
        canvas.drawText(if(mode==4) "$pointCount stitched points · drag to orbit · pinch to zoom" else "Sensor orientation · depth 0–5 m",15f,40f,paint)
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

    /** Colour for a voxel by coverage evidence: 2 = multi-view (green), 1 = recorded (orange), 0 = red. */
    private fun coverageTint(evidence: Int): Int = when (evidence) {
        2 -> Color.rgb(0, 220, 90)
        1 -> Color.rgb(255, 140, 0)
        else -> Color.rgb(255, 60, 0)
    }

    /** Invert a rigid 4x4 column-major matrix (camera->world pose -> world->camera view). */
    private fun invertRigid(m: FloatArray, out: FloatArray) {
        out[0]=m[0];  out[1]=m[4];  out[2]=m[8];  out[3]=0f
        out[4]=m[1];  out[5]=m[5];  out[6]=m[9];  out[7]=0f
        out[8]=m[2];  out[9]=m[6];  out[10]=m[10]; out[11]=0f
        out[12]=-(m[0]*m[12]+m[4]*m[13]+m[8]*m[14])
        out[13]=-(m[1]*m[12]+m[5]*m[13]+m[9]*m[14])
        out[14]=-(m[2]*m[12]+m[6]*m[13]+m[10]*m[14])
        out[15]=1f
    }

    /**
     * Reproject accumulated voxels into the current camera image (world->camera via the live pose +
     * texture intrinsics) so the veil can paint coverage colour over the real scene. Strided to bound
     * per-frame cost. Runs on the GL thread via liveCoverage().
     */
    private fun updateVeil(frame: Frame) {
        if (!veilOn || voxels.isEmpty() || width == 0) { veilReady=false; return }
        val k = frame.camera.textureIntrinsics
        val tex = k.imageDimensions
        if (tex[0] <= 0 || tex[1] <= 0) { veilReady=false; return }
        frame.camera.pose.toMatrix(veilPose, 0)
        veilFx=k.focalLength[0]; veilFy=k.focalLength[1]; veilCx=k.principalPoint[0]; veilCy=k.principalPoint[1]
        veilTexW=tex[0]; veilTexH=tex[1]
        val view = FloatArray(16); invertRigid(veilPose, view)
        val sx = width.toFloat()/veilTexW; val sy = height.toFloat()/veilTexH
        val total = voxels.size
        val stride = if (total > 4000) (total/4000)+1 else 1
        val cap = total/stride + 1
        if (veilXs.size < cap) { veilXs=FloatArray(cap); veilYs=FloatArray(cap); veilCs=IntArray(cap) }
        var kept = 0; var seen = 0
        val it = voxels.values.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (stride > 1 && (seen++ % stride) != 0) continue
            val x=p[0]; val y=p[1]; val z=p[2]
            val czx = view[0]*x + view[4]*y + view[8]*z + view[12]
            val czy = view[1]*x + view[5]*y + view[9]*z + view[13]
            val czw = view[2]*x + view[6]*y + view[10]*z + view[14]
            val depth = -czw
            if (depth < 0.15f) continue
            val u = veilFx*czx/depth + veilCx
            val v = veilCy - veilFy*czy/depth
            if (u < 0 || v < 0 || u >= veilTexW || v >= veilTexH) continue
            val evidence = synchronized(coverage) { coverage.evidence(x,y,z) }
            veilXs[kept]=u*sx; veilYs[kept]=v*sy
            veilCs[kept]=(coverageTint(evidence) and 0x00FFFFFF) or (0x66 shl 24)
            kept++
        }
        veilN=kept; veilReady=true
    }

    /** Translucent per-point coverage veil painted over the live camera (finer than the tile grid). */
    private fun drawVeil(canvas: Canvas) {
        if (!veilReady || veilN == 0) return
        val radius = (min(width, height) * 0.008f).coerceIn(2f, 6f)
        for (i in 0 until veilN) { paint.color = veilCs[i]; canvas.drawCircle(veilXs[i], veilYs[i], radius, paint) }
    }

    /**
     * Top-down coverage minimap in the corner: every accumulated voxel coloured by evidence
     * (green = multi-view, orange = recorded, red = unseen) with a white dot + heading line showing
     * where the phone is. Uses world X/Z only, so it needs no calibration.
     */
    private fun drawMinimap(canvas: Canvas) {
        if (voxels.size < 2 || width == 0) return
        val scaleD = resources.displayMetrics.density
        val size = (min(width, height) * 0.34f).coerceAtLeast(120f*scaleD)
        val right = width - 12f; val top = 34f*scaleD
        val left = right - size; val bottom = top + size
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(150, 10, 12, 18)
        canvas.drawRect(left, top, right, bottom, paint)
        var minX=Float.POSITIVE_INFINITY; var maxX=Float.NEGATIVE_INFINITY
        var minZ=Float.POSITIVE_INFINITY; var maxZ=Float.NEGATIVE_INFINITY
        for (p in voxels.values) {
            if (p[0]<minX) minX=p[0]; if (p[0]>maxX) maxX=p[0]
            if (p[2]<minZ) minZ=p[2]; if (p[2]>maxZ) maxZ=p[2]
        }
        val span = max(maxX-minX, maxZ-minZ).coerceAtLeast(0.5f)
        val cxw=(minX+maxX)/2; val czw=(minZ+maxZ)/2
        val sc = (size - 20f) / span
        val ox = left + size/2; val oz = top + size/2
        val stride = if (voxels.size > 6000) (voxels.size/6000)+1 else 1
        var i = 0
        for (p in voxels.values) {
            if (stride > 1 && (i++ % stride) != 0) continue
            val evidence = synchronized(coverage) { coverage.evidence(p[0],p[1],p[2]) }
            paint.color = coverageTint(evidence)
            // True top-down view: +X right, +Z down the screen (right-handed world,
            // viewer above with +Y toward them). Plotting +Z upwards would mirror
            // the map and make the heading pin appear rotated the wrong way.
            canvas.drawCircle(ox + (p[0]-cxw)*sc, oz + (p[2]-czw)*sc, 2.2f, paint)
        }
        // Camera position + heading from the live pose. toMatrix is column-major:
        // columns 0-2 are the camera X/Y/Z axes in world space and the camera looks
        // along -Z, so world forward = -(column 2); with +Z down the screen the
        // screen-y component keeps the same sign as the world z component.
        if (veilReady) {
            val camx = ox + (veilPose[12]-cxw)*sc
            val camz = oz + (veilPose[14]-czw)*sc
            val dx = -veilPose[8]; val dz = -veilPose[10]
            val len = sqrt(dx*dx + dz*dz).coerceAtLeast(1e-3f)
            paint.color = Color.WHITE; paint.strokeWidth = 3f
            canvas.drawCircle(camx, camz, 4f, paint)
            canvas.drawLine(camx, camz, camx + dx/len*20f, camz + dz/len*20f, paint)
            paint.strokeWidth = 1f
        }
        paint.color = Color.WHITE; paint.textSize = 11f*scaleD
        canvas.drawText("coverage · green = enough data", left+5f, bottom-6f, paint)
    }
}
