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

    // 0 = unseen, 1 = recorded, 2 = multi-view with raw depth support.
    fun evidence(x: Float, y: Float, z: Float): Int {
        val cell = cells[key(x,y,z)] ?: return 0
        return if (cell.secondView && cell.rawSupport) 2 else 1
    }

    fun supported(x: Float, y: Float, z: Float) = evidence(x,y,z) == 2
}

/** Classify a screen tile only when its four sampled corners agree on a continuous surface. */
internal fun coverageTiles(samples: IntArray, mm: IntArray, columns: Int, rows: Int, detailed: Boolean): IntArray {
    val covered = 0x8034e981.toInt()
    val recorded = 0x6749b6ff
    val revisit = 0x56ffae35
    return IntArray((columns-1)*(rows-1)) { tile ->
        val a = tile/(columns-1)*columns + tile%(columns-1)
        val b = a+1
        val c = a+columns
        val d = c+1
        val near = minOf(mm[a],mm[b],mm[c],mm[d])
        val far = maxOf(mm[a],mm[b],mm[c],mm[d])
        when {
            near == 0 || far-near > 100+near*.05f -> 0
            minOf(samples[a],samples[b],samples[c],samples[d]) == 2 -> covered
            minOf(samples[a],samples[b],samples[c],samples[d]) >= 1 -> recorded
            detailed -> revisit
            else -> 0
        }
    }
}

internal class DepthProjector(private val pose: FloatArray, private val fx: Float, private val fy: Float,
                             private val cx: Float, private val cy: Float) {
    fun world(u: Float, v: Float, z: Float, out: FloatArray) {
        val x = (u-cx)*z/fx
        val y = -(v-cy)*z/fy
        for (r in 0..2) out[r] = pose[r]*x + pose[4+r]*y - pose[8+r]*z + pose[12+r]
    }
}
