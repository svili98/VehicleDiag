package app.stilodiag.obd

import app.stilodiag.tr
import java.util.Locale

enum class Grade { Good, Watch, Bad }
class Finding(val grade: Grade, val text: String)

/**
 * Follows the adapter voltage while the engine is started. It only sees the voltage at the OBD socket, so it
 * tells whether the battery is worth checking, never that it is the cause.
 */
class CrankTest {
    enum class Phase { Waiting, Cranking, Stopped, Running }

    /**
     * One turn of the starter. [low] is the lowest voltage that lasted, not a single stray reading, and not
     * the normal deep dip of the first moment, when the starter is still standing.
     */
    class Crank(val rest: Double, val from: Long) {
        var low = rest
            internal set
        var until = from
            internal set

        internal var turning = false

        /** The adapter went silent during it, so the real lowest voltage may be missing. */
        var gap = false
            internal set
        val ms: Long get() = until - from
    }

    private val recent = ArrayDeque<Double>()
    private val lastFew = ArrayDeque<Double>()
    private var lastT = 0L
    private var dips = 0
    private var backSince = 0L
    private var current: Crank? = null
    private val before = ArrayDeque<Pair<Long, Double>>()
    private val curve = mutableListOf<Pair<Long, Double>>()

    var phase = Phase.Waiting
        private set
    var last = 0.0
        private set

    /** Voltage before the first start; null until known. */
    var rest: Double? = null
        private set

    /** The start with the deepest drop. */
    var worst: Crank? = null
        private set
    var starts = 0
        private set

    /** Voltage with the engine running; null until known. */
    var charging: Double? = null
        private set

    /** The engine got going, but the drop was not seen. */
    var missed = false
        private set

    private fun ArrayDeque<Double>.median() = sorted()[size / 2]

    fun sample(t: Long, v: Double) {
        if (v < 3 || v > 20) return // not a supply voltage: the adapter would not even work
        val silent = lastT != 0L && t - lastT > GAP_MS
        lastT = t
        last = v
        lastFew.addLast(v)
        if (lastFew.size > 3) lastFew.removeFirst()
        before.addLast(t to v)
        while (before.first().first < t - 1000) before.removeFirst()

        val c = current
        if (c != null) {
            if (silent) c.gap = true
            curve += t to v
            // The last three readings must all be later than the first moment.
            if (!c.turning && v < c.rest - 0.6 && before.count { it.first >= c.from + INRUSH_MS } >= 3) {
                c.turning = true
                c.low = lastFew.median()
            }
            c.low = minOf(c.low, lastFew.median())
            if (v < c.rest - 0.6) {
                c.until = t
                backSince = 0
            } else if (backSince == 0L) backSince = t
            // Between two compressions the voltage jumps up for a moment; only a lasting return is the end.
            if (backSince != 0L && t - backSince >= 700) {
                current = null
                backSince = 0
                recent.clear()
                recent.addLast(v)
                phase = Phase.Stopped
            }
            return
        }
        val base = if (recent.size >= 10) recent.median() else null
        if (base != null && v <= base - DROP && v < CRANK_BELOW) {
            if (++dips < 2) return
            dips = 0
            starts++
            curve.clear()
            curve += before
            val started = Crank(base, before.first { it.second <= base - DROP }.first)
            started.low = lastFew.median()
            started.until = t
            started.gap = silent
            current = started
            phase = Phase.Cranking
            if (worst == null) rest = base
            // Kept even if the test ends in the middle; [low] still falls.
            if (worst == null) worst = started else later = started
            return
        }
        dips = 0
        recent.addLast(v)
        if (recent.size > 60) recent.removeFirst()
        val now = if (recent.size >= 10) recent.median() else return
        later?.let { if (it.low < worst!!.low) worst = it }
        later = null
        if (now >= RUNNING_FROM) {
            if (worst == null && rest != null && rest!! < RUNNING_FROM) missed = true
            if (phase == Phase.Waiting && rest == null) return // running already when the test began
            phase = Phase.Running
            charging = now
        } else {
            if (worst == null) rest = now
            if (phase == Phase.Running) phase = Phase.Stopped
        }
    }

    /** A later start, taken as the worst one if it proves deeper. */
    private var later: Crank? = null

    /** The engine seems to be running although it should be off. */
    val runningAlready: Boolean get() = phase == Phase.Waiting && rest == null && recent.size >= 10

    fun findings(): List<Finding> = buildList {
        fun s(v: Double) = String.format(Locale.ROOT, "%.1f", v)
        rest?.let {
            add(
                when {
                    it >= 12.3 -> Finding(Grade.Good, tr("Pre paljenja %s V: akumulator je dovoljno pun.", s(it)))
                    it >= 11.8 -> Finding(Grade.Watch, tr("Pre paljenja %s V: akumulator možda nije pun. Napuni ga i ponovi test.", s(it)))
                    else -> Finding(Grade.Bad, tr("Pre paljenja %s V: akumulator je prazan ili slab. Napuni ga i ponovi test.", s(it)))
                }
            )
        }
        worst?.let {
            add(
                when {
                    it.low < 9.0 -> Finding(Grade.Bad, tr("Pri verglanju pada na %s V: previše. Sumnjivi su akumulator, kleme, masa ili starter.", s(it.low)))
                    it.low < 10.0 -> Finding(Grade.Watch, tr("Pri verglanju pada na %s V: granično, pogotovo ako nije hladno.", s(it.low)))
                    else -> Finding(Grade.Good, tr("Pri verglanju pada na %s V: u redu.", s(it.low)))
                }
            )
            if (it.gap) add(Finding(Grade.Watch, tr("Adapter je zastao tokom verglanja, pa je najniži napon možda bio još niži. Ponovi test.")))
            if (it.ms > 3000) add(Finding(Grade.Watch, tr("Verglao je %s s. Dugo verglanje ne mora da bude od akumulatora.", s(it.ms / 1000.0))))
        }
        if (missed) add(Finding(Grade.Watch, tr("Motor je upalio, ali pad napona nije uhvaćen. Ugasi ga i ponovi test.")))
        charging?.let {
            add(
                if (it > 15.0) Finding(Grade.Bad, tr("Dok motor radi %s V: punjenje je previsoko.", s(it)))
                else if (it < 13.3) Finding(Grade.Watch, tr("Dok motor radi %s V: punjenje je slabo ili još rade grejači. Sačekaj minut.", s(it)))
                else Finding(Grade.Good, tr("Dok motor radi %s V: alternator puni.", s(it)))
            )
        }
    }

    /** The last start in steps of 100 ms, the lowest value of each, from just before it. For the diary. */
    fun curve(): String {
        val t0 = curve.firstOrNull()?.first ?: return ""
        return curve.groupBy { (it.first - t0) / 100 }.toSortedMap().entries.take(100)
            .joinToString(" ") { (k, l) -> "${k * 100}:" + String.format(Locale.ROOT, "%.1f", l.minOf { it.second }) }
    }

    companion object {
        const val DROP = 0.8

        /** Turning a charged battery's engine off also drops the voltage, but not this low. */
        const val CRANK_BELOW = 11.9
        const val RUNNING_FROM = 13.0
        const val GAP_MS = 400L
        const val INRUSH_MS = 400L
    }
}
