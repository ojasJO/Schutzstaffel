# Camera Match checkpoint

## Session Summary

The repository moved from a specification to a native Android and JVM implementation checkpoint, stabilized GitHub Actions CI, merged PR #1 (Filament renderer, animated projector, sounds, and local feedback), and completed a swarm pass (`afe4221`..`0785c3d`) covering the duel-only capability gate, serialized authority checks, YOLACT fixture parity tests and candidate evaluation, LAN hotspot reservation cleanup, `RoomHub` hardening, on-device torso feature extraction, and staged group calibration wiring. An independent `agy` review (`0adb5df8`) caught three group-mode blockers and hardening items, all of which were fixed and verified before pushing to `main`. The project is still in development pending physical-device verification and M7 release audits.

## Current Project State

- Branch `main`, remote `origin` at `ojasJO/Schutzstaffel`.
- Previous handoff tip was `e77e462` (following `05d77cf` and feature tip `d44e3d9`).
- PR #1 merged at `2274748` (`0e47208` Filament/projector/audio/haptics integration, `0d06e64` clear-color double array fix).
- Latest verified feature tip before this handoff update is `0785c3d42147c6265adaca0b0f5125df8c4688ce` (`afe4221`, `17b1ae0`, `f2e2bb7`, `6769fea`, `276fbca`, `16f3d58`, `0785c3d`).
- GitHub Actions run `50455034669` (`Build and test`) passed on `0785c3d`: `android` in 2m27s, `jvm` in 51s (`https://github.com/ojasJO/Schutzstaffel/actions/runs/50455034669`).
- Three untracked JVM crash logs remain in the repo root (`hs_err_pid34024.log`, `hs_err_pid36040.log`, `replay_pid36040.log`) and are intentionally left out of source control.
- `AGENTS.md`, Serena, and Ruflo state are local and ignored. No device credentials or server keys are required to read the project.

## Active Objective

Resume [PRD.md](PRD.md) and [PLAN.md](PLAN.md) from `main`. The next delivery gate is a fresh, offline two-phone duel and rematch with real on-device observations and latency measurements against the 100 ms freshness gate. Follow it with dedicated-server play across two separate networks, physical Filament/thermal profiling, held-out group attribution evaluation, and M7 release-variant audits.

## Changes Made

- M0 contains the pinned wrapper, SDK-free build, Android shell, and CI workflow (all `[x]`).
- M1 contains CameraX, versioned frame geometry, bundled YOLACT-Edge LiteRT model, `YolactDecoder` extraction, `YolactFixtureTest`, `tools/candidate-evaluation.md`, camera diagnostic, freshness replay tests, and on-device `TorsoFeature` extraction (observation/replay items marked `[x]`; hardware items open).
- M2 contains the pure reducer, session authority, Java Lite Protobuf schema (`MINOR = 1`), bounded frame codec, and deterministic room simulations (all `[x]`).
- M3 contains TLS links, LAN discovery and QR/direct invitation utilities, `LanHotspot` reservation cleanup, calibration/match screens, reconnect UI, and 20 `lan` unit tests.
- M4 contains a JVM entry point, installation distribution, Docker build definition (`camera-match-server:dev`), real TLS loopback tests, and runtime isolation audit (all `[x]`).
- M5 (merged in PR #1, `2274748`) contains `presentation/tools/generate_projector.py`, `projector.glb` (91,524 B), 4 WAV sounds (`confirm`, `impact`, `pulse`, `slide`), `Projector.kt` (Filament `TextureView` + `gltfio` + `Choreographer`), `WeaponLayer.kt` (`SoundPool` + haptics), `GameSettings`, mirrored controls, thermal policy, and `CameraDiagnostic`/`MatchScreen` integration.
- M6 contains local `GroupAppearance` enrollment/tracking, duel-only capability gate (`Welcome.qualified_groups`, `REJECTION_REASON_GROUP_UNQUALIFIED`), `GroupSessionBridge` (in-memory, per-frame cached attribution), staged `TRAIN` + `HELD_OUT` calibration UI, `GroupWiringTest`, and `RoomHubCapabilityGateTest` (shared FFA/team rules and capability gate item marked `[x]`).
- CI and build stabilization (`830048f`..`3261aa7`) aligned Filament to `1.75.0` for `compileSdk = 36`, hardened `LanIdentityTest`, configured `android-actions/setup-android@v4` with SDK 36, updated workflow actions to Node 24 versions, and ignored `**/bin/`.

## Architectural / Design Decisions

- `RoomAuthority` owns state and deadlines via a bounded single-writer worker mailbox (`canJoin` and `guardCommand` run inside the serialized writer). The plan calls for a coroutine mailbox; revisit that difference before closing the milestone.
- `RoomHub` defaults `qualifiedGroups = emptySet()` (duel-only) until physical-device attribution qualifies a specific group size.
- Use the 100 ms freshness gate, generation validation, and motion fences to reject stale results. Keep `yolact-edge.tflite` in production until a replacement is verified for licensing, mask quality, and device latency; stock MediaPipe Tasks SDK was disqualified due to telemetry.
- Keep frames, masks, tracks, and appearance features strictly on-device (`GroupSessionBridge` is in-memory only and clears on `WELCOME`, duel mode, abort/close, roster change, and `MatchController.close()`).
- Keep `compileSdk = "36"` and `targetSdk = "36"` with Filament `1.75.0` (`minCompileSdk = 1`) rather than prematurely requiring `platforms;android-37.0`.

## Dependencies Added / Removed

Gradle 9.6.1, AGP 9.3.1, Kotlin 2.2.10, Compose, DataStore, CameraX, LiteRT 1.4.1, Protobuf Java Lite, ZXing, Bouncy Castle, and Filament `1.75.0` are pinned in [the version catalog](gradle/libs.versions.toml). The dedicated JVM `runtimeClasspath` contains only `kotlin-stdlib:2.2.10`, `annotations:13.0`, `:game-core`, `:transport`, `:protocol`, `protobuf-javalite:4.33.4`, and `:authority` (no Android, LiteRT, Filament, or model artifacts).

## Environment / Configuration Changes

JDK 21 runs Gradle and the dedicated service; shared modules and Android target Java 11 bytecode. Android uses SDK 36 (`platforms;android-36`, `build-tools;36.0.0`) and min SDK 29. No physical phones are attached (`adb devices -l` returned 0 devices). Docker built `camera-match-server:dev` in a prior session. GitHub Actions uses `android-actions/setup-android@v4`, `actions/checkout@v7`, `actions/setup-java@v6`, and `gradle/actions/setup-gradle@v6`.

## Database / Schema Changes

No database or persistent player records. Preferences use on-device DataStore. [camera_match.proto](protocol/src/main/proto/camera_match.proto) is at `ProtocolVersion.MAJOR = 1`, `MINOR = 1` with `REJECTION_REASON_GROUP_UNQUALIFIED = 23` and `Welcome.qualified_groups = 7` (`GroupCapability`). Calibration transmits only numbered slots, stage, result, and `conflicting_slots`.

## API Contract Changes

`RoomHub.Peer.receive` accepts the same typed envelope for in-process and remote input. Shot claims carry an optional target slot and life ID. Reconnect credentials rotate and sequence continuity stays scoped to the authenticated session and match. LAN certificates are verified by exact fingerprint and dedicated hosts use TLS certificate and hostname verification. `Welcome` advertises exact qualified group rosters (empty = duel-only).

## Bugs Fixed

- Prior checkpoints: shared Gradle plugin classpath (`BaseVariant` fix), SDK-free root exclusion, LiteRT `1.4.1` dependency alignment, reconnect sequence baseline reset, calibration crosshair origin, CI `sdkmanager` setup, Filament `1.75.0` / SDK 36 alignment, and `LanIdentityTest` TLS 1.3 peer-abort race.
- PR #1 (`0d06e64`): Filament `1.75.0` `ClearOptions.clearColor` double array fix.
- Swarm & `agy` review remediation (`afe4221`..`0785c3d`):
  - Fixed duplicate `GroupAppearance.associate()` calls on the same `sceneTimeNanos` (Compose body + `shoot()`) by caching per-frame attribution in `GroupSessionBridge`.
  - Fixed group calibration UI so both `EnrollmentSample.TRAIN` and `EnrollmentSample.HELD_OUT` are captured per view (`0/2`).
  - Fixed `MatchController.reportGroupCalibration()` sending `RETRY` on non-final calibration stages by checking `calibrationSubject !in missingSlots`.
  - Excluded letterbox gray (`114`) padding pixels from `YolactModel.torsoFeature`.
  - Guarded `RoomHub.approve()` against already-closed peers and removed redundant `snapshot()` emission immediately after `attach()`.
  - Finished `LanHotspot.kt` reservation cleanup (no guessed addresses or wildcard listeners).

## Known Issues / Blockers

- Desktop YOLACT-Edge CPU inference took 400–488 ms (4–5× over the 100 ms freshness budget); phone latency and Android fixture parity remain unverified.
- Physical-device verification is open (0 phones attached): offline LAN duel/rematch, NSD-blocked/client-isolation handling, hotspot hosting UX, Filament `TextureView` transparency/layer order/surface recreation, focus-loss held-fire stop, reload deadline sync, reconnect non-replay, and 3×5-minute thermal profiling.
- Held-out group attribution evaluation (<1% wrong attribution, ≥85% correct attribution) has not been run on real hardware; production stays duel-only.
- M7 release-variant audit (no debug target selection, fake vision, insecure trust manager, embedded secrets, or cloud-only model downloads) and final delivery docs remain open.
- Minor hygiene: `LanHotspot.close()` throws off-main (unlike `LanDiscovery`), `LanDiscovery.track()` callbacks could marshal explicitly to `main`, CI notes Gradle `9.6.1` is out of date, and three untracked JVM crash logs sit in the repo root.

## TODO / Next Steps

1. Attach two physical Android phones on offline Wi-Fi (or hotspot), install `app/build/outputs/apk/debug/app-debug.apk`, and run the M1/M3/M5 verification matrix in [PLAN.md](PLAN.md) (`./gradlew :app:connectedDebugAndroidTest`, offline duel/rematch, camera latency benchmark, Filament layer/focus/thermal checks).
2. Evaluate faster standalone LiteRT person-segmentation candidates on device if YOLACT-Edge exceeds the 100 ms budget on phone hardware.
3. Run online dedicated-server play across two separate networks (M4 exit).
4. Run held-out group attribution trials before enabling any group capability gate (M6 exit).
5. Complete M7 release-variant audit, documentation/device matrix, and Gradle wrapper update if desired.

## Testing Status

- **Android build, lint, and unit tests**: `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest --max-workers=2 --console=plain` — `BUILD SUCCESSFUL` (locally and in CI run `50455034669`: `android` 2m27s).
- **SDK-free JVM suite, distribution, & isolation**: `Remove-Item Env:ANDROID_HOME,Env:ANDROID_SDK_ROOT -ErrorAction SilentlyContinue; .\gradlew.bat -PserverOnly=true :game-core:test :protocol:test :authority:test :transport:test :simulation:test :dedicated:test :dedicated:installDist :dedicated:dependencies --configuration runtimeClasspath --console=plain` — `BUILD SUCCESSFUL` (and CI run `50455034669`: `jvm` 51s).
- **Model integrity**: `python tools/import_yolact.py` passed (`yolact-edge.tflite` 8,752,416 B, SHA-256, MIT notices).
- **Independent review**: `agy` read-only review (`0adb5df8`, medium effort) findings remediated and re-verified.
- **Physical devices**: Not run (0 attached devices).

## Performance Notes

One eight-player simulated authority run processed 429 requests with p95 latency 1.31 ms, peak eight in flight, and ~1.9 MB used-heap increase. Desktop YOLACT-Edge CPU latency (400–488 ms) exceeds the 100 ms freshness budget. Physical-device frame age, rendering FPS, and thermal metrics remain unmeasured.

## Important Context

Read [PRD.md](PRD.md) and [PLAN.md](PLAN.md) in full before changing behavior. Keep [README.md](README.md) focused on the game concept; technical setup and measured status live in [DEVELOPMENT.md](DEVELOPMENT.md) and [dedicated/README.md](dedicated/README.md). Ruflo namespace `schutzstaffel` stores `m1-m6-swarm-checkpoint` alongside earlier checkpoints.

## Files Touched

- Build and CI: [.github/workflows/build.yml](.github/workflows/build.yml), [.gitignore](.gitignore), [gradle/libs.versions.toml](gradle/libs.versions.toml).
- Protocol, authority, and transport: [camera_match.proto](protocol/src/main/proto/camera_match.proto), [ProtocolVersion.kt](protocol/src/main/kotlin/dev/cameramatch/protocol/ProtocolVersion.kt), [WireCompatibilityTest.kt](protocol/src/test/kotlin/dev/cameramatch/protocol/WireCompatibilityTest.kt), [RoomAuthority.kt](authority/src/main/kotlin/dev/cameramatch/authority/RoomAuthority.kt), `RoomAuthorityTest.kt`, [RoomHub.kt](transport/src/main/kotlin/dev/cameramatch/transport/RoomHub.kt), `WireState.kt`, `RoomHubCapabilityGateTest.kt`.
- Vision and tooling: [YolactDecoder.kt](vision/src/main/kotlin/dev/cameramatch/vision/YolactDecoder.kt), [YolactModel.kt](vision/src/main/kotlin/dev/cameramatch/vision/YolactModel.kt), [LocalObservation.kt](vision/src/main/kotlin/dev/cameramatch/vision/LocalObservation.kt), [YolactFixtureTest.kt](vision/src/test/kotlin/dev/cameramatch/vision/YolactFixtureTest.kt), [candidate-evaluation.md](tools/candidate-evaluation.md).
- LAN: [LanHotspot.kt](lan/src/main/kotlin/dev/cameramatch/lan/LanHotspot.kt), `LanDiscovery.kt`, `LanNetworks.kt`, `LanHotspotTest.kt`, `LanDiscoveryTest.kt`, `LanNetworksTest.kt`, `LanIdentityTest.kt`, `LanInvitationTest.kt`.
- Presentation & App: `Projector.kt`, `WeaponLayer.kt`, `projector.glb`, 4 WAVs, [GroupSessionBridge.kt](app/src/main/kotlin/dev/cameramatch/app/GroupSessionBridge.kt), [MatchController.kt](app/src/main/kotlin/dev/cameramatch/app/MatchController.kt), [MatchScreen.kt](app/src/main/kotlin/dev/cameramatch/app/MatchScreen.kt), [GroupWiringTest.kt](app/src/test/kotlin/dev/cameramatch/app/GroupWiringTest.kt).
- Docs: [PLAN.md](PLAN.md), [DEVELOPMENT.md](DEVELOPMENT.md), [HANDOFF.md](HANDOFF.md).

## Suggested Starting Point For Next Agent

Attach two physical Android phones on shared Wi-Fi without internet (or a local hotspot), build and install `app/build/outputs/apk/debug/app-debug.apk` from `main`, and run the M1/M3/M5 physical-device checks in [PLAN.md](PLAN.md) (`./gradlew :app:connectedDebugAndroidTest`, Camera Check alignment/latency, Filament transparency/layer order, and offline duel/rematch). If phones are still unavailable, complete the M7 release-variant audit and clean up the untracked JVM crash logs.

### Suggested skills

Use `development-workflow` for milestone verification, `antigravity-method` for independent review at medium effort with a 25-minute timeout, `design-frontend` for Android UI/HUD polish, `security-audit` for the M7 release-variant and transport audit, and Ruflo memory/task tracking for continuity.
