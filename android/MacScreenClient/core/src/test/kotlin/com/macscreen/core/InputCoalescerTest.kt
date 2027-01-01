package com.macscreen.core

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class InputCoalescerTest {

    @Test
    fun adjacentDragKeepsLatestCoordinate() {
        val c = InputCoalescer()
        c.add(InputOp.Mouse("drag", 0.1, 0.2, noAck = true))
        c.add(InputOp.Mouse("drag", 0.3, 0.4, noAck = true))
        c.add(InputOp.Mouse("drag", 0.5, 0.6, noAck = true))
        assertEquals(1, c.size)
        val out = c.drain()
        assertEquals(listOf(InputOp.Mouse("drag", 0.5, 0.6, noAck = true)), out)
        assertEquals(0, c.size)
        assertEquals(emptyList(), c.drain())
    }

    @Test
    fun adjacentMoveKeepsLatestButDoesNotMergeDragWithMove() {
        val c = InputCoalescer()
        c.add(InputOp.Mouse("move", 0.1, 0.1, noAck = true))
        c.add(InputOp.Mouse("move", 0.2, 0.2, noAck = true))
        c.add(InputOp.Mouse("drag", 0.3, 0.3, noAck = true))
        c.add(InputOp.Mouse("drag", 0.4, 0.4, noAck = true))
        assertEquals(
            listOf(
                InputOp.Mouse("move", 0.2, 0.2, noAck = true),
                InputOp.Mouse("drag", 0.4, 0.4, noAck = true),
            ),
            c.drain(),
        )
    }

    @Test
    fun adjacentScrollSumsDeltasAndRespectsNoAck() {
        val c = InputCoalescer()
        c.add(InputOp.Scroll(1.5, -2.0, noAck = true))
        c.add(InputOp.Scroll(2.5, 4.0, noAck = true))
        c.add(InputOp.Scroll(10.0, 0.0, noAck = false))
        c.add(InputOp.Scroll(5.0, 0.0, noAck = false))
        val out = c.drain()
        assertEquals(
            listOf(
                InputOp.Scroll(4.0, 2.0, noAck = true),
                InputOp.Scroll(15.0, 0.0, noAck = false),
            ),
            out,
        )
    }

    @Test
    fun scrollDoesNotMergeAcrossDragAndDragDoesNotMergeAcrossScroll() {
        val c = InputCoalescer()
        c.add(InputOp.Scroll(1.0, 0.0, noAck = true))
        c.add(InputOp.Mouse("drag", 0.1, 0.1, noAck = true))
        c.add(InputOp.Scroll(2.0, 0.0, noAck = true))
        c.add(InputOp.Mouse("drag", 0.2, 0.2, noAck = true))
        c.add(InputOp.Mouse("drag", 0.3, 0.3, noAck = true))
        val out = c.drain()
        assertEquals(
            listOf(
                InputOp.Scroll(1.0, 0.0, noAck = true),
                InputOp.Mouse("drag", 0.1, 0.1, noAck = true),
                InputOp.Scroll(2.0, 0.0, noAck = true),
                InputOp.Mouse("drag", 0.3, 0.3, noAck = true),
            ),
            out,
        )
    }

    @Test
    fun discreteMouseActionsAreBoundariesAndNeverMerged() {
        val c = InputCoalescer()
        c.add(InputOp.Mouse("down", 0.1, 0.1))
        c.add(InputOp.Mouse("drag", 0.2, 0.2, noAck = true))
        c.add(InputOp.Mouse("drag", 0.3, 0.3, noAck = true))
        c.add(InputOp.Mouse("up", 0.3, 0.3))
        c.add(InputOp.Mouse("click", 0.4, 0.4))
        c.add(InputOp.Mouse("double", 0.5, 0.5))
        c.add(InputOp.Mouse("right", 0.6, 0.6))
        c.add(InputOp.Mouse("click", 0.7, 0.7))
        val out = c.drain()
        assertEquals(
            listOf(
                InputOp.Mouse("down", 0.1, 0.1),
                InputOp.Mouse("drag", 0.3, 0.3, noAck = true),
                InputOp.Mouse("up", 0.3, 0.3),
                InputOp.Mouse("click", 0.4, 0.4),
                InputOp.Mouse("double", 0.5, 0.5),
                InputOp.Mouse("right", 0.6, 0.6),
                InputOp.Mouse("click", 0.7, 0.7),
            ),
            out,
        )
    }

    @Test
    fun rawRequestActsAsBoundaryAndKeepsBytes() {
        val c = InputCoalescer()
        val raw = InputOp.Raw(Requests.ping())
        c.add(InputOp.Mouse("drag", 0.1, 0.1, noAck = true))
        c.add(raw)
        c.add(InputOp.Mouse("drag", 0.2, 0.2, noAck = true))
        c.add(InputOp.Scroll(1.0, 1.0, noAck = true))
        c.add(InputOp.Raw(Requests.typeText("x")))
        c.add(InputOp.Scroll(2.0, 2.0, noAck = true))
        val out = c.drain()
        assertEquals(6, out.size)
        assertEquals(InputOp.Mouse("drag", 0.1, 0.1, noAck = true), out[0])
        assertContentEquals(Requests.ping(), (out[1] as InputOp.Raw).request)
        assertEquals(InputOp.Mouse("drag", 0.2, 0.2, noAck = true), out[2])
        assertEquals(InputOp.Scroll(1.0, 1.0, noAck = true), out[3])
        assertIs<InputOp.Raw>(out[4])
        assertEquals(InputOp.Scroll(2.0, 2.0, noAck = true), out[5])
    }

    @Test
    fun encodeAddsNoAckOnlyWhenRequested() {
        val ackDrag = JSONObject(String(InputOp.Mouse("drag", 0.5, 0.25).encode()))
        assertEquals("mouse", ackDrag.getString("op"))
        assertEquals("drag", ackDrag.getString("action"))
        assertEquals(0.5, ackDrag.getDouble("x"), 1e-9)
        assertFalse(ackDrag.has("no-ack"))

        val noAckScroll = JSONObject(String(InputOp.Scroll(3.0, -4.0, noAck = true).encode()))
        assertEquals("scroll", noAckScroll.getString("op"))
        assertEquals(3.0, noAckScroll.getDouble("dx"), 1e-9)
        assertEquals(-4.0, noAckScroll.getDouble("dy"), 1e-9)
        assertTrue(noAckScroll.getBoolean("no-ack"))

        val raw = Requests.ping()
        assertSameBytes(raw, InputOp.Raw(raw).encode())
    }

    private fun assertSameBytes(expected: ByteArray, actual: ByteArray) {
        assertContentEquals(expected, actual)
    }
}
