# Future Features

Planned ideas for Alt Reality, grounded in its existing architecture (on-device vision, no 3D room map, deterministic Kotlin/JVM `game-core` + `RoomAuthority`).

---

## Priority 1 — Post-Match & Party Flow

### Player Names & Post-Match Summary
The results table now marks the local player and shows eliminations, deaths, hits, shots and accuracy. The winner or draw appears above the table. Display names, streaks, fastest elimination and damage totals remain open.

- **Optional display names:** Ask each player to enter a short local display name in Lobby / Join (persisted in `GameSettings` or kept session-only). No account or cloud required; fall back to `Player 1`, `Player 2`, etc. if left blank.
- **Protocol & privacy boundary:** Send only a bounded, sanitized display string (e.g., max 16–20 chars) on join — never frames, masks, tracks, or persistent identifiers.
- **Summary screen:** Show each player's name alongside:
  - Eliminations & deaths (and team score in Team mode)
  - Shots fired, hits landed, and accuracy %
  - Best streak & fastest elimination
  - Damage dealt / taken
  - Winner banner (with draw support on `TIME_LIMIT` tie)

### Quick Rematch & Easy Rejoin
- **One-tap Rematch:** Instant rematch button on the post-match summary that resets HP, ammo, utility charges, and stats cleanly for the same roster without going back to Home.
- **Shareable Lobby Code / QR Quick-Rejoin:** Let dropped players rejoin cleanly without re-scanning when someone loses Wi-Fi briefly.

---

## Priority 2 — Tactical Utilities

Because there are no 3D world positions in a real room, utilities work as **authority-timed status effects** enforced through the same serialized, idempotent `RoomAuthority` command boundary as `Fire` and `Reload`.

> **Done:** Frag, flash and smoke grenades. Section 3 of [PRD.md](PRD.md) has their rules, and `game-core/src/main/kotlin/dev/cameramatch/core/GrenadeSpec.kt` their numbers.

### Grenade polish
- **Turn away from a flash:** The gyroscope of the target's phone could shorten the blindness when they turn around in time.
- **Smoke in group modes:** Room-wide smoke may stop a large fight for too long. Try smoke for one attributed opponent, or a shorter room-wide pulse with a long cooldown.

### Shield / Overheal Stim
- 1 charge per life: temporary 2–3 s shield bar or +50 HP burst with a subtle golden edge vignette and audio hum for crossing open room space.

### Sonar Ping / Radar Pulse
- Forces the opponent's phone to emit an audible ping **out loud in the room** plus a brief screen-edge glow — turns the physical room itself into the radar.

---

## Priority 3 — Ammo, Reload & Gunfeel

> **Note:** Authority-enforced unlimited reserve with reloads **already exists** in `GameReducer.kt`. Each gun has its own magazine, fire interval and reload time in `game-core/src/main/kotlin/dev/cameramatch/core/WeaponSpec.kt`.

Remaining polish items:
- **Reticle reload ring:** Thin champagne-gold progress ring around the crosshair during the reload.
- **Dry-fire feedback:** Crisp click + light haptic tick when tapping Fire while reloading or empty.
- **Hitmarkers & damage vignette:** Quick X-flash + hitmarker tick on server-confirmed hits, directional muted-red vignette when taking damage.
- **Distinct haptic signatures:** Separate patterns for hit confirm, elimination, taking damage, low ammo (last 5 rounds), and reload complete.
- **Out-loud room audio cues:** Optional `3… 2… 1… GO!` countdown and elimination chimes so players and spectators in the room can follow the match.

---

## Priority 4 — Game Modes & Lobby Rules

Small `GameReducer` config presets — all sharing the same rules engine:
- **One in the Chamber:** 1 HP, 1 round loaded, reload on miss for tense stealth duels.
- **First to 5 / Elimination:** Best-of-rounds instead of a countdown timer.
- **King of the Couch / Hold:** Score increases while staying unhit / out of sight.
- **Juggernaut:** 1vN with boosted HP and slower fire rate.
- **Lobby rules presets:** Host toggles match duration (2 / 3 / 5 min), starting HP, friendly fire (group), and utilities on/off before starting.
- **Anti-stalemate chirp:** Optional gentle audio cue if a player stays completely out of sight/still for an extended period.

---

## Priority 5 — Performance & Hardware Qualification

- **Camera capture latency:** Measure whether raw Camera2 with `maxImages = 2` reduces the observed `~94–126 ms` capture delay on `CPH2491`.
- **Adaptive frame pacing / thermal guard:** Step down analysis cadence or visual effects before sustained heat (`shell_skin mStatus >= 2`) causes frame spikes during 5-minute matches.
- **2-phone offline LAN & separate-network tests:** Full duel, rematch, reconnect, and teardown verification on two physical Android phones.
- **Real-room vision qualification:** Test furniture occlusion, limb gaps, empty walls, and 5-minute thermals for `PersonModel` (RTMDet-Ins tiny on NCNN), whose speed on real phones has not been measured yet.
- **Group attribution qualification:** Keep production duel-only until real-room multi-player attribution qualifies a specific group size.
