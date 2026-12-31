package com.shahbaz.controller.service

import com.divpundir.mavlink.definitions.common.CommandLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Single pending user-command slot. Disconnect/reconnect clears it so commands
 * created on an old transport session can never be replayed on a new one.
 */
class PendingFlightCommandQueue {
    private val pending = AtomicReference<CommandLong?>(null)

    fun enqueue(command: CommandLong): Boolean = pending.compareAndSet(null, command)
    fun take(): CommandLong? = pending.getAndSet(null)
    fun clear() { pending.set(null) }
    fun hasPending(): Boolean = pending.get() != null
}
