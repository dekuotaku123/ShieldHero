package com.shieldhero.app

import com.shieldhero.app.domain.UndoWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoWindowTest {
    private val t0 = 1_766_400_000_000L
    private val min = 60_000L

    @Test fun windowIsTenMinutes() {
        assertTrue(UndoWindow.isOpen(t0, t0))
        assertTrue(UndoWindow.isOpen(t0, t0 + 9 * min + 59_000))
        assertFalse(UndoWindow.isOpen(t0, t0 + 10 * min))
        assertFalse(UndoWindow.isOpen(t0, t0 - 1))   // a change "from the future" (clock moved) doesn't count
        assertFalse(UndoWindow.isOpen(0L, t0))       // unknown time
        assertEquals(10, UndoWindow.minutesLeft(t0, t0))
        assertEquals(1, UndoWindow.minutesLeft(t0, t0 + 9 * min + 30_000))
        assertEquals(0, UndoWindow.minutesLeft(t0, t0 + 11 * min))
    }

    @Test fun recordFindAndConsume() {
        var raw = UndoWindow.record(emptySet(), "quota:7", "60", t0)
        assertEquals("60", UndoWindow.find(raw, "quota:7", t0 + min)?.value)
        assertNull(UndoWindow.find(raw, "quota:8", t0 + min))
        assertNull(UndoWindow.find(raw, "quota:7", t0 + 11 * min))
        raw = UndoWindow.consume(raw, "quota:7", t0 + 2 * min)
        assertNull(UndoWindow.find(raw, "quota:7", t0 + 2 * min))
    }

    @Test fun aSecondChangeKeepsTheOriginalStateAndDoesNotExtendTheWindow() {
        // 60 -> 30 at t0, then 30 -> 20 at t0+8 min: undo may go back to 60, but only until t0+10 min.
        var raw = UndoWindow.record(emptySet(), "quota:7", "60", t0)
        raw = UndoWindow.record(raw, "quota:7", "30", t0 + 8 * min)
        val c = UndoWindow.find(raw, "quota:7", t0 + 9 * min)
        assertNotNull(c)
        assertEquals("60", c!!.value)
        assertNull(UndoWindow.find(raw, "quota:7", t0 + 10 * min + 1))
    }

    @Test fun closedChangesAreDroppedAndOddValuesSurvive() {
        var raw = UndoWindow.record(emptySet(), "cat:adult", "", t0)
        raw = UndoWindow.record(raw, "rule|with|pipes", "a:b|c", t0 + 11 * min)
        assertEquals(1, raw.size) // the closed cat:adult entry was dropped
        assertEquals("a:b|c", UndoWindow.find(raw, "rule|with|pipes", t0 + 12 * min)?.value)
        assertTrue(UndoWindow.parse(setOf("garbage", "a\u001Fb")).isEmpty())
    }
}
