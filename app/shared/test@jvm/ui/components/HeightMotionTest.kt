package io.github.kineks0_0.luminaweave.ui.components

import kotlin.test.*

class HeightMotionTest {
    @Test
    fun easeOutKeepsVelocityAndSettlesIn550MillisAfterLastUpdate() {
        val motion = HeightMotion(100)
        motion.retarget(500, 1f)
        assertFalse(motion.advance(275_000_000))
        assertEquals(400, motion.pixels)
        repeat(40) {
            val before = motion.pixels
            motion.retarget(600 + it * 4, 1f)
            assertFalse(motion.advance(10_000_000))
            assertTrue(motion.pixels > before)
            if (it == 0) assertEquals(407, motion.pixels)
        }
        assertFalse(motion.advance(539_000_000))
        assertTrue(motion.advance(1_000_000))
        assertEquals(756, motion.pixels)
    }

    @Test
    fun largeJumpAndReversalNeverOvershoot() {
        val motion = HeightMotion(0)
        motion.retarget(1200, 1f)
        motion.advance(275_000_000)
        assertEquals(900, motion.pixels)
        motion.retarget(910, 1f)
        motion.advance(100_000_000)
        assertTrue(motion.pixels in 901..910)
        motion.retarget(100, 1f)
        repeat(55) {
            val before = motion.pixels
            motion.advance(10_000_000)
            assertTrue(motion.pixels in 100..before)
        }
        assertEquals(100, motion.pixels)
    }
}
