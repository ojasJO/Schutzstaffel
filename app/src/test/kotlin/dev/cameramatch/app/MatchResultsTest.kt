package dev.cameramatch.app

import dev.cameramatch.protocol.PlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchResultsTest {
    private fun player(slot: Int, eliminations: Int, hits: Int, shots: Int) =
        PlayerState.newBuilder().setSlot(slot).setEliminations(eliminations)
            .setDeaths(1).setConfirmedHits(hits).setAcceptedShots(shots).build()

    @Test fun ranksByEliminationsAndMarksLocalPlayerAfterSorting() {
        val rows = resultRows(listOf(player(1, 1, 2, 3), player(2, 2, 4, 4)), 2)
        assertEquals(listOf("You (P2)", "Player 1"), rows.map { it.player })
        assertEquals("100%", rows.first().accuracy)
        assertEquals("66%", rows.last().accuracy)
        assertTrue(rows.last().description.contains("2 hits from 3 shots"))
    }

    @Test fun separatesNoAttemptsFromAllMissesAndKeepsTieOrder() {
        val rows = resultRows(listOf(player(2, 0, 0, 0), player(1, 0, 0, 5)), null)
        assertEquals("Player 2", rows.first().player)
        assertEquals("—", rows.first().accuracy)
        assertTrue(rows.first().description.contains("no shots fired"))
        assertEquals("0%", rows.last().accuracy)
    }
}
