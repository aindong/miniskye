package dev.miniskye

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceTest {
    @Test fun snapsToTheNearerEdgeUnlessThrown() {
        assertFalse(snapsRight(400f, 0f, 1000, 500f))
        assertTrue(snapsRight(600f, 0f, 1000, 500f))
        assertTrue(snapsRight(100f, 900f, 1000, 500f))
        assertFalse(snapsRight(900f, -900f, 1000, 500f))
    }

    @Test fun staysInsideTheSpace() {
        assertEquals(450, fit(500, 100, 50, 900))
        assertEquals(50, fit(60, 100, 50, 900))
        assertEquals(800, fit(890, 100, 50, 900))
        assertEquals("too tall, so it starts at the top", 50, fit(500, 2000, 50, 900))
    }

    @Test fun stepsAsideTheShortWay() {
        assertEquals(430, stepAside(490, 100, 500, 20, 0, 1000))
        assertEquals(570, stepAside(510, 100, 500, 20, 0, 1000))
        assertEquals("no room above", 150, stepAside(70, 100, 80, 20, 0, 1000))
        assertNull(stepAside(100, 150, 100, 20, 0, 200))
    }

    @Test fun whatStepsAsideLeavesThePointFree() {
        for (size in 99..100) for (y in 0..999) {
            val top = fit(stepAside(500, size, y, 20, 0, 1000)!!, size, 0, 1000)
            assertFalse(Box(0, top, 10, top + size).contains(5, y))
        }
    }

    @Test fun ignoresDifferencesInsideTheHoles() {
        val before = IntArray(16)
        val after = IntArray(16).also { it[5] = 1 } // x 1, y 1
        assertTrue(sameOutside(emptyList(), before, before, 4))
        assertFalse(sameOutside(listOf(Box(2, 0, 4, 4)), before, after, 4))
        assertTrue(sameOutside(listOf(Box(2, 0, 4, 4), Box(1, 1, 2, 2)), before, after, 4))
    }
}
