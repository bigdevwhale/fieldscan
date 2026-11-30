package app.fieldscan

import app.fieldscan.domain.Bestiary
import app.fieldscan.domain.Catch
import app.fieldscan.domain.Cond
import app.fieldscan.domain.Daypart
import app.fieldscan.domain.GameState
import app.fieldscan.domain.Geo
import app.fieldscan.domain.Habitat
import app.fieldscan.domain.Moment
import app.fieldscan.domain.Place
import app.fieldscan.domain.Rules
import app.fieldscan.domain.Scanner
import app.fieldscan.domain.Tier
import app.fieldscan.domain.Weather
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The catalogue holds together: unique ids, rumours that lead somewhere, every creature reachable. */
class BestiaryTest {
    @Test fun idsAreUnique() = assertEquals(Bestiary.all.size, Bestiary.all.map { it.id }.toSet().size)

    @Test fun rumoursPointToCreatures() {
        for (c in Bestiary.all) for (t in c.tells) assertTrue("${c.id} tells $t", t in Bestiary.byId)
    }

    @Test fun everyoneIsToldAboutOrSeen() {
        // a creature is found either by a trace on the scanner (dwellers, homelings, wanderers in their weather)
        // or through a rumour; keepers and the legend need a rumour or a trace too
        val told = Bestiary.all.flatMap { it.tells }.toSet()
        val lonely = Bestiary.all.filter { it.id !in told && it.tier == Tier.HOST }
        assertTrue("keepers nobody mentions: ${lonely.map { it.id }}", lonely.isEmpty())
    }

    @Test fun textsAreFilled() {
        for (c in Bestiary.all) {
            for (t in listOf(c.name, c.riddle, c.hint, c.rumour)) assertTrue(c.id, t.ru.isNotBlank() && t.en.isNotBlank())
            assertTrue(c.id, c.steps.isNotEmpty())
        }
        println("creatures: ${Bestiary.all.size} " + Tier.entries.joinToString { "${it.name}=${Bestiary.all.count { c -> c.tier == it }}" })
    }

    private val o = Geo(55.74, 37.61)
    private fun catch(id: String) = Catch(id, "p", "", o, 0, Daypart.DAY, 0.0, false, false, false, 0.0, 0)
    private val places = Habitat.entries.filter { it != Habitat.HOME }.flatMap { h ->
        List(60) { k -> Place("n${h.ordinal}_$k", h, o.offset(k * 6.0, 30.0 + k)) }
    }

    @Test fun everyoneHasAWayOntoTheScanner() {
        for (c in Bestiary.all) {
            val way = when (c.tier) {
                Tier.DWELLER -> if (c.back) c in Bestiary.returnedOf(c.habitat) else c in Bestiary.dwellersOf(c.habitat)
                Tier.HOST -> c.most != null
                Tier.WANDERER -> c.conds.any { it !is Cond.Window }
                Tier.LEGEND -> c.id == "strazh"
                Tier.HOMELY -> c.habitat == Habitat.HOME
            }
            assertTrue(c.id, way)
        }
    }

    @Test fun everyHomelingHasATraceAtHome() {
        // the dawn and midnight homelings used to have none, so they couldn't be caught
        val m = Moment(0, o, Weather(), GameState(home = o))
        val ids = Scanner.traces(m, emptyList(), emptyMap(), limit = 20).map { it.creature.id }
        for (c in Bestiary.all.filter { it.tier == Tier.HOMELY }) assertTrue(c.id, c.id in ids)
    }

    @Test fun theReturnedOnlyTakeEmptyPlaces() {
        var back = 0
        for (p in places) {
            val r = Rules.returned(p) ?: continue
            assertTrue(p.id, Rules.dweller(p) == null)
            assertTrue(r.back && r.habitat == p.habitat)
            back++
        }
        val share = back.toDouble() / places.size
        println("returned share %.2f".format(share))
        assertTrue("$share", share in .1..0.3)
        // every kind of place has its returned
        for (h in Habitat.entries.filter { it != Habitat.HOME }) assertTrue(h.name, Bestiary.returnedOf(h).isNotEmpty())
    }

    @Test fun theReturnedComeAfterThirtyKinds() {
        val few = GameState(home = o, catches = Bestiary.all.filter { !it.back }.take(Rules.BACK_AT - 1).map { catch(it.id) })
        val many = few.copy(catches = few.catches + catch(Bestiary.all.filter { !it.back }[Rules.BACK_AT].id))
        fun backs(s: GameState) = Scanner.traces(Moment(0, o, Weather(), s), places, emptyMap(), limit = 1000).count { it.creature.back }
        assertEquals(0, backs(few))
        assertTrue(backs(many) > 0)
    }
}
