# Camera Match checkpoint

## Session Summary

The repository moved from a specification to a native Android and JVM implementation checkpoint, and the follow-up CI stabilization pass resolved the failing GitHub Actions `Build and test` pipeline, Android SDK 36 AAR metadata mismatch, and TLS 1.3 handshake test race. Small feature commits were pushed to `main`, `PLAN.md` and `DEVELOPMENT.md` were updated with verified evidence, and this handoff preserves the previous checkpoint details alongside the verified CI pass. The project is still in development.

## Current Project State

- Branch `main`, remote `origin` at `ojasJO/Schutzstaffel`.
- The previous handoff tip was `05d77cfcff6b5ed7897d1d10dc942ae646944539` (on top of feature tip `d44e3d9e0137bfcec7b73111e80311bc8f23b047`).
- The verified feature tip immediately before this handoff update is `eb6ee52` (`830048f`..`eb6ee52` on top of `05d77cf`).
- GitHub Actions run `50321092528` (`Build and test`) passed on `eb6ee52` for both `android` and `jvm` jobs (`https://github.com/ojasJO/Schutzstaffel/actions/runs/50321092528`).
- `AGENTS.md`, Serena, and Ruflo state are local and ignored. No device credentials or server keys are required to read the project.

## Active Objective

Resume [PRD.md](PRD.md) and [PLAN.md](PLAN.md) from the verified checkpoint when requested. The next delivery gate is a fresh, offline two-phone duel and rematch with real on-device observations. Follow it with dedicated-server play across two separate networks and the remaining presentation, group, and release checks.

## Changes Made

- M0 contains the pinned wrapper, SDK-free build, Android shell, and CI workflow.
- M1 contains CameraX, versioned frame geometry, a bundled LiteRT model, a camera diagnostic, and freshness replay tests.
- M2 contains the pure reducer, session authority, Java Lite Protobuf schema, bounded frame codec, and deterministic room simulations (all M2 implementation/test checklist items verified and marked `[x]` in [PLAN.md](PLAN.md)).
- M3 contains TLS links, LAN discovery and invitation utilities, calibration and match screens, and reconnect UI.
- M4 contains a JVM entry point, installation distribution, Docker build definition, and real TLS tests (all M4 implementation/test checklist items verified and marked `[x]` in [PLAN.md](PLAN.md)).
- M5 has original asset generation scaffolding, settings, mirrored controls, and thermal policy code. The Filament renderer is pending.
- M6 has local appearance enrollment and tracking with synthetic unit tests. Live group wiring and validation are pending.
- CI and build stabilization (`830048f`..`eb6ee52`) aligned Filament to `1.75.0` for `compileSdk = 36`, hardened `LanIdentityTest` against TLS 1.3 peer close/reset timing, configured `android-actions/setup-android@v4` with `platforms;android-36` and `build-tools;36.0.0`, and updated workflow actions to Node 24 versions (`actions/checkout@v7`, `actions/setup-java@v6`, `gradle/actions/setup-gradle@v6`).

## Architectural / Design Decisions

`RoomAuthority` owns state and deadlines. The LAN host's in-process link and dedicated TLS clients enter the same `RoomHub`. Frames stay on the capturing device. The implementation uses a bounded single-writer worker mailbox. The plan calls for a coroutine mailbox, so revisit that difference before closing the milestone.

Use the 100 ms freshness gate, generation validation, and motion fences to reject stale results. The bundled model is the MIT-licensed, fixed 550×550 NXP YOLACT-Edge CPU candidate. The 320/416 profiles discussed in the plan remain unevaluated.

Keep `compileSdk = "36"` and `targetSdk = "36"` aligned with [DEVELOPMENT.md](DEVELOPMENT.md) and the local SDK by pinning Filament to `1.75.0` (`minCompileSdk=1`) rather than prematurely requiring `platforms;android-37.0` before M5 Filament integration begins.

## Dependencies Added / Removed

Gradle 9.6.1, AGP 9.3.1, Kotlin 2.2.10, Compose, DataStore, CameraX, LiteRT 1.4.1, Protobuf Java Lite, ZXing, Bouncy Castle, and Filament (`1.75.0`, adjusted from `1.81.1` which required `compileSdk >= 37`) are pinned in [the version catalog](gradle/libs.versions.toml). The JVM service's runtime dependency graph excludes Android, rendering, LiteRT, and the model.

## Environment / Configuration Changes

JDK 21 is used to run Gradle and the dedicated service. Shared code targets Java 11 bytecode. Android uses SDK 36 (`platforms;android-36`, `build-tools;36.0.0`) and min SDK 29. No physical phones were attached. Docker Desktop built `camera-match-server:dev` in the prior session. GitHub Actions now provisions Android SDK 36 via `android-actions/setup-android@v4` and runs all actions on Node 24 (`actions/checkout@v7`, `actions/setup-java@v6`, `gradle/actions/setup-gradle@v6`).

## Database / Schema Changes

No database or persistent player records. Preferences use on-device DataStore. The [Protobuf schema](protocol/src/main/proto/camera_match.proto) defines the versioned room state and commands.

## API Contract Changes

`RoomHub.Peer.receive` accepts the same typed envelope for in-process and remote input. Shot claims carry an optional target slot and life ID. Reconnect credentials rotate and sequence continuity stays scoped to the authenticated session and match. LAN certificates are verified by exact fingerprint and dedicated hosts use TLS certificate and hostname verification.

## Bugs Fixed

The shared Gradle plugin classpath fixed AGP's `BaseVariant` classloading failure. The SDK-free root excludes Android plugins. LiteRT 1.4.1 avoids the newer artifact's Play delivery dependency. Reconnect snapshots reset the client sequence baseline. The calibration crosshair now uses the drawing canvas center.

In the CI stabilization pass:
- Fixed `sdkmanager: command not found` (exit code 127) in [the CI workflow](.github/workflows/build.yml) by adding `android-actions/setup-android@v4` with `platform-tools`, `platforms;android-36`, and `build-tools;36.0.0`.
- Fixed `:presentation:checkDebugAarMetadata` and `:app:checkDebugAarMetadata` failures caused by `filament-android:1.81.1` and `gltfio-android:1.81.1` requiring `compileSdk >= 37` while the project targets `compileSdk = 36`.
- Fixed a TLS 1.3 handshake teardown race in `LanIdentityTest.freshIdentitiesAcceptOnlyTheirOwnPin` where the server thread only caught `SSLHandshakeException` and failed with `SocketException` when a rejected client closed/reset the connection during `ServerFinished`; now catches `IOException` and asserts `handshakesCompleted == 1`.

## Known Issues / Blockers

- The CPU model took 400–488 ms on the tested desktop. Phone freshness and Android fixture parity remain unverified. Keep the readiness gate until hardware data supports a profile.
- Real LAN discovery, offline match, Android hotspot hosting, rendering layer order, and thermal behavior require device tests. The hotspot reservation utility exists and still needs a dependable host UI and bind-address path.
- M5 asset tooling has no production Filament renderer yet. Audio, haptics, and lifecycle profiling are unfinished.
- Group galleries are tested in isolation. The client and release capability gate do not enable live group play.
- No final release-variant audit, clean-checkout device matrix, or completed M7 delivery.

## TODO / Next Steps

1. Compare Android inference with a known-good fixture, complete camera timing measurements on two phones, then run the offline play and reconnect matrix in [PLAN.md](PLAN.md).
2. Finish M5 renderer integration, wire M6 staged enrollment without exporting appearance data, and qualify group configurations before enabling them.
3. Complete the release-variant and dependency audits and record actual artifact paths and measured results.

## Testing Status

[DEVELOPMENT.md](DEVELOPMENT.md) records the commands and detailed evidence. JVM reducer, protocol, simulation, and dedicated TLS tests passed. Both local and GitHub Actions (`50321092528`) runs passed `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest --max-workers=2 --console=plain` (producing `app/build/outputs/apk/debug/app-debug.apk`) and SDK-free `-PserverOnly=true test`. Physical device verification remains open.

## Performance Notes

One eight-player simulated authority run processed 429 requests with a p95 latency of 1.31 ms, a peak of eight requests in flight, and about 1.9 MB used-heap increase. It did not measure device or visual performance. The desktop model latency exceeds the first freshness budget.

## Important Context

Read the two checked-in specifications end to end before changing behavior. Keep the README centered on the game concept. Keep technical setup and measured status in the development log and dedicated run instructions. Use Ruflo namespace `schutzstaffel` as supplementary context. Antigravity was run read-only at medium effort with a 25-minute timeout.

## Files Touched

- Build and CI in [.github/workflows/build.yml](.github/workflows/build.yml), [gradle/libs.versions.toml](gradle/libs.versions.toml), `gradle/`, and the root Gradle files.
- Android app, camera, vision, LAN, and presentation files within their matching modules (including [LanIdentityTest.kt](lan/src/test/kotlin/dev/cameramatch/lan/LanIdentityTest.kt)).
- Shared core, authority, protocol, transport, simulation, and dedicated service files within their modules.
- [PLAN.md](PLAN.md), [DEVELOPMENT.md](DEVELOPMENT.md), [HANDOFF.md](HANDOFF.md), [model tooling](tools/yolact-model.md), and [dedicated setup](dedicated/README.md).

## Suggested Starting Point For Next Agent

Attach two physical Android phones on a shared Wi-Fi network without internet (or a local hotspot), build and install `app/build/outputs/apk/debug/app-debug.apk` from `main`, and run the M1/M3 device verification matrix in [PLAN.md](PLAN.md) (`./gradlew :app:connectedDebugAndroidTest` and two-phone duel/rematch).

### Suggested skills

Use `development-workflow` for milestone verification, `antigravity-method` for independent review at the requested effort and timeout, and Ruflo memory and task tracking for continuity. Use `design-frontend` for Android UI work and `security-audit` for the defensive transport and packaging review.
