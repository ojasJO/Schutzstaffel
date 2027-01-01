package dev.cameramatch.core

enum class Mode { DUEL, FREE_FOR_ALL, TEAM }
enum class Hosting { LAN, DEDICATED }
enum class Phase { LOBBY, CALIBRATION, COUNTDOWN, ACTIVE, RESULTS, CLOSED, ABORTED }

data class Rules(val mode: Mode = Mode.DUEL, val durationMs: Long = 300_000) {
    init {
        require(durationMs in setOf(180_000L, 300_000L, 600_000L))
    }

    internal val capacity: Int get() = if (mode == Mode.DUEL) 2 else 8
}

data class PlayerState(
    val slot: Int,
    val team: Int? = null,
    val lifeId: Long = 1,
    val hp: Int = 100,
    val ammo: Int = 25,
    val nextFireAt: Long = 0,
    val reloadUntil: Long? = null,
    val respawnAt: Long? = null,
    val protectedUntil: Long? = null,
    val connected: Boolean = true,
    val reservedUntil: Long? = null,
    val departed: Boolean = false,
    val ready: Boolean = false,
    val calibrated: Boolean = false,
    val duelPauseUsed: Boolean = false,
    val eliminations: Int = 0,
    val deaths: Int = 0,
    val acceptedShots: Int = 0,
    val confirmedHits: Int = 0,
    val weapon: WeaponSpec = WeaponSpec.RIFLE,
    val grenades: Int = GrenadeSpec.PER_LIFE,
    val grenade: LiveGrenade? = null,
    val flashedUntil: Long? = null,
)

data class RoomState(
    val rules: Rules = Rules(),
    val hosting: Hosting = Hosting.LAN,
    val matchId: Long = 1,
    val revision: Long = 0,
    val lastEventId: Long = 0,
    val phase: Phase = Phase.LOBBY,
    val players: Map<Int, PlayerState> = emptyMap(),
    val ownerSlot: Int? = null,
    val rosterRevision: Long = 0,
    val calibrationStage: Int = 0,
    val startAt: Long? = null,
    val endsAt: Long? = null,
    val pausedAt: Long? = null,
    val hostSuspendedUntil: Long? = null,
    val lastAdvancedMs: Long = 0,
    val endReason: EndReason? = null,
    val smokeUntil: Long? = null,
) {
    val teamScores: Map<Int, Int>
        get() = players.values.filter { it.team != null }.groupBy { checkNotNull(it.team) }
            .mapValues { (_, members) -> members.sumOf { it.eliminations } }

    /** Team IDs in team matches, player slots in individual matches. Equal leaders share a draw. */
    val leaders: List<Int>
        get() {
            val scores = if (rules.mode == Mode.TEAM) teamScores else players.mapValues { it.value.eliminations }
            val high = scores.values.maxOrNull() ?: return emptyList()
            return scores.filterValues { it == high }.keys.sorted()
        }

    val calibrationSubject: Int?
        get() = players.keys.sorted().getOrNull(calibrationStage - 1)
}

sealed interface RoomInput {
    data class Join(val slot: Int) : RoomInput
    data class Disconnect(val slot: Int) : RoomInput
    data class Resume(val slot: Int) : RoomInput
    data class Leave(val slot: Int) : RoomInput
    data class Action(val slot: Int, val command: Command) : RoomInput
    data object HostSuspended : RoomInput
    data object HostResumed : RoomInput
    data object Shutdown : RoomInput
    data object Tick : RoomInput
}

sealed interface Command {
    data class Ready(val rosterRevision: Long, val ready: Boolean) : Command
    data class CalibrationStatus(val rosterRevision: Long, val stage: Int, val ready: Boolean) : Command
    data class Configure(val rules: Rules, val teams: Map<Int, Int> = emptyMap()) : Command
    data object Start : Command
    data object Rematch : Command
    data class Shot(val shooterLifeId: Long, val target: Target? = null) : Command
    data class Reload(val shooterLifeId: Long) : Command
    data class SelectWeapon(val weapon: WeaponSpec) : Command
    data class ThrowGrenade(val throwerLifeId: Long, val grenade: GrenadeSpec) : Command
    /** Whom the thrower's camera saw when the grenade went off. */
    data class GrenadeReport(val throwerLifeId: Long, val target: Target? = null) : Command
}

data class Target(val slot: Int, val lifeId: Long)

enum class Reason {
    OK, WRONG_PHASE, INVALID_SLOT, ROOM_FULL, NOT_CONNECTED, NOT_OWNER, STALE_ROSTER,
    STALE_CALIBRATION, ROSTER_NOT_READY, INVALID_TEAMS, PAUSED, STALE_LIFE, ELIMINATED,
    RELOADING, EMPTY, TOO_EARLY, MAGAZINE_FULL, RESERVATION_EXPIRED, NO_GRENADE, FLASHED,
}

enum class EventKind {
    LOBBY_CHANGED, CALIBRATION_STAGE, MATCH_START, ACTIVE, DAMAGE, ELIMINATED, RESPAWNED,
    MATCH_END, ABORTED, PAUSED, RESUMED, DISCONNECTED, DEPARTED, OWNER_CHANGED, CLOSED,
}

enum class EndReason { TIME_LIMIT, INSUFFICIENT_PLAYERS, RECOVERY_FAILED, HOST_LOST }

data class Reply(
    val accepted: Boolean,
    val reason: Reason,
    val ammo: Int? = null,
    val nextFireAt: Long? = null,
)

data class GameEvent(
    val id: Long,
    val kind: EventKind,
    val atMs: Long,
    val slot: Int? = null,
    val targetSlot: Int? = null,
    val lifeId: Long? = null,
    val value: Int? = null,
    val endReason: EndReason? = null,
    val damage: Int? = null,
    /** Set when a grenade and not a gun caused this. */
    val grenade: GrenadeSpec? = null,
)

data class Transition(val state: RoomState, val reply: Reply?, val events: List<GameEvent>)
