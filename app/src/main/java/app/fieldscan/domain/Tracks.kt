package app.fieldscan.domain

import kotlin.math.abs

/** One GPS fix for the trackers: where, how sure (metres), when (ms). */
data class Pt(val at: Geo, val acc: Double, val time: Long)

/** How close counts as "at" a point, given the GPS accuracy. */
fun reach(acc: Double) = maxOf(6.0, minOf(acc, 12.0))

/** Walking round [centre]: the signed angle swept (clockwise positive), ignoring fixes too near, too far or too vague. */
class CircleTrack(private val centre: Geo, private val maxR: Double = 70.0) {
    var total = 0.0; private set
    private var prev: Double? = null
    private var prevAt: Geo? = null
    fun add(p: Pt) {
        val d = p.at.dist(centre)
        // too close to the centre the bearing is all noise; standing still isn't walking round
        if (p.acc > 25 || d < maxOf(4.0, p.acc * .8) || d > maxR) return
        if (prevAt?.let { it.dist(p.at) < 2.0 } == true) return
        val a = centre.bearing(p.at)
        prev?.let { val dt = Geo.turn(it, a); if (abs(dt) < 90) total += dt }
        prev = a; prevAt = p.at
    }
    fun rounds(ccw: Boolean) = (if (ccw) -total else total) / 360.0
}

/**
 * Walking round by the compass (#6): going round a point, one's heading turns a full 360° a round, whatever the GPS
 * does. Only turning while walking counts, sharp jumps (a phone swung in the hand) don't, and a round needs at
 * least [secPerRound] seconds of walking, so spinning on the spot is no round. Clockwise is positive, as above.
 */
class HeadingTrack(private val secPerRound: Double = 12.0) {
    var total = 0.0; private set
    var walked = 0.0; private set
    private var prev: Double? = null
    /** [heading] in degrees, [moving] whether one is walking, [dt] seconds since the last call. */
    fun add(heading: Double, moving: Boolean, dt: Double) {
        val p = prev
        prev = heading
        if (!moving || p == null) return
        val d = Geo.turn(p, heading)
        if (abs(d) < 45) total += d
        walked += dt
    }
    fun rounds(ccw: Boolean): Double {
        val r = (if (ccw) -total else total) / 360.0
        val most = walked / secPerRound
        return if (r > 0) minOf(r, most) else r
    }
}

/** Moving a circle's centre to where the walker stood (#3: a lawn or a six-lane road in the way). */
sealed interface Recentre {
    data class Ok(val at: Geo) : Recentre
    data class TooFar(val m: Double) : Recentre
    data object NoFix : Recentre

    companion object {
        const val MAX_SHIFT = 100.0

        /** The average of the steady fixes taken while standing, if it's within [maxShift] of [place]. */
        fun of(place: Geo, fixes: List<Pt>, maxShift: Double = MAX_SHIFT): Recentre {
            val good = fixes.filter { it.acc <= 20 }
            if (good.isEmpty()) return NoFix
            val c = Geo(good.map { it.at.lat }.average(), good.map { it.at.lon }.average())
            val d = c.dist(place)
            return if (d <= maxShift) Ok(c) else TooFar(d)
        }
    }
}

/**
 * Steps without a stop, from the phone's step counter (a running total since reboot): counted from the first
 * reading; no new step for [stallMs] once walking has begun, and the count starts over (#2: the barometer and
 * GPS climbs failed on many phones).
 */
class StepsTrack(private val target: Int, private val stallMs: Long = 25_000) {
    private var base: Long? = null
    private var last = 0L
    private var lastAt = 0L
    var count = 0; private set
    var stalled = false; private set
    var done = false; private set

    fun add(total: Long, now: Long) {
        if (done) return
        val b = base
        if (b == null) { base = total; last = total; lastAt = now; return }
        if (total > last) {
            last = total; lastAt = now; stalled = false
            count = (total - b).toInt()
            if (count >= target) done = true
        }
    }

    /** Called on a timer, so standing still is noticed without new readings. */
    fun tick(now: Long) {
        if (done || count == 0) return
        if (now - lastAt > stallMs) { base = last; count = 0; stalled = true }
    }
}

/** Distance walked, counting only hops a walker could make (≤ 3 m/s) and, if asked, only near water. */
class WalkTrack(private val water: List<Geo>? = null) {
    var metres = 0.0; private set
    var off = false; private set
    private var last: Pt? = null
    fun add(p: Pt) {
        if (p.acc > 30) return
        if (water != null) { off = water.none { it.dist(p.at) < 250 }; if (off) { last = p; return } }
        val l = last
        if (l != null) {
            val d = l.at.dist(p.at)
            val most = maxOf(8.0, (p.time - l.time) / 1000.0 * 3.0)
            if (d in 2.0..most) metres += d
        }
        if (l == null || l.at.dist(p.at) >= 2) last = p
    }
}

/**
 * Staying at a place for a while (#7). Time counts while good fixes put the observer within reach of [place]; a weak
 * fix (worse than [Rules.WEAK_GPS]) neither counts nor stops it. With the app in the background the GPS sleeps, so
 * that time counts only if the first fix taken after coming back still finds the observer there. The track lives
 * outside the screen, so leaving the rite and coming back doesn't reset it.
 */
class WaitTrack(private val place: Geo, val goalMs: Long, private val maxGap: Long = 15 * 60_000L) {
    var waited = 0L; private set
    /** True at the place, false away from it, null when the device can't tell (weak or old fix). */
    var here: Boolean? = null; private set
    /** The app went to the background and no fix has come since. */
    val paused get() = pausedAt != null
    val done get() = waited >= goalMs
    private var lastAt: Long? = null
    private var pausedAt: Long? = null

    /** The app went to the background (its GPS stops): what comes next must be proved by a fresh fix. */
    fun pause(now: Long) { if (pausedAt == null) pausedAt = now }

    fun tick(now: Long, fix: Pt?) {
        if (done || fix == null) return
        pausedAt?.let { if (fix.time <= it) { here = null; return }; pausedAt = null }
        if (fix.acc > Rules.WEAK_GPS) { here = null; return }
        if (fix.at.dist(place) <= 60 + minOf(fix.acc, 40.0)) {
            lastAt?.let { val gap = now - it; if (gap in 0..maxGap) waited = minOf(goalMs, waited + gap) }
            lastAt = now; here = true
        } else { lastAt = null; here = false }
    }
}
