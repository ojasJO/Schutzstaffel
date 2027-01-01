package dev.cameramatch.transport

import dev.cameramatch.authority.CommandGuardRejection
import dev.cameramatch.authority.CommandResponse
import dev.cameramatch.authority.CommandStatus
import dev.cameramatch.core.EventKind
import dev.cameramatch.core.GameEvent
import dev.cameramatch.core.Mode
import dev.cameramatch.core.Phase
import dev.cameramatch.core.Reason
import dev.cameramatch.core.RoomState
import dev.cameramatch.protocol.*

internal fun envelope() = ServerEnvelope.newBuilder().setMajor(ProtocolVersion.MAJOR).setMinor(ProtocolVersion.MINOR)

internal fun Mode.wire(): MatchMode = when (this) {
    Mode.DUEL -> MatchMode.MATCH_MODE_DUEL
    Mode.FREE_FOR_ALL -> MatchMode.MATCH_MODE_FREE_FOR_ALL
    Mode.TEAM -> MatchMode.MATCH_MODE_TEAMS
}

internal fun dev.cameramatch.core.Rules.wire(): Rules = Rules.newBuilder()
    .setMode(mode.wire()).setDurationMs(durationMs.toInt()).build()

internal fun QualifiedGroup.wire(): GroupCapability = GroupCapability.newBuilder()
    .setMode(mode.wire()).setPlayerCount(playerCount).build()

internal fun Rules.core(): dev.cameramatch.core.Rules? {
    val mode = when (mode) {
        MatchMode.MATCH_MODE_DUEL -> Mode.DUEL
        MatchMode.MATCH_MODE_FREE_FOR_ALL -> Mode.FREE_FOR_ALL
        MatchMode.MATCH_MODE_TEAMS -> Mode.TEAM
        else -> return null
    }
    return runCatching { dev.cameramatch.core.Rules(mode, durationMs.toLong()) }.getOrNull()
}

private fun Phase.wire(): RoomPhase = RoomPhase.valueOf("ROOM_PHASE_$name")

internal fun WeaponType.core(): dev.cameramatch.core.WeaponSpec? = when (this) {
    WeaponType.WEAPON_TYPE_RIFLE -> dev.cameramatch.core.WeaponSpec.RIFLE
    WeaponType.WEAPON_TYPE_CARBINE -> dev.cameramatch.core.WeaponSpec.CARBINE
    WeaponType.WEAPON_TYPE_SMG -> dev.cameramatch.core.WeaponSpec.SMG
    WeaponType.WEAPON_TYPE_PISTOL -> dev.cameramatch.core.WeaponSpec.PISTOL
    WeaponType.WEAPON_TYPE_REVOLVER -> dev.cameramatch.core.WeaponSpec.REVOLVER
    WeaponType.WEAPON_TYPE_SHOTGUN -> dev.cameramatch.core.WeaponSpec.SHOTGUN
    WeaponType.WEAPON_TYPE_SNIPER -> dev.cameramatch.core.WeaponSpec.SNIPER
    WeaponType.WEAPON_TYPE_UNSPECIFIED, WeaponType.UNRECOGNIZED -> null
}

private fun dev.cameramatch.core.WeaponSpec.wire(): WeaponType = WeaponType.valueOf("WEAPON_TYPE_$name")

internal fun GrenadeType.core(): dev.cameramatch.core.GrenadeSpec? = when (this) {
    GrenadeType.GRENADE_TYPE_FRAG -> dev.cameramatch.core.GrenadeSpec.FRAG
    GrenadeType.GRENADE_TYPE_FLASH -> dev.cameramatch.core.GrenadeSpec.FLASH
    GrenadeType.GRENADE_TYPE_SMOKE -> dev.cameramatch.core.GrenadeSpec.SMOKE
    GrenadeType.GRENADE_TYPE_UNSPECIFIED, GrenadeType.UNRECOGNIZED -> null
}

private fun dev.cameramatch.core.GrenadeSpec.wire(): GrenadeType = GrenadeType.valueOf("GRENADE_TYPE_$name")

private fun dev.cameramatch.core.PlayerState.wire(): PlayerState = PlayerState.newBuilder()
    .setSlot(slot).setLifeId(lifeId).setHealth(hp).setAmmo(ammo).setNextFireAtMs(nextFireAt)
    .setConnected(connected).setReady(ready).setEliminations(eliminations).setDeaths(deaths)
    .setAcceptedShots(acceptedShots).setConfirmedHits(confirmedHits).setDeparted(departed).setCalibrated(calibrated)
    .setWeapon(weapon.wire()).setGrenades(grenades)
    .also { builder ->
        team?.let(builder::setTeam)
        reloadUntil?.let(builder::setReloadUntilMs)
        respawnAt?.let(builder::setRespawnAtMs)
        protectedUntil?.let(builder::setProtectedUntilMs)
        reservedUntil?.let(builder::setReservedUntilMs)
        grenade?.let { builder.setLiveGrenade(it.spec.wire()).setGrenadeExplodesAtMs(it.explodesAt) }
        flashedUntil?.let(builder::setFlashedUntilMs)
    }.build()

private fun RoomState.wireScores() = teamScores.toSortedMap().map { (team, score) ->
    TeamScore.newBuilder().setTeam(team).setEliminations(score).build()
}

internal fun RoomState.wireSnapshot(lastProcessed: Long): ServerEnvelope = envelope().setSnapshot(
    Snapshot.newBuilder().setRevision(revision).setLastProcessedSequence(lastProcessed).setLastEvent(lastEventId)
        .setPhase(phase.wire()).setMatchId(matchId.toString()).setRosterRevision(rosterRevision)
        .setOwnerSlot(ownerSlot ?: 0).setRules(rules.wire())
        .addAllPlayers(players.toSortedMap().values.map { it.wire() }).addAllTeamScores(wireScores())
        .setCalibrationStage(calibrationStage)
        .also { builder ->
            startAt?.let(builder::setStartsAtMs)
            endsAt?.let(builder::setEndsAtMs)
            pausedAt?.let(builder::setPausedAtMs)
            calibrationSubject?.let(builder::setCalibrationSubject)
            smokeUntil?.let(builder::setSmokeUntilMs)
        },
).build()

internal fun CommandResponse.wire(state: RoomState, slot: Int): ServerEnvelope {
    val player = state.players[slot]
    val reason = when (status) {
        CommandStatus.INVALID_SESSION -> RejectionReason.REJECTION_REASON_UNAUTHENTICATED
        CommandStatus.STALE_MATCH -> RejectionReason.REJECTION_REASON_WRONG_MATCH
        CommandStatus.INVALID_SEQUENCE, CommandStatus.FORGOTTEN_SEQUENCE -> RejectionReason.REJECTION_REASON_OUT_OF_ORDER
        CommandStatus.PROCESSED -> when (guardRejection) {
            CommandGuardRejection.GROUP_UNQUALIFIED -> RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED
            null -> when (reply?.reason) {
                Reason.OK -> RejectionReason.REJECTION_REASON_UNSPECIFIED
                Reason.WRONG_PHASE, Reason.PAUSED -> RejectionReason.REJECTION_REASON_WRONG_PHASE
                Reason.NOT_OWNER -> RejectionReason.REJECTION_REASON_NOT_OWNER
                Reason.STALE_ROSTER, Reason.STALE_CALIBRATION -> RejectionReason.REJECTION_REASON_STALE_ROSTER
                Reason.ROSTER_NOT_READY -> RejectionReason.REJECTION_REASON_NOT_READY
                Reason.STALE_LIFE -> RejectionReason.REJECTION_REASON_WRONG_LIFE
                Reason.NOT_CONNECTED, Reason.RESERVATION_EXPIRED -> RejectionReason.REJECTION_REASON_DISCONNECTED
                Reason.ELIMINATED -> RejectionReason.REJECTION_REASON_ELIMINATED
                Reason.RELOADING -> RejectionReason.REJECTION_REASON_RELOADING
                Reason.EMPTY -> RejectionReason.REJECTION_REASON_EMPTY
                Reason.TOO_EARLY -> RejectionReason.REJECTION_REASON_COOLDOWN
                Reason.MAGAZINE_FULL -> RejectionReason.REJECTION_REASON_FULL_MAGAZINE
                Reason.ROOM_FULL -> RejectionReason.REJECTION_REASON_ROOM_FULL
                Reason.NO_GRENADE -> RejectionReason.REJECTION_REASON_NO_GRENADE
                Reason.FLASHED -> RejectionReason.REJECTION_REASON_FLASHED
                else -> RejectionReason.REJECTION_REASON_BAD_REQUEST
            }
        }
    }
    return envelope().setCommandResult(
        CommandResult.newBuilder().setSequence(sequence).setRevision(revision).setReason(reason)
            .setAccepted(reply?.accepted == true).setAmmo(reply?.ammo ?: player?.ammo ?: 0)
            .setNextFireAtMs(reply?.nextFireAt ?: player?.nextFireAt ?: 0)
            .also { builder -> player?.reloadUntil?.let(builder::setReloadUntilMs) },
    ).build()
}

internal fun GameEvent.wire(state: RoomState): ServerEnvelope? {
    val match = state.matchId.toString()
    val player = slot?.let(state.players::get)
    val target = targetSlot?.let(state.players::get)
    val builder = envelope()
    val event = GameplayEvent.newBuilder().setEventId(id).setRevision(state.revision).setMatchId(match)
    val end = when (endReason) {
        dev.cameramatch.core.EndReason.TIME_LIMIT -> EndReason.END_REASON_TIMEOUT
        dev.cameramatch.core.EndReason.INSUFFICIENT_PLAYERS -> EndReason.END_REASON_INSUFFICIENT_PLAYERS
        dev.cameramatch.core.EndReason.RECOVERY_FAILED -> EndReason.END_REASON_RECONNECT_EXPIRED
        dev.cameramatch.core.EndReason.HOST_LOST -> EndReason.END_REASON_HOST_LOST
        null -> EndReason.END_REASON_UNSPECIFIED
    }
    when (kind) {
        EventKind.DAMAGE -> {
            if (player == null || target == null) return null
            builder.setEvent(event.setDamage(Damage.newBuilder().setShooterSlot(player.slot)
                .setTargetSlot(target.slot).setTargetLifeId(lifeId ?: target.lifeId)
                .setDamage(damage ?: 0).setHealth(value ?: target.hp)
                .also { b -> grenade?.let { b.setGrenade(it.wire()) } }))
        }
        EventKind.ELIMINATED -> {
            if (player == null || target == null) return null
            builder.setEvent(event.setEliminated(Eliminated.newBuilder().setScorerSlot(player.slot)
                .setTargetSlot(target.slot).setTargetLifeId(lifeId ?: target.lifeId)
                .setRespawnAtMs(target.respawnAt ?: 0).setScorerEliminations(player.eliminations)
                .setTargetDeaths(target.deaths)))
        }
        EventKind.RESPAWNED -> {
            if (player == null) return null
            builder.setEvent(event.setRespawned(Respawned.newBuilder().setSlot(player.slot)
                .setLifeId(player.lifeId).setHealth(player.hp).setAmmo(player.ammo)
                .setProtectedUntilMs(player.protectedUntil ?: 0)))
        }
        EventKind.DISCONNECTED, EventKind.DEPARTED -> {
            val changedSlot = slot ?: return null
            builder.setEvent(event.setConnectionChanged(ConnectionChanged.newBuilder().setSlot(changedSlot)
                .setConnected(false).also { b -> player?.reservedUntil?.let(b::setReservedUntilMs) }))
        }
        EventKind.MATCH_START -> builder.setMatchStart(MatchStart.newBuilder().setMatchId(match)
            .setStartsAtMs(state.startAt ?: 0).setEndsAtMs(state.endsAt ?: 0).setRules(state.rules.wire()))
        EventKind.MATCH_END -> builder.setMatchEnd(MatchEnd.newBuilder().setMatchId(match)
            .setFinalRevision(state.revision).setReason(end).addAllStandings(state.players.toSortedMap().values.map { it.wire() })
            .addAllTeamScores(state.wireScores()).also { b ->
                if (state.rules.mode == Mode.TEAM) b.addAllWinningTeams(state.leaders)
                else b.addAllWinningSlots(state.leaders)
            })
        EventKind.ABORTED -> builder.setAborted(Aborted.newBuilder().setMatchId(match)
            .setFinalRevision(state.revision).setReason(end))
        else -> return null
    }
    return builder.build()
}
