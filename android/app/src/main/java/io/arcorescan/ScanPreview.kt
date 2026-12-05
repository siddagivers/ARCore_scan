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

/** Bounded preview only; original recordings are independent of this display cache. */
class ScanPreview(context: Context) : View(context) {
    @Volatile var mode = 0
    private val paint=Paint()
    private val imageRect=android.graphics.Rect()
    private val center=FloatArray(3)
    private var image: Bitmap? = null
    private var points=emptyList<FloatArray>()
    private val voxels=LinkedHashMap<String,FloatArray>()
    private var yaw=.3f
    private var pitch=-.2f
    private var zoom=100f
    private var lastX=0f; private var lastY=0f
    @Synchronized fun reset() { voxels.clear(); points=emptyList(); image=null; postInvalidate() }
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
            for(v in 0 until h step 3) for(u in 0 until w step 3) {
                val i=v*w+u; val z=(raw.get(i).toInt() and 65535)/1000f
                if(z !in .2f..5f || (c.confidence[i].toInt() and 255)<128) continue
                val p=floatArrayOf((u-cx)*z/fx,-(v-cy)*z/fy,-z)
                val world=FloatArray(3) { row -> (t.getDouble(row)*p[0]+t.getDouble(row+4)*p[1]+t.getDouble(row+8)*p[2]+t.getDouble(row+12)).toFloat() }
                val key=world.joinToString(",") { floor(it/.03f).toInt().toString() }
                if(voxels.size<30000 || voxels.containsKey(key)) voxels[key]=world
            }
            points=voxels.values.toList()
            if(points.isNotEmpty()) for(axis in 0..2) center[axis]=(points.minOf { it[axis] }+points.maxOf { it[axis] })/2
        }
        postInvalidate()
    }
    @Synchronized override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if(mode==0) return
        canvas.drawColor(Color.rgb(15,25,35))
        if(mode in 1..3) {
            image?.let {
                // Calibration orientation: intentionally no display-rotation resampling.
                imageRect.set(0,0,width,height)
                canvas.drawBitmap(it,null,imageRect,paint)
            }
        } else {
            if(points.isEmpty()) return
            paint.color=Color.CYAN
            for(p in points) {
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
}
