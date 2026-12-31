package com.shahbaz.controller.service

import com.shahbaz.controller.mavlink.FlightCommandFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingFlightCommandQueueTest {
    @Test
    fun onlyOneExplicitCommandCanBePendingAtATime() {
        val queue = PendingFlightCommandQueue()
        val arm = FlightCommandFactory.arm()
        val land = FlightCommandFactory.land()
        assertTrue(queue.enqueue(arm))
        assertFalse(queue.enqueue(land))
        assertTrue(queue.hasPending())
        assertSame(arm, queue.take())
        assertFalse(queue.hasPending())
        assertNull(queue.take())
    }

    @Test
    fun disconnectClearsPendingCommandAndPreventsReplayAfterReconnect() {
        val queue = PendingFlightCommandQueue()
        val takeoff = FlightCommandFactory.takeoff(1.5f)
        assertTrue(queue.enqueue(takeoff))
        queue.clear()
        assertNull(queue.take())
        assertFalse(queue.hasPending())
    }
}
