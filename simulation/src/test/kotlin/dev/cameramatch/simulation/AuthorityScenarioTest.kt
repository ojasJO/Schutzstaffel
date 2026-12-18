package dev.cameramatch.simulation

import dev.cameramatch.authority.CommandRequest
import dev.cameramatch.authority.CommandStatus
import dev.cameramatch.core.Command
import dev.cameramatch.core.EventKind
import dev.cameramatch.core.Hosting
import dev.cameramatch.core.Phase
import dev.cameramatch.core.Reason
import dev.cameramatch.core.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorityScenarioTest {
    @Test
    fun duplicateFinalHitAndOldLifeDoNotApplyDamageTwice() = DuelHarness(Hosting.LAN).use { duel ->
        val startsAt = duel.activeMatch()
        val lastHitAt = startsAt + 800
        val firstLife = duel.player(2).lifeId

        val hits = (startsAt..lastHitAt step 200).map {
            duel.command(it, 1, Command.Shot(duel.player(1).lifeId, Target(2, firstLife)))
        }
        assertTrue(hits.all { it.reply?.accepted == true })
        assertEquals(0, duel.player(2).hp)
        assertEquals(1, duel.player(1).eliminations)
        assertEquals(20, duel.player(1).ammo)
        assertEquals(lastHitAt + 5000, duel.player(2).respawnAt)

        val retry = duel.retry(lastHitAt, 1)
        assertEquals(hits.last(), retry)
        assertEquals(1, duel.events.count { it.kind == EventKind.ELIMINATED })
        assertEquals(20, duel.player(1).ammo)

        val respawnsAt = lastHitAt + 5000
        duel.tick(respawnsAt)
        assertEquals(firstLife + 1, duel.player(2).lifeId)
        assertEquals(respawnsAt + 3000, duel.player(2).protectedUntil)
        val staleTarget = duel.command(respawnsAt, 1, Command.Shot(duel.player(1).lifeId, Target(2, firstLife)))
        assertTrue(staleTarget.reply?.accepted == true)
        assertEquals(19, duel.player(1).ammo)
        assertEquals(100, duel.player(2).hp)
    }

    @Test
    fun emptyMagazineReloadsAtDeadlineAndMatchDeadlineIsExclusive() = DuelHarness(Hosting.DEDICATED).use { duel ->
        val startsAt = duel.activeMatch()
        for (at in startsAt..startsAt + 4800 step 200) {
            assertTrue(duel.command(at, 1, Command.Shot(1)).reply?.accepted == true)
        }
        assertEquals(25, duel.player(1).acceptedShots)
        assertEquals(0, duel.player(1).ammo)
        assertEquals(startsAt + 6800, duel.player(1).reloadUntil)
        assertEquals(Reason.RELOADING, duel.command(startsAt + 6799, 1, Command.Shot(1)).reply?.reason)
        assertTrue(duel.command(startsAt + 6800, 1, Command.Shot(1)).reply?.accepted == true)
        assertEquals(24, duel.player(1).ammo)

        val endsAt = checkNotNull(duel.state.endsAt)
        val previousMatch = duel.state.matchId
        assertEquals(Reason.WRONG_PHASE, duel.command(endsAt, 1, Command.Shot(1, Target(2, 1))).reply?.reason)
        assertEquals(Phase.RESULTS, duel.state.phase)
        assertEquals(100, duel.player(2).hp)
        assertEquals(listOf(1, 2), duel.state.leaders)

        assertTrue(duel.command(endsAt, 1, Command.Rematch).reply?.accepted == true)
        assertEquals(previousMatch + 1, duel.state.matchId)
        assertEquals(Phase.LOBBY, duel.state.phase)
        assertEquals(25, duel.player(1).ammo)
        assertEquals(0L, duel.authority.lastProcessedSequence(duel.session(1)).await())
        assertEquals(CommandStatus.STALE_MATCH, duel.retry(endsAt, 1).status)
        assertEquals(CommandStatus.PROCESSED, duel.submit(
            endsAt, duel.session(1), CommandRequest(duel.state.matchId, 1, Command.Ready(duel.state.rosterRevision, true)),
        ).status)
    }

    @Test
    fun recoveryRotatesTokenAndPreservesSequenceAndLife() = DuelHarness(Hosting.LAN).use { duel ->
        val startsAt = duel.activeMatch()
        val old = duel.session(2)
        val token = duel.token(2)
        val fired = duel.command(startsAt, 2, Command.Shot(duel.player(2).lifeId, Target(1, duel.player(1).lifeId)))
        val ammoBefore = duel.player(2).ammo
        val lifeBefore = duel.player(2).lifeId
        val endBefore = checkNotNull(duel.state.endsAt)
        assertEquals(80, duel.player(1).hp)

        duel.setTime(startsAt + 100)
        assertTrue(duel.authority.disconnect(old).await())
        assertEquals(startsAt + 100, duel.state.pausedAt)
        assertFalse(duel.player(2).connected)

        duel.setTime(startsAt + 610)
        val recovered = checkNotNull(duel.authority.resume(token).await())
        assertEquals(old.slot, recovered.session.slot)
        assertEquals(old.generation + 1, recovered.session.generation)
        assertNotEquals(token, recovered.reconnectToken)
        assertNull(duel.authority.resume(token).await())
        assertEquals(fired.sequence, duel.authority.lastProcessedSequence(recovered.session).await())
        assertEquals(ammoBefore, duel.player(2).ammo)
        assertEquals(lifeBefore, duel.player(2).lifeId)
        assertNull(duel.player(2).protectedUntil)
        assertNull(duel.state.pausedAt)
        assertEquals(endBefore + 510, duel.state.endsAt)

        val retry = CommandRequest(duel.state.matchId, fired.sequence, Command.Shot(lifeBefore, Target(1, 1)))
        assertEquals(CommandStatus.INVALID_SESSION, duel.submit(startsAt + 610, old, retry).status)
        assertEquals(fired, duel.submit(startsAt + 610, recovered.session, retry))
        assertEquals(80, duel.player(1).hp)
        assertEquals(ammoBefore, duel.player(2).ammo)
        val next = retry.copy(sequence = fired.sequence + 1, command = Command.Shot(lifeBefore))
        assertTrue(duel.submit(startsAt + 710, recovered.session, next).reply?.accepted == true)
        assertEquals(ammoBefore - 1, duel.player(2).ammo)
    }
}
