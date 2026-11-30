package app.fieldscan

import app.fieldscan.domain.CircleTrack
import app.fieldscan.domain.Geo
import app.fieldscan.domain.HeadingTrack
import app.fieldscan.domain.Pt
import app.fieldscan.domain.Recentre
import app.fieldscan.domain.StepsTrack
import app.fieldscan.domain.WaitTrack
import app.fieldscan.domain.WalkTrack
import app.fieldscan.sense.Yin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** The rites' GPS and pitch logic on synthetic tracks. */
class TracksTest {
    private val o = Geo(55.74, 37.61)
    private fun at(east: Double, north: Double) = o.offset(0.0, north).offset(90.0, east)

    @Test fun circleCountsAnticlockwise() {
        val t = CircleTrack(o)
        var time = 0L
        for (k in 0..(3 * 360 / 20)) { val b = Math.toRadians(-k * 20.0); t.add(Pt(at(20 * sin(b), 20 * kotlin.math.cos(b)), 5.0, time)); time += 3000 }
        assertTrue("${t.rounds(true)}", t.rounds(true) >= 3.0)
        assertTrue(t.rounds(false) < 0)
    }

    @Test fun circleIgnoresJitterAtCentre() {
        val t = CircleTrack(o)
        // standing on the spot with GPS noise: no rounds
        repeat(200) { t.add(Pt(at(sin(it * 1.3) * 2.5, sin(it * 0.7) * 2.5), 5.0, it * 1000L)) }
        assertTrue(abs(t.rounds(true)) < .1)
    }

    @Test fun recentreAveragesSteadyFixesNearby() {
        val fixes = listOf(Pt(at(60.0, 2.0), 8.0, 0), Pt(at(60.0, -2.0), 8.0, 1000), Pt(at(500.0, 0.0), 80.0, 2000))
        val r = Recentre.of(o, fixes)
        assertTrue("$r", r is Recentre.Ok)
        assertTrue((r as Recentre.Ok).at.dist(at(60.0, 0.0)) < 1.0)
    }

    @Test fun recentreRefusesFarOrVague() {
        assertTrue(Recentre.of(o, listOf(Pt(at(150.0, 0.0), 5.0, 0))) is Recentre.TooFar)
        assertEquals(Recentre.NoFix, Recentre.of(o, listOf(Pt(at(10.0, 0.0), 40.0, 0))))
        assertEquals(Recentre.NoFix, Recentre.of(o, emptyList()))
    }

    @Test fun stepsCountFromTheFirstReading() {
        val t = StepsTrack(40)
        t.add(10_000, 0)
        t.add(10_020, 10_000)
        assertEquals(20, t.count); assertFalse(t.done)
        t.add(10_040, 20_000)
        assertTrue(t.done)
    }

    @Test fun stepsStartOverAfterAStop() {
        val t = StepsTrack(40)
        t.add(500, 0); t.add(530, 10_000)
        t.tick(40_000)
        assertTrue(t.stalled); assertEquals(0, t.count)
        t.add(545, 41_000)
        assertEquals(15, t.count); assertFalse(t.stalled); assertFalse(t.done)
    }

    @Test fun walkCountsStepsNotJumps() {
        val w = WalkTrack()
        var time = 0L
        w.add(Pt(at(0.0, 0.0), 5.0, time))
        time += 1000; w.add(Pt(at(0.0, 45.0), 5.0, time)) // GPS jump: 45 m in a second
        assertEquals(0.0, w.metres, .01)
        for (k in 1..20) { time += 2000; w.add(Pt(at(0.0, 45.0 + k * 5.0), 5.0, time)) }
        assertEquals(100.0, w.metres, 3.0)
    }

    @Test fun walkAlongWaterOnly() {
        val w = WalkTrack(water = listOf(at(0.0, 0.0)))
        var time = 0L
        for (k in 0..20) { time += 2000; w.add(Pt(at(500.0, k * 5.0), 5.0, time)) }
        assertTrue(w.off); assertEquals(0.0, w.metres, .01)
    }

    private fun sine(hz: Double, amp: Double = 3000.0, rate: Int = 22050) = ShortArray(2048) { (sin(2 * PI * hz * it / rate) * amp).toInt().toShort() }

    @Test fun yinFindsNotes() {
        for (hz in listOf(110.0, 196.0, 293.66, 300.0, 440.0, 523.25, 880.0)) {
            val got = Yin.pitch(sine(hz), 22050)
            assertTrue("$hz -> $got", got != null && abs(got - hz) / hz < .02)
        }
    }

    @Test fun yinQuietAndNoise() {
        assertNull(Yin.pitch(sine(440.0, amp = 20.0), 22050))
        val r = java.util.Random(1)
        assertNull(Yin.pitch(ShortArray(2048) { (r.nextGaussian() * 2000).toInt().toShort() }, 22050))
    }

    @Test fun yinVoiceLike() {
        // a sung A with overtones and a little vibrato
        val buf = ShortArray(2048) { i ->
            val t = i / 22050.0; val f = 220.0 * (1 + .004 * sin(2 * PI * 5 * t))
            ((sin(2 * PI * f * t) + .5 * sin(4 * PI * f * t) + .3 * sin(6 * PI * f * t)) * 2500).toInt().toShort()
        }
        val got = Yin.pitch(buf, 22050)
        assertTrue("$got", got != null && abs(got - 220.0) < 5)
    }

    /** The compass counts rounds while walking, not spinning on the spot or swinging the phone (#6). */
    @Test fun headingCountsRoundsWhileWalking() {
        val t = HeadingTrack(secPerRound = 12.0)
        // one round clockwise in 30 s of walking, a sample every 0.2 s
        repeat(151) { t.add(it * 360.0 / 150 % 360, moving = true, dt = .2) }
        assertEquals(1.0, t.rounds(ccw = false), .02)
        assertTrue(t.rounds(ccw = true) < 0)
        // spinning on the spot in 3 s is capped by the time walked
        val spin = HeadingTrack(secPerRound = 12.0)
        repeat(31) { spin.add(it * 12.0 % 360, moving = true, dt = .1) }
        assertEquals(.25, spin.rounds(false), .01)
        // standing still while the phone turns counts nothing
        val still = HeadingTrack()
        repeat(151) { still.add(it * 360.0 / 150 % 360, moving = false, dt = .2) }
        assertEquals(0.0, still.rounds(false), 1e-9)
    }

    // #7: the Stopwaiter's wait

    @Test fun waitCountsWhileThere() {
        val t = WaitTrack(o, 5 * 60_000L)
        for (s in 0..300) t.tick(s * 1000L, Pt(at(10.0, 0.0), 8.0, s * 1000L))
        assertTrue(t.done)
        assertEquals(true, t.here)
    }

    @Test fun waitStopsAwayAndDoesntCountTheWayBack() {
        val t = WaitTrack(o, 10 * 60_000L)
        for (s in 0..60) t.tick(s * 1000L, Pt(at(10.0, 0.0), 8.0, s * 1000L))
        val before = t.waited
        t.tick(120_000, Pt(at(300.0, 0.0), 8.0, 120_000))
        assertEquals(false, t.here)
        t.tick(180_000, Pt(at(10.0, 0.0), 8.0, 180_000))
        assertEquals(before, t.waited)
    }

    @Test fun weakFixNeitherCountsNorStops() {
        val t = WaitTrack(o, 10 * 60_000L)
        t.tick(0, Pt(at(10.0, 0.0), 8.0, 0))
        // a weak fix throws the observer 200 m off: the clock waits, it doesn't break
        t.tick(30_000, Pt(at(200.0, 0.0), 90.0, 30_000))
        assertNull(t.here)
        t.tick(60_000, Pt(at(10.0, 0.0), 8.0, 60_000))
        assertEquals(60_000L, t.waited)
        // a so-so fix just past 60 m still counts: its own error is allowed for
        t.tick(61_000, Pt(at(80.0, 0.0), 30.0, 61_000))
        assertEquals(true, t.here)
    }

    @Test fun backgroundCountsOnlyIfStillThere() {
        val stay = WaitTrack(o, 10 * 60_000L)
        stay.tick(0, Pt(at(5.0, 0.0), 8.0, 0))
        stay.pause(1_000)
        // the frozen fix from before the pause proves nothing
        stay.tick(200_000, Pt(at(5.0, 0.0), 8.0, 0))
        assertTrue(stay.paused); assertEquals(0L, stay.waited)
        stay.tick(240_000, Pt(at(5.0, 0.0), 8.0, 239_000))
        assertEquals(240_000L, stay.waited)

        val left = WaitTrack(o, 10 * 60_000L)
        left.tick(0, Pt(at(5.0, 0.0), 8.0, 0))
        left.pause(1_000)
        left.tick(240_000, Pt(at(500.0, 0.0), 8.0, 239_000))
        assertEquals(0L, left.waited)
    }
}
