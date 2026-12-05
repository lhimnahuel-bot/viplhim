package com.viplhim.app.mesh

import java.util.concurrent.ConcurrentHashMap

class ReplayWindow(
    initialEpochs: Map<Int, Short> = emptyMap(),
    private val onNewEpoch: ((Int, Short) -> Unit)? = null
) {
    private class State(var max: Int, var bits: Long, var last: Long)

    private val states = ConcurrentHashMap<Long, State>()
    private val latest = ConcurrentHashMap<Int, Short>(initialEpochs)

    /** commit=false solo consulta. commit=true registra el paquete como visto. */
    fun accept(origin: Int, epoch: Short, seq: Int, commit: Boolean): Boolean {
        val lastEpoch = latest[origin]
        if (lastEpoch != null && (epoch - lastEpoch).toShort() < 0) return false

        val now = System.currentTimeMillis()
        val key = (origin.toLong() shl 16) xor (epoch.toLong() and 0xFFFF)
        val s = states[key]
        if (s == null) {
            if (!commit) return true
            if (states.size > 500) states.entries.removeIf { now - it.value.last > 600_000 }
            states[key] = State(seq, 1L, now)
            if (lastEpoch == null || (epoch - lastEpoch).toShort() > 0) {
                latest[origin] = epoch
                onNewEpoch?.invoke(origin, epoch)
            }
            return true
        }
        synchronized(s) {
            val d = seq - s.max
            if (d > 0) {
                if (commit) {
                    s.bits = if (d >= 64) 1L else (s.bits shl d) or 1L
                    s.max = seq
                    s.last = now
                }
                return true
            }
            val back = -d
            if (back >= 64) return false
            val mask = 1L shl back
            if ((s.bits and mask) != 0L) return false
            if (commit) {
                s.bits = s.bits or mask
                s.last = now
            }
            return true
        }
    }
}
