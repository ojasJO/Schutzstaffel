# Camera Match checkpoint

## Session Summary

The repository moved from a specification to a native Android and JVM implementation checkpoint. The user paused implementation and requested small feature commits, a separate handoff commit, and a push to `main`. The project is still in development.

## Current Project State

- Branch `main`, remote `origin` at `ojasJO/Schutzstaffel`.
- The feature tip immediately before this handoff is `d44e3d9e0137bfcec7b73111e80311bc8f23b047`. The working tree was clean at that tip.
- The previous published starting point was `2edc8bda5b5f592e374fc4bc5bdcc12d34e34146`. The requested push includes the feature series and this handoff.
- `AGENTS.md`, Serena, and Ruflo state are local and ignored. No device credentials or server keys are required to read the project.

## Active Objective

Resume [PRD.md](PRD.md) and [PLAN.md](PLAN.md) from the verified checkpoint when requested. The next delivery gate is a fresh, offline two-phone duel and rematch with real on-device observations. Follow it with dedicated-server play across two separate networks and the remaining presentation, group, and release checks.

## Changes Made

- M0 contains the pinned wrapper, SDK-free build, Android shell, and CI workflow.
- M1 contains CameraX, versioned frame geometry, a bundled LiteRT model, a camera diagnostic, and freshness replay tests.
- M2 contains the pure reducer, session authority, Java Lite Protobuf schema, bounded frame codec, and deterministic room simulations.
- M3 contains TLS links, LAN discovery and invitation utilities, calibration and match screens, and reconnect UI.
- M4 contains a JVM entry point, installation distribution, Docker build definition, and real TLS tests.
- M5 has original asset generation scaffolding, settings, mirrored controls, and thermal policy code. The Filament renderer is pending.
- M6 has local appearance enrollment and tracking with synthetic unit tests. Live group wiring and validation are pending.

## Architectural / Design Decisions

`RoomAuthority` owns state and deadlines. The LAN host's in-process link and dedicated TLS clients enter the same `RoomHub`. Frames stay on the capturing device. The implementation uses a bounded single-writer worker mailbox. The plan calls for a coroutine mailbox, so revisit that difference before closing the milestone.

Use the 100 ms freshness gate, generation validation, and motion fences to reject stale results. The bundled model is the MIT-licensed, fixed 550×550 NXP YOLACT-Edge CPU candidate. The 320/416 profiles discussed in the plan remain unevaluated.

## Dependencies Added / Removed

Gradle 9.6.1, AGP 9.3.1, Kotlin 2.2.10, Compose, DataStore, CameraX, LiteRT 1.4.1, Protobuf Java Lite, ZXing, Bouncy Castle, and Filament dependencies are pinned in [the version catalog](gradle/libs.versions.toml). The JVM service's runtime dependency graph excludes Android, rendering, LiteRT, and the model.

## Environment / Configuration Changes

JDK 21 is used to run Gradle and the dedicated service. Shared code targets Java 11 bytecode. Android uses SDK 36 and min SDK 29. No physical phones were attached. Docker Desktop started late in the session and the container build was initiated. The Linux image result was pending when this handoff was drafted.

## Database / Schema Changes

No database or persistent player records. Preferences use on-device DataStore. The [Protobuf schema](protocol/src/main/proto/camera_match.proto) defines the versioned room state and commands.

## API Contract Changes

`RoomHub.Peer.receive` accepts the same typed envelope for in-process and remote input. Shot claims carry an optional target slot and life ID. Reconnect credentials rotate and sequence continuity stays scoped to the authenticated session and match. LAN certificates are verified by exact fingerprint and dedicated hosts use TLS certificate and hostname verification.

## Bugs Fixed

The shared Gradle plugin classpath fixed AGP's `BaseVariant` classloading failure. The SDK-free root excludes Android plugins. LiteRT 1.4.1 avoids the newer artifact's Play delivery dependency. Reconnect snapshots reset the client sequence baseline. The calibration crosshair now uses the drawing canvas center.

## Known Issues / Blockers

- The CPU model took 400–488 ms on the tested desktop. Phone freshness and Android fixture parity remain unverified. Keep the readiness gate until hardware data supports a profile.
- The final integrated Android Kotlin compile passed. Full APK assembly on the integrated revision still needs a successful run after a Windows resource-pressure failure. An earlier M1 APK and lint did pass.
- Real LAN discovery, offline match, Android hotspot hosting, rendering layer order, and thermal behavior require device tests. The hotspot reservation utility exists and still needs a dependable host UI and bind-address path.
- M5 asset tooling has no production Filament renderer yet. Audio, haptics, and lifecycle profiling are unfinished.
- Group galleries are tested in isolation. The client and release capability gate do not enable live group play.
- No final release-variant audit, clean-checkout device matrix, or completed M7 delivery.

## TODO / Next Steps

1. Run the full Android artifact build at this checkout and inspect CI. If the local machine runs out of resources, keep Gradle at two workers and use CI for the clean build.
2. Compare Android inference with a known-good fixture, complete camera timing measurements on two phones, then run the offline play and reconnect matrix in [PLAN.md](PLAN.md).
3. Finish M5 renderer integration, wire M6 staged enrollment without exporting appearance data, and qualify group configurations before enabling them.
4. Complete the release-variant and dependency audits and record actual artifact paths and measured results.

## Testing Status

[DEVELOPMENT.md](DEVELOPMENT.md) records the commands and detailed evidence. JVM reducer, protocol, simulation, and dedicated TLS tests passed. Android CameraX and LAN lint passed. Sixteen vision unit tests passed. The final Android Kotlin compile passed with `.\gradlew.bat :app:compileDebugKotlin --max-workers=2 --console=plain`. Final CI and physical device verification were still open when this document was committed.

## Performance Notes

One eight-player simulated authority run processed 429 requests with a p95 latency of 1.31 ms, a peak of eight requests in flight, and about 1.9 MB used-heap increase. It did not measure device or visual performance. The desktop model latency exceeds the first freshness budget.

## Important Context

Read the two checked-in specifications end to end before changing behavior. Keep the README centered on the game concept. Keep technical setup and measured status in the development log and dedicated run instructions. Use Ruflo namespace `schutzstaffel` as supplementary context. Antigravity was run read-only at medium effort with a 25-minute timeout.

## Files Touched

- Build and CI in `.github/`, `gradle/`, and the root Gradle files.
- Android app, camera, vision, LAN, and presentation files within their matching modules.
- Shared core, authority, protocol, transport, simulation, and dedicated service files within their modules.
- [PLAN.md](PLAN.md), [DEVELOPMENT.md](DEVELOPMENT.md), [model tooling](tools/yolact-model.md), and [dedicated setup](dedicated/README.md).

## Suggested Starting Point For Next Agent

From the repository root on `main`, run `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :vision:testDebugUnitTest :lan:testDebugUnitTest --max-workers=2`. Expect a debug APK under `app/build/outputs/apk/debug/` and inspect any failure before proceeding to device checks.

### Suggested skills

Use `development-workflow` for milestone verification, `antigravity-method` for independent review at the requested effort and timeout, and Ruflo memory and task tracking for continuity. Use `design-frontend` for Android UI work and `security-audit` for the defensive transport and packaging review.
