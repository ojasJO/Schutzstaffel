package dev.cameramatch.core

/** The room mailbox supplies authenticated slot actions and monotonic receive times. */
object GameReducer {
    private const val COUNTDOWN_MS = 5_000L
    private const val RESERVATION_MS = 10_000L
    private const val FIRE_INTERVAL_MS = 200L
    private const val EARLY_TOLERANCE_MS = 30L
    /** The thrower's phone only estimates the room clock. */
    private const val EARLY_REPORT_MS = 100L
    private const val RELOAD_MS = 2_000L
    private const val RESPAWN_MS = 5_000L
    private const val PROTECTION_MS = 3_000L
    private const val MAGAZINE = 25

    fun reduce(state: RoomState, input: RoomInput, nowMs: Long): Transition {
        require(nowMs >= state.lastAdvancedMs) { "Room time cannot go backwards" }
        return Transaction(state).apply(input, nowMs)
    }

    fun nextDeadline(state: RoomState): Long? {
        if (state.phase == Phase.CLOSED || state.phase == Phase.ABORTED) return null
        var earliest = Long.MAX_VALUE
        state.hostSuspendedUntil?.let { if (it < earliest) earliest = it }
        for (player in state.players.values) {
            player.reservedUntil?.let { if (it < earliest) earliest = it }
        }
        if (state.pausedAt == null) {
            when (state.phase) {
                Phase.COUNTDOWN -> state.startAt?.let { if (it < earliest) earliest = it }
                Phase.ACTIVE -> {
                    state.endsAt?.let { if (it < earliest) earliest = it }
                    for (player in state.players.values) {
                        player.reloadUntil?.let { if (it < earliest) earliest = it }
                        player.respawnAt?.let { if (it < earliest) earliest = it }
                        player.protectedUntil?.let { if (it < earliest) earliest = it }
                        player.grenade?.let { if (it.endsAt < earliest) earliest = it.endsAt }
                    }
                }
                else -> Unit
            }
        }
        return if (earliest == Long.MAX_VALUE) null else earliest
    }

    private class Transaction(private val initial: RoomState) {
        private var state = initial
        private val events = mutableListOf<GameEvent>()

        fun apply(input: RoomInput, now: Long): Transition {
            advance(now)
            val reply = when (input) {
                is RoomInput.Action -> action(input.slot, input.command, now)
                is RoomInput.Join -> join(input.slot, now)
                is RoomInput.Disconnect -> disconnect(input.slot, now)
                is RoomInput.Leave -> leave(input.slot, now)
                is RoomInput.Resume -> resume(input.slot, now)
                RoomInput.HostSuspended -> suspendHost(now)
                RoomInput.HostResumed -> resumeHost(now)
                RoomInput.Shutdown -> shutdown(now)
                RoomInput.Tick -> null
            }
            val revision = if (state == initial) initial.revision else initial.revision + 1
            return Transition(state.copy(lastAdvancedMs = now, revision = revision), reply, events.toList())
        }

        private fun advance(now: Long) {
            while (true) {
                val due = nextDeadline(state)?.takeIf { it <= now } ?: return
                if (state.phase == Phase.ACTIVE && state.pausedAt == null && state.endsAt == due) {
                    end(EndReason.TIME_LIMIT, due)
                    state.ownerSlot?.let { owner ->
                        state.players[owner]?.takeIf { it.reservedUntil != null && it.reservedUntil <= due }?.let { player ->
                            update(player.copy(reservedUntil = null))
                        }
                    }
                }
                if (state.hostSuspendedUntil == due) abort(EndReason.HOST_LOST, due)
                val expired = state.players.values.filter { it.reservedUntil == due }.sortedBy { it.slot }
                for (player in expired) {
                    if (state.phase == Phase.ABORTED || state.phase == Phase.CLOSED) break
                    retire(player, due)
                }
                if (state.phase == Phase.COUNTDOWN && state.pausedAt == null && state.startAt == due) {
                    state = state.copy(phase = Phase.ACTIVE)
                    event(EventKind.ACTIVE, due)
                }
                if (state.phase != Phase.ACTIVE || state.pausedAt != null) continue
                for (player in state.players.values.sortedBy { it.slot }) {
                    when {
                        player.respawnAt == due -> {
                            val life = player.lifeId + 1
                            update(player.copy(
                                lifeId = life, hp = 100, ammo = player.weapon.magazine, nextFireAt = due,
                                respawnAt = null, protectedUntil = due + PROTECTION_MS,
                                grenades = GrenadeSpec.PER_LIFE,
                            ))
                            event(EventKind.RESPAWNED, due, player.slot, lifeId = life)
                        }
                        player.reloadUntil == due -> {
                            val weapon = player.weapon
                            val ammo = if (weapon.loadsSingleRounds) player.ammo + 1 else weapon.magazine
                            update(player.copy(
                                ammo = ammo,
                                reloadUntil = if (ammo < weapon.magazine) due + weapon.reloadStepMs else null,
                            ))
                        }
                        player.protectedUntil == due -> update(player.copy(protectedUntil = null))
                        player.grenade?.endsAt == due -> {
                            if (player.grenade.spec == GrenadeSpec.SMOKE) {
                                state = state.copy(smokeUntil = due + GrenadeSpec.SMOKE.effectMs)
                            }
                            update(player.copy(grenade = null))
                        }
                    }
                }
            }
        }

        private fun action(slot: Int, command: Command, now: Long): Reply {
            val player = state.players[slot] ?: return reject(Reason.INVALID_SLOT)
            if (!player.connected || player.departed) return reject(Reason.NOT_CONNECTED, player)
            return when (command) {
                is Command.Shot -> shot(player, command, now)
                is Command.Reload -> reload(player, command, now)
                is Command.SelectWeapon -> selectWeapon(player, command, now)
                is Command.ThrowGrenade -> throwGrenade(player, command, now)
                is Command.GrenadeReport -> reportGrenade(player, command, now)
                is Command.Ready -> ready(player, command, now)
                is Command.CalibrationStatus -> calibrate(player, command, now)
                is Command.Configure -> configure(player, command, now)
                Command.Start -> start(player, now)
                Command.Rematch -> rematch(player, now)
            }
        }

        private fun join(slot: Int, now: Long): Reply {
            if (state.phase != Phase.LOBBY) return reject(Reason.WRONG_PHASE)
            if (slot !in 1..8 || slot in state.players) return reject(Reason.INVALID_SLOT)
            if (state.players.size >= state.rules.capacity) return reject(Reason.ROOM_FULL)
            val team = if (state.rules.mode == Mode.TEAM) preferredTeam() else null
            update(PlayerState(slot, team))
            if (state.ownerSlot == null) setOwner(slot, now)
            invalidateLobby(now)
            return accept()
        }

        private fun preferredTeam(): Int =
            if (state.players.values.count { it.team == 1 } <= state.players.values.count { it.team == 2 }) 1 else 2

        private fun configure(player: PlayerState, command: Command.Configure, now: Long): Reply {
            if (state.phase != Phase.LOBBY) return reject(Reason.WRONG_PHASE)
            if (state.ownerSlot != player.slot) return reject(Reason.NOT_OWNER)
            val rules = command.rules
            if (state.players.size > rules.capacity) return reject(Reason.ROOM_FULL)
            if (command.teams.isNotEmpty() &&
                (rules.mode != Mode.TEAM || command.teams.keys != state.players.keys ||
                    command.teams.values.any { it !in 1..2 })) return reject(Reason.INVALID_TEAMS)
            val players = state.players.values.sortedBy { it.slot }.mapIndexed { index, member ->
                val team = if (rules.mode == Mode.TEAM) command.teams[member.slot] ?: member.team ?: (index % 2 + 1) else null
                member.slot to member.copy(team = team)
            }.toMap()
            if (rules == state.rules && players == state.players) return accept()
            state = state.copy(rules = rules, players = players)
            invalidateLobby(now)
            return accept()
        }

        private fun ready(player: PlayerState, command: Command.Ready, now: Long): Reply {
            if (state.phase != Phase.LOBBY) return reject(Reason.WRONG_PHASE)
            if (command.rosterRevision != state.rosterRevision) return reject(Reason.STALE_ROSTER)
            if (player.ready != command.ready) {
                update(player.copy(ready = command.ready))
                event(EventKind.LOBBY_CHANGED, now, player.slot)
            }
            return accept()
        }

        private fun start(player: PlayerState, now: Long): Reply {
            if (state.phase != Phase.LOBBY) return reject(Reason.WRONG_PHASE)
            if (state.ownerSlot != player.slot) return reject(Reason.NOT_OWNER)
            if (state.players.values.any { !it.connected || !it.ready }) return reject(Reason.ROSTER_NOT_READY)
            val size = state.players.size
            val valid = when (state.rules.mode) {
                Mode.DUEL -> size == 2
                Mode.FREE_FOR_ALL -> size in 3..8
                Mode.TEAM -> size in 4..8 && size % 2 == 0 &&
                    state.players.values.count { it.team == 1 } == size / 2 &&
                    state.players.values.count { it.team == 2 } == size / 2
            }
            if (!valid) return reject(Reason.ROSTER_NOT_READY)
            val stage = if (state.rules.mode == Mode.DUEL) 0 else 1
            state = state.copy(phase = Phase.CALIBRATION, calibrationStage = stage)
            event(EventKind.CALIBRATION_STAGE, now, target = state.calibrationSubject, value = stage)
            return accept()
        }

        private fun calibrate(player: PlayerState, command: Command.CalibrationStatus, now: Long): Reply {
            if (state.phase != Phase.CALIBRATION) return reject(Reason.WRONG_PHASE)
            if (command.rosterRevision != state.rosterRevision) return reject(Reason.STALE_ROSTER)
            if (command.stage != state.calibrationStage) return reject(Reason.STALE_CALIBRATION)
            if (player.slot == state.calibrationSubject) return accept()
            if (player.calibrated != command.ready) {
                update(player.copy(calibrated = command.ready))
                event(EventKind.LOBBY_CHANGED, now, player.slot)
            }
            if (!state.players.values.all { it.calibrated || it.slot == state.calibrationSubject }) return accept()
            if (state.rules.mode != Mode.DUEL && state.calibrationStage < state.players.size) {
                val stage = state.calibrationStage + 1
                state = state.copy(calibrationStage = stage, players = state.players.mapValues {
                    it.value.copy(calibrated = false)
                })
                event(EventKind.CALIBRATION_STAGE, now, target = state.calibrationSubject, value = stage)
                return accept()
            }
            val start = now + COUNTDOWN_MS
            state = state.copy(
                phase = Phase.COUNTDOWN, startAt = start, endsAt = start + state.rules.durationMs,
                players = state.players.mapValues { it.value.copy(nextFireAt = start) },
            )
            event(EventKind.MATCH_START, now)
            return accept()
        }

        private fun shot(player: PlayerState, command: Command.Shot, now: Long): Reply {
            val failure = fireControlReason(player, command.shooterLifeId, now, firing = true)
            if (failure != null) return reject(failure, player)
            if (player.ammo == 0) return reject(Reason.EMPTY, player)
            if (now < player.nextFireAt - EARLY_TOLERANCE_MS) return reject(Reason.TOO_EARLY, player)

            val spec = player.weapon
            val remaining = player.ammo - 1
            var shooter = player.copy(
                ammo = remaining,
                nextFireAt = maxOf(now, player.nextFireAt) + spec.fireIntervalMs,
                reloadUntil = if (remaining == 0) now + spec.reloadStepMs else null,
                protectedUntil = null,
                acceptedShots = player.acceptedShots + 1,
            )
            val target = eligibleTarget(player, command.target, now)
            if (target != null) {
                shooter = hurt(shooter.copy(confirmedHits = shooter.confirmedHits + 1), target, spec.damage, now)
                val struck = state.players.getValue(target.slot)
                if (struck.hp > 0 && spec.effect == WeaponEffect.CONCUSS) {
                    update(struck.copy(nextFireAt = maxOf(now, struck.nextFireAt) + WeaponEffect.CONCUSS_MS))
                }
            }
            update(shooter)
            return accept(shooter)
        }

        /** Updates the target and returns the attacker with the score. The caller stores the attacker. */
        private fun hurt(
            attacker: PlayerState, target: PlayerState, damage: Int, now: Long, grenade: GrenadeSpec? = null,
        ): PlayerState {
            val health = (target.hp - damage).coerceAtLeast(0)
            event(EventKind.DAMAGE, now, attacker.slot, target.slot, target.lifeId, health, damage = damage, grenade = grenade)
            if (health > 0) {
                update(target.copy(hp = health))
                return attacker
            }
            // A grenade that is already in the air still goes off after its thrower is out.
            update(target.copy(
                hp = 0, deaths = target.deaths + 1, reloadUntil = null,
                respawnAt = now + RESPAWN_MS, protectedUntil = null, flashedUntil = null,
            ))
            event(EventKind.ELIMINATED, now, attacker.slot, target.slot, target.lifeId)
            return attacker.copy(eliminations = attacker.eliminations + 1)
        }

        private fun throwGrenade(player: PlayerState, command: Command.ThrowGrenade, now: Long): Reply {
            val failure = combatReason(player, command.throwerLifeId, now)
            if (failure != null) return reject(failure, player)
            if (player.grenades == 0 || player.grenade != null) return reject(Reason.NO_GRENADE, player)
            val thrower = player.copy(
                grenades = player.grenades - 1,
                grenade = LiveGrenade(command.grenade, now + GrenadeSpec.FUSE_MS),
                protectedUntil = null,
            )
            update(thrower)
            return accept(thrower)
        }

        private fun reportGrenade(player: PlayerState, command: Command.GrenadeReport, now: Long): Reply {
            if (state.phase != Phase.ACTIVE) return reject(Reason.WRONG_PHASE, player)
            if (state.pausedAt != null) return reject(Reason.PAUSED, player)
            if (player.lifeId != command.throwerLifeId) return reject(Reason.STALE_LIFE, player)
            val live = player.grenade?.takeIf { it.spec != GrenadeSpec.SMOKE } ?: return reject(Reason.NO_GRENADE, player)
            if (now < live.explodesAt - EARLY_REPORT_MS) return reject(Reason.TOO_EARLY, player)
            var thrower = player.copy(grenade = null)
            val target = eligibleTarget(player, command.target, live.explodesAt)
            if (target != null) when (live.spec) {
                GrenadeSpec.FRAG -> thrower = hurt(thrower, target, live.spec.damage, now, live.spec)
                GrenadeSpec.FLASH -> update(target.copy(flashedUntil = now + live.spec.effectMs))
                GrenadeSpec.SMOKE -> Unit
            }
            update(thrower)
            return accept(thrower)
        }

        private fun eligibleTarget(shooter: PlayerState, claimed: Target?, smokeCheckAt: Long): PlayerState? {
            if (claimed == null || state.smokeUntil?.let { GrenadeSpec.smokeDensity(it, smokeCheckAt) == 1f } == true) return null
            val target = state.players[claimed.slot] ?: return null
            if (target.slot == shooter.slot || !target.connected || target.departed || target.hp == 0 ||
                target.lifeId != claimed.lifeId || target.protectedUntil != null) return null
            if (state.rules.mode == Mode.TEAM && target.team == shooter.team) return null
            return target
        }

        private fun reload(player: PlayerState, command: Command.Reload, now: Long): Reply {
            val failure = fireControlReason(player, command.shooterLifeId, now)
            if (failure != null) return reject(failure, player)
            val spec = player.weapon
            if (player.ammo == spec.magazine) return reject(Reason.MAGAZINE_FULL, player)
            val reloading = player.copy(reloadUntil = now + spec.reloadStepMs)
            update(reloading)
            return accept(reloading)
        }

        private fun selectWeapon(player: PlayerState, command: Command.SelectWeapon, now: Long): Reply {
            if (state.phase != Phase.LOBBY && state.phase != Phase.RESULTS) return reject(Reason.WRONG_PHASE, player)
            val updated = player.copy(weapon = command.weapon, ammo = command.weapon.magazine, reloadUntil = null)
            update(updated)
            if (state.phase == Phase.LOBBY) event(EventKind.LOBBY_CHANGED, now, player.slot)
            return accept(updated)
        }

        /** Why this player cannot act at all right now. */
        private fun combatReason(player: PlayerState, lifeId: Long, now: Long): Reason? = when {
            state.phase != Phase.ACTIVE -> Reason.WRONG_PHASE
            state.pausedAt != null -> Reason.PAUSED
            player.lifeId != lifeId -> Reason.STALE_LIFE
            player.hp == 0 -> Reason.ELIMINATED
            player.flashedUntil?.let { now < it } == true -> Reason.FLASHED
            else -> null
        }

        private fun fireControlReason(player: PlayerState, lifeId: Long, now: Long, firing: Boolean = false): Reason? {
            val interrupts = firing && player.weapon.loadsSingleRounds && player.ammo > 0
            return combatReason(player, lifeId, now) ?: Reason.RELOADING.takeIf { player.reloadUntil != null && !interrupts }
        }

        private fun rematch(player: PlayerState, now: Long): Reply {
            if (state.phase != Phase.RESULTS) return reject(Reason.WRONG_PHASE)
            if (state.ownerSlot != player.slot) return reject(Reason.NOT_OWNER)
            state = state.copy(
                matchId = state.matchId + 1, phase = Phase.LOBBY,
                players = state.players.filterValues { !it.departed }.mapValues {
                    val old = it.value
                    PlayerState(
                        old.slot, old.team, ammo = old.weapon.magazine,
                        connected = old.connected, reservedUntil = old.reservedUntil, weapon = old.weapon,
                    )
                },
                pausedAt = null, hostSuspendedUntil = null, endReason = null, smokeUntil = null,
            )
            invalidateLobby(now)
            return accept()
        }

        private fun disconnect(slot: Int, now: Long): Reply {
            val player = state.players[slot] ?: return reject(Reason.INVALID_SLOT)
            if (!player.connected || player.departed) return reject(Reason.NOT_CONNECTED)
            if (state.phase == Phase.CLOSED || state.phase == Phase.ABORTED) return reject(Reason.WRONG_PHASE)
            val duel = state.phase == Phase.ACTIVE && state.rules.mode == Mode.DUEL
            update(player.copy(
                connected = false, reservedUntil = now + RESERVATION_MS,
                duelPauseUsed = player.duelPauseUsed || duel,
            ))
            event(EventKind.DISCONNECTED, now, slot)
            when {
                duel && player.duelPauseUsed -> abort(EndReason.RECOVERY_FAILED, now)
                duel -> pause(now)
                state.phase == Phase.COUNTDOWN || state.phase == Phase.CALIBRATION || state.phase == Phase.LOBBY ->
                    invalidateLobby(now)
            }
            return accept()
        }

        private fun resume(slot: Int, now: Long): Reply {
            val player = state.players[slot] ?: return reject(Reason.INVALID_SLOT)
            if (state.phase == Phase.CLOSED || state.phase == Phase.ABORTED) return reject(Reason.WRONG_PHASE)
            if (player.departed || player.reservedUntil == null || player.reservedUntil <= now)
                return reject(Reason.RESERVATION_EXPIRED)
            update(player.copy(connected = true, reservedUntil = null))
            if (state.ownerSlot == null) setOwner(slot, now)
            thawIfReady(now)
            return accept()
        }

        private fun leave(slot: Int, now: Long): Reply {
            val player = state.players[slot] ?: return reject(Reason.INVALID_SLOT)
            if (player.departed) return reject(Reason.NOT_CONNECTED)
            if (state.phase == Phase.CLOSED || state.phase == Phase.ABORTED) return reject(Reason.WRONG_PHASE)
            retire(player, now)
            return accept()
        }

        private fun retire(player: PlayerState, now: Long) {
            val wasActive = state.phase == Phase.ACTIVE
            val wasOwner = state.ownerSlot == player.slot
            val keepScores = wasActive || state.phase == Phase.RESULTS
            if (keepScores) {
                update(player.copy(
                    connected = false, departed = true, reservedUntil = null,
                    respawnAt = null, reloadUntil = null, protectedUntil = null, grenade = null,
                ))
            } else {
                state = state.copy(players = state.players - player.slot)
            }
            event(EventKind.DEPARTED, now, player.slot)
            if (wasOwner) {
                if (state.hosting == Hosting.LAN) {
                    shutdown(now)
                    return
                }
                val owner = state.players.values.filter { it.connected && !it.departed }.minByOrNull { it.slot }
                setOwner(owner?.slot, now)
            }
            if (!wasActive && state.phase != Phase.RESULTS) {
                invalidateLobby(now)
            } else if (wasActive) {
                val remaining = state.players.values.filter { !it.departed }
                when {
                    state.rules.mode == Mode.DUEL -> abort(EndReason.RECOVERY_FAILED, now)
                    remaining.size < 2 || state.rules.mode == Mode.TEAM && remaining.map { it.team }.distinct().size < 2 ->
                        end(EndReason.INSUFFICIENT_PLAYERS, now)
                }
            }
        }

        private fun suspendHost(now: Long): Reply {
            if (state.hosting != Hosting.LAN || state.phase != Phase.ACTIVE) return reject(Reason.WRONG_PHASE)
            if (state.hostSuspendedUntil == null) {
                state = state.copy(hostSuspendedUntil = now + RESERVATION_MS)
                pause(now)
            }
            return accept()
        }

        private fun resumeHost(now: Long): Reply {
            if (state.phase != Phase.ACTIVE || state.hostSuspendedUntil == null) return reject(Reason.WRONG_PHASE)
            state = state.copy(hostSuspendedUntil = null)
            thawIfReady(now)
            return accept()
        }

        private fun pause(now: Long) {
            if (state.pausedAt == null) {
                state = state.copy(pausedAt = now)
                event(EventKind.PAUSED, now)
            }
        }

        private fun thawIfReady(now: Long) {
            val paused = state.pausedAt ?: return
            if (state.hostSuspendedUntil != null) return
            if (state.rules.mode == Mode.DUEL && state.players.values.any { !it.connected }) return
            val elapsed = now - paused
            state = state.copy(
                pausedAt = null, endsAt = state.endsAt?.plus(elapsed), smokeUntil = state.smokeUntil?.plus(elapsed),
                players = state.players.mapValues {
                    val player = it.value
                    player.copy(
                        nextFireAt = player.nextFireAt + elapsed,
                        reloadUntil = player.reloadUntil?.plus(elapsed),
                        respawnAt = player.respawnAt?.plus(elapsed),
                        protectedUntil = player.protectedUntil?.plus(elapsed),
                        grenade = player.grenade?.let { live -> live.copy(explodesAt = live.explodesAt + elapsed) },
                        flashedUntil = player.flashedUntil?.plus(elapsed),
                    )
                },
            )
            event(EventKind.RESUMED, now)
        }

        private fun shutdown(now: Long): Reply {
            when (state.phase) {
                Phase.CLOSED, Phase.ABORTED -> return reject(Reason.WRONG_PHASE)
                Phase.ACTIVE, Phase.COUNTDOWN -> abort(EndReason.HOST_LOST, now)
                else -> {
                    state = state.copy(phase = Phase.CLOSED, pausedAt = null, hostSuspendedUntil = null)
                    event(EventKind.CLOSED, now)
                }
            }
            return accept()
        }

        private fun end(reason: EndReason, now: Long) {
            state = state.copy(
                phase = Phase.RESULTS, endsAt = now, pausedAt = null, hostSuspendedUntil = null, endReason = reason,
            )
            event(EventKind.MATCH_END, now, endReason = reason)
        }

        private fun abort(reason: EndReason, now: Long) {
            state = state.copy(
                phase = Phase.ABORTED, endsAt = now, pausedAt = null, hostSuspendedUntil = null, endReason = reason,
            )
            event(EventKind.ABORTED, now, endReason = reason)
        }

        private fun invalidateLobby(now: Long) {
            state = state.copy(
                phase = Phase.LOBBY, rosterRevision = state.rosterRevision + 1, calibrationStage = 0,
                startAt = null, endsAt = null,
                players = state.players.mapValues { it.value.copy(ready = false, calibrated = false) },
            )
            event(EventKind.LOBBY_CHANGED, now)
        }

        private fun setOwner(slot: Int?, now: Long) {
            state = state.copy(ownerSlot = slot)
            event(EventKind.OWNER_CHANGED, now, slot)
        }

        private fun update(player: PlayerState) {
            state = state.copy(players = state.players + (player.slot to player))
        }

        private fun event(
            kind: EventKind,
            now: Long,
            slot: Int? = null,
            target: Int? = null,
            lifeId: Long? = null,
            value: Int? = null,
            endReason: EndReason? = null,
            damage: Int? = null,
            grenade: GrenadeSpec? = null,
        ) {
            val id = state.lastEventId + 1
            state = state.copy(lastEventId = id)
            events += GameEvent(id, kind, now, slot, target, lifeId, value, endReason, damage, grenade)
        }

        private fun reject(reason: Reason, player: PlayerState? = null) =
            Reply(false, reason, player?.ammo, player?.nextFireAt)

        private fun accept(player: PlayerState? = null) = Reply(true, Reason.OK, player?.ammo, player?.nextFireAt)
    }
}
