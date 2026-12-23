package app.stilodiag.obd

import kotlin.math.abs

enum class Signal { Ok, Jump, Lost }

/**
 * Watches the intake pressure sensor while somebody moves its connector and wires. With the engine off
 * or idling the pressure stands still, so a sudden change is the wiring, not the air.
 */
class WiggleTest {
    private val steady = ArrayDeque<Double>()
    private val odd = ArrayDeque<Double>()

    var signal = Signal.Ok
        private set
    var last = 0.0
        private set
    var min = Double.MAX_VALUE
        private set
    var max = -Double.MAX_VALUE
        private set

    /** How many times the signal went from good to bad. */
    var faults = 0
        private set

    fun sample(kpa: Double): Signal {
        last = kpa
        min = minOf(min, kpa)
        max = maxOf(max, kpa)
        val usual = if (steady.size >= 5) steady.sorted()[steady.size / 2] else null
        val now = when {
            kpa <= LOST_BELOW || kpa >= LOST_ABOVE -> Signal.Lost.also { odd.clear() }
            usual != null && abs(kpa - usual) >= JUMP -> {
                odd.addLast(kpa)
                if (odd.size > SETTLED) odd.removeFirst()
                if (odd.size == SETTLED && odd.max() - odd.min() < JUMP) {
                    // The engine was started or the idle changed: this is the usual value from now on.
                    steady.clear()
                    steady.addAll(odd)
                    odd.clear()
                    Signal.Ok
                } else Signal.Jump
            }
            else -> {
                odd.clear()
                steady.addLast(kpa)
                Signal.Ok
            }
        }
        while (steady.size > 9) steady.removeFirst()
        if (now != Signal.Ok && signal == Signal.Ok) faults++
        signal = now
        return now
    }

    private companion object {
        /** No engine makes such pressures at a standstill; the top is where one byte ends. */
        const val LOST_BELOW = 20.0
        const val LOST_ABOVE = 250.0
        const val JUMP = 8.0
        const val SETTLED = 15
    }
}
