package app.stilodiag.obd

import app.stilodiag.tr

/** Counts what came while following values, so the diary shows that it really worked, not only what failed. */
class LinkStats(start: Long) {
    private var since = start
    private var lastGood = start
    private var longest = 0L
    private var good = 0
    private var missed = 0
    private var stalls = 0

    @Synchronized
    fun good(t: Long) {
        good++
        longest = maxOf(longest, t - lastGood)
        lastGood = t
    }

    @Synchronized
    fun missed() {
        missed++
    }

    @Synchronized
    fun stalled() {
        stalls++
    }

    /** One line about the time since the last call, and a fresh start. A pause still going on counts too. */
    @Synchronized
    fun line(t: Long): String {
        val pause = maxOf(longest, t - maxOf(lastGood, since))
        val text = tr(
            "Praćenje, poslednjih %s s: %s očitavanja, %s bez vrednosti, %s zastoja, najduža pauza %s s",
            (t - since + 500) / 1000, good, missed, stalls, "%.1f".format(java.util.Locale.ROOT, pause / 1000.0),
        )
        since = t
        longest = 0
        good = 0
        missed = 0
        stalls = 0
        return text
    }
}
