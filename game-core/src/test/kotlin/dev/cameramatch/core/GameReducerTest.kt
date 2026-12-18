package dev.cameramatch.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameReducerTest {
    @Test
    fun fiveHitsEliminateOnceAndANewLifeCannotReceiveOldDamage() {
        val room = activeDuel()
        for (time in 0L..800L step 200) assertTrue(room.shot(time, target = Target(2, 1)).reply!!.accepted)
        assertEquals(0, room.player(2).hp)
        assertEquals(1, room.player(1).eliminations)
        assertEquals(20, room.player(1).ammo)
        assertEquals(listOf(EventKind.DAMAGE, EventKind.ELIMINATED), room.last.events.map { it.kind })
        assertEquals(5800L, room.player(2).respawnAt)
        assertFalse(room.shot(800, slot = 2, target = Target(1, 1)).reply!!.accepted)

        room.tick(5800)
        assertEquals(2L, room.player(2).lifeId)
        assertEquals(100, room.player(2).hp)
        assertEquals(8800L, room.player(2).protectedUntil)
        assertTrue(room.shot(5800, target = Target(2, 1)).reply!!.accepted)
        assertEquals(19, room.player(1).ammo)
        assertEquals(100, room.player(2).hp)
        assertTrue(room.last.events.isEmpty())
        assertEquals(Reason.STALE_LIFE, room.shot(5800, slot = 2, life = 1).reply!!.reason)
        assertTrue(room.shot(5800, slot = 2, life = 2).reply!!.accepted)
        assertNull(room.player(2).protectedUntil)
    }

    @Test
    fun emptyMagazineReloadsOnItsDeadlineEvenWhenEveryRoundMisses() {
        val room = activeDuel()
        for (time in 0L..4800L step 200) assertTrue(room.shot(time).reply!!.accepted)
        assertEquals(25, room.player(1).acceptedShots)
        assertEquals(0, room.player(1).ammo)
        assertEquals(6800L, room.player(1).reloadUntil)
        assertEquals(Reason.RELOADING, room.shot(6799).reply!!.reason)
        assertTrue(room.shot(6800).reply!!.accepted)
        assertEquals(24, room.player(1).ammo)
    }

    @Test
    fun cadenceDoesNotCompoundToleranceOrBankIdleTime() {
        val room = activeDuel()
        assertTrue(room.shot(0).reply!!.accepted)
        assertEquals(Reason.TOO_EARLY, room.shot(169).reply!!.reason)
        assertTrue(room.shot(170).reply!!.accepted)
        assertEquals(400L, room.player(1).nextFireAt)
        assertEquals(Reason.TOO_EARLY, room.shot(369).reply!!.reason)
        assertTrue(room.shot(370).reply!!.accepted)
        assertTrue(room.shot(2000).reply!!.accepted)
        assertEquals(2200L, room.player(1).nextFireAt)
        assertEquals(Reason.TOO_EARLY, room.shot(2000).reply!!.reason)
    }

    @Test
    fun overdueRespawnUsesOriginalTimestampAndTimeLimitWinsATie() {
        val room = activeDuel()
        for (time in 0L..800L step 200) room.shot(time, target = Target(2, 1))
        room.tick(9000)
        assertEquals(2L, room.player(2).lifeId)
        assertNull(room.player(2).protectedUntil)
        assertEquals(5800L, room.last.events.single().atMs)

        val timeLimit = room.state.endsAt!!
        val receivedAtLimit = room.shot(timeLimit, target = Target(2, 2))
        assertEquals(Reason.WRONG_PHASE, receivedAtLimit.reply!!.reason)
        assertEquals(Phase.RESULTS, room.state.phase)
        assertEquals(100, room.player(2).hp)
        assertEquals(listOf(1), room.state.leaders)
        assertEquals(EndReason.TIME_LIMIT, receivedAtLimit.events.single().endReason)
    }

    @Test
    fun deathCancelsReloadAndRejectsFiringDuringElimination() {
        val room = activeDuel()
        room.shot(0, slot = 2)
        assertTrue(room.action(1, 2, Command.Reload(1)).reply!!.accepted)
        for (time in 1L..801L step 200) room.shot(time, target = Target(2, 1))
        assertNull(room.player(2).reloadUntil)
        assertEquals(Reason.ELIMINATED, room.shot(802, slot = 2).reply!!.reason)
        room.tick(5801)
        assertEquals(Reason.MAGAZINE_FULL, room.action(5801, 2, Command.Reload(2)).reply!!.reason)
    }

    @Test
    fun duelPausesForBoundedRecoveryOncePerPlayer() {
        val room = activeDuel()
        room.shot(0)
        room.action(1, 1, Command.Reload(1))
        room.apply(100, RoomInput.Disconnect(2))
        assertEquals(100L, room.state.pausedAt)
        assertEquals(Reason.PAUSED, room.shot(2200).reply!!.reason)
        assertEquals(24, room.player(1).ammo)
        room.apply(3100, RoomInput.Resume(2))
        assertNull(room.state.pausedAt)
        assertEquals(303_000L, room.state.endsAt)
        assertEquals(5001L, room.player(1).reloadUntil)
        assertNull(room.player(2).protectedUntil)
        room.tick(5001)
        assertEquals(25, room.player(1).ammo)
        room.apply(5100, RoomInput.Disconnect(2))
        assertEquals(Phase.ABORTED, room.state.phase)
    }

    @Test
    fun expiringReservationCannotBeResumed() {
        val room = activeDuel()
        room.apply(100, RoomInput.Disconnect(2))
        room.apply(10_100, RoomInput.Resume(2))
        assertEquals(Phase.ABORTED, room.state.phase)
        assertFalse(room.last.reply!!.accepted)
    }

    @Test
    fun lobbyRequiresCurrentReadinessAndCountdownLossReturnsToLobby() {
        val room = Harness(RoomState())
        room.apply(0, RoomInput.Join(1))
        val oldRevision = room.state.rosterRevision
        room.apply(0, RoomInput.Join(2))
        assertEquals(Reason.STALE_ROSTER, room.action(0, 1, Command.Ready(oldRevision, true)).reply!!.reason)
        assertEquals(Reason.ROSTER_NOT_READY, room.action(0, 1, Command.Start).reply!!.reason)
        for (slot in 1..2) room.action(0, slot, Command.Ready(room.state.rosterRevision, true))
        room.action(0, 1, Command.Start)
        for (slot in 1..2) room.action(0, slot, Command.CalibrationStatus(room.state.rosterRevision, 0, true))
        assertEquals(Phase.COUNTDOWN, room.state.phase)
        assertEquals(Reason.WRONG_PHASE, room.shot(4998).reply!!.reason)
        room.apply(4999, RoomInput.Disconnect(2))
        assertEquals(Phase.LOBBY, room.state.phase)
        assertTrue(room.state.players.values.none { it.ready || it.calibrated })
        room.tick(5000)
        assertEquals(Phase.LOBBY, room.state.phase)
    }

    @Test
    fun friendlyShotConsumesAmmoAndDepartingOwnerKeepsEarnedPoints() {
        val room = Harness(
            RoomState(
                rules = Rules(Mode.TEAM), hosting = Hosting.DEDICATED, phase = Phase.ACTIVE,
                ownerSlot = 1, startAt = 0, endsAt = 300_000,
                players = (1..4).associateWith { PlayerState(it, if (it <= 2) 1 else 2) },
            ),
        )
        assertTrue(room.shot(0, target = Target(2, 1)).reply!!.accepted)
        assertEquals(24, room.player(1).ammo)
        assertEquals(100, room.player(2).hp)
        for (time in 200L..1000L step 200) room.shot(time, target = Target(3, 1))
        room.apply(1100, RoomInput.Leave(1))
        assertEquals(2, room.state.ownerSlot)
        assertEquals(Phase.ACTIVE, room.state.phase)
        assertEquals(1, room.state.teamScores[1])
        room.apply(1200, RoomInput.Leave(2))
        assertEquals(Phase.RESULTS, room.state.phase)
        assertEquals(listOf(1), room.state.leaders)
        assertEquals(1, room.state.teamScores[1])
        assertTrue(room.action(1300, 3, Command.Rematch).reply!!.accepted)
        assertEquals(2L, room.state.matchId)
        assertEquals(setOf(3, 4), room.state.players.keys)
        assertEquals(0, room.state.teamScores[2])
    }

    @Test
    fun groupCalibrationRequiresEachObserverAndRejectsAnEarlierStage() {
        val room = Harness(RoomState(rules = Rules(Mode.FREE_FOR_ALL), hosting = Hosting.DEDICATED))
        for (slot in 1..3) room.apply(0, RoomInput.Join(slot))
        val roster = room.state.rosterRevision
        for (slot in 1..3) room.action(0, slot, Command.Ready(roster, true))
        room.action(0, 1, Command.Start)
        for (stage in 1..3) {
            assertEquals(stage, room.state.calibrationSubject)
            assertEquals(
                Reason.STALE_CALIBRATION,
                room.action(0, stage, Command.CalibrationStatus(roster, stage - 1, true)).reply!!.reason,
            )
            val observers = (1..3).filter { it != stage }
            room.action(0, stage, Command.CalibrationStatus(roster, stage, true))
            room.action(0, observers.first(), Command.CalibrationStatus(roster, stage, true))
            assertEquals(stage, room.state.calibrationStage)
            room.action(0, observers.last(), Command.CalibrationStatus(roster, stage, true))
        }
        assertEquals(Phase.COUNTDOWN, room.state.phase)
        room.tick(5000)
        assertEquals(Phase.ACTIVE, room.state.phase)
        room.apply(5100, RoomInput.Disconnect(2))
        assertNull(room.state.pausedAt)
        assertTrue(room.shot(5200, target = Target(2, 1)).reply!!.accepted)
        assertEquals(100, room.player(2).hp)
        room.tick(15_100)
        assertTrue(room.player(2).departed)
        assertEquals(Phase.ACTIVE, room.state.phase)
        room.apply(15_101, RoomInput.Leave(3))
        assertEquals(Phase.RESULTS, room.state.phase)
        assertEquals(EndReason.INSUFFICIENT_PLAYERS, room.state.endReason)
    }

    @Test
    fun resumingTheLanHostDoesNotResumeAnOutstandingDuelPause() {
        val room = activeDuel()
        room.apply(100, RoomInput.HostSuspended)
        room.apply(200, RoomInput.Disconnect(2))
        room.apply(300, RoomInput.HostResumed)
        assertEquals(100L, room.state.pausedAt)
        room.apply(500, RoomInput.Resume(2))
        assertNull(room.state.pausedAt)
        assertEquals(300_400L, room.state.endsAt)
        assertTrue(room.shot(500).reply!!.accepted)
    }

    private fun activeDuel(): Harness = Harness(
        RoomState(
            phase = Phase.ACTIVE, startAt = 0, endsAt = 300_000, ownerSlot = 1,
            players = mapOf(1 to PlayerState(1), 2 to PlayerState(2)),
        ),
    )

    private class Harness(initial: RoomState) {
        var state = initial
        lateinit var last: Transition

        fun player(slot: Int) = state.players.getValue(slot)
        fun tick(now: Long) = apply(now, RoomInput.Tick)
        fun action(now: Long, slot: Int, command: Command) = apply(now, RoomInput.Action(slot, command))
        fun shot(now: Long, slot: Int = 1, life: Long = 1, target: Target? = null) =
            action(now, slot, Command.Shot(life, target))

        fun apply(now: Long, input: RoomInput): Transition {
            val old = state
            last = GameReducer.reduce(old, input, now)
            state = last.state
            for (player in state.players.values) {
                assertTrue(player.hp in 0..100)
                assertTrue(player.ammo in 0..25)
                assertTrue(player.confirmedHits <= player.acceptedShots)
                if (state.matchId == old.matchId) {
                    assertTrue(player.eliminations >= (old.players[player.slot]?.eliminations ?: 0))
                }
            }
            assertEquals(
                last.events.size, last.events.filter { it.kind != EventKind.ELIMINATED }.size +
                    last.events.filter { it.kind == EventKind.ELIMINATED }
                        .distinctBy { it.targetSlot to it.lifeId }.size,
            )
            assertEquals(last.events.map { it.id }.sorted(), last.events.map { it.id })
            return last
        }
    }
}
