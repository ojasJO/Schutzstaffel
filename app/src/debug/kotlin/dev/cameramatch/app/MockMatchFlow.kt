package dev.cameramatch.app

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cameramatch.presentation.WeaponLayer
import kotlinx.coroutines.delay

private enum class MockPhase {
    CONNECT,
    LOBBY,
    CALIBRATION,
    COUNTDOWN,
    ACTIVE,
    RESULTS,
}

private enum class MockMode(val label: String) {
    DUEL("Duel"),
    TEAMS("Teams"),
    FFA("FFA"),
}

private data class MockPlayerStat(
    val slot: Int,
    val label: String,
    val team: Int,
    val eliminations: Int,
    val deaths: Int,
    val shots: Int,
    val hits: Int,
)

private data class MockMatchState(
    val phase: MockPhase = MockPhase.CONNECT,
    val isHost: Boolean = true,
    val roomCode: String = "ALT-482",
    val mode: MockMode = MockMode.DUEL,
    val durationMinutes: Int = 3,
    val p1Ready: Boolean = false,
    val p2Joined: Boolean = true,
    val p2Ready: Boolean = true,
    val incomingJoinRequest: Boolean = false,
    val targetLocked: Boolean = false,
    val countdownSeconds: Int = 3,
    val health: Int = 100,
    val ammo: Int = 25,
    val maxAmmo: Int = 25,
    val reloading: Boolean = false,
    val paused: Boolean = false,
    val remainingSeconds: Long = 180L,
    val eliminations: Int = 0,
    val deaths: Int = 0,
    val acceptedShots: Int = 0,
    val confirmedHits: Int = 0,
    val opponentHealth: Int = 100,
    val opponentEliminations: Int = 0,
    val opponentDeaths: Int = 0,
    val hitEventId: Long = 0L,
    val damageEventId: Long = 0L,
    val transientStatus: String? = null,
) {
    val activePlayerCount: Int
        get() = when {
            !p2Joined -> 1
            mode == MockMode.DUEL -> 2
            else -> 4
        }

    val canStartCalibration: Boolean
        get() = p2Joined && p1Ready && p2Ready

    val startDisabledHint: String?
        get() = when {
            !p2Joined -> "Admit Player 2 to start"
            !p1Ready -> "Mark ready to start"
            !p2Ready -> "Waiting for Player 2"
            else -> null
        }

    fun resetForLobby(): MockMatchState = copy(
        phase = MockPhase.LOBBY,
        p1Ready = false,
        p2Ready = true,
        targetLocked = false,
        countdownSeconds = 3,
        health = 100,
        ammo = 25,
        reloading = false,
        paused = false,
        remainingSeconds = durationMinutes * 60L,
        eliminations = 0,
        deaths = 0,
        acceptedShots = 0,
        confirmedHits = 0,
        opponentHealth = 100,
        opponentEliminations = 0,
        opponentDeaths = 0,
        transientStatus = null,
    )

    fun buildStandings(): List<MockPlayerStat> {
        val p1 = MockPlayerStat(
            slot = 1,
            label = "Player 1 (You)",
            team = 1,
            eliminations = eliminations,
            deaths = deaths,
            shots = acceptedShots,
            hits = confirmedHits,
        )
        val p2 = MockPlayerStat(
            slot = 2,
            label = "Player 2",
            team = 2,
            eliminations = opponentEliminations,
            deaths = opponentDeaths,
            shots = (opponentEliminations * 4 + 3).coerceAtLeast(1),
            hits = (opponentEliminations * 2 + 1).coerceAtLeast(0),
        )
        return if (mode == MockMode.DUEL) {
            listOf(p1, p2).sortedByDescending { it.eliminations }
        } else {
            val p3 = MockPlayerStat(
                slot = 3,
                label = "Player 3",
                team = 1,
                eliminations = (eliminations / 2).coerceAtLeast(1),
                deaths = (deaths + 1).coerceAtLeast(1),
                shots = 10,
                hits = 5,
            )
            val p4 = MockPlayerStat(
                slot = 4,
                label = "Player 4",
                team = 2,
                eliminations = (opponentEliminations / 2).coerceAtLeast(0),
                deaths = (eliminations / 2 + 1).coerceAtLeast(1),
                shots = 9,
                hits = 3,
            )
            listOf(p1, p2, p3, p4).sortedByDescending { it.eliminations }
        }
    }
}

@Composable
internal fun MockMatchScreen(onExit: () -> Unit) {
    var state by remember { mutableStateOf(MockMatchState()) }
    var menuOpen by remember { mutableStateOf(false) }
    val settings = gameSettings(LocalContext.current)
    var reloadEnd by remember { mutableLongStateOf(0L) }

    // Countdown auto-step (3 -> 2 -> 1 -> Active)
    LaunchedEffect(state.phase, state.countdownSeconds) {
        if (state.phase == MockPhase.COUNTDOWN) {
            delay(850L)
            state = if (state.countdownSeconds > 1) {
                state.copy(countdownSeconds = state.countdownSeconds - 1)
            } else {
                state.copy(
                    phase = MockPhase.ACTIVE,
                    remainingSeconds = state.durationMinutes * 60L,
                    transientStatus = null,
                )
            }
        }
    }

    // Active match timer tick
    LaunchedEffect(state.phase, state.paused) {
        if (state.phase == MockPhase.ACTIVE && !state.paused) {
            while (state.remainingSeconds > 0L) {
                delay(1000L)
                state = state.copy(remainingSeconds = (state.remainingSeconds - 1L).coerceAtLeast(0L))
            }
            if (state.remainingSeconds == 0L) {
                state = state.copy(phase = MockPhase.RESULTS)
            }
        }
    }

    // Reload timer
    LaunchedEffect(state.reloading) {
        if (state.reloading) {
            reloadEnd = SystemClock.elapsedRealtime() + 2_000L
            delay(2_000L)
            state = state.copy(ammo = state.maxAmmo, reloading = false, transientStatus = null)
        }
        reloadEnd = 0L
    }

    // Clear transient status banner after short pause
    LaunchedEffect(state.transientStatus) {
        if (state.transientStatus != null && !state.paused && state.health > 0 && !state.reloading) {
            delay(1350L)
            state = state.copy(transientStatus = null)
        }
    }

    val isLightScreen = state.phase == MockPhase.CONNECT ||
        state.phase == MockPhase.LOBBY ||
        state.phase == MockPhase.RESULTS

    val dealMockHit: () -> Unit = {
        val nextOpponentHp = (state.opponentHealth - 34).coerceAtLeast(0)
        val eliminated = nextOpponentHp == 0
        state = state.copy(
            opponentHealth = if (eliminated) 100 else nextOpponentHp,
            eliminations = if (eliminated) state.eliminations + 1 else state.eliminations,
            opponentDeaths = if (eliminated) state.opponentDeaths + 1 else state.opponentDeaths,
            confirmedHits = state.confirmedHits + 1,
            hitEventId = state.hitEventId + 1L,
            transientStatus = if (eliminated) "Eliminated Player 2" else "Hit Player 2 (-34)",
        )
    }

    val takeMockDamage: () -> Unit = {
        val nextHp = (state.health - 35).coerceAtLeast(0)
        val defeated = nextHp == 0
        state = state.copy(
            health = nextHp,
            deaths = if (defeated) state.deaths + 1 else state.deaths,
            opponentEliminations = if (defeated) state.opponentEliminations + 1 else state.opponentEliminations,
            damageEventId = state.damageEventId + 1L,
            transientStatus = if (defeated) "Eliminated · Tap Respawn" else "Took 35 damage",
        )
    }

    val fireMockShot: () -> Unit = fire@{
        if (state.phase != MockPhase.ACTIVE || state.paused || state.health <= 0 || state.reloading) return@fire
        if (state.ammo <= 0) {
            state = state.copy(transientStatus = "Magazine empty · Reload")
            return@fire
        }
        val spent = state.copy(
            ammo = (state.ammo - 1).coerceAtLeast(0),
            acceptedShots = state.acceptedShots + 1,
        )
        state = spent
        if (state.targetLocked) {
            val nextOpponentHp = (spent.opponentHealth - 34).coerceAtLeast(0)
            val eliminated = nextOpponentHp == 0
            state = spent.copy(
                opponentHealth = if (eliminated) 100 else nextOpponentHp,
                eliminations = if (eliminated) spent.eliminations + 1 else spent.eliminations,
                opponentDeaths = if (eliminated) spent.opponentDeaths + 1 else spent.opponentDeaths,
                confirmedHits = spent.confirmedHits + 1,
                hitEventId = spent.hitEventId + 1L,
                transientStatus = if (eliminated) "Eliminated Player 2" else "Hit Player 2 (-34)",
            )
        }
    }

    if (isLightScreen) {
        AltRealityMenuTheme {
            MenuBackdrop(showArchitecturalArt = false) {
                when (state.phase) {
                    MockPhase.CONNECT -> MockConnectScreen(
                        onHost = {
                            state = state.copy(
                                phase = MockPhase.LOBBY,
                                isHost = true,
                                p2Joined = false,
                                incomingJoinRequest = true,
                                p1Ready = false,
                                p2Ready = true,
                            )
                        },
                        onJoinQr = {
                            state = state.copy(
                                phase = MockPhase.LOBBY,
                                isHost = false,
                                p2Joined = true,
                                incomingJoinRequest = false,
                                p1Ready = false,
                                p2Ready = true,
                            )
                        },
                        onInstantLobby = {
                            state = state.copy(
                                phase = MockPhase.LOBBY,
                                isHost = true,
                                p2Joined = true,
                                incomingJoinRequest = false,
                                p1Ready = true,
                                p2Ready = true,
                            )
                        },
                        onExit = onExit,
                    )

                    MockPhase.LOBBY -> MockLobbyScreen(
                        state = state,
                        onAdmit = {
                            state = state.copy(
                                p2Joined = true,
                                p2Ready = true,
                                incomingJoinRequest = false,
                            )
                        },
                        onDeny = {
                            state = state.copy(
                                p2Joined = false,
                                incomingJoinRequest = false,
                            )
                        },
                        onSimulateRequest = {
                            state = state.copy(incomingJoinRequest = true)
                        },
                        onSelectMode = { mode ->
                            state = state.copy(mode = mode)
                        },
                        onSelectDuration = { minutes ->
                            state = state.copy(durationMinutes = minutes, remainingSeconds = minutes * 60L)
                        },
                        onToggleReady = {
                            state = state.copy(p1Ready = !state.p1Ready)
                        },
                        onStartCalibration = {
                            state = state.copy(phase = MockPhase.CALIBRATION, targetLocked = false)
                        },
                        onExit = onExit,
                    )

                    MockPhase.RESULTS -> MockResultsScreen(
                        state = state,
                        onRematch = { state = state.resetForLobby() },
                        onExit = onExit,
                    )

                    else -> Unit
                }
            }
        }
    } else {
        AltRealityHudTheme {
            Box(Modifier.fillMaxSize()) {
                MockCameraBackdrop(
                    targetLocked = state.targetLocked,
                    damagePulseKey = state.damageEventId,
                )

                when (state.phase) {
                    MockPhase.CALIBRATION -> MockCalibrationScreen(
                        targetLocked = state.targetLocked,
                        onToggleLock = { state = state.copy(targetLocked = !state.targetLocked) },
                        onConfirm = {
                            state = state.copy(
                                phase = MockPhase.COUNTDOWN,
                                countdownSeconds = 3,
                            )
                        },
                        onSkipToMatch = {
                            state = state.copy(
                                phase = MockPhase.ACTIVE,
                                targetLocked = true,
                                remainingSeconds = state.durationMinutes * 60L,
                                transientStatus = null,
                            )
                        },
                        onExit = onExit,
                    )

                    MockPhase.COUNTDOWN, MockPhase.ACTIVE -> {
                        val countdown = state.phase == MockPhase.COUNTDOWN
                        if (!state.paused) WeaponLayer(
                            modifier = Modifier.fillMaxSize(),
                            gun = settings.gun,
                            mirrored = false,
                            reducedMotion = settings.reducedMotion,
                            volume = settings.volume,
                            haptics = settings.haptics,
                            shot = state.acceptedShots.toLong(),
                            hit = state.hitEventId,
                            damage = state.damageEventId,
                            reloadEnd = reloadEnd,
                            alive = state.health > 0,
                        )
                        MockRoundHud(
                            health = state.health,
                            ammo = state.ammo,
                            maxAmmo = state.maxAmmo,
                            eliminations = state.eliminations,
                            seconds = state.remainingSeconds,
                            status = when {
                                countdown -> "Starting in ${state.countdownSeconds}"
                                state.paused -> "Match paused"
                                state.health == 0 -> "Respawn ready"
                                state.reloading -> "Reloading"
                                else -> state.transientStatus
                            },
                            reloading = state.reloading,
                            targetLocked = state.targetLocked,
                            firingAllowed = !countdown && !state.paused && state.health > 0 && !state.reloading,
                            hitEvent = state.hitEventId,
                            countdownNumber = if (countdown) state.countdownSeconds else null,
                            paused = state.paused,
                            onFire = fireMockShot,
                            onReload = {
                                if (!state.reloading && state.ammo < state.maxAmmo) {
                                    state = state.copy(reloading = true, transientStatus = null)
                                }
                            },
                            onMenu = { menuOpen = true },
                            onMockHit = dealMockHit,
                            onMockDamage = takeMockDamage,
                            onMockRespawn = {
                                state = state.copy(
                                    health = 100,
                                    ammo = state.maxAmmo,
                                    reloading = false,
                                    transientStatus = "Respawned",
                                )
                            },
                            onMockPauseToggle = {
                                state = state.copy(
                                    paused = !state.paused,
                                    transientStatus = if (!state.paused) "Match paused" else "Resumed",
                                )
                            },
                            onMockToggleLock = {
                                state = state.copy(targetLocked = !state.targetLocked)
                            },
                            onMockEnd = {
                                state = state.copy(phase = MockPhase.RESULTS, paused = false)
                            },
                        )

                        if (menuOpen) {
                            AlertDialog(
                                onDismissRequest = { menuOpen = false },
                                containerColor = Color(0xFF1A1815),
                                titleContentColor = AltPalette.WarmOffWhite,
                                textContentColor = Color(0xFFC9C1B4),
                                shape = RoundedCornerShape(22.dp),
                                title = { Text("Match menu", style = MaterialTheme.typography.headlineSmall) },
                                text = { Text("Mock session runs locally on this device") },
                                confirmButton = {
                                    Button(
                                        onClick = { menuOpen = false },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = AltPalette.ChampagneGold,
                                            contentColor = AltPalette.SoftBlack,
                                        ),
                                        shape = RoundedCornerShape(999.dp),
                                    ) { Text("Return to match") }
                                },
                                dismissButton = {
                                    TextButton(onClick = {
                                        menuOpen = false
                                        onExit()
                                    }) { Text("Leave room", color = AltPalette.MutedRedDark) }
                                },
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun MockFlowStepBar(currentStep: Int, darkSurface: Boolean) {
    val steps = listOf("Connect", "Invite", "Ready", "Calibrate")
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        steps.forEachIndexed { index, label ->
            val step = index + 1
            val active = step == currentStep
            val completed = step < currentStep
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                active || completed -> AltPalette.ChampagneGold
                                darkSurface -> AltPalette.WarmOffWhite.copy(alpha = 0.25f)
                                else -> AltPalette.WarmBorder
                            }
                        )
                )
                Text(
                    "$step $label",
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        active && darkSurface -> AltPalette.WarmOffWhite
                        active -> AltPalette.SoftBlack
                        darkSurface -> AltPalette.WarmOffWhite.copy(alpha = 0.55f)
                        else -> AltPalette.SoftInkMuted.copy(alpha = 0.68f)
                    },
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun MockTopBar(
    backText: String,
    step: Int?,
    darkSurface: Boolean,
    trailingBadge: String? = null,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (darkSurface) {
            HudPill(padding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                TextButton(
                    onClick = onBack,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(backText, style = MaterialTheme.typography.labelMedium, color = AltPalette.WarmOffWhite)
                }
            }
        } else {
            BackLinkButton(text = backText, onClick = onBack)
        }

        if (step != null) {
            MockFlowStepBar(currentStep = step, darkSurface = darkSurface)
        } else if (trailingBadge != null) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = AltPalette.WarmElevated,
                border = BorderStroke(1.dp, AltPalette.WarmBorder),
            ) {
                Text(
                    trailingBadge,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                    color = AltPalette.SoftInkMuted,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun MockConnectScreen(
    onHost: () -> Unit,
    onJoinQr: () -> Unit,
    onInstantLobby: () -> Unit,
    onExit: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MockTopBar(
            backText = "Exit mock",
            step = 1,
            darkSurface = false,
            onBack = onExit,
        )

        Row(
            modifier = Modifier
                .widthIn(max = 700.dp)
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Host mock card
            Surface(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                shape = RoundedCornerShape(20.dp),
                color = AltPalette.WarmCard,
                border = BorderStroke(1.dp, AltPalette.WarmBorder),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            HostSignalIcon(color = AltPalette.ChampagneGold, size = 22.dp)
                            Text(
                                "Host a room",
                                style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp),
                                color = AltPalette.SoftBlack,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        Text(
                            "Walk through room creation and player admission",
                            style = MaterialTheme.typography.bodySmall,
                            color = AltPalette.SoftInkMuted,
                            maxLines = 2,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Button(
                            onClick = onHost,
                            colors = primaryPillColors(),
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                        ) {
                            Text("Host mock room", style = MaterialTheme.typography.labelLarge)
                        }
                        Text(
                            "Skip straight to ready lobby",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = AltPalette.SoftInkMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onInstantLobby)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // Join mock card
            Surface(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                shape = RoundedCornerShape(20.dp),
                color = AltPalette.WarmCard,
                border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.72f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            QrFrameIcon(color = AltPalette.ChampagneGold, size = 22.dp)
                            Text(
                                "Join a room",
                                style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp),
                                color = AltPalette.SoftBlack,
                            )
                        }
                        Text(
                            "Simulate scanning a host invitation QR code",
                            style = MaterialTheme.typography.bodySmall,
                            color = AltPalette.SoftInkMuted,
                            maxLines = 2,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Button(
                            onClick = onJoinQr,
                            colors = primaryPillColors(),
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                        ) {
                            Text("Simulate QR scan", style = MaterialTheme.typography.labelLarge)
                        }
                        Text(
                            "Mock code ALT-482 ready",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = AltPalette.SoftInkMuted,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = AltPalette.WarmCard,
            border = BorderStroke(1.dp, AltPalette.WarmBorder),
        ) {
            Text(
                "Debug mock flow · No second phone, Wi-Fi, or camera required",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = AltPalette.SoftInkMuted,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MockLobbyScreen(
    state: MockMatchState,
    onAdmit: () -> Unit,
    onDeny: () -> Unit,
    onSimulateRequest: () -> Unit,
    onSelectMode: (MockMode) -> Unit,
    onSelectDuration: (Int) -> Unit,
    onToggleReady: () -> Unit,
    onStartCalibration: () -> Unit,
    onExit: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MockTopBar(
            backText = "Leave room",
            step = if (state.p2Joined) 3 else 2,
            darkSurface = false,
            onBack = onExit,
        )

        Surface(
            modifier = Modifier
                .widthIn(max = 700.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = AltPalette.WarmCard,
            border = BorderStroke(1.dp, AltPalette.WarmBorder),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header line: Lobby + Room code + Player count
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Lobby",
                            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp),
                            color = AltPalette.SoftBlack,
                            modifier = Modifier.semantics { heading() },
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = AltPalette.WarmElevated,
                        ) {
                            Text(
                                "Code ${state.roomCode}",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = AltPalette.SoftBlack,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Text(
                        "${state.activePlayerCount}/${if (state.mode == MockMode.DUEL) 2 else 4} players · ${if (state.isHost) "Host" else "Guest"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AltPalette.SoftInkMuted,
                    )
                }

                // Compact 2-column body so everything fits cleanly with zero scroll
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    // Left: Roster & incoming join request
                    Column(
                        modifier = Modifier.weight(1.15f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MockRosterRow(
                            label = "Player 1 (You)",
                            badge = if (state.mode == MockMode.TEAMS) "Team 1" else null,
                            ready = state.p1Ready,
                        )
                        if (state.p2Joined) {
                            MockRosterRow(
                                label = "Player 2 (Mock)",
                                badge = if (state.mode == MockMode.TEAMS) "Team 2" else null,
                                ready = state.p2Ready,
                            )
                            if (state.mode != MockMode.DUEL) {
                                Text(
                                    "+ Players 3 & 4 simulated automatically",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    color = AltPalette.SoftInkMuted,
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                        } else if (state.incomingJoinRequest) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = AltPalette.WarmElevated,
                                border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.65f)),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "Join request #104",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AltPalette.SoftBlack,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(
                                            onClick = onAdmit,
                                            colors = primaryPillColors(),
                                            shape = RoundedCornerShape(999.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                            modifier = Modifier.height(28.dp),
                                        ) {
                                            Text("Admit", fontSize = 11.sp)
                                        }
                                        OutlinedButton(
                                            onClick = onDeny,
                                            shape = RoundedCornerShape(999.dp),
                                            border = BorderStroke(1.dp, AltPalette.WarmBorder),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                            modifier = Modifier.height(28.dp),
                                        ) {
                                            Text("Deny", fontSize = 11.sp, color = AltPalette.SoftInkMuted)
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Waiting for Player 2",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AltPalette.SoftInkMuted,
                                )
                                OutlinedButton(
                                    onClick = onSimulateRequest,
                                    shape = RoundedCornerShape(999.dp),
                                    border = BorderStroke(1.dp, AltPalette.ChampagneGold),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    modifier = Modifier.height(28.dp),
                                ) {
                                    Text("Simulate request", fontSize = 11.sp, color = AltPalette.SoftBlack)
                                }
                            }
                        }
                    }

                    // Right: Mode & Duration chips
                    Column(
                        modifier = Modifier.weight(0.85f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Mode",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = AltPalette.SoftInkMuted,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (mode in MockMode.values()) {
                                    MockPillChip(
                                        text = mode.label,
                                        selected = state.mode == mode,
                                        onClick = { onSelectMode(mode) },
                                    )
                                }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Duration",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = AltPalette.SoftInkMuted,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (minutes in listOf(3, 5, 10)) {
                                    MockPillChip(
                                        text = "$minutes min",
                                        selected = state.durationMinutes == minutes,
                                        onClick = { onSelectDuration(minutes) },
                                    )
                                }
                            }
                        }
                    }
                }

                // Bottom action row
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onToggleReady,
                        colors = primaryPillColors(),
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text(if (state.p1Ready) "Cancel ready" else "Ready", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = onStartCalibration,
                        enabled = state.canStartCalibration,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(
                            1.dp,
                            if (state.canStartCalibration) AltPalette.ChampagneGold else AltPalette.WarmBorder,
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text(
                            "Start calibration",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (state.canStartCalibration) AltPalette.SoftBlack else AltPalette.SoftInkMuted,
                        )
                    }
                    state.startDisabledHint?.let { hint ->
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = AltPalette.SoftInkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MockRosterRow(label: String, badge: String?, ready: Boolean) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AltPalette.WarmOffWhite,
        border = BorderStroke(1.dp, AltPalette.WarmBorder),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (ready) AltPalette.ChampagneGold else AltPalette.WarmBorder)
                )
                Text(label, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = AltPalette.SoftBlack)
                if (badge != null) {
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                        color = AltPalette.SoftInkMuted,
                    )
                }
            }
            Text(
                if (ready) "Ready" else "Not ready",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                color = if (ready) AltPalette.SoftBlack else AltPalette.SoftInkMuted,
            )
        }
    }
}

@Composable
private fun MockPillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(shape)
            .background(if (selected) AltPalette.SoftBlack else AltPalette.WarmOffWhite)
            .border(1.dp, if (selected) AltPalette.SoftBlack else AltPalette.WarmBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = if (selected) AltPalette.WarmOffWhite else AltPalette.SoftBlack,
            maxLines = 1,
        )
    }
}

@Composable
private fun MockCameraBackdrop(
    targetLocked: Boolean,
    damagePulseKey: Long,
) {
    var flashDamage by remember { mutableStateOf(false) }
    LaunchedEffect(damagePulseKey) {
        if (damagePulseKey > 0L) {
            flashDamage = true
            delay(180L)
            flashDamage = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF1B1916), Color(0xFF0E0D0B), AltPalette.SoftBlack),
                    center = Offset(size.width * 0.5f, size.height * 0.48f),
                    radius = size.maxDimension * 0.68f,
                )
            )
            // Faint camera grid framing lines
            val gridColor = AltPalette.WarmOffWhite.copy(alpha = 0.055f)
            val sw = 1.dp.toPx()
            for (frac in listOf(0.33f, 0.66f)) {
                drawLine(gridColor, Offset(size.width * frac, 0f), Offset(size.width * frac, size.height), sw)
                drawLine(gridColor, Offset(0f, size.height * frac), Offset(size.width, size.height * frac), sw)
            }
            // Subtle simulated silhouette circle when target lock is toggled on
            if (targetLocked) {
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                drawCircle(
                    color = AltPalette.ChampagneGold.copy(alpha = 0.14f),
                    radius = 52.dp.toPx(),
                    center = c,
                )
                drawCircle(
                    color = AltPalette.ChampagneGold.copy(alpha = 0.35f),
                    radius = 16.dp.toPx(),
                    center = c.copy(y = c.y - 24.dp.toPx()),
                )
            }
            if (flashDamage) {
                drawRect(color = AltPalette.MutedRedDark.copy(alpha = 0.24f))
            }
        }
    }
}

@Composable
private fun MockCalibrationScreen(
    targetLocked: Boolean,
    onToggleLock: () -> Unit,
    onConfirm: () -> Unit,
    onSkipToMatch: () -> Unit,
    onExit: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        // Calibration crosshair
        Canvas(Modifier.fillMaxSize()) {
            val span = 12.dp.toPx()
            val gap = 4.dp.toPx()
            val color = if (targetLocked) AltPalette.ChampagneGold else AltPalette.WarmOffWhite
            val stroke = 1.8.dp.toPx()
            val c = this.center
            drawLine(color, Offset(c.x - span, c.y), Offset(c.x - gap, c.y), stroke, StrokeCap.Round)
            drawLine(color, Offset(c.x + gap, c.y), Offset(c.x + span, c.y), stroke, StrokeCap.Round)
            drawLine(color, Offset(c.x, c.y - span), Offset(c.x, c.y - gap), stroke, StrokeCap.Round)
            drawLine(color, Offset(c.x, c.y + gap), Offset(c.x, c.y + span), stroke, StrokeCap.Round)
        }

        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.align(Alignment.TopStart),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HudPill(padding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    TextButton(
                        onClick = onExit,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Text("Leave room", style = MaterialTheme.typography.labelMedium, color = AltPalette.WarmOffWhite)
                    }
                }
                HudPill(padding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    Text("MOCK CAM", style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp), color = AltPalette.ChampagneGold)
                }
            }

            HudPill(
                modifier = Modifier.align(Alignment.BottomStart),
                padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                MockFlowStepBar(currentStep = 4, darkSurface = true)
            }

            // Right dark frosted floating calibration panel
            Surface(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(264.dp),
                shape = RoundedCornerShape(20.dp),
                color = AltPalette.HudSurfaceStrong,
                border = BorderStroke(1.dp, AltPalette.HudBorder),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text(
                        "Calibrate",
                        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 21.sp),
                        color = AltPalette.WarmOffWhite,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        if (targetLocked) "Target locked · Ready to confirm"
                        else "Simulate aiming at Player 2 to unlock",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (targetLocked) AltPalette.ChampagneGold else Color(0xFFC9C1B4),
                        maxLines = 2,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1F1C18))
                            .clickable(onClick = onToggleLock)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Simulate target lock",
                            style = MaterialTheme.typography.labelMedium,
                            color = AltPalette.WarmOffWhite,
                        )
                        Switch(
                            checked = targetLocked,
                            onCheckedChange = { onToggleLock() },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = AltPalette.SoftBlack,
                                checkedTrackColor = AltPalette.ChampagneGold,
                                uncheckedThumbColor = AltPalette.WarmOffWhite,
                                uncheckedTrackColor = Color(0xFF3A352E),
                            ),
                        )
                    }

                    Button(
                        onClick = onConfirm,
                        enabled = targetLocked,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AltPalette.ChampagneGold,
                            contentColor = AltPalette.SoftBlack,
                            disabledContainerColor = Color(0xFF302C26),
                            disabledContentColor = Color(0xFF8C857A),
                        ),
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                    ) {
                        Text("Confirm calibration", style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedButton(
                        onClick = onSkipToMatch,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, AltPalette.HudBorderSubtle),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.fillMaxWidth().height(34.dp),
                    ) {
                        Text("Skip to match", style = MaterialTheme.typography.labelMedium, color = AltPalette.WarmOffWhite)
                    }
                }
            }
        }
    }
}

@Composable
private fun MockRoundHud(
    health: Int,
    ammo: Int,
    maxAmmo: Int,
    eliminations: Int,
    seconds: Long,
    status: String?,
    reloading: Boolean,
    targetLocked: Boolean,
    firingAllowed: Boolean,
    hitEvent: Long,
    countdownNumber: Int?,
    paused: Boolean,
    onFire: () -> Unit,
    onReload: () -> Unit,
    onMenu: () -> Unit,
    onMockHit: () -> Unit,
    onMockDamage: () -> Unit,
    onMockRespawn: () -> Unit,
    onMockPauseToggle: () -> Unit,
    onMockToggleLock: () -> Unit,
    onMockEnd: () -> Unit,
) {
    var held by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }

    LaunchedEffect(hitEvent) {
        confirmed = false
        if (hitEvent > 0L) {
            confirmed = true
            delay(180L)
            confirmed = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Minimal editorial crosshair matching RoundHud
        Canvas(Modifier.fillMaxSize()) {
            val lineColor = if (targetLocked) AltPalette.ChampagneGold else AltPalette.WarmOffWhite
            val bracketColor = if (targetLocked) AltPalette.ChampagneGold else AltPalette.ChampagneGold.copy(alpha = 0.48f)
            val width = 1.8.dp.toPx()
            val span = 12.dp.toPx()
            val gap = 4.5.dp.toPx()
            drawLine(lineColor, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), width, StrokeCap.Round)
            drawLine(lineColor, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), width, StrokeCap.Round)
            drawLine(lineColor, Offset(center.x, center.y - span), Offset(center.x, center.y - gap), width, StrokeCap.Round)
            drawLine(lineColor, Offset(center.x, center.y + gap), Offset(center.x, center.y + span), width, StrokeCap.Round)
            drawCircle(lineColor, radius = 1.6.dp.toPx(), center = center)

            val boxR = 22.dp.toPx()
            val seg = 7.dp.toPx()
            val bs = 1.3.dp.toPx()
            drawLine(bracketColor, Offset(center.x - boxR, center.y - boxR), Offset(center.x - boxR + seg, center.y - boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x - boxR, center.y - boxR), Offset(center.x - boxR, center.y - boxR + seg), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y - boxR), Offset(center.x + boxR - seg, center.y - boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y - boxR), Offset(center.x + boxR, center.y - boxR + seg), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x - boxR, center.y + boxR), Offset(center.x - boxR + seg, center.y + boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x - boxR, center.y + boxR), Offset(center.x - boxR, center.y + boxR - seg), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y + boxR), Offset(center.x + boxR - seg, center.y + boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y + boxR), Offset(center.x + boxR, center.y + boxR - seg), bs, StrokeCap.Round)

            if (confirmed) {
                val hs = 10.dp.toPx()
                val hg = 4.dp.toPx()
                drawLine(AltPalette.ChampagneGold, Offset(center.x - hs, center.y - hs), Offset(center.x - hg, center.y - hg), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(AltPalette.ChampagneGold, Offset(center.x + hg, center.y + hg), Offset(center.x + hs, center.y + hs), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(AltPalette.ChampagneGold, Offset(center.x + hs, center.y - hs), Offset(center.x + hg, center.y - hg), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(AltPalette.ChampagneGold, Offset(center.x - hg, center.y + hg), Offset(center.x - hs, center.y + hs), 2.2.dp.toPx(), StrokeCap.Round)
            }
        }

        // Countdown number overlay
        if (countdownNumber != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(86.dp)
                    .clip(CircleShape)
                    .background(AltPalette.HudSurfaceStrong)
                    .border(1.5.dp, AltPalette.ChampagneGold, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "$countdownNumber",
                    style = MaterialTheme.typography.displayMedium.copy(fontSize = 46.sp),
                    color = AltPalette.ChampagneGold,
                )
            }
        }

        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 14.dp, vertical = 10.dp)) {
            // Top-left: Health pill
            HudPill(
                modifier = Modifier.align(Alignment.TopStart),
                accentBorder = true,
                padding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeartLineIcon(
                        color = if (health <= 30) AltPalette.MutedRedDark else AltPalette.ChampagneGold,
                        size = 18.dp,
                    )
                    Text(
                        "$health",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                        color = if (health <= 30) AltPalette.MutedRedDark else AltPalette.WarmOffWhite,
                    )
                }
            }

            // Top-center: Match timer + subtle mock control strip
            Column(
                modifier = Modifier.align(Alignment.TopCenter),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HudPill(padding = PaddingValues(horizontal = 16.dp, vertical = 7.dp)) {
                    Text(
                        "%d:%02d".format(seconds / 60, seconds % 60),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                        color = AltPalette.WarmOffWhite,
                    )
                }
                if (countdownNumber == null) {
                    HudPill(
                        padding = PaddingValues(horizontal = 6.dp, vertical = 3.dp),
                        accentBorder = false,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MockStripChip(
                                label = if (targetLocked) "Lock on" else "Lock off",
                                active = targetLocked,
                                onClick = onMockToggleLock,
                            )
                            MockStripChip(label = "Hit", onClick = onMockHit)
                            MockStripChip(label = "Damage", onClick = onMockDamage)
                            MockStripChip(label = "Respawn", onClick = onMockRespawn)
                            MockStripChip(
                                label = if (paused) "Resume" else "Pause",
                                active = paused,
                                onClick = onMockPauseToggle,
                            )
                            MockStripChip(label = "End", accent = true, onClick = onMockEnd)
                        }
                    }
                }
            }

            // Top-right: Eliminations pill + Menu button
            Row(
                modifier = Modifier.align(Alignment.TopEnd),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HudPill(padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        "$eliminations",
                        style = MaterialTheme.typography.labelLarge,
                        color = AltPalette.ChampagneGold,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(AltPalette.HudSurface.copy(alpha = 0.55f))
                        .border(1.dp, AltPalette.HudBorderSubtle.copy(alpha = 0.25f), CircleShape)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Match menu"
                            onClick { onMenu(); true }
                        }
                        .pointerInput(Unit) { detectTapGestures { onMenu() } },
                    contentAlignment = Alignment.Center,
                ) {
                    MenuLinesIcon(color = AltPalette.WarmOffWhite.copy(alpha = 0.85f), size = 15.dp)
                }
            }

            // Transient status pill
            status?.let {
                HudPill(
                    modifier = Modifier.align(Alignment.Center).padding(top = 112.dp),
                    strong = true,
                    accentBorder = true,
                    padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = AltPalette.WarmOffWhite)
                }
            }

            // Bottom-left: Ammo pill with progress bar (/ 25f)
            HudPill(
                modifier = Modifier.align(Alignment.BottomStart),
                padding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        if (reloading) "Reloading" else "$ammo",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                        color = AltPalette.WarmOffWhite,
                    )
                    Box(
                        Modifier
                            .width(66.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(AltPalette.WarmOffWhite.copy(alpha = 0.22f))
                    ) {
                        val fraction = (ammo / maxAmmo.toFloat()).coerceIn(0f, 1f)
                        if (!reloading) {
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(fraction)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (ammo == 0) AltPalette.MutedRedDark else AltPalette.WarmOffWhite)
                            )
                        }
                    }
                }
            }

            // Bottom-right: Reload & Fire buttons
            Row(
                modifier = Modifier.align(Alignment.BottomEnd),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val reloadEnabled = countdownNumber == null && !paused && health > 0 && !reloading
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(AltPalette.HudSurface.copy(alpha = if (reloadEnabled) 0.78f else 0.42f))
                        .border(1.dp, if (reloadEnabled) AltPalette.HudBorderSubtle else Color.Transparent, CircleShape)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Reload"
                            if (reloadEnabled) onClick { onReload(); true }
                        }
                        .pointerInput(reloadEnabled) {
                            if (reloadEnabled) detectTapGestures { onReload() }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    ReloadLineIcon(
                        color = AltPalette.WarmOffWhite.copy(alpha = if (reloadEnabled) 1f else 0.4f),
                        size = 21.dp,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                !firingAllowed -> AltPalette.HudSurface.copy(alpha = 0.42f)
                                held -> AltPalette.MutedRedDark.copy(alpha = 0.68f)
                                else -> AltPalette.HudSurfaceStrong
                            }
                        )
                        .border(
                            width = 1.6.dp,
                            color = when {
                                !firingAllowed -> AltPalette.WarmOffWhite.copy(alpha = 0.16f)
                                held -> AltPalette.MutedRedDark
                                else -> AltPalette.ChampagneGold
                            },
                            shape = CircleShape,
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = "Fire"
                            if (firingAllowed) onClick { onFire(); true }
                        }
                        .pointerInput(firingAllowed) {
                            if (firingAllowed) detectTapGestures(onPress = {
                                onFire()
                                held = true
                                try { tryAwaitRelease() } finally { held = false }
                            })
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    FireReticleIcon(
                        color = AltPalette.WarmOffWhite.copy(alpha = if (firingAllowed) 1f else 0.35f),
                        size = 34.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun MockStripChip(
    label: String,
    active: Boolean = false,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(24.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(
                when {
                    accent -> AltPalette.ChampagneGold
                    active -> AltPalette.ChampagneGoldSoft
                    else -> Color(0xFF211E1A)
                }
            )
            .border(
                width = 0.8.dp,
                color = when {
                    accent || active -> AltPalette.ChampagneGold
                    else -> AltPalette.HudBorderSubtle
                },
                shape = RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
            color = if (accent) AltPalette.SoftBlack else AltPalette.WarmOffWhite,
            maxLines = 1,
        )
    }
}

@Composable
private fun MockResultsScreen(
    state: MockMatchState,
    onRematch: () -> Unit,
    onExit: () -> Unit,
) {
    val standings = state.buildStandings()
    val isTeams = state.mode == MockMode.TEAMS
    val team1Score = standings.filter { it.team == 1 }.sumOf { it.eliminations }
    val team2Score = standings.filter { it.team == 2 }.sumOf { it.eliminations }
    val bannerTitle = if (isTeams) {
        when {
            team1Score > team2Score -> "Team 1 wins"
            team2Score > team1Score -> "Team 2 wins"
            else -> "Draw"
        }
    } else {
        val topElims = standings.maxOf { it.eliminations }
        val leaders = standings.filter { it.eliminations == topElims }
        if (leaders.size == 1) "Player ${leaders.first().slot} wins" else "Draw"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MockTopBar(
            backText = "Exit mock",
            step = null,
            darkSurface = false,
            trailingBadge = "${state.mode.label} · ${state.durationMinutes} min",
            onBack = onExit,
        )

        Surface(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = AltPalette.WarmCard,
            border = BorderStroke(1.dp, AltPalette.WarmBorder),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "Results",
                            style = MaterialTheme.typography.labelMedium,
                            color = AltPalette.SoftInkMuted,
                        )
                        Text(
                            bannerTitle,
                            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 23.sp),
                            color = AltPalette.SoftBlack,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    if (isTeams) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = AltPalette.WarmElevated,
                            border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.65f)),
                        ) {
                            Text(
                                "Team 1: $team1Score · Team 2: $team2Score",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = AltPalette.SoftBlack,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            )
                        }
                    }
                }

                // Compact standings table
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, AltPalette.WarmBorder, RoundedCornerShape(12.dp)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(AltPalette.WarmElevated)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text("Player", style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp), color = AltPalette.SoftInkMuted, modifier = Modifier.weight(1.9f))
                        Text("Elims", style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp), color = AltPalette.SoftInkMuted, textAlign = TextAlign.End, modifier = Modifier.weight(0.7f))
                        Text("Deaths", style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp), color = AltPalette.SoftInkMuted, textAlign = TextAlign.End, modifier = Modifier.weight(0.7f))
                        Text("Accuracy", style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp), color = AltPalette.SoftInkMuted, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                    }
                    standings.forEach { entry ->
                        val acc = if (entry.shots == 0) 0 else entry.hits * 100 / entry.shots
                        val rowText = if (isTeams) "${entry.label} · T${entry.team}" else entry.label
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (entry.slot == 1) AltPalette.ChampagneGoldSoft else AltPalette.WarmCard)
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                rowText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = if (entry.slot == 1) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = AltPalette.SoftBlack,
                                modifier = Modifier.weight(1.9f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text("${entry.eliminations}", style = MaterialTheme.typography.bodySmall, color = AltPalette.SoftBlack, textAlign = TextAlign.End, modifier = Modifier.weight(0.7f))
                            Text("${entry.deaths}", style = MaterialTheme.typography.bodySmall, color = AltPalette.SoftInkMuted, textAlign = TextAlign.End, modifier = Modifier.weight(0.7f))
                            Text("$acc%", style = MaterialTheme.typography.bodySmall, color = AltPalette.SoftInkMuted, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
                        }
                    }
                }

                // Bottom actions
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onRematch,
                        colors = primaryPillColors(),
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text("Rematch", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = onExit,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, AltPalette.WarmBorder),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text("Exit mock", style = MaterialTheme.typography.labelLarge, color = AltPalette.SoftBlack)
                    }
                }
            }
        }
    }
}
