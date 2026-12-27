# Camera Match checkpoint

This checkpoint predates the current guns, person model and hit rule. Read the first section of [DEVELOPMENT.md](DEVELOPMENT.md) and the [model notes](tools/person-model.md) first. Links to removed files open the last version that had them.

## Session Summary

The newest follow-up from `8787da7` prepares smaller camera model inputs. `tools/resize_yolact.py` derives them from the pinned weights, and debug builds can load one for measurement. Gameplay still uses the pinned 550x550 model and the 100 ms freshness cutoff. On the M55, 486x230 cut median frame age from 417 to 237 ms, but no frame met 100 ms. About 100 ms passes before analysis starts, so a smaller model cannot meet the limit alone. See the [phone results](tools/candidate-evaluation.md#wide-inputs-on-the-sm-m556b).

Latest follow-up from `2586900` adds C++ camera preprocessing and a benchmark for Kotlin and C++ on the same input. Gameplay still uses the pinned YOLACT-Edge model and the 100 ms freshness cutoff. The same follow-up fixes stale lobby command sequencing and checks the active camera preview generation at shot and calibration input.

The Windows host test produced byte-identical Kotlin and C++ tensors across eight rotation and chroma layout cases. Median preprocessing dropped from **8.257 ms to 3.249 ms**, with p95 dropping from **10.334 ms to 4.606 ms** over 50 timed synthetic runs. Android Kotlin compilation, vision unit tests, native Android builds for four ABIs, and debug APK assembly passed. The APK contains all four native libraries. Rebuild the signed release and rerun the release audit after this change.

The OnePlus Nord 3 5G on Android 16 passed all eight YUV parity cases and five inference fixture profiles. C++ reduced median live preprocessing from 3.97 ms to 2.86 ms. Across 73 observations, none met the 100 ms freshness limit. Median age at analysis start was about 112 ms before inference ran. The debug NNAPI profile measured 45 ms median inference on a prepared image. Live NNAPI and sustained performance remain open. See the [OnePlus results](tools/candidate-evaluation.md#oneplus-nord-3-5g-on-android-16).

Duel mode skips appearance extraction and stops mask decoding when it detects multiple people. The desktop probe shortlisted the 320-pixel YOLO26n-seg export for further evaluation. Android lint, 85 Android and JVM unit tests, the dedicated distribution, and the rebuilt release APK audit passed. The connected Gradle task completed without reporting test cases. Phone fixture tests ran through the debug benchmark instrumentation.

The repository moved from a specification to a native Android and JVM implementation checkpoint, stabilized GitHub Actions CI, merged PR #1 (Filament renderer, animated projector, sounds, and local feedback), and completed a swarm pass (`afe4221`..`0785c3d`) covering the duel-only capability gate, serialized authority checks, YOLACT fixture parity tests and candidate evaluation, LAN hotspot reservation cleanup, `RoomHub` hardening, on-device torso feature extraction, and staged group calibration wiring. An independent `agy` review (`0adb5df8`) caught three group-mode blockers and hardening items, all of which were fixed and verified before pushing to `main`. The project is still in development pending physical-device verification. See [the delivery report](DELIVERY.md) for subsequent M7 results.

## Current Project State

- Branch `main`, remote `origin` at `ojasJO/Schutzstaffel`.
- Previous handoff tip was `e77e462` (following `05d77cf` and feature tip `d44e3d9`).
- PR #1 merged at `2274748` (`0e47208` Filament/projector/audio/haptics integration, `0d06e64` clear-color double array fix).
- Latest verified feature tip before this handoff update is `0785c3d42147c6265adaca0b0f5125df8c4688ce` (`afe4221`, `17b1ae0`, `f2e2bb7`, `6769fea`, `276fbca`, `16f3d58`, `0785c3d`).
- GitHub Actions run `50455034669` (`Build and test`) passed on `0785c3d`: `android` in 2m27s, `jvm` in 51s (`https://github.com/ojasJO/Schutzstaffel/actions/runs/50455034669`).
- The three JVM logs reported in the earlier workspace were absent from the delivery checkout.
- `AGENTS.md`, Serena, and Ruflo state are local and ignored. No device credentials or server keys are required to read the project.

## Active Objective

Resume [PRD.md](PRD.md) and [PLAN.md](PLAN.md) from `main`. The next delivery gate is a fresh, offline two-phone duel and rematch with real on-device observations and latency measurements against the 100 ms freshness gate. Follow it with dedicated-server play across two separate networks, physical Filament/thermal profiling, held-out group attribution evaluation.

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
- Use the 100 ms freshness gate, generation validation, and motion fences to reject stale results. `yolact-edge.tflite` stayed in production until a replacement was verified for licensing and mask quality. RTMDet-Ins on NCNN has since replaced it, and its latency on phones is still to be measured. Stock MediaPipe Tasks SDK was disqualified due to telemetry.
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
- Lobby and crosshair refresh: `MatchScreen` read the frame history only when other state changed, so **Ready** could stay disabled and the crosshair could freeze during a round. It now follows the 40 ms clock. This affected every build, including release.

## Known Issues / Blockers

- The [Galaxy M55 results](tools/candidate-evaluation.md#samsung-sm-m556b-on-android-16) from before the C++ change show five inference profiles passed the reference bounds. With the GPU profile, median live observation age was 293 ms and zero of 57 frames met the 100 ms freshness budget. End-to-end timing after the C++ change remains open.
- Physical-device verification is open (0 phones attached): offline LAN duel/rematch, NSD-blocked/client-isolation handling, hotspot hosting UX, Filament `TextureView` transparency/layer order/surface recreation, focus-loss held-fire stop, reload deadline sync, reconnect non-replay, and 3×5-minute thermal profiling.
- Held-out group attribution evaluation (<1% wrong attribution, ≥85% correct attribution) has not been run on real hardware; production stays duel-only.
- See [DELIVERY.md](DELIVERY.md) for package checks, release limitations and reproducible commands.
- Hotspot shutdown and discovery callbacks now marshal to the main thread. Gradle 9.6.1 remains pinned.

## TODO / Next Steps

1. Attach two physical Android phones on offline Wi-Fi (or hotspot), install `app/build/outputs/apk/debug/app-debug.apk`, and run the M1/M3/M5 verification matrix in [PLAN.md](PLAN.md) (`./gradlew :app:connectedDebugAndroidTest`, offline duel/rematch, camera latency benchmark, Filament layer/focus/thermal checks).
2. Try delayed hits on two phones, then decide whether they become a game rule. Debug builds that use a derived input size confirm a duel shot when the frame the player saw finishes, about a quarter of a second later on the M55. Release builds and the pinned model keep the 100 ms rule. See [Delayed hits](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/tools/yolact-model.md#delayed-hits-in-debug-builds). Check 486x230 masks with real players first, and measure the preview delay, which the code assumes is 80 ms.
3. Run online dedicated-server play across two separate networks (M4 exit).
4. Run held-out group attribution trials before enabling any group capability gate (M6 exit).
5. Re-run the release audit after dependency changes and smoke-test a signed release on phones.

## Testing Status

- **Android build, lint, and unit tests**: `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest --max-workers=2 --console=plain` — `BUILD SUCCESSFUL` (locally and in CI run `50455034669`: `android` 2m27s).
- **SDK-free JVM suite, distribution, & isolation**: `Remove-Item Env:ANDROID_HOME,Env:ANDROID_SDK_ROOT -ErrorAction SilentlyContinue; .\gradlew.bat -PserverOnly=true :game-core:test :protocol:test :authority:test :transport:test :simulation:test :dedicated:test :dedicated:installDist :dedicated:dependencies --configuration runtimeClasspath --console=plain` — `BUILD SUCCESSFUL` (and CI run `50455034669`: `jvm` 51s).
- **Model integrity**: `python tools/import_yolact.py` passed (`yolact-edge.tflite` 8,752,416 B, SHA-256, MIT notices).
- **Independent review**: `agy` read-only review (`0adb5df8`, medium effort) findings remediated and re-verified.
- **Physical devices**: Short Camera Check runs on the Galaxy M55 and OnePlus Nord 3 5G are recorded in the candidate evaluation. Two-phone play and sustained profiling remain open.

## Performance Notes

One eight-player simulated authority run processed 429 requests with p95 latency 1.31 ms, peak eight in flight, and ~1.9 MB used-heap increase. Rendering FPS and thermal metrics remain unmeasured.

## Important Context

Read [PRD.md](PRD.md) and [PLAN.md](PLAN.md) in full before changing behavior. Keep [README.md](README.md) focused on the game concept; technical setup and measured status live in [DEVELOPMENT.md](DEVELOPMENT.md) and [dedicated/README.md](dedicated/README.md). Ruflo namespace `schutzstaffel` stores `m1-m6-swarm-checkpoint` alongside earlier checkpoints.

## Files Touched

- Build and CI: [.github/workflows/build.yml](.github/workflows/build.yml), [.gitignore](.gitignore), [gradle/libs.versions.toml](gradle/libs.versions.toml).
- Protocol, authority, and transport: [camera_match.proto](protocol/src/main/proto/camera_match.proto), [ProtocolVersion.kt](protocol/src/main/kotlin/dev/cameramatch/protocol/ProtocolVersion.kt), [WireCompatibilityTest.kt](protocol/src/test/kotlin/dev/cameramatch/protocol/WireCompatibilityTest.kt), [RoomAuthority.kt](authority/src/main/kotlin/dev/cameramatch/authority/RoomAuthority.kt), `RoomAuthorityTest.kt`, [RoomHub.kt](transport/src/main/kotlin/dev/cameramatch/transport/RoomHub.kt), `WireState.kt`, `RoomHubCapabilityGateTest.kt`.
- Vision and tooling: [YolactDecoder.kt](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/vision/src/main/kotlin/dev/cameramatch/vision/YolactDecoder.kt), [YolactModel.kt](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/vision/src/main/kotlin/dev/cameramatch/vision/YolactModel.kt), [LocalObservation.kt](vision/src/main/kotlin/dev/cameramatch/vision/LocalObservation.kt), [YolactFixtureTest.kt](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/vision/src/test/kotlin/dev/cameramatch/vision/YolactFixtureTest.kt), [candidate-evaluation.md](tools/candidate-evaluation.md).
- LAN: [LanHotspot.kt](lan/src/main/kotlin/dev/cameramatch/lan/LanHotspot.kt), `LanDiscovery.kt`, `LanNetworks.kt`, `LanHotspotTest.kt`, `LanDiscoveryTest.kt`, `LanNetworksTest.kt`, `LanIdentityTest.kt`, `LanInvitationTest.kt`.
- Presentation & App: `Projector.kt`, `WeaponLayer.kt`, `projector.glb`, 4 WAVs, [GroupSessionBridge.kt](app/src/main/kotlin/dev/cameramatch/app/GroupSessionBridge.kt), [MatchController.kt](app/src/main/kotlin/dev/cameramatch/app/MatchController.kt), [MatchScreen.kt](app/src/main/kotlin/dev/cameramatch/app/MatchScreen.kt), [GroupWiringTest.kt](app/src/test/kotlin/dev/cameramatch/app/GroupWiringTest.kt).
- Docs: [PLAN.md](PLAN.md), [DEVELOPMENT.md](DEVELOPMENT.md), [HANDOFF.md](HANDOFF.md).

## Suggested Starting Point For Next Agent

Measure capture-to-analysis delay and test an accelerated inference profile in Camera Check. Recheck the 100 ms limit before attempting the offline duel and rematch. Use two physical Android phones for the M1/M3/M5 checks in [PLAN.md](PLAN.md), including Filament layer order and sustained performance.

### Suggested skills

Use `development-workflow` for milestone verification, `antigravity-method` for independent review at medium effort with a 25-minute timeout, `design-frontend` for Android UI/HUD polish, `security-audit` for the M7 release-variant and transport audit, and Ruflo memory/task tracking for continuity.
