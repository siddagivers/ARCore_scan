package io.arcorescan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import org.json.JSONArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Bounded preview only; original recordings are independent of this display cache. */
class ScanPreview(context: Context) : View(context) {
    @Volatile var mode = 0
    private val paint=Paint()
    private val imageRect=android.graphics.Rect()
    private val center=FloatArray(3)
    private val camPos=FloatArray(3)
    private val camDir=floatArrayOf(0f,-1f)   // world (x,z) direction the camera looks, for the minimap heading
    private var image: Bitmap? = null
    private var points=emptyList<FloatArray>()
    private val voxels=LinkedHashMap<String,FloatArray>()
    /** Distinct confident viewpoints per voxel; drives coverage colouring. */
    private val voxelCount=LinkedHashMap<String,Int>()
    private var yaw=.3f
    private var pitch=-.2f
    private var zoom=100f
    private var lastX=0f; private var lastY=0f
    /** Live camera pose/intrinsics for the reprojection overlay (mode 0). */
    private var viewMatrix=FloatArray(16)   // world -> camera (column-major, identity until first frame)
    private var hasPose=false
    private var ovFx=0f; private var ovFy=0f; private var ovCx=0f; private var ovCy=0f
    private var ovTexW=0; private var ovTexH=0
    /** Projected coverage dots in view pixels, rebuilt each consume(). */
    private var projXs=FloatArray(0)
    private var projYs=FloatArray(0)
    private var projC=IntArray(0)
    private var projN=0
    @Volatile var overlay=true   // live camera coverage veil on/off
    @Synchronized fun reset() { voxels.clear(); voxelCount.clear(); points=emptyList(); image=null; hasPose=false; postInvalidate() }
    @Synchronized fun consume(c: Capture) {
        val f=c.metadata
        val size=f.optJSONArray("depth_size")
        if (size == null) { image=null; postInvalidate(); return }
        val w=size.getInt(0); val h=size.getInt(1)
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
            val seenThisFrame=HashSet<String>()
            for(v in 0 until h step 3) for(u in 0 until w step 3) {
                val i=v*w+u; val z=(raw.get(i).toInt() and 65535)/1000f
                if(z !in .2f..5f || (c.confidence[i].toInt() and 255)<128) continue
                val p=floatArrayOf((u-cx)*z/fx,-(v-cy)*z/fy,-z)
                val world=FloatArray(3) { row -> (t.getDouble(row)*p[0]+t.getDouble(row+4)*p[1]+t.getDouble(row+8)*p[2]+t.getDouble(row+12)).toFloat() }
                val key=world.joinToString(",") { floor(it/.03f).toInt().toString() }
                if(voxels.size<30000 || voxels.containsKey(key)) {
                    voxels[key]=world
                    // Count one distinct viewpoint per frame per voxel (for coverage colour).
                    if(seenThisFrame.add(key)) voxelCount[key]=(voxelCount[key]?:0)+1
                }
            }
            // index 3 carries the viewpoint count used for coverage colouring.
            points=voxels.map { (k,w) -> FloatArray(4).also { it[0]=w[0]; it[1]=w[1]; it[2]=w[2]; it[3]=(voxelCount[k]?:1).toFloat() } }
            // Camera pose for the minimap: translation = last column; view dir = -column 2.
            camPos[0]=t.getDouble(12).toFloat(); camPos[1]=t.getDouble(13).toFloat(); camPos[2]=t.getDouble(14).toFloat()
            camDir[0]=(-t.getDouble(8)).toFloat(); camDir[1]=(-t.getDouble(10)).toFloat()
            // World->camera view matrix + texture intrinsics for the live coverage overlay.
            invert4(toMatrix4(t), viewMatrix); hasPose=true
            val tk=f.getJSONObject("texture_intrinsics")
            ovFx=tk.getDouble("fx").toFloat(); ovFy=tk.getDouble("fy").toFloat()
            ovCx=tk.getDouble("cx").toFloat(); ovCy=tk.getDouble("cy").toFloat()
            ovTexW=tk.getInt("width"); ovTexH=tk.getInt("height")
            projectOntoScreen()
            if(points.isNotEmpty()) for(axis in 0..2) center[axis]=(points.minOf { it[axis] }+points.maxOf { it[axis] })/2
        }
        postInvalidate()
    }
    @Synchronized override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if(mode==0) {
            // Keep the live camera visible; overlay the reprojection coverage veil + minimap.
            if(points.isNotEmpty()) { drawCoverageVeil(canvas); drawMinimap(canvas) }
            return
        }
        canvas.drawColor(Color.rgb(15,25,35))
        if(mode in 1..3) {
            image?.let {
                // Calibration orientation: intentionally no display-rotation resampling.
                imageRect.set(0,0,width,height)
                canvas.drawBitmap(it,null,imageRect,paint)
            }
            if(points.isNotEmpty()) drawMinimap(canvas)
        } else {
            if(points.isEmpty()) return
            for(p in points) {
                paint.color=coverageColor(p[3])
                val x=p[0]-center[0]; val y=p[1]-center[1]; val z=p[2]-center[2]
                val xx=cos(yaw)*x+sin(yaw)*z
                val zz=-sin(yaw)*x+cos(yaw)*z
                val yy=cos(pitch)*y-sin(pitch)*zz
                canvas.drawPoint(width/2+xx*zoom,height/2-yy*zoom,paint)
            }
        }
        paint.color=Color.WHITE; paint.textSize=30f
        canvas.drawText(if(mode==4) "${points.size} preview points · drag to orbit" else "Sensor orientation · depth 0–5 m",15f,40f,paint)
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

    /**
     * Coverage colour: GREEN only when a voxel has enough confident viewpoints (>=2) to trust
     * its geometry. Below that, ramp RED (little data) -> ORANGE (more data) so the user can see
     * where extra scanning would help without being told a surface is "good".
     */
    /**
     * Top-down coverage minimap drawn over the live view. Each accumulated surface patch is coloured
     * by coverage (green = enough viewpoints for geometry, red/orange = scan more). A white marker and
     * heading line show where the phone is. Uses world X/Z only, so it needs no camera calibration.
     */
    private fun drawMinimap(canvas: Canvas) {
        if (points.size < 2 || width == 0) return
        val size = min(width, height) * 0.36f
        val right = width - 16f; val top = 16f
        val left = right - size; val bottom = top + size
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(150, 10, 12, 18)
        canvas.drawRect(left, top, right, bottom, paint)
        var minX = points[0][0]; var maxX = minX; var minZ = points[0][2]; var maxZ = minZ
        for (p in points) { if (p[0] < minX) minX = p[0]; if (p[0] > maxX) maxX = p[0]; if (p[2] < minZ) minZ = p[2]; if (p[2] > maxZ) maxZ = p[2] }
        val span = max(maxX - minX, maxZ - minZ).coerceAtLeast(0.5f)
        val cxw = (minX + maxX) / 2; val czw = (minZ + maxZ) / 2
        val scale = (size - 24f) / span
        val ox = left + size / 2; val oz = top + size / 2
        for (p in points) {
            paint.color = coverageColor(p[3])
            canvas.drawCircle(ox + (p[0] - cxw) * scale, oz - (p[2] - czw) * scale, 2.4f, paint)
        }
        val camx = ox + (camPos[0] - cxw) * scale
        val camz = oz - (camPos[2] - czw) * scale
        val dx = camDir[0]; val dz = -camDir[1]
        val len = sqrt(dx * dx + dz * dz).coerceAtLeast(1e-3f)
        paint.color = Color.WHITE; paint.strokeWidth = 3f
        canvas.drawCircle(camx, camz, 4f, paint)
        canvas.drawLine(camx, camz, camx + dx / len * 22f, camz + dz / len * 22f, paint)
        paint.strokeWidth = 1f
        paint.color = Color.WHITE; paint.textSize = 20f
        canvas.drawText("coverage · green = enough data", left + 6f, bottom - 8f, paint)
    }

    private fun coverageColor(count: Float): Int {
        if (count >= 2f) return Color.rgb(0, 220, 90)
        val t = (count / 2f).coerceIn(0f, 1f)
        return Color.rgb(255, (50 + 150 * t).toInt(), 0)
    }

    /** Flatten a 16-entry column-major pose JSON array into a Float matrix. */
    private fun toMatrix4(t: JSONArray): FloatArray = FloatArray(16) { t.getDouble(it).toFloat() }

    /**
     * Invert a rigid 4x4 column-major matrix (rotation + translation), e.g. camera->world pose to
     * world->camera view. Exact for ARCore poses and cheaper/general-safe than a full inverse.
     */
    private fun invert4(m: FloatArray, out: FloatArray) {
        out[0]=m[0];  out[1]=m[4];  out[2]=m[8];  out[3]=0f
        out[4]=m[1];  out[5]=m[5];  out[6]=m[9];  out[7]=0f
        out[8]=m[2];  out[9]=m[6];  out[10]=m[10]; out[11]=0f
        out[12]=-(m[0]*m[12]+m[4]*m[13]+m[8]*m[14])
        out[13]=-(m[1]*m[12]+m[5]*m[13]+m[9]*m[14])
        out[14]=-(m[2]*m[12]+m[6]*m[13]+m[10]*m[14])
        out[15]=1f
    }

    /**
     * Reproject every accumulated voxel into the current camera image and map it to view pixels, so
     * the live coverage veil can be painted over the camera feed. Points behind the camera or off the
     * image are dropped. Uses the recorded pose (world->camera) and texture intrinsics.
     */
    private fun projectOntoScreen() {
        if (!hasPose || points.isEmpty() || ovTexW <= 0 || width == 0) { projN = 0; return }
        val n = points.size
        if (projXs.size < n) {
            // grow buffers (kept across frames to avoid per-frame allocation)
            val cap = maxOf(n, projXs.size * 2, 64)
            val nx = FloatArray(cap); val ny = FloatArray(cap); val nc = IntArray(cap)
            for (i in 0 until projN) { nx[i]=projXs[i]; ny[i]=projYs[i]; nc[i]=projC[i] }
            projXs = nx; projYs = ny; projC = nc
        }
        val sx = width.toFloat() / ovTexW
        val sy = height.toFloat() / ovTexH
        var kept = 0
        for (p in points) {
            val x = p[0]; val y = p[1]; val z = p[2]
            // camera-space = view * world
            val czx = viewMatrix[0]*x + viewMatrix[4]*y + viewMatrix[8]*z + viewMatrix[12]
            val czy = viewMatrix[1]*x + viewMatrix[5]*y + viewMatrix[9]*z + viewMatrix[13]
            val czw = viewMatrix[2]*x + viewMatrix[6]*y + viewMatrix[10]*z + viewMatrix[14]
            val depth = -czw                       // positive in front (camera looks down -Z)
            if (depth < 0.15f) continue
            val u = ovFx * czx / depth + ovCx      // texture pixels
            val v = ovCy - ovFy * czy / depth      // image Y grows downward
            if (u < 0 || v < 0 || u >= ovTexW || v >= ovTexH) continue
            projXs[kept] = u * sx
            projYs[kept] = v * sy
            projC[kept] = coverageColor(p[3])
            kept++
        }
        projN = kept
    }

    /**
     * Translucent coverage veil painted over the live camera: each scanned surface patch is a soft
     * dot coloured by coverage (green = enough viewpoints, red/orange = scan more). Only drawn while
     * tracking and when the overlay is enabled, so the camera stays visible underneath.
     */
    private fun drawCoverageVeil(canvas: Canvas) {
        if (!overlay || !hasPose || projN == 0) return
        val radius = (min(width, height) * 0.012f).coerceIn(3f, 9f)
        for (i in 0 until projN) {
            paint.color = (projC[i] and 0x00FFFFFF) or (0x66 shl 24)   // ~40% alpha
            canvas.drawCircle(projXs[i], projYs[i], radius, paint)
        }
    }
}
