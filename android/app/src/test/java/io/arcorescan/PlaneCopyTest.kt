package io.arcorescan

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class PlaneCopyTest {
    @Test fun paddedLittleEndian16() {
        val buffer=ByteBuffer.wrap(byteArrayOf(1,2,3,4,99,99,5,6,7,8))
        assertArrayEquals(byteArrayOf(1,2,3,4,5,6,7,8),PlaneCopy.packed(buffer,2,2,6,2,2))
    }
    @Test fun interleavedChromaWithOffset() {
        val buffer=ByteBuffer.wrap(byteArrayOf(99,1,99,2,99,3,99,4)); buffer.position(1)
        assertArrayEquals(byteArrayOf(1,2,3,4),PlaneCopy.packed(buffer,2,2,4,2,1))
    }
}
