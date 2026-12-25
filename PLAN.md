# Implementation plan | Native Android camera multiplayer

Read [PRD.md](PRD.md) first, then this file including the engineering appendix. Implement the application and both hosting paths in this repository. Begin by inspecting the existing worktree and applicable repository instructions. Preserve unrelated changes. If the repository is empty, bootstrap it. Use the PRD as the source of truth for gameplay. No third document is required.

## Execution instructions for Codex

- Work through the milestones in order. Continue through all unblocked tasks, including later independent tasks. A missing phone prevents hardware verification but does not block writing and testing the rules, networking, camera pipeline or dedicated service.
- Keep the build runnable at each checkpoint. Update the checklist only with evidence. Track implemented, tested and device-verified status separately. Record actual commands, outcomes, device details and unresolved blockers in the repository's development log.
- Deliver a Kotlin Android application, an embedded LAN authority, the same authority running in a headless JVM service, a reproducible build, tests and run instructions. No browser client or mandatory cloud dependency.
- Restrict scripted vision and simulated participants to automated tests or an unmistakable debug-only environment. Never count simulated matches as physical-device validation.
- Use bundled, distributable assets. If a model cannot be fetched or distributed, implement the actual adapter, model validation and reproducible import procedure. Record precisely what is missing. Keep live play unavailable until the model passes verification.
- Never upload frames, embeddings or tracks. Never implement inference in the authority. Do not deploy a public service or commit signing material to demonstrate local functionality.

## Milestones

### M0 · Reproducible workspace

- [x] Inspect JDK, Gradle, Android SDK, ADB, Docker and available devices. Preserve an existing package ID or use a neutral development namespace.
- [x] Pin compatible Android Gradle Plugin, Gradle wrapper, Kotlin, SDK and dependencies in a version catalog. Separate Gradle's runtime JDK from Android-compatible bytecode targets. Set up repository modules using appendix B.
- [x] Provide a headless build path for the JVM modules on a clean machine without an Android SDK. Keep shared code compatible with the Android minimum API. Add CI jobs for JVM tests, Android lint, unit tests and debug assembly.
- [x] Add a landscape activity with Home, Local, Internet, Settings and Camera Check routes. Implement permission denial and retry UI. No authentication dependency.

**Exit** A clean checkout builds the shell and runs a JVM smoke test. Document exact prerequisites and commands.

### M1 · Camera, model and reticle vertical slice

- [ ] Implement CameraX preview and analyzer with common viewport, bounded frame ownership and lifecycle cleanup. Add a debug overlay for crop, transform version, frame age, inference time and mask boundaries.
- [x] Implement an interface accepting a frame lease and returning an immutable local observation. Test inverse transforms and timestamps before integrating a model.
- [ ] Select a legally distributable candidate. Pin model source, version, checksum, labels, tensor contract and licenses. Supply tooling to reproduce the conversion and compare Android output with known-good fixture masks. Package a working CPU path first.
- [ ] Implement per-round mask evaluation, local calibration and no-target handling. Add a local practice view with touch input and a diagnostic result only. Keep all of this separate from scoring.
- [x] Add replay tests for empty frames, rapid pan, rotated crops, occlusion, ambiguous overlap and stale observations. Use synthetic geometry for unit tests and consented fixtures for ML validation.

**Exit** AC-03 and CV-01 through CV-06 have automated coverage where possible. Verify the actual camera on two phones. Record unverified cases.

### M2 · Deterministic game core and protocol

- [x] Implement a pure reducer with injected clock, typed commands, state snapshots and ordered events. Cover every rule in PRD section 3. Use integer monotonic milliseconds for authority deadlines. Keep device camera timestamps in their own clock domain.
- [x] Define Protobuf schemas, golden wire fixtures, session validation and one room mailbox. Assign sequence numbers per authenticated session and match. Keep sequence continuity on resume and issue a new match ID on rematch.
- [x] Implement the in-memory host adapter and a simulated remote client through the same command boundary. Run identical traces through both. Test malformed frames, stale lives, early shots, duplicate inputs and invalid slots.
- [x] Build a test harness that advances a fake clock with no real sleeps. Assert invariants after every action including HP bounds, magazine capacity, score monotonicity and one elimination per life.

**Exit** AC-02 passes. The following deterministic cases are mandatory.

| Given | Input | Expected |
|---|---|---|
| Active opponent, 100 HP | Legal hits at 0, 200, 400, 600, 800 ms | 0 HP, one point, 20 rounds left |
| Same final command | Retry identical sequence | Same response, no extra point or round |
| Empty scene | 25 misses from 0 through 4800 ms | 0 rounds until reload completes at 6800 ms |
| Opponent eliminated at 800 ms | Advance through 5800 ms | New life, 100 HP, protection until 8800 ms unless firing |
| Old target life ID | Otherwise legal shot after respawn | One round consumed, zero damage |
| Match expires at T | Command at exactly T | Rejected, final score unchanged |

### M3 · Two-phone LAN game

- [ ] Implement TLS framing, bounded per-peer queues, time probes and session resumption. Add local discovery, QR pairing and verified manual entry. Test a Wi-Fi network without internet and ensure the socket uses that network.
- [ ] Wire Home → Create or Join → Lobby → Calibration → Countdown → Match → Results → Rematch. Connect the host through the in-process adapter. Both phones use their own observations.
- [ ] Implement the HUD and immediate firing feedback. Reconcile ammo and confirmed damage. Handle disconnect, foreground loss and host termination with the same deadlines on all peers.
- [ ] Test NSD blocked with direct routing available, then test genuine client isolation. Distinguish the failure messages. Verify teardown and immediate room recreation.

**Exit** AC-01, AC-02, AC-05 and LAN portions of AC-06. Demonstrate a fresh offline install and completed match. A socket echo test alone is insufficient.

### M4 · Dedicated service

- [x] Package the same room authority as a headless JVM service with a configurable listener, TLS, bounded room registry, admission checks, expiry and graceful shutdown. Provide a Dockerfile and local run command. Document certificate configuration for a test device.
- [x] Implement internet create, code entry, host admission and owner reassignment. Move the client between transports only before room creation or joining.
- [x] Add loopback integration tests with real framed connections, separate rooms, dropped replies, reconnect token rotation and delayed commands. Assert canonical state equivalence against M2.
- [x] Run simulated eight-player sessions. Track memory, queue backlog and p95 command latency. Inspect the runtime dependency graph and packaged files for Android, ML and model artifacts.

**Exit** AC-04, AC-05 and AC-06. Verify online play on separate connections when a test deployment is available.

### M5 · Presentation and sustained performance

- [ ] Replace the temporary overlay with an original animated GLB, Filament rendering, recoil, reload, sounds and optional haptics. Verify transparency, layer order and correct disposal on surface changes.
- [ ] Implement mirrored controls, reduced motion, accessible symbols, device insets and UI feedback for invalid targets and poor tracking. Test pointer cancellation and backgrounding mid-burst.
- [ ] Compare CPU and supported accelerator profiles. Measure end-to-end observation age and thermal changes, including a phone hosting the hotspot. Implement quality reduction and recovery with hysteresis.

**Exit** AC-07 and AC-08. Publish measured values separately from targets.

### M6 · Individual recognition and group modes

- [ ] Follow PRD section 6. Add synchronized enrollment stages and local appearance matching. Only slot numbers, stage and status cross the network. Invalidate stale calibration on roster change.
- [ ] Add track association, independent held-out evaluation, rejection margins and reacquisition after loss. Test similar outfits, crossing tracks and occluded participants.
- [x] Implement FFA and team rules in the shared core. Test with simulated participants independently of the visual evaluation. Enable live group sizes through explicit capability gates.
- [ ] Measure both wrong attribution and refusal rate. If tests fail, retain working duels, document failed scenarios and keep affected group sizes disabled. Do not silently replace individual scoring with team-only scoring.

**Exit** AC-09 and AC-10 for every enabled configuration.

### M7 · Delivery and regression checks

- [x] Run the automated suite from a clean checkout. Provide setup, offline play, dedicated service startup, permissions, troubleshooting and a device test matrix in README.md.
- [x] Produce a debug APK, JVM distribution and container build instructions. List paths, model checksum, dependency notices, actual test results and remaining hardware checks. Keep release keys outside source control.
- [x] Verify that no debug target selection, fake vision, insecure trust manager, embedded developer secret or cloud-only model download entered the release variant.

See [delivery evidence and audit limits](DELIVERY.md) and the [clean CI run](https://github.com/ojasJO/Schutzstaffel/actions/runs/50469430931). Physical acceptance checks remain open.

## Follow-up work without phones

The 100 ms observation gate stays in force. All 57 measured Galaxy M55 observations and all 73 OnePlus Nord 3 5G observations missed it. On the OnePlus, median observation age at analysis start was already about 112 ms. Measure capture-to-analysis delay and benchmark accelerated inference end to end. The 320-pixel YOLO26n-seg export is a desktop candidate for further evaluation. See the [candidate notes](tools/candidate-evaluation.md).

1. Keep lobby commands in sequence when the roster changes. Exercise stale Configure and Start requests, cached retries, and the next valid command through the production room protocol. The authority should validate the roster revision inside its single writer.
2. Keep the camera error and readiness state tied to the active preview generation. When analysis recovers, clear the previous failure only after the new preview produces an observation. Discard queued UI updates from invalidated previews.
3. Prepare a smaller standalone LiteRT instance-segmentation profile. Require pinned weights and license, a known-good positive mask and blank control, and desktop repeatability before adding an Android profile. Keep the existing production model and threshold until measurements establish that a replacement preserves mask quality and meets the freshness budget. The desktop part is done: [wide inputs derived from the pinned weights](tools/candidate-evaluation.md#smaller-inputs-from-the-same-weights) can be loaded in debug builds. On the M55 they are faster but still miss the budget, because the camera delay alone uses it. Judging mask quality with real players is open.
4. Rebuild the APK, run Android lint and unit tests and the SDK-free JVM suite, and audit the rebuilt release. Record which checks ran locally. Leave the offline duel, separate-network play, and group and thermal qualification open until hardware is available.

## Expected verification commands

Provide these Gradle tasks or document equivalent commands if an existing build uses other names. On Windows replace the wrapper invocation with gradlew.bat. The serverOnly project property is a build convention to implement in M0.

~~~sh
./gradlew -PserverOnly=true :game-core:test :protocol:test :authority:test :transport:test :simulation:test :dedicated:test :dedicated:installDist
./gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest
./gradlew -PserverOnly=true :dedicated:dependencies --configuration runtimeClasspath
docker build -f dedicated/Dockerfile -t camera-match-server:dev .
~~~

## Engineering appendix

Use these contracts throughout the milestones. Bracketed numbers refer to the implementation references at the end.

## A. Native implementation stack

| Layer | Choice and responsibility |
|---|---|
| App | Kotlin, Android SDK, Gradle Kotlin DSL, AndroidX lifecycle, coroutines and StateFlow |
| Device baseline | Proposed Android 10+ API 29, arm64-v8a. Qualify by sustained performance. Target the current supported SDK at build time |
| UI | Jetpack Compose menus and controls, AndroidView for camera and rendering surfaces |
| Camera | CameraX Preview, PreviewView, ImageAnalysis, common ViewPort and UseCaseGroup [9,10] |
| Rendering | Filament Android, gltfio, one animated GLB from Blender, transparent overlay [11] |
| HUD | Compose Canvas for reticle and bars. Keep per-frame animation separate from lobby state |
| Inference | Bundled LiteRT Kotlin runtime, compiled model where supported, CPU reference path and measured GPU option [5] |
| Model | Benchmark a nano instance segmenter such as YOLO26n-seg exported to LiteRT. Keep person detections only [6,7] |
| Tracking | Kotlin implementation of short-lived box association using motion and overlap, informed by ByteTrack [8] |
| Appearance | Masked torso colour histograms first. Optional mobile appearance encoder after measured need |
| Native helpers | Add C++ via JNI or OpenCV only if profiling identifies preprocessing or tracking bottlenecks |
| Motion and feedback | SensorManager for cosmetic sway, SoundPool for short audio, platform haptics |
| Transport | Java sockets and JSSE TLS on Android and JVM, Kotlin coroutines on bounded I/O dispatchers [12] |
| Protocol | Protocol Buffers with generated Java Lite classes accessible from Kotlin, explicit length framing |
| LAN | NsdManager DNS-SD, Android Network socket routing and optional local-only hotspot [13–16] |
| Dedicated service | Kotlin/JVM on a supported JDK 21 distribution, Linux container, one process with multiple rooms |
| Persistence | DataStore for preferences, RAM for live sessions. No persistent player records required |
| Testing | JUnit, coroutine test scheduler, Android instrumentation, recorded fixtures with permission, Perfetto and Android Studio profiler |

Use one rendering engine. Do not introduce a separate OpenGL renderer for HUD effects. Start the first vertical slice with an animated 2D overlay so renderer integration cannot block camera and scoring tests. No Unity or ARCore dependency is required for the specified features.

## B. Project structure and deployment boundaries

| Gradle module | Responsibilities |
|---|---|
| :app | Android entry point, permissions, navigation, dependency wiring |
| :camera | CameraX binding, frame leases, geometry and timestamps |
| :vision | LiteRT, preprocessing, mask decoder, tracking and enrollment |
| :presentation | Filament, HUD, feedback, touch and accessibility |
| :protocol | Protobuf schemas, generated messages and compatibility fixtures |
| :game-core | Pure Kotlin rules, state transitions, deadlines and scoring |
| :authority | Room actor, session registry, snapshots and command validation |
| :transport | JVM/Android compatible framing, sockets and bounded queues |
| :lan | Android discovery, hotspot, trust setup and embedded host lifecycle |
| :dedicated | Linux JVM entry point, room directory, metrics and shutdown |
| :simulation | Fake clients, virtual clock, event replay and network fault tests |

Keep Android classes out of the game core and authority. The dedicated dependency graph must exclude camera, vision, rendering, Android UI and model weights. Inject transport and clock interfaces. A command handler takes current state, authenticated action and authority time and returns a new state plus ordered events. Replay a deterministic trace through both deployments and compare canonical snapshots.

Typical internal types include PlayerState(slot, team, lifeId, hp, ammo, nextFireAt, reloadUntil, respawnAt, protectedUntil, connected), MatchState(id, revision, phase, rules, players, scores, endsAt), and LocalObservation(frameId, capturedAt, transformVersion, tracks). LocalObservation is never a wire type.

Build an Android debug APK for hardware testing, a signed release bundle for distribution and a separate JVM container for internet rooms. Pin compatible dependencies and model hashes. Run schema compatibility tests on every release. Deploy to one nearby region first. Monitor active rooms, sessions, command latency, outbound queue age, disconnects, rejected inputs and memory. Capacity is a load-test result.

## C. Camera, vision and timing

### Frame ownership

Bind the rear main lens in landscape with a common preview and analysis crop. Request 1280×720 preview at 30 FPS and a smaller analysis stream such as 640×360. Inspect actual selected dimensions and crop rectangles. Disable automatic lens switching and digital zoom where feasible. Avoid independent stabilization or mirroring that changes alignment.

Use ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST with one analyzer and one inference in flight. Drop work when busy. Copy needed pixels into a reusable owned buffer before closing the ImageProxy, or hold it until synchronous consumption completes. Always close it in a finally block. Avoid converting every camera frame to JPEG or allocating a Bitmap for every analysis pass. Handle YUV row stride, pixel stride, rotation, colour range and padding explicitly. Never feed the composited weapon or HUD into the model.

### Model pipeline

1. Rotate and crop the analysis buffer to the agreed orientation. Letterbox into a fixed tensor, initially 320×320, with a 416×416 comparison build. Save scale and padding per frame.
2. Apply the exact input normalization or quantization specified by the exported tensor. Run inference locally. Compare float, FP16 and calibrated INT8 on representative devices.
3. Decode using the exported graph's actual tensor shapes, class order and output semantics. Apply suppression only if the graph requires it. Filter person predictions, reconstruct individual masks and undo padding. Reconstruct masks only for candidates needed for tracking, identification or reticle testing.
4. Associate visible detections with local tracks. Compute appearance from the original camera pixels inside the torso mask. Publish immutable results with frame ID, camera timestamp, transform version, confidence and local track ID.
5. Keep a small timestamped result ring. Overwrite old entries and discard all pending observations on lens changes, rotation, pause or session changes.

Export is an offline developer activity. Package the validated model and a manifest with SHA-256, input shape, quantization, class map, decoder version and compatible runtime. Compare a fixed fixture set against the desktop model before release. A generic pretrained model filtered to people still computes its other classes. Train a smaller person-only model only if benchmarks justify the effort. Review the selected weights and software distribution terms before committing to a release [7].

### Reticle geometry

Define the reticle in the actual visible preview rectangle, independent of the phone's full display dimensions. Let A map analysis pixels to preview pixels using CameraX crop and rotation metadata. Let B map analysis pixels to model input including rotation and padding. For preview reticle p, sample the model at B × inverse(A) × p. Apply the output stride if the mask grid is smaller than the input. Reject out-of-bounds or non-invertible transforms. Version the transform so stale observations cannot survive a layout change.

Use the centre pixel plus a small circular neighbourhood to suppress noisy edges. Initial tuning requires the centre inside the visible mask and at least 60% mask support over a radius of roughly 0.5% of the shorter preview dimension. Calibrate with actual mask resolution. If two credible masks claim the same centre, reject attribution. Never expand a bounding box into a valid hit area or count a predicted track through cover. Segmentation can still hallucinate obscured limbs. Test partial occlusion explicitly.

### Aligning a shot with the displayed frame

Capture input on a monotonic clock. Camera capture, analysis completion and actual display presentation are separate times. A smooth 60 Hz UI does not imply 60 fresh masks each second. Record frame arrival, inference completion and input timestamps. Check the camera timestamp domain before comparing it with elapsedRealtimeNanos. If unknown, estimate from frame arrival and measure error, or use a timestamped custom preview compositor for stricter alignment.

For the prototype, select the newest completed observation consistent with the estimated displayed frame. Start with a 100 ms maximum age and reject observations after rapid pans or transform changes. If stale, the shot consumes ammo and has no target. Never wait indefinitely for a later frame or reuse a future observation to grant damage. For sustained automatic fire, re-evaluate every round. Track age-related misses separately. At 10 inferences per second the interval alone is 100 ms, so low-end devices may fail the freshness gate. Tune with replay measurements before widening it.

Debug builds that use a derived model size test a different rule for duels. A shot waits at most 500 ms for the frame nearest the displayed scene, and that frame must be within 100 ms of the scene and no newer than the shot. The [delayed hit notes](tools/yolact-model.md#delayed-hits-in-debug-builds) give the details. The rule above still governs release builds.

## D. Hosting, discovery and deployment

### LAN listen server

The host starts an in-process authority scoped to the room and a TLS listener on the selected LAN interface. Its own player connects through an in-memory adapter and submits the same commands as remote clients. All clients pass through the same rule checks. This removes a redundant network hop for the host and leaves a small host latency advantage.

- Join a shared Wi-Fi network or a player's hotspot. Optionally create a local-only hotspot with WifiManager. Keep its reservation open for the room lifetime. No cloud request is required.
- Advertise a DNS-SD service such as _camgame._tcp. with protocol major, opaque room ID and availability. Resolve the actual port and address. Never broadcast join secrets in discovery metadata.
- Generate an ephemeral host key and certificate for the room. The join QR contains the endpoint, room ID, expiring invitation and certificate fingerprint. Verify the expected certificate for this session before transmitting credentials. Nearby discovery can use a short authentication string compared on both screens and explicit host approval. Reject unverified changes. Do not disable TLS validation globally.
- Bind outgoing sockets to the selected Wi-Fi Network before connecting when cellular is the default. Handle IPv6 addresses and interface scopes. Manual address or QR helps when multicast is blocked. Neither bypasses access-point client isolation. Switch to a hotspot or internet room if direct traffic is blocked.
- Request CAMERA at point of use. Declare INTERNET and ACCESS_NETWORK_STATE. Add Wi-Fi permissions appropriate to the chosen hotspot API. For local-only hotspot creation on modern targets handle NEARBY_WIFI_DEVICES, and older platform location requirements where applicable. For direct LAN use when targeting API 37+ on Android 17+, handle ACCESS_LOCAL_NETWORK [13–16]. Permission denial should leave internet play available if camera and internet are usable.
- Keep the game foreground and the screen awake during active play. Release camera on backgrounding. If the LAN host backgrounds, suspend the room, freeze deadlines and allow a short recovery window if the process survives. On process loss or expired recovery, clients end the match as aborted. No automatic election in version 1.

### Dedicated server

Run the same authority module in a Linux JVM service. Clients open outbound TLS connections to a configured hostname using normal certificate and hostname verification. Bind the service directly or use a TCP-capable load balancer. An HTTP-only reverse proxy cannot forward the proposed raw socket protocol without a TCP listener.

- Generate a random, short-lived six-digit room locator with collision checks. Throttle lookup attempts and require host approval or an additional invitation secret. A code alone is guessable.
- The lobby owner selects settings and starts the game. The service owns the live state. If the owner leaves, reassign administrative control to a connected participant. An active match can continue if enough players remain.
- Start with one instance, a bounded room registry and in-memory sessions. Expire empty rooms, abandoned lobbies and results after configurable deadlines. A process restart loses active matches. Report the interruption honestly.
- For scaling, assign each room to one worker. Route reconnects to that worker through a room directory or a connection gateway. Drain workers during deploys. Introduce shared storage only for durable history or recovery requirements. No inference workers, model registry or GPU server belongs in the runtime deployment.

### Common authority execution

Use a single writer per room, backed by a coroutine mailbox and an injected monotonic clock. Validate ingress size and session membership before enqueueing. Stamp receive time and a stable ingress order at the room boundary. Process commands and timer deadlines in order. Wake on input or the next deadline. Periodic housekeeping can run at 20 Hz without forcing every shot to wait for a tick. All socket writes use separate bounded queues. Coalesce superseded snapshots, preserve ordered gameplay events and disconnect a persistently slow peer before memory grows without bound.

## E. Protocol and consistency

Use a persistent reliable TCP connection with TLS, TCP_NODELAY and length-prefixed Protobuf messages. One writer coroutine per connection prevents interleaved frames. Read the four-byte big-endian length, reject zero or values above 16 KiB before allocation, then read exactly that many bytes. Distinguish a disconnect from a truncated message. Support an explicit major version and additive minor changes. Never reuse retired field numbers.

| Direction | Message | Essential fields |
|---|---|---|
| Client to authority | Hello, Join, Resume | protocol, build, room locator, session credential, last event seen |
| Authority to client | Welcome | room ID, slot, session generation, private reconnect token, rules |
| Client to authority | Ready, CalibrationStatus | roster revision, stage, ready or retry |
| Authority to all | LobbyState, CalibrationStage | slot roster, sides, stage, revision |
| Authority to all | MatchStart | match ID, start and end times, immutable rules |
| Client to authority | Shot | match ID, sequence, shooter life ID, local shot time, optional target slot and observed target life ID |
| Client to authority | Reload | match ID, sequence, shooter life ID |
| Authority to shooter | CommandResult | sequence, accepted flag, reason, confirmed ammo, next legal fire time |
| Authority to all | Damage, Eliminated, Respawned | event ID, slots, life IDs, HP, score changes, deadlines |
| Both | Ping, Pong | nonce and timing samples |
| Authority to client | Snapshot | revision, last processed command, last event, phase, deadlines, roster state, scores |
| Authority to all | MatchEnd, Aborted | final revision, scores and reason |

The authenticated session determines the sender. A client never supplies damage, final health, team authority, scores or another player's credentials. Omit the optional target on a miss. Send one command per round, including misses. Avoid independently ordered fire and hit messages that could double-count or disagree.

### Authoritative shot transaction

1. Verify membership, match and sequence. Duplicate commands replay the cached acknowledgement or return current state without applying damage.
2. Advance due deadlines through receive time. Reject stale life IDs, dead shooters, empty magazines, ongoing reloads and excessive fire rate. Use authority time for enforcement. Client timestamps are diagnostic.
3. Consume one round, update cadence, cancel the shooter's protection and schedule reload if empty. Do this even when target attribution fails.
4. If target is missing, self, disconnected, dead, protected, friendly or has a different life ID, resolve zero damage. Retain the ammunition change.
5. Otherwise subtract up to 20 HP. At zero, emit exactly one elimination, update score, cancel target reload and schedule respawn. Increment life ID on respawn.
6. Commit one revision, acknowledge the shooter and broadcast ordered effects. On a gap, request a snapshot. Do not replay sounds for events already applied.

For jitter, use a 200 ms server cadence with at most 30 ms early tolerance. For an accepted shot, advance the next allowed deadline from the later of the prior deadline and receive time. This prevents repeated early shots from compounding their advantage. Do not bank idle time or send catch-up bursts. Strict arrival ordering favours low latency. Document this limitation before competitive play.

### Synchronization and recovery

Send time probes at join and periodically. With local send and receive times t0 and t3 and authority receive and send times t1 and t2, estimate offset as ((t1 − t0) + (t2 − t3)) / 2. Prefer low-RTT samples and smooth UI adjustments. Use authority deadlines for the countdown, respawn, protection and reload. A changed phone wall clock must have no effect.

Apply local animation and provisional ammo immediately. Keep a bounded list of pending input sequences. On acknowledgement, restore authoritative state, remove acknowledged inputs and reapply only pending predictions. Never predict a confirmed elimination. Broadcast changes immediately and send a full snapshot every two seconds and on reconnect.

Proposed heartbeat interval is two seconds. After six seconds without traffic, mark the connection unavailable and block local firing. Reserve the slot for ten further seconds. Resume through a single-use rotating token, invalidate the old connection, clear pending shots and reconcile a full snapshot. Preserve health and cooldowns. No reconnect protection. In a duel, pause on confirmed connection loss once per player and abort if recovery fails. In groups remove expired slots and end early if a side is empty or fewer than two participants remain. Require recalibration if the client lost its local gallery. A room cannot reconstruct it.

### Traffic budget

At eight players and five rounds per second the maximum ordinary input rate is 40 shots per second. With an illustrative 64-byte encoded shot, that is 2,560 bytes/s inbound before transport overhead. Broadcasting an 80-byte damage event to eight peers for each shot would add 25,600 bytes/s outbound. Budget separately for acknowledgements, additional events, snapshots, TLS and retransmissions. Measure encoded sizes. The design needs no continuous pose or camera stream. TCP retransmission can stall later events under loss, so test impaired Wi-Fi before changing transport.

## F. Rendering, performance and Android lifecycle

Compose the display in three layers. CameraX owns the background. Filament renders a transparent, screen-relative first-person weapon with a fixed perspective and no real-world anchoring. Compose draws the topmost HUD and touch regions. Prototype a compatible PreviewView texture-backed path with a translucent renderer surface and verify z-order, alpha, rotation, latency and surface recreation across manufacturers. If compositing costs too much, retain the animated sprite option or implement a single custom compositor.

Bundle one GLB per gun in the cosmetic collection. Every GLB has the same Idle, Fire and Reload clips, so one renderer shows all of them and holds one model in memory at a time. Fire clips fit within the 200 ms shot interval. Reload clips last exactly 2 seconds, and their sounds are scheduled from the same deadline. Reuse CC0 models and sounds, and list each file in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The release audit rejects models and sounds that are not listed.

Start with a shared material, baked textures and simple lighting. Align reload progress with the authoritative deadline and cancel clips on death. Small damped cosmetic recoil and gyro sway affect only the weapon. No virtual aim offset. Pool muzzle particles. Preload short audio samples and avoid camera-frame work on the UI thread.

| Work | Proposed initial budget | Response if missed |
|---|---|---|
| Preview | 30 FPS, 33.3 ms between frames | Lower preview resolution and inspect camera stream combinations |
| UI and weapon | 60 Hz preferred, 30 Hz fallback | Lower particle count, material complexity and render scale |
| Vision | 15–20 fresh results/s preferred | Compare CPU vs GPU and smaller inputs. Measure full pipeline age |
| Input to local feedback | p95 under 50 ms | Remove main-thread work and delayed audio loading |
| LAN confirmation | p95 under 100 ms on controlled Wi-Fi | Inspect queue delays, retransmits and clock sampling |
| Online confirmation | p95 under 200 ms in the chosen region | Measure separately by network and region |
| Sustained play | Three consecutive five-minute rounds | Record temperature, frame times, memory and host load |

Monitor thermal status and available thermal headroom where supported [17]. Apply hysteresis before raising quality again. Reduce effects first, then cap rendering, then compare smaller validated inference profiles. Keep the model's preprocessing matched to its export. If masks become too stale to play fairly, warn and stop competitive scoring for that client. Do not silently grant hits from older frames. Test the host with hotspot, camera, ML and renderer active together.

On pause, release camera, audio focus, stale detections and input state. On resume, recreate surfaces, warm the model, recheck alignment and request a snapshot. Observe network changes and close stale sockets. Stop discovery after connecting. Release NSD registration, server listener, hotspot reservation, coroutines, graphics resources and local gallery at exit.

## G. Verification matrix

- **Rules.** Verify five-hit elimination, full-magazine timing, death during reload, first protected shot, friendly fire, expiry boundaries, draws, duplicated commands and old-life hits.
- **Geometry.** Use synthetic masks at centre and edges with 4:3, 16:9 and tall displays, both landscape rotations, letterboxing and cropped previews. Require transform round trips within one analysis pixel before measuring model quality.
- **Vision.** Evaluate annotated shots with visible and occluded bodies, dark rooms, backlight, quick pans, neutral clothing, similar outfits, crossings, reflections and nonparticipants. Split evaluation by person, clothing and location. Record false hits, wrong-player hits, missed opportunities and deliberate abstentions separately.
- **Group release gate.** Proposed target of under 1% wrong-player assignments among attributed shots and at least 85% correct attribution among eligible clear shots. Report both metrics by scenario, including sample counts and confidence intervals. Reject a system that achieves high precision by refusing almost all shots. With zero errors in 300 independent trials the approximate one-sided 95% upper bound is still about 1%. Correlated frames from one burst are not independent trials.
- **Networking.** Test airplane mode with Wi-Fi enabled, hotspot without upstream internet, isolated campus Wi-Fi, blocked discovery, cellular fallback, lost host, changed interface, expired tokens, duplicate sequences and reconnect during respawn. Simulate 30, 100 and 200 ms RTT and 1–5% packet loss.
- **Performance.** Profile at least one entry, midrange and high-end phone, both client and host roles. Record p50/p95/p99 frame age, analysis duration, input feedback, confirmation latency, thermal state and battery change. Include 15-minute sustained runs.
- **Isolation.** Inspect serialized messages and server dependencies. Verify fresh offline startup without model downloads, no camera data on the wire, no file-backed appearance cache and no inference library in the server.
- **Operations.** Run eight simulated players per room with firing, reconnects and timeouts. Increase room count until latency or memory targets fail. Exercise graceful shutdown and verify no orphaned room jobs.

## Implementation references

1. [Android camera-tag product listing](https://play.google.com/store/apps/details?id=com.hatchify.arblast) · Gameplay precedent, vendor description only.
2. [Phone flash-based tag product listing](https://apps.apple.com/in/app/flash-tag-ar/id1343499972) · Alternative optical interaction.
3. [ML Kit selfie segmentation](https://developers.google.com/ml-kit/vision/selfie-segmentation) · Foreground confidence mask.
4. [ML Kit pose detection](https://developers.google.com/ml-kit/vision/pose-detection) · Single-person limitation.
5. [Google LiteRT](https://github.com/google-ai-edge/LiteRT) · Edge runtime and Android examples.
6. [Ultralytics instance segmentation](https://docs.ultralytics.com/tasks/segment/) and [LiteRT export](https://docs.ultralytics.com/integrations/litert) · Model output and conversion.
7. [Ultralytics licensing](https://www.ultralytics.com/license) · Distribution options.
8. [ByteTrack reference implementation](https://github.com/FoundationVision/ByteTrack) · Detection association.
9. [CameraX image analysis](https://developer.android.com/media/camera/camerax/analyze) and [ImageInfo](https://developer.android.com/reference/androidx/camera/core/ImageInfo) · Frame handling.
10. [CameraX transform output](https://developer.android.com/media/camera/camerax/transform-output) · Coordinate mapping.
11. [Filament](https://github.com/google/filament) · Android renderer and glTF loading.
12. [Android TLS guidance](https://developer.android.com/privacy-and-security/security-ssl) · Socket authentication.
13. [Android network service discovery](https://developer.android.com/develop/connectivity/wifi/use-nsd) · LAN advertising and discovery.
14. [Local-only hotspot](https://developer.android.com/develop/connectivity/wifi/localonlyhotspot) · Offline network creation.
15. [Android local network permissions](https://developer.android.com/privacy-and-security/local-network-permission) · LAN permission requirements.
16. [Android Network](https://developer.android.com/reference/android/net/Network) · Per-socket routing.
17. [Android Thermal API](https://developer.android.com/games/optimize/adpf/thermal) · Sustainable workload adaptation.

