package com.focusguard.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttemptGuardTest {
    private val prefs = FakePrefs()
    private val clock = FakeClock()
    private fun guard(scope: String = AttemptGuard.SCOPE_VERIFY) = AttemptGuard(prefs, clock, scope)
    private val min = 60_000L

    @Test fun maxWrongEntersCooldown() {
        val g = guard()
        // 规则已放宽：累计 MAX_WRONG 次才进冷却（原来 2 次），冷却时长用 COOLDOWN_MS
        repeat(AttemptGuard.MAX_WRONG - 1) {
            assertFalse(g.recordWrong())
            assertFalse(g.isInCooldown)
        }
        assertTrue(g.recordWrong()); assertTrue(g.isInCooldown)
        clock.advance(AttemptGuard.COOLDOWN_MS - 1000); assertTrue(g.isInCooldown)
        clock.advance(2000); assertFalse(g.isInCooldown)
        assertEquals(AttemptGuard.MAX_WRONG, g.wrongLeft)
    }

    @Test fun cooldownSurvivesReopenAndWallClockChange() {
        guard().apply { repeat(AttemptGuard.MAX_WRONG) { recordWrong() } }
        clock.wallMs += 24 * 60 * min
        assertTrue(guard().isInCooldown)
    }

    @Test fun cooldownRestartsAfterReboot() {
        guard().apply { repeat(AttemptGuard.MAX_WRONG) { recordWrong() } }
        clock.reboot(offMs = min)
        assertEquals(AttemptGuard.COOLDOWN_MS, guard().cooldownRemainingMs)
    }

    @Test fun refreshLimitedToFive() {
        val g = guard()
        repeat(5) { assertTrue(g.tryRefresh()) }
        assertFalse(g.tryRefresh()); assertEquals(0, guard().refreshLeft)
        g.resetSession(); assertTrue(g.tryRefresh())
    }

    @Test fun noRefreshDuringCooldown() {
        val g = guard(); repeat(AttemptGuard.MAX_WRONG) { g.recordWrong() }
        assertFalse(g.tryRefresh())
    }

    @Test fun correctClearsWrongCount() {
        val g = guard(); g.recordWrong(); g.recordCorrect()
        assertFalse(g.recordWrong())
    }

    @Test fun scopesAreIndependent() {
        guard(AttemptGuard.SCOPE_LOCK).apply { repeat(AttemptGuard.MAX_WRONG) { recordWrong() } }
        assertFalse(guard(AttemptGuard.SCOPE_VERIFY).isInCooldown)
    }
}
