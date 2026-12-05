package io.arcorescan

import kotlin.math.floor

/** Evidence from committed captures only. World coordinates and baseline are in metres. */
internal class CoverageMap(private val limit: Int = 60_000) {
    private data class Cell(val firstStamp: Long, val x: Float, val y: Float, val z: Float,
                            var secondView: Boolean, var rawSupport: Boolean)
    private val cells = LinkedHashMap<Long, Cell>()
    private fun key(x: Float, y: Float, z: Float): Long {
        fun index(v: Float) = floor(v / .12f).toLong() and 0x1fffffL
        return (index(x) shl 42) or (index(y) shl 21) or index(z)
    }

    fun clear() = cells.clear()

    fun observe(x: Float, y: Float, z: Float, camera: FloatArray, stamp: Long, confident: Boolean) {
        val key = key(x,y,z)
        val c = cells[key]
        if (c == null) {
            if (cells.size >= limit) cells.entries.iterator().apply { next(); remove() }
            cells[key] = Cell(stamp, camera[12], camera[13], camera[14], false, confident)
            return
        }
        c.rawSupport = c.rawSupport || confident
        if (stamp != c.firstStamp && !c.secondView) {
            val dx = camera[12] - c.x; val dy = camera[13] - c.y; val dz = camera[14] - c.z
            c.secondView = dx*dx + dy*dy + dz*dz >= .10f*.10f
        }
    }

    fun supported(x: Float, y: Float, z: Float): Boolean =
        cells[key(x,y,z)]?.let { it.secondView && it.rawSupport } ?: false
}

internal class DepthProjector(private val pose: FloatArray, private val fx: Float, private val fy: Float,
                             private val cx: Float, private val cy: Float) {
    fun world(u: Float, v: Float, z: Float, out: FloatArray) {
        val x = (u-cx)*z/fx
        val y = -(v-cy)*z/fy
        for (r in 0..2) out[r] = pose[r]*x + pose[4+r]*y - pose[8+r]*z + pose[12+r]
    }
}
