package dev.cameramatch.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.cameramatch.protocol.PlayerState

internal data class ResultRow(
    val player: String,
    val eliminations: Int,
    val deaths: Int,
    val hits: Int,
    val shots: Int,
) {
    val accuracy = if (shots > 0) "${hits * 100L / shots}%" else "—"
    val description = "$player, $eliminations eliminations, $deaths deaths, " +
        if (shots == 0) "no shots fired" else "$hits hits from $shots shots, $accuracy accuracy"
}

internal fun resultRows(players: List<PlayerState>, ownSlot: Int?) =
    players.sortedByDescending { it.eliminations }.map {
        ResultRow(
            if (it.slot == ownSlot) "You (P${it.slot})" else "Player ${it.slot}",
            it.eliminations, it.deaths, it.confirmedHits, it.acceptedShots,
        )
    }

@Composable
internal fun MatchResults(players: List<PlayerState>, ownSlot: Int?) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ResultLine(listOf("Player", "Eliminations", "Deaths", "Hits / shots", "Accuracy"))
        for (row in resultRows(players, ownSlot)) {
            ResultLine(
                listOf(row.player, row.eliminations.toString(), row.deaths.toString(),
                    "${row.hits} / ${row.shots}", row.accuracy),
                Modifier.clearAndSetSemantics { contentDescription = row.description },
                header = false,
            )
        }
    }
}

@Composable
private fun ResultLine(cells: List<String>, modifier: Modifier = Modifier, header: Boolean = true) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        cells.forEachIndexed { index, value ->
            Text(
                value,
                modifier = Modifier.weight(when (index) {
                    1 -> 1.35f
                    2 -> 0.8f
                    else -> 1f
                }),
                textAlign = if (index == 0) TextAlign.Start else TextAlign.End,
                style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
                color = if (header) AltPalette.ChampagneGold else AltPalette.WarmOffWhite,
            )
        }
    }
}
