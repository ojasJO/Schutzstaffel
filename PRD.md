# Product requirements | Camera-based multiplayer FPS for Android

**Status** Proposed for implementation · **Platform** Native Android · **Companion** [PLAN.md](PLAN.md)

Build a real, installable game that a group can play in the same physical space. The decisive first test is two phones completing a match with mobile data off and no internet route. The second test repeats the same game over separate internet connections using the dedicated server.

This file owns product behaviour and acceptance criteria. PLAN.md owns implementation order, technical contracts and validation procedures. These two documents contain the entire development brief. No prior conversation or third specification is required.

## Release contract

| Delivery | Required outcome |
|---|---|
| First playable | Two physical devices complete an offline LAN duel with real local vision, damage, respawn, results and rematch |
| Core release | Both hosting modes, full presentation, lifecycle recovery, device profiling and privacy checks pass |
| Group release | Three to eight players in free-for-all and balanced team matches, enabled only for verified configurations |

The full scope includes all three deliveries. A simulator, hard-coded target, camera demo or lobby alone cannot satisfy any delivery. Keep incomplete features clearly unavailable to players. Use neutral application labels and numbered slots. Avoid invented branding and example identities.

**Design invariant.** Each camera's pixels, masks, tracks and appearance features stay on the device that captured them. The phone hosting a LAN room runs its own player client alongside a separate rules engine. The dedicated server runs only the rules engine and networking. Neither authority performs any ML work, including identity matching.

## 1. Product and scope

Players gather in a bounded, clear play area, hold phones horizontally and aim by moving the device. Each display combines live rear-camera preview, a first-person weapon, a fixed reticle and touch controls. Physical movement provides locomotion. The game has no synthetic player coordinates, physics-driven bullets or synchronized 3D map. An online room still requires physical line of sight between participants.

The first release candidate is a complete two-player game over both transports. The proposed full game supports two to eight players. Enable larger matches only after measuring individual attribution. The base experience requires no wearable, printed marker, external controller, GPS, Bluetooth, cloud inference or account. Bundle the model, labels, renderer assets, sounds and fonts in the install so the first LAN match can start offline.

### Deliberate exclusions

No armor, inventory, healing, special powers, minimap, headshot multiplier, voice chat, ranked play, advertising, progression or host migration. Grenades that land at a point in the room and other proximity effects would require a separate shared spatial model. A decorative weapon attached to the viewport needs no plane detection or AR session.

### Guns and customization

A player can choose a rifle, carbine, submachine gun, pistol, revolver, shotgun, or sniper rifle from the home screen. Each gun has its own damage, fire interval, magazine and reload time, listed in section 3. The room receives the chosen gun and enforces its numbers.

Each gun can have a skin, a silencer or compensator, and iron sights, a red dot, a holographic sight or a 3x scope. These parts are saved on the phone and never sent to the room. They change looks, sound and zoom, and never damage, fire rate or reload time.

### Grenades

A player also picks a frag, flash or smoke grenade and gets one per life. The room knows no positions, so a grenade never lands anywhere. The authority times a 1.5 second fuse and warns the opponent. When the fuse ends, the thrower's camera reports whether the opponent is still visible inside a ring around the crosshair. Whoever takes cover in time is safe. Smoke needs no report, because it covers both screens.

The sight button zooms the camera. The scope gives 3x on every gun and the other sights give 1.5x, so no gun sees further than another. The person model receives the same zoomed picture.

## 2. Player flow and interface

1. **Home.** Choose local or internet play, create or join, adjust settings or enter a local camera diagnostic. Assign temporary numbered slots. Optional display labels remain cosmetic.
2. **Connect.** For LAN, show available rooms, host verification and a QR fallback. For internet play, enter a short room code or scan an invite. Show connection, player count, rules and permissions before requesting camera access.
3. **Lobby.** Host selects mode, duration and team assignments. Clients report build compatibility, camera readiness and local model warm-up. The host sees readiness flags only. Any roster or team change invalidates affected readiness.
4. **Calibration.** Check preview orientation, light, usable frame age and player distinguishability. Show a test outline only on the scanning phone. In a duel, confirm a private two-person area. In group mode, complete section 6.
5. **Countdown.** Lock the roster and rules. The authority sends a future start time. Show five seconds of countdown and disable fire. A disconnect before start returns everyone to the lobby.
6. **Play.** Hold to fire with automatic weapons or tap once per shot with semi-automatic weapons. Tap reload. Real cover may obscure people. Do not award hits from an invisible tracked position. Keep eyes on the surroundings and use walking movement. Exclude roads, stairs, obstacles likely to cause falls and uninvolved people from the play area.
7. **Elimination.** Disable input, keep the camera visible and show the respawn timer. The player remains physically in the play area. No virtual teleportation or enforced spawn location.
8. **Results.** Show final scores, eliminations, deaths and confirmed hits divided by accepted shots. Rematch creates a new match ID and resets state. Recheck calibration if clothing, participants or lighting changed.

### Landscape layout

| Area | Contents |
|---|---|
| Top centre | Remaining time and team score or leading score |
| Top left | Health, optional connection warning |
| Top right | Personal eliminations, compact event feed, menu |
| Centre | Fixed reticle, separate hit confirmation and short status prompt |
| Lower left | Magazine count and reload progress |
| Lower right | Fire and reload targets, weapon behind controls |

Keep touch controls within display cutout and gesture insets. Start with a 76 dp fire target and at least 48 dp for other actions. Support mirrored controls, scalable UI, high-contrast symbols, reduced motion, adjustable audio and optional haptics. Track the firing pointer by ID. Cancel on pointer loss, focus loss, menu open, ACTION_CANCEL, elimination or disconnect. Opening the local menu does not pause other players.

White reticle means no valid target. Small inward brackets indicate a locally eligible target. A barred symbol indicates teammate or protection. A separate cross flashes only after the authority confirms damage. Use a short local sound and animation for firing. Play incoming damage feedback only on authoritative events. Avoid continuous warnings and full-screen flashes that obscure the camera. A flash grenade is the one exception. It fades once without flickering, and reduced motion replaces the white with a dark amber.

## 3. Rules and state machines

| Setting | Proposed default |
|---|---|
| Modes | Duel, free-for-all, team deathmatch |
| Roster | Duel 2, FFA 3–8, teams 2v2 to 4v4 with balanced sides |
| Duration | 5 minutes, selectable 3, 5 or 10 |
| Health | 100 integer units |
| Weapon | Eight automatic hitscan guns, no random spread or range falloff. See the table below |
| Damage | Per confirmed hit, capped at remaining health |
| Fire interval | First round immediate |
| Magazine | Unlimited reserve |
| Reload | Manual, or automatic when empty |
| Respawn | 5 seconds, full health and magazine |
| Protection | Up to 3 seconds after respawn, ends on first accepted shot |
| Friendly fire | Disabled, fired rounds still count |
| Victory | Highest eliminations at timeout, equal leaders share a draw |

| Gun | Damage | Fire interval | Magazine | Reload | Effect on a hit |
|---|---|---|---|---|---|
| Rifle | 20 | 200 ms | 25 | 2.0 s | None |
| Carbine | 17 | 160 ms | 30 | 1.9 s | None |
| Submachine gun | 12 | 100 ms | 32 | 1.8 s | None |
| Pistol | 20 | 180 ms | 15 | 1.3 s | None |
| Revolver | 35 | 420 ms | 6 | 2.2 s | None |
| Shotgun | 50 | 700 ms | 6 | 520 ms per shell | None |
| Sniper rifle | 75 | 1050 ms | 5 | 2.6 s | Delays the target's next shot by 0.4 s |

`WeaponSpec.kt` holds these numbers. The shotgun spread ring is used for hit checks in virtual practice, camera practice, and duels. A valid center hit or at least two outer samples on one eligible opponent count as one hit. A bystander under the center reticle blocks the shot. Group modes retain their center-reticle attribution. The sniper has a fixed 3x scope, and the shotgun has a fixed muzzle. With the rifle, five hits eliminate a full-health player and the ideal time from first to fifth shot is 800 ms. A full magazine fires its last round at 4.8 seconds. The earliest following round is at 6.8 seconds after automatic reload. Use those values in deterministic tests.

| Grenade | Effect | Decided by |
|---|---|---|
| Frag | 60 damage | The thrower's camera, 1.5 s after the throw |
| Flash | The target cannot see, fire, reload or throw for 2.5 s | The thrower's camera, 1.5 s after the throw |
| Smoke | Nobody can hit anybody while it is thick. It rises for 0.4 s and clears during the last 1.2 of 5 s | The authority alone |

`GrenadeSpec.kt` holds these numbers. The authority accepts the thrower's report up to one second after the blast. Grenades do not hurt teammates, protected players or the thrower. One that is already in the air still goes off after its thrower is out. A pause also stops fuses, flashes and smoke.

- Room lifecycle follows Lobby → Calibration → Countdown → Active → Results → Closed. A rematch returns to Lobby. A LAN host shutdown or unrecoverable outage can enter Aborted.
- Player lifecycle follows Joining → Ready → Alive → Eliminated → Protected → Alive. Protected players can fire. A separate connectivity flag prevents disconnected clients from submitting inputs.
- Weapon lifecycle follows Ready → Cooldown → Ready, or Reloading → Ready. The shotgun inserts one shell every 520 ms and can interrupt loading with an accepted shot when at least one shell is loaded. Death cancels reload. Reject manual reload when full, already reloading or dead. Automatic weapons can repeat shots while Fire is held and the controls permit firing. Release is mandatory after death or reconnect.
- Process each accepted shot once in authority order. First valid elimination wins a simultaneous exchange. Reject later shots from an already eliminated shooter. Never transfer damage to a new life.
- Time advances on a monotonic authority clock. The match interval is half-open. A command received at the end deadline is too late. A team gets one point per enemy elimination. Retain departed players' earned points in results.

## 4. Hosting and connectivity

| ID | User-visible requirement | Acceptance example |
|---|---|---|
| NET-01 | Create and join rooms on shared Wi-Fi or a participant hotspot | A fresh installation can play with no upstream internet, account, remote configuration or model download |
| NET-02 | Discover nearby rooms and support QR or manual connection with host verification | Blocking multicast still permits a direct connection if peers are routable |
| NET-03 | Explain denied access, incompatible clients, full rooms and isolated Wi-Fi | Offer a retry, hotspot or internet room without silently changing transport |
| NET-04 | Create and join an internet room with an expiring six-digit locator and host admission | Two phones using separate networks join the same physical game |
| NET-05 | Run identical gameplay rules on both authorities | An identical ordered action trace yields the same scores, ammo and deadlines |
| NET-06 | Handle an interrupted connection explicitly | Disable firing, show reconnect status and restore exactly one slot from the current snapshot |
| NET-07 | Make the consequence of leaving clear | Ending the LAN host closes the room. An online owner can leave and transfer control if enough players remain |

Joining after countdown starts is limited to authenticated recovery. No late entrants. Reserve a disconnected slot for ten seconds after the six-second connection timeout. Pause a duel once per player on a confirmed loss. Abort on failed recovery or a further loss by that player. In a larger match, continue with connected players and end early if fewer than two remain or a team becomes empty after reservations expire. Show the reason and preserve earned points. Explicit departures bypass recovery.

## 5. Camera and hit decisions

| ID | Required behaviour |
|---|---|
| CV-01 | The full-screen rear-camera preview continues while the model runs. The model sees only camera pixels |
| CV-02 | Assess a fresh visible person mask at the actual displayed reticle for every round. Reject box-only intersections, invisible predicted tracks and ambiguous overlaps |
| CV-03 | Reject stale, future or geometrically mismatched observations. A valid fired round with no eligible target consumes ammunition |
| CV-04 | Recheck visibility during a held burst. Moving behind cover must stop damage as soon as current evidence no longer supports a hit |
| CV-05 | If the model is missing or the camera is unavailable, explain the failure and prevent readiness. Never simulate successful detection in a production build |
| CV-06 | If sustained performance is inadequate, warn the player and suspend new shots until reliable observations return |

The firing client supplies one optional target and the observed life identifier. The authority checks match, shooter, cadence, ammo, target life, immunity and teams. A delayed shot against an earlier life cannot damage the respawned player. A shot that consumes the last round starts automatic reload even when it misses.

## 6. Mapping a visible person to a player

A mask answers which pixels look like a person. A local track links observations across nearby frames. A room slot identifies a connection. No general-purpose detector supplies the mapping between these three concepts.

### Duel

Before the first round each player scans the opponent. The phone keeps the colours of the opponent's clothing in memory and treats everybody else as a stranger. A round that reaches a stranger, or a person standing in front of the opponent, is a miss. Without a scan, one unambiguous visible person counts as the opponent, and a round is a miss if the reticle is ambiguous. People in near-identical clothes, a mirror or an image on a screen can still cause a false match, so a private area remains the best place to play.

### Group play without sending appearance data

Use synchronized enrollment so every observing phone builds its own gallery. This costs more setup time but preserves offline operation and avoids an image relay.

1. Authority announces a slot and calibration round. That player steps into a designated clear area while others point their cameras at the player.
2. Each observer requires exactly one well-lit subject in the guide region. Collect a short front, side and back sample. The subject needs no self-template.
3. Estimate torso region from the upper middle of the visible mask, excluding edges, face and exposed background where possible. Store normalized hue/saturation and brightness features. Include brightness for neutral clothing. Reject tiny or heavily occluded crops.
4. Compare independent held-out samples with other locally enrolled templates. Flag indistinguishable pairs. Each device reports only ready, retry or conflict with relevant slot numbers.
5. During play, compare a visible track with the roster using histogram distance. Accept the best candidate only if it passes both an absolute distance threshold and a separation margin from second place over recent observations. Estimate thresholds from held-out matches. Enforce one identity per visible track and one track per identity.
6. Drop identity after extended loss, a crossing with uncertain association or an abrupt camera pan. Reacquire with fresh visual evidence. Never let a tracker alone create a hit. Erase templates when the room closes or roster identity changes.

For N participants this requires N group stages and N × (N − 1) observer-subject pairs. Eight players create 56 local associations across the room. A missed calibration step can be retried individually. Test setup time as a product requirement.

If two outfits remain ambiguous, offer a clothing change and recalibration or a duel. Team colour by itself cannot support individual deaths or respawns. A learned appearance embedding may improve matching across viewpoints but must run on the device and be evaluated against the same test set. GPS, Bluetooth signal strength and compass headings cannot independently prove which silhouette owns a given connection.

## 7. Privacy, fairness and reliability

The server receives gameplay commands and connection metadata. No raw images, video, masks, histograms, embeddings, IMU streams or physical locations are necessary. Do not record default camera sessions or include per-frame arrays in logs. Use generated slot IDs. Keep authentication secrets, QR invitations and reconnect tokens out of logs. Disable gallery persistence and clear it after the room.

TLS and session checks protect transport and identity binding. They cannot prove that a client saw the claimed target. A modified client can lie about hits. A player hosting the server can modify state. A dedicated server reduces host control while retaining the same visual trust limitation. Treat the first version as casual play. Rate-limit invitations, joins and malformed commands, cap message sizes and never expose a LAN listener after the match.

## 8. Performance targets

These are proposed targets for physical-device validation. Report measurements for clients and LAN hosts separately. Record actual device, OS, scene, model, accelerator, network and test duration. Estimates do not count as results.

| Work | Proposed initial budget | Response if missed |
|---|---|---|
| Preview | 30 FPS, 33.3 ms between frames | Lower preview resolution and inspect camera stream combinations |
| UI and weapon | 60 Hz preferred, 30 Hz fallback | Lower particle count, material complexity and render scale |
| Vision | 15–20 fresh results/s preferred | Compare CPU vs GPU and smaller inputs. Measure full pipeline age |
| Input to local feedback | p95 under 50 ms | Remove main-thread work and delayed audio loading |
| LAN confirmation | p95 under 100 ms on controlled Wi-Fi | Inspect queue delays, retransmits and clock sampling |
| Online confirmation | p95 under 200 ms in the chosen region | Measure separately by network and region |
| Sustained play | Three consecutive five-minute rounds | Record temperature, frame times, memory and host load |

## 9. Release acceptance

| ID | Scenario | Pass condition |
|---|---|---|
| AC-01 | Fresh offline installation | Host and guest start, play, finish and rematch with no internet access |
| AC-02 | Combat correctness | Five legal hits cause one elimination. Misses consume ammo. Rejected commands never damage anyone |
| AC-03 | Camera alignment | Reticle mapping survives both landscape rotations and multiple aspect ratios. Background and covered regions receive no hit in controlled fixtures |
| AC-04 | Online parity | Same rules pass over a dedicated room, including owner transfer where roster permits |
| AC-05 | Recovery | Resuming cannot duplicate a player, replay damage or grant new protection. Host loss terminates cleanly |
| AC-06 | Data boundaries | Wire schema, decoded test traffic, logs and server dependency audit contain no visual payload or server inference |
| AC-07 | Presentation | Both control layouts, animations, cutouts, accessible feedback, pause and surface recreation pass on device |
| AC-08 | Sustained performance | Record three consecutive five-minute rounds against section 8 targets. Report thermal degradation and stale-result rate |
| AC-09 | Group identity | Under 1% wrong-player assignments among attributed shots and at least 85% correct attribution among eligible clear shots, broken down by scenario |
| AC-10 | Group rules | Balanced teams, blocked friendly fire, FFA scoring, ambiguous enrollment rejection, disconnection and final standings pass |

AC-01 through AC-08 cover the core release. AC-09 and AC-10 additionally gate group release. Report sample counts and uncertainty. Do not declare a configuration validated from a small set of correlated frames. Full test procedures and technical references are in [PLAN.md](PLAN.md).
