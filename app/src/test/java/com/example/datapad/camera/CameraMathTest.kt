package com.example.datapad.camera

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraMathTest {

    private fun px(y: Int, u: Int, v: Int): Int {
        val out = IntArray(4)
        // A 2x2 picture of one colour: padded rows (stride 4) and interleaved chroma (pixel stride 2).
        val yb = ByteBuffer.wrap(ByteArray(8) { y.toByte() })
        val ub = ByteBuffer.wrap(byteArrayOf(u.toByte(), 0))
        val vb = ByteBuffer.wrap(byteArrayOf(v.toByte(), 0))
        CameraMath.yuvToArgb(yb, 4, ub, vb, 4, 2, 2, 2, out)
        assertEquals(out[0], out[3])
        return out[0]
    }

    private fun near(expected: Int, actual: Int) = assertTrue("$expected vs $actual", Math.abs(expected - actual) <= 3)

    @Test
    fun greyStaysGrey() {
        val p = px(200, 128, 128)
        near(200, (p shr 16) and 0xFF); near(200, (p shr 8) and 0xFF); near(200, p and 0xFF)
        assertEquals(0xFF, p ushr 24)
    }

    @Test
    fun blackAndWhiteClampAtTheEnds() {
        assertEquals(0xFF000000.toInt(), px(0, 128, 128))
        assertEquals(0xFFFFFFFF.toInt(), px(255, 128, 128))
    }

    @Test
    fun redAndBlueComeOutTheRightWayRound() {
        val red = px(76, 85, 255) // BT.601 full-range red
        assertTrue(((red shr 16) and 0xFF) > 240)
        assertTrue(((red shr 8) and 0xFF) < 20)
        assertTrue((red and 0xFF) < 20)
        val blue = px(29, 255, 107) // blue
        assertTrue((blue and 0xFF) > 240)
        assertTrue(((blue shr 16) and 0xFF) < 20)
    }

    @Test
    fun theChromaOfTheRightSampleIsUsed() {
        // 4x2: the left pair is grey, the right pair red; the chroma plane has one sample per pair.
        val out = IntArray(8)
        val yb = ByteBuffer.wrap(ByteArray(8) { 120 })
        val ub = ByteBuffer.wrap(byteArrayOf(128.toByte(), 85))
        val vb = ByteBuffer.wrap(byteArrayOf(128.toByte(), 255.toByte()))
        CameraMath.yuvToArgb(yb, 4, ub, vb, 2, 1, 4, 2, out)
        near(120, (out[0] shr 16) and 0xFF)
        assertTrue(((out[3] shr 16) and 0xFF) > 200)
        assertTrue((out[3] and 0xFF) < 100)
    }

    @Test
    fun theFrameIsTurnedUpright() {
        // A phone's back camera (sensor 90) held upright: turn it a quarter. Held in landscape: not at all.
        assertEquals(90, CameraMath.rotationFor(90, 0, false))
        assertEquals(0, CameraMath.rotationFor(90, 90, false))
        assertEquals(180, CameraMath.rotationFor(90, 270, false))
        // Front cameras run the other way.
        assertEquals(270, CameraMath.rotationFor(270, 0, true))
        assertEquals(0, CameraMath.rotationFor(270, 90, true))
        assertEquals(90, CameraMath.degrees(1))
    }

    @Test
    fun sizesAreChosenForShapeAndWeight() {
        val sizes = listOf(1920 to 1080, 1280 to 720, 800 to 600, 640 to 480, 320 to 240)
        assertEquals(800 to 600, CameraMath.pickPreview(sizes, 800, 4f / 3))
        assertEquals(1280 to 720, CameraMath.pickPreview(sizes, 1280, 16f / 9))
        assertEquals(320 to 240, CameraMath.pickPreview(listOf(1920 to 1080, 320 to 240), 100, 1f))
        val stills = listOf(4000 to 3000, 4160 to 2340, 2000 to 1500, 1000 to 750)
        assertEquals(4000 to 3000, CameraMath.pickStill(stills, 4f / 3, 13_000_000))
        assertEquals(2000 to 1500, CameraMath.pickStill(stills, 4f / 3, 5_000_000))
    }

    @Test
    fun previewWidthsAreThinnedAndKeepTheEnds() {
        val sizes = listOf(176 to 144, 320 to 240, 640 to 480, 800 to 600, 1024 to 768, 1280 to 960, 1600 to 1200, 1920 to 1440, 1920 to 1080, 4000 to 3000)
        val w = CameraMath.previewWidths(sizes, 4f / 3, 5)
        assertEquals(320, w.first())
        assertEquals(1920, w.last())
        assertTrue(w.size <= 5)
        assertEquals(listOf(1920), CameraMath.previewWidths(listOf(1920 to 1080), 16f / 9))
    }

    @Test
    fun zoomCropIsCentredAndStepsStayWithinTheCamera() {
        assertEquals(listOf(1f, 2f, 3f), CameraMath.zoomSteps(3.4f).toList())
        assertEquals(listOf(1f), CameraMath.zoomSteps(0.5f).toList())
        val c = CameraMath.cropFor(4000, 3000, 2f)
        assertEquals(listOf(1000, 750, 3000, 2250), c.toList())
        assertEquals(listOf(0, 0, 4000, 3000), CameraMath.cropFor(4000, 3000, 0.5f).toList())
    }

    @Test
    fun exposureIndicesFollowTheCamerasStep() {
        assertEquals(listOf(-6, -3, 0, 3, 6), CameraMath.evIndices(-12, 12, 1f / 3))
        assertEquals(listOf(-1, 0, 1), CameraMath.evIndices(-1, 1, 1f)) // a camera with only +-1 step
        assertEquals(listOf(0), CameraMath.evIndices(0, 0, 0.5f))
    }

    @Test
    fun videoSizeIsTheBiggestOfTheShapeWithinFullHd() {
        val sizes = listOf(3840 to 2160, 1920 to 1080, 1280 to 720, 1600 to 1200, 1921 to 1081)
        assertEquals(1920 to 1080, CameraMath.pickVideo(sizes, 16f / 9))
        assertEquals(1600 to 1200, CameraMath.pickVideo(sizes, 4f / 3))
        assertEquals(null, CameraMath.pickVideo(emptyList(), 1.5f))
    }

    @Test
    fun clockShowsMinutesAndSeconds() {
        assertEquals("0:07", CameraMath.clock(7_400))
        assertEquals("2:05", CameraMath.clock(125_000))
    }
}
