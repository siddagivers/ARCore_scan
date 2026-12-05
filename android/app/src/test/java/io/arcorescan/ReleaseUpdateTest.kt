package io.arcorescan

import org.junit.Assert.*
import org.junit.Test

class ReleaseUpdateTest {
    @Test fun recognizesExactRecorderApkNames() {
        assertEquals(listOf(0, 1, 10), releaseVersion("ARCoreScan-0.1.10-debug.apk"))
        assertNull(releaseVersion("../ARCoreScan-0.1.10-debug.apk"))
        assertNull(releaseVersion("ARCoreScan-0.1.10-windows.zip"))
    }

    @Test fun comparesVersionNumbersAcrossDigitBoundaries() {
        val installed = listOf(0, 1, 9)
        assertTrue(newer(listOf(0, 1, 10), installed))
        assertTrue(newer(listOf(1, 0, 0), installed))
        assertFalse(newer(installed, installed))
        assertFalse(newer(listOf(0, 0, 99), installed))
    }
}
