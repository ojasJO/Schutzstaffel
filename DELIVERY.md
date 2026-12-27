# Android 15 and 16 test delivery

This report covers the build at `bb519fb`. Its sizes, checksums and test counts belong to that build. Later changes, including the current person model, are in [DEVELOPMENT.md](DEVELOPMENT.md). The dependency notices below are current.

Tested code at `bb519fb` on top of `main` at `fda909b`. Use the [two-phone guide](https://github.com/ojasJO/Schutzstaffel/blob/8ca96d8/README.md#try-a-two-phone-duel-on-android-15-or-16) for installation and connection. Device qualification remains open. The shared project targets API 36 and retains its API 29 installation floor. This test campaign covers phones running API 35 and 36.

## Packages

The later OnePlus Nord 3 5G Android 16 run verified the debug APK's inference fixtures and live camera timings. None of the 73 live observations met the 100 ms limit. The two-phone delivery gate remains open. See the [device report](tools/candidate-evaluation.md#oneplus-nord-3-5g-on-android-16).

| Local build output | Use |
| --- | --- |
| `app/build/outputs/apk/debug/app-debug.apk` | Install this debug-signed build on both phones. APK signature v2 verified. |
| `app/build/outputs/apk/release/app-release-unsigned.apk` | Audited release candidate. Requires a separate signing step before installation. Keep signing keys outside the repository. |
| `dedicated/build/distributions/dedicated.zip` | JVM distribution, ZIP integrity checked. See [server settings, TLS and Docker](dedicated/README.md). |
| `dedicated/build/install/dedicated/bin/dedicated` | Local launcher. Use `dedicated.bat` on Windows. |

These SHA-256 values identify the local test artifacts. Signing keys and generated metadata may differ between builds.

| File | SHA-256 |
| --- | --- |
| Debug APK | `f43b21f2ff9eb4eb33c06b681b276e0b1601d2ebf2922067364a9a2b56fe6535` |
| Unsigned release APK | `168ce34dddf750bb9a0bafd68f7f56850cd9ad61c596c3b529aafc6ca6d3424e` |
| Server ZIP | `c02314095d297a009c1bc3a3c1fb79cafa4b1d8919afa1efcc191fdb5f4e9487` |
| YOLACT-Edge, 8,752,416 bytes | `da7fa76f1b4a510581b9c7e99217f2fb751dd2c99cc540e2831d63cd02a123e4` |

## Reproduce the checks

Use JDK 21, Android SDK 36 with Build Tools 36.0.0, ANDROID_HOME and Python 3.10+. On Windows use `.\gradlew.bat` and `python`. The audit uses the Python standard library.

~~~sh
./gradlew -PserverOnly=true test :dedicated:installDist :dedicated:distZip
./gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :camera:testDebugUnitTest :vision:testDebugUnitTest :presentation:testDebugUnitTest :lan:testDebugUnitTest
./gradlew :app:assembleRelease :app:dependencies --configuration releaseRuntimeClasspath
python3 -B tools/audit_release.py app/build/outputs/apk/release/app-release-unsigned.apk
~~~

Local Gradle results include up-to-date tasks. XML reports recorded 82 tests with zero failures, errors or skips.

| Suite | Passed |
| --- | --- |
| Android host tests | App 1, LAN 21, presentation 2, vision 21. Camera had no host tests. |
| JVM | Authority 4, dedicated 3, game core 12, protocol 6, simulation 4, transport 8 |

Debug lint reported 0 errors, 8 warnings and 2 hints. Warnings cover SDK versions, rear camera assumptions, landscape orientation, the dependency below, resource shrinking, the missing launcher icon and a preferences API suggestion. The Docker engine was unavailable. No connected device tests ran.

## Release review

- The source review found no debug target override or fake vision path in production. Camera check gates boundary and timing overlays on the debug flag. The release audit rejected the debug APK.
- Debug lint flagged an empty certificate check in Bouncy Castle 1.84's unused EST helper. The unshrunk APK contained it. Release shrinking removed `JcaJceUtils` and its nested classes. The audit rejected the old binary and passed the rebuilt release. The debug dependency still triggers lint.
- LAN joins validate certificate dates and compare the presented certificate against the invitation fingerprint. Dedicated joins use platform trust and HTTPS hostname verification. See [connection setup](app/src/main/kotlin/dev/cameramatch/app/MatchController.kt) and [TLS checks](transport/src/main/kotlin/dev/cameramatch/transport/TlsRooms.kt).
- The APK includes the pinned model, its metadata and both license files. Standalone LiteRT 1.4.1 is a runtime dependency. Source and APK checks found no matching embedded credentials or cloud-only model dependency. The [CI audit](tools/audit_release.py) checks known markers and file types. It cannot prove the absence of every possible secret or unsafe code path.

## Dependency notices

The app packages the licences of [RTMDet](vision/src/main/assets/models/RTMDET-LICENSE.txt) (Apache 2.0) and [NCNN](vision/src/main/assets/models/NCNN-LICENSE.txt) (BSD 3-Clause). See [model provenance](tools/person-model.md). The guns, range, light, sounds and font are CC0, CC BY 4.0 or OFL 1.1, and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) credits them. The [version catalog](gradle/libs.versions.toml) pins AndroidX including Compose, CameraX and DataStore, Kotlin, ZXing and Filament (Apache 2.0), protobuf Java Lite (BSD 3-Clause) and Bouncy Castle (Bouncy Castle Licence). Preserve upstream notices when redistributing packages. This inventory covers the main dependencies.

## Remaining qualification

Run the [physical device matrix](https://github.com/ojasJO/Schutzstaffel/blob/8ca96d8/README.md#physical-device-checks-still-required) on the same build on both phones. Repeat startup, camera inference, rendering and network joins on a signed release after shrinking. Record median and p95 frame age, the fraction within 100 ms, thermal changes, and results per device and network. The desktop 400–488 ms measurement cannot qualify a phone. Keep group capabilities disabled pending the held-out evaluation in [PLAN.md](PLAN.md).
