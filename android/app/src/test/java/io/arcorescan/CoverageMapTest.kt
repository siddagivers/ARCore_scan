package io.arcorescan

import org.junit.Assert.*
import org.junit.Test

class CoverageMapTest {
    private val pose = FloatArray(16).apply { this[0]=1f; this[5]=1f; this[10]=1f; this[15]=1f }
    @Test fun requiresDistinctDepthViewAndRawEvidence() {
        val map = CoverageMap()
        fun see(time: Long, x: Float, confident: Boolean) {
            pose[12]=x; map.observe(.4f,.4f,-2f,pose,time,confident)
        }
        see(10,0f,false); see(11,.01f,false); see(10,.2f,false)
        assertFalse(map.supported(.4f,.4f,-2f))
        see(12,.21f,false); assertFalse(map.supported(.4f,.4f,-2f))
        see(13,.22f,true); assertTrue(map.supported(.4f,.4f,-2f))
        assertFalse(map.supported(.4f,.4f,-1f))
        map.clear(); assertFalse(map.supported(.4f,.4f,-2f))
    }
    @Test fun projectionUsesSensorAxesAndWorldPose() {
        val p=FloatArray(3); pose[12]=1f
        DepthProjector(pose,100f,100f,80f,45f).world(90f,65f,2f,p)
        assertArrayEquals(floatArrayOf(1.2f,-.4f,-2f),p,.00001f)
    }
}
