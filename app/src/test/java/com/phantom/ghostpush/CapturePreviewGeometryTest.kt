package com.phantom.ghostpush

import org.junit.Assert.*
import org.junit.Test

class CapturePreviewGeometryTest {
    @Test fun usesAspectRatioAndBottomLeft() {
        val p = capturePreviewPlacement(360, 640, 640, 1f)!!
        assertEquals(132f, 640 * p.scale, 0.01f)
        assertEquals(12f, p.x, 0.01f)
        assertEquals(628f, p.y + 640 * p.scale, 0.01f)
    }
    @Test fun keepsClearOfAlerts() {
        val p = capturePreviewPlacement(1080, 1600, 900, 3f)!!
        assertEquals(864f, p.y + 1600 * p.scale, 0.02f)
        assertTrue(p.x > 0)
        assertTrue(1080 * p.scale <= 312.01f)
    }
    @Test fun tinyViewportSuppressesPreview() {
        assertNull(capturePreviewPlacement(300, 400, 40, 2f))
        assertNull(capturePreviewPlacement(0, 400, 400, 1f))
    }
    @Test fun landscapeStaysWithinHost() {
        val p = capturePreviewPlacement(800, 400, 300, 1f)!!
        assertTrue(p.x + 800 * p.scale <= 800)
        assertTrue(p.y + 400 * p.scale <= 300)
    }
}
