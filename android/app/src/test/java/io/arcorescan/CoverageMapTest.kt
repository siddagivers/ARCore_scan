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

    @Test fun normalCameraShowsSavedAndRevisitedSurfaces() {
        val map = CoverageMap()
        val wall = floatArrayOf(.2f,.2f,-2f)
        val depths = IntArray(4) { 2000 }
        fun cameraColor() = coverageTiles(IntArray(4) { map.evidence(wall[0],wall[1],wall[2]) }, depths,2,2,false).single()
        assertEquals(0,cameraColor())
        map.observe(wall[0],wall[1],wall[2],pose,1,true)
        val singleView = cameraColor()
        assertNotEquals(0,singleView)
        pose[12] = .25f
        map.observe(wall[0],wall[1],wall[2],pose,2,true)
        val covered = cameraColor()
        assertNotEquals(singleView,covered)
        pose[12] = 0f
        assertEquals(covered,cameraColor())
        assertEquals(0,map.evidence(wall[0],wall[1],-.7f))
        map.clear()
        assertEquals(0,cameraColor())
    }

    @Test fun maskStaysClearAcrossObjectEdgesAndMissingDepth() {
        val marked = IntArray(4) { 2 }
        fun color(depths: IntArray) = coverageTiles(marked,depths,2,2,false).single()
        assertEquals(0,color(intArrayOf(1000,1000,2000,2000)))
        assertEquals(0,color(intArrayOf(2000,2000,2000,0)))
        assertNotEquals(0,color(intArrayOf(2010,2000,1990,2020)))
        val unsaved = IntArray(4)
        assertNotEquals(0,coverageTiles(unsaved,IntArray(4) { 1000 },2,2,true).single())
    }
}
