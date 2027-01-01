# Development log

## Grenades and protocol version 2

[PRD.md](PRD.md) describes the rules. `GrenadeSpec` holds the numbers and `GameReducer` times the fuse. `ThrowGrenade` starts it. When it ends, the thrower's phone picks the camera frame closest to the blast (`ObservationRing.matchBlast`), counts how much of the opponent shows inside the blast ring (`assessBlast`), and sends one `GrenadeReport`. The window is wider than for a round, because a phone that skips one frame should not waste the only grenade of a life. `GrenadeWatch` shows each blast once on every phone.

Versions 0.0.1 and 0.0.2 both used protocol version 1, although their rules differ. Grenades raise the major version to 2, so older apps cannot join newer ones. The app names the phone that needs the update. `WireStateTest.changedRulesNeedANewProtocolVersion` fails when a number in `WeaponSpec` or `GrenadeSpec` changes. Raise `ProtocolVersion.MAJOR` then, and update the test and the fixtures in `protocol/src/test/resources/wire`.

Checked on an Android 15 emulator against a scripted opponent. A frag took 60 health from an opponent who stayed in view, and none from one who disappeared after the throw. The scripted opponent's frag, flash and smoke worked on the phone, and a host with protocol version 1 produced the update message. Two real phones, the sounds and the vibration still need a check.

```powershell
.\gradlew.bat -PserverOnly=true test
.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest :app:assembleRelease
```

## Rifle materials and hit feedback

The rifle is the material pilot. Its existing normal and packed occlusion, roughness and metallic maps distinguish steel from painted and matte surfaces. Home uses a more neutral key light and the Range uses a softer weapon key. The camera-match light keeps its original settings.

The Training Bay now bakes overhead light pools and darker seams into the room mesh. The drone settles when downed, recoils on impact and hovers while idle. A bounded set of short sparks and dust effects distinguishes confirmed hits from known floor strikes. Reduced Motion keeps a stationary impact fade and direct target pose changes.

Range, camera practice and LAN use the same hit marker. LAN confirmation comes from a fresh authority damage event for the local shooter. Eliminations display an extended marker and label. Gameplay settings can mute the confirmation sound independently. The Range shows short sparks anchored to the virtual target and small impact effects on the central floor tiles. Floor effects stay within the known surface bounds.

Per-device visual and performance checks are pending. The Range room currently uses baked unlit shading, so screen-space ambient occlusion is deferred until a lit scene can be profiled. Real furniture occlusion needs camera-aligned depth or geometry.

## Range controls and combat feedback

The shotgun inserts one shell every 520 ms in practice and the shared room authority. An accepted shot interrupts a reload when a shell is loaded. The HUD keeps the ammunition count visible during reloads. The Range starts with a stationary target and offers a moving-target toggle and session reset. Shotgun and sniper firing cue sequences use the existing pump and bolt samples. The SMG recovers between shots with a shorter firing animation. Camera practice and multiplayer use the same HUD and provide a short tracking-recovery hint. Duel rematches can reuse a saved scan after player confirmation. Group calibration rules still apply.

```powershell
.\gradlew.bat --offline --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx1700m -XX:ActiveProcessorCount=4 -XX:+UseSerialGC" "-Pkotlin.compiler.execution.strategy=in-process" :app:assembleDebug :app:testDebugUnitTest :presentation:testDebugUnitTest :vision:testDebugUnitTest :game-core:test :authority:test :transport:test :simulation:test :dedicated:test --console=plain
```

Build and test tasks passed. Installed and launched on the OnePlus Nord 3 running Android 16. The Range UI showed the moving target mode, reset cleared the target and accuracy, a shotgun shot reduced ammunition from six to five, and a reload restored it to six. Two-phone LAN rematch verification and listening checks are pending.

## Weapon handling and firing cues

The seven weapons use distinct downloaded firing samples. Shotgun and Sniper shots include pump and bolt cues. Semi-automatic weapons consume one shot per tap. Saved loadouts normalize unsupported attachments. The shotgun spread sampler preserves the center-bystander check and only awards one hit. Group attribution remains center-based.

The debug APK installed and launched on the OnePlus Nord 3. The app, presentation, vision, and game-core unit suites passed with:

```powershell
.\gradlew.bat --offline --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx1700m -XX:ActiveProcessorCount=4 -XX:+UseSerialGC" "-Pkotlin.compiler.execution.strategy=in-process" :app:assembleDebug :app:testDebugUnitTest :presentation:testDebugUnitTest :vision:testDebugUnitTest :game-core:test --console=plain
```

## Weapon audio

Standard shots use the seven downloaded fc-weapons clips. Suppressed shots use six Freesound clips converted with FFmpeg. All 13 Ogg clips decoded successfully. The Projector, its model and thumbnail, and its dedicated sounds were removed. Saved Projector selections fall back to Rifle, and its old wire ID is reserved. Playback on a phone still needs a listening check.

```powershell
.\gradlew.bat --offline --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx1700m -XX:ActiveProcessorCount=4 -XX:+UseSerialGC" "-Pkotlin.compiler.execution.strategy=in-process" :app:assembleDebug :presentation:testDebugUnitTest :app:testDebugUnitTest --console=plain
```

## Home stage and guide layout

The Home stage follows the supplied diagonal layout with stacked actions, icon-only guide and Settings controls, and a dedicated current loadout strip. Guide and Settings headings are centered. The guide fits the full 4:3 illustrations without cropping.

On the API 37 x86_64 emulator, the guide, Settings, and Change gun controls opened their screens. The final spacing build removed the multiplayer eyebrow and reopened Home after the guide check. Android build, lint, and unit tests passed before the final spacing adjustment. The final APK was rebuilt with:

```powershell
.\gradlew.bat --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx1400m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC" "-Pkotlin.compiler.execution.strategy=in-process" "-Pkotlin.incremental=false" :app:assembleDebug --console=plain
```

Entries describe the project at the time they were written, newest first. Links to removed files open the last version that had them.

## Guns, scope, crowds and the new home screen

**Guns.** Seven guns use textured models with skins, muzzle devices and sights. Each gun keeps its own setup on the phone. A setup changes looks, sound and zoom. Damage, fire rate, magazine and reload come from `WeaponSpec` and are enforced by the room. [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) lists the sources and changes, and Settings shows the credits.

**Scope.** The sight button zooms the camera itself, so the person model also sees the enlarged picture. Iron sights, the red dot and the holographic sight give 1.5x and the scope gives 3x on every gun. A phone that cannot zoom that far stops at its own limit.

**Finding people.** RTMDet-Ins tiny on NCNN replaces YOLACT-Edge and YOLO26. Each mask cell belongs only to the person in front, so somebody hidden behind another person is not hit. Before a duel each player scans the opponent, and a round that reaches a stranger is a miss. See the [model notes](tools/person-model.md) and the [comparison](tools/candidate-evaluation.md#decision).

**Hits.** A duel shot is judged on the frame the player saw, for up to 500 ms after firing. Release builds now use this rule too. Group modes keep the 100 ms limit.

**Compatibility.** The carbine has its own stats and a new wire value, which v0.0.1 rejects. Install the same build on both phones.

**Checks.** Lint reported no errors. All 76 Android unit tests passed except one that is skipped without a desktop build of the camera library, and all 45 server tests passed. The release audit passed. On an Android 15 emulator, a full duel against a scripted opponent ran from the scan to an elimination and respawn in the debug build. The shrunk release build opened the menus, range and camera practice and registered hits on a photo of a person. The unsigned release for phones is 69 MB, compared with 168 MB for v0.0.1. Nothing in this entry has run on a real phone yet, so detection speed, camera zoom and heat are still to be measured there.

## Shared tactical HUD

Virtual Range, Camera Practice, and live matches share the same controls and combat feedback. Settings stores position, size, and opacity per HUD group. Range and Camera Practice keep their own navigation and training readouts.

Verification ran the Gradle tasks in `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest`. The API 37 x86_64 emulator opened Settings and the Range and showed the saved Fire position during play. The camera and two-phone LAN flows still need a physical-device pass.

The follow-up menu pass gave Play Together visual priority, kept utility navigation at the edges, and added condensed headings, chamfered actions, and 220 ms directional menu transitions. Reduced motion disables those transitions. Haptic feedback uses Android view feedback and follows system settings. The game offers Off through the haptics switch, plus Light and Strong for confirmation cues.

On the API 37 x86_64 emulator, the debug APK opened Home, How to Play, Settings, the weapon picker, virtual Range, Camera Practice, and the LAN lobby. A Pistol hit reduced Range target health from 100 to 80 and reload restored 15 rounds. Camera Practice granted camera access and consumed one round with no target in the virtual scene. The LAN host reported the camera and local model ready, accepted Ready, showed the invitation QR, and returned to Home after leaving. `.\gradlew.bat :app:connectedDebugAndroidTest` succeeded with no instrumented test cases discovered. Windows commit memory blocked a second emulator, so joining, calibration, and live rounds were outside this run.

Settings now lays out equal-size cards in shared rows and keeps haptic intensity in the toolbar. Home keeps its split bottom controls, with an icon-only Settings action. Virtual Range and Camera Practice share the training header and loadout menu. Players can preview weapon stats and equip from either mode. Play Together retains the same hosting and joining flows with Host as the primary action.

The same debug build command passed after caching the Home stage, removing pill-shaped Material press effects, and adding bullet controls. On the API 37 emulator, the equipped weapon was visible on the first captured frame after returning from Settings. The Loadout preview controls appeared above the option row, the Play Together heading was centered, and the shared Fire control appeared in the Range.

## Smaller camera model inputs

`tools/resize_yolact.py` derives wide inputs such as 486x230 from the pinned weights. The rebuilt 550x550 model gives outputs identical to the pinned file. The decoder, packer and mask transform now take their sizes from `YolactGeometry`, with the pinned 550x550 size as the default. Debug builds can load a derived size for Camera Check and duels. Release builds always load the pinned asset, and the release audit rejects the debug flag.

On an Android 16 x86_64 emulator, the 486x230 model matched its desktop run exactly (score 0.9180, 1363 mask cells). Median inference with two CPU threads was 106 ms, against 282 ms for the pinned model. In Camera Check, median frame age was 117 ms over 162 frames, against 299 ms over 61 frames. Zero frames met 100 ms in either run, and the virtual camera showed no person. These emulator timings do not predict phone speed.

On the Galaxy M55, 486x230 cut median GPU inference from 163 to 87 ms and median live frame age from 417 to 237 ms. Zero frames met 100 ms at any size, because about 100 ms passes before analysis starts. Mask decoding took 50 to 92 ms with a person in view, so the decoder now copies prototype rows in bulk. That change has not been timed on a phone. See the [size comparison](tools/candidate-evaluation.md#smaller-inputs-from-the-same-weights) and [phone commands](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/tools/yolact-model.md#derive-and-measure-a-smaller-input).

The Android debug and release builds, lint, unit tests, server test suite and release audit passed. These local Android builds used NDK 28.2.13676358 because the pinned NDK 30.0.16248370 was not installed.

## Delayed hits for slow phones

Debug builds that use a derived input size now judge a duel shot on the frame the player saw, once that frame finishes. The [model notes](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/tools/yolact-model.md#delayed-hits-in-debug-builds) describe the rule. Release builds are unchanged.

Replaying the frame times recorded on the Galaxy M55 through this rule gave a usable frame for 97% of shots at 486x230, with a median confirmation 223 ms after the shot. The pinned 550x550 model reached 52%. Under the 100 ms rule, no recorded frame was usable at any size.

A duel on the Android 16 emulator against a scripted opponent on a real TLS room gave these results:

| Check | Result |
|---|---|
| One shot at a picture of a person | Hit, 182 ms after firing |
| One shot at an empty wall | Miss, one round used |
| Shot followed at once by a reload | Shot counted, then the reload ran |
| Fire held for 3 seconds | 15 of 15 rounds accepted in order |

The frames logged just before the first shot were 108 to 150 ms old, so the 100 ms rule would have rejected them. Delayed hits have not been played on a phone, and the 80 ms preview delay is an estimate.

## Duel mask decoding and desktop model comparison

Duel observations skip torso appearance features and stop before mask reconstruction when non-maximum suppression retains two distinct people. The reticle still reports ambiguity. Camera Check keeps full masks for diagnostics, and group mode keeps full masks and local appearance features. The Android compile and vision tests cover the single-person, duplicate, and ambiguous-scene behavior.

The [desktop comparison](tools/candidate-evaluation.md#desktop-comparison-of-yolo26n-seg-exports) put the 320-pixel YOLO26n-seg ONNX export at 36.07 ms median for the one-person fixture through mask decoding. The current YOLACT model also passed its standalone reference and remains bundled.

The Android 16 OnePlus Nord 3 5G passed the bundled model's five on-device fixture profiles and all eight YUV byte-parity cases. C++ reduced median tensor packing from 4.883 ms to 2.547 ms. Production CPU inference took 287.5 ms median on the fixture. The debug NNAPI profile took 45 ms median and the GPU profile took 66.5 ms. See the [OnePlus results](tools/candidate-evaluation.md#oneplus-nord-3-5g-on-android-16) for p95 and mask checks.

`.\gradlew.bat -PserverOnly=true test :dedicated:installDist` and `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest` passed. The release APK built with `:app:assembleRelease` and passed `python -B tools/audit_release.py app/build/outputs/apk/release/app-release-unsigned.apk`.

`.\gradlew.bat :app:connectedDebugAndroidTest` completed on an online retry after downloading the Android test platform dependency. The Gradle task produced no test case reports. The phone profiles ran through the debug APK's `VisionBenchmark` instrumentation. After camera permission was granted, [live Camera Check](tools/candidate-evaluation.md#oneplus-nord-3-5g-on-android-16) measured zero observations within 100 ms across both preprocessing paths. Sustained performance and the two-phone LAN flow remain open.

## Native YUV preprocessing benchmark

The Android camera analyzer can pack the cropped, rotated YUV frame into the existing model tensor in one JNI call. It reads the camera planes within the frame lease and writes directly to the interpreter's input buffer. The Kotlin implementation uses the same sampling map and remains available as a fallback and debug comparison. See [benchmark commands](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/tools/yolact-model.md#compare-kotlin-and-c-preprocessing).

On the Windows workstation, a JNI library built from the Android kernel source with MSVC `/O2` passed two host JUnit tests. Kotlin and C++ produced identical tensor bytes across four rotations and two chroma layouts. After warm-up, 50 alternating runs measured Kotlin p50/p95 of 8.257/10.334 ms and C++ p50/p95 of 3.249/4.606 ms. These are synthetic preprocessing timings on one host. Physical-device preprocessing, end-to-end freshness, and sustained behavior remain open.

## Desktop follow-up after the Galaxy M55 benchmark

The [work plan](PLAN.md#follow-up-work-without-phones) covers fixes and verification that can run without phones. The measured M55 profile improved inference but did not produce frames within the 100 ms limit. Keep the existing model and limit while evaluating a smaller, properly licensed instance-segmentation profile.

Stale Start and Configure commands now receive a sequenced rejection from the room authority. The regression test reproduced the missing acknowledgement on the previous code, then passed with the fix as part of `.\gradlew.bat -PserverOnly=true test --console=plain --max-workers=1`. It exercises the stale rejection, cached retry, and next valid command through `RoomHub`.

The Android camera screens ignore results queued for a prior preview generation. Shot, ready, and calibration input check the active generation again when invoked. A recovered preview can clear a previous camera failure when it delivers a current observation. Hardware lifecycle and timing checks remain open.

## Android presentation integration

The integration branch starts from `3261aa7`. The standalone prototype used a different application ID, packet format, room engine, camera adapter, and model. Its APK cannot join rooms hosted by this implementation. Install the same branch build on both phones. The earlier prototype's test results do not apply to this branch.

The client keeps the existing CameraX viewport, YOLACT model, observation ring, 100 ms freshness check, and calibration gate. Both hosting modes still enter RoomHub and RoomAuthority through the existing Protobuf contract. The presentation module receives local shot IDs, confirmed damage IDs, the reload deadline and device preferences. It receives no camera frames or room credentials.

Seven guns are checked in under `presentation/src/main/assets/guns`. `presentation/tools/import_guns.py` rebuilds them and lists the files it needs, `make_skins.py` then paints their finishes, and `make_light.py` makes the light they reflect. [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) gives the sources and licences.

To add a gun, give it the clips Idle, Fire (at most 180 ms) and Reload (2 seconds), add it to `Gun.kt` with its sound times, give it stats in `WeaponSpec` and a wire type, and list its files in the notices. `GunTest` checks the clips, and the release audit checks the notices.

Open **Change gun** from the home screen to set up each gun, and **Practice range** to try it without a camera. On Android 15 and 16, switch to **Camera practice** there and try a practice shot. Check that the preview remains visible behind the model and the reticle stays fixed. Repeat with mirrored controls, reduced motion, muted audio and after backgrounding. In a real duel, verify that held fire stops on focus loss, the reload animation follows the authoritative deadline, and reconnecting does not replay old effects. Physical-device verification is still required.

## Build prerequisites

- JDK 21 for Gradle and the dedicated server. Shared modules and Android produce Java 11 bytecode.
- Android SDK Platform 36, Build Tools 36.0.0, Platform Tools, NDK 30.0.16248370, and SDK CMake 3.22.1 for Android builds. Set `ANDROID_HOME` to the SDK directory.
- Use the checked-in Gradle 9.6.1 wrapper. On Unix, run `bash gradlew` in place of `.\gradlew.bat`.

## Verification

| Milestone | Check | Observed result |
| --- | --- | --- |
| M0 | `.\gradlew.bat -PserverOnly=true test --no-daemon --console=plain` with both Android SDK environment variables removed | Passed the Kotlin/JVM smoke test. Android modules were excluded. |
| M0 | `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest --console=plain` | The shell compiled, lint ran, and a debug APK was produced. The app had no unit-test sources at this checkpoint. |
| M1 | `python tools/import_yolact.py --fetch` and desktop LiteRT 2.5.0 `python tools/import_yolact.py --smoke-test` | SHA-256 and both notices verified. The NASA fixture scored 0.9883 with 7,830 positive mask cells. The blank fixture stayed below the person threshold. |
| M1 | `.\gradlew.bat :app:assembleDebug :app:lintDebug :vision:testDebugUnitTest :camera:lintDebug --console=plain` | Passed with the camera diagnostic and bundled LiteRT interpreter. A later focused vision run passed all 16 observation and group appearance tests. |
| M2 | `.\gradlew.bat -PserverOnly=true :game-core:test :protocol:test :transport:test :simulation:test` | Targeted runs passed, including the 11 reducer cases, eight wire/framing cases, and direct authority versus framed production RoomHub scenarios. |
| M3 | `.\gradlew.bat :lan:testDebugUnitTest :lan:lintDebug` | Passed, including QR and matching/wrong certificate pin cases over desktop TLS. |
| M3 | `.\gradlew.bat :app:compileDebugKotlin --max-workers=2 --console=plain` | Passed for the integrated Android room screens before the final controller reconciliation edits. A previous APK run hit Windows resource pressure during dex/resource processing. |
| M4 | `.\gradlew.bat -PserverOnly=true :dedicated:test :dedicated:installDist :dedicated:dependencies --configuration runtimeClasspath --offline --no-daemon` | Passed. TLS loopback verified isolated rooms, owner approval, rotated reconnect tokens, and duplicate suppression. Installed JVM distribution started on an ephemeral TLS port. Runtime graph contains no Android or ML artifacts. |
| M4 | Eight-player in-process authority workload | 429 processed requests, p95 1.31 ms, peak eight in flight, and about 1.9 MB used-heap increase in a single run. This run did not measure physical clients or group vision. |
| M0-M4 | `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest --max-workers=2 --console=plain` | Passed after pinning Filament to `1.75.0` for `compileSdk = 36` compatibility and handling TLS 1.3 peer close/reset in `LanIdentityTest`. Produced `app/build/outputs/apk/debug/app-debug.apk`. |
| M0-M4 | `Remove-Item Env:ANDROID_HOME,Env:ANDROID_SDK_ROOT -ErrorAction SilentlyContinue; .\gradlew.bat -PserverOnly=true test --console=plain` | Passed all headless JVM tests with Android SDK environment variables removed. |
| M1, M3, M6 | `.\gradlew.bat :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest --max-workers=2 --console=plain` | Passed (`BUILD SUCCESSFUL`) after `afe4221` (duel-only capability gate & serialized authority), `17b1ae0` (`YolactFixtureTest` & `tools/candidate-evaluation.md`), `f2e2bb7` (`LanHotspot` cleanup & 20 `lan` tests), and staged group calibration + `GroupWiringTest` + `agy` remediation fixes. |
| M2, M4, M6 | `Remove-Item Env:ANDROID_HOME,Env:ANDROID_SDK_ROOT -ErrorAction SilentlyContinue; .\gradlew.bat -PserverOnly=true :game-core:test :protocol:test :authority:test :transport:test :simulation:test :dedicated:test :dedicated:installDist :dedicated:dependencies --configuration runtimeClasspath --console=plain` | Passed (`BUILD SUCCESSFUL`). Runtime classpath contains only `kotlin-stdlib`, `annotations`, `:game-core`, `:transport`, `:protocol`, `protobuf-javalite`, and `:authority` (no Android, ML, Filament, or model artifacts). |

JDK 21.0.10, Android SDK Platform 36 and ADB were present on the Windows workstation. ADB reported zero devices. Docker Desktop started later and a container build was launched. Physical preview alignment, offline LAN matches, and sustained thermal measurements remain open.

AGP 9.3.1 and Kotlin 2.2.10 share a root plugin classpath in the Android build to resolve the AGP built-in Kotlin classloading dependency. The server-only root excludes the Android plugins. Antigravity reviewed M0 with medium reasoning effort and a 25-minute timeout.

The first model was the MIT-licensed YOLACT-Edge, described in its [import notes](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/tools/yolact-model.md). Desktop inference took approximately 400–488 ms in the probe environment. The app now uses the [current person model](tools/person-model.md).
