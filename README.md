# ALT REALITY

Locally Hostile.

Touch grass without going AFK.

ALT REALITY is a first-person Android game you play with people in the same room. Everyone holds their phone sideways and sees a live view from the rear camera, with a crosshair, health and ammo indicators, and buttons to fire and reload. You walk to move around and turn your phone to aim.

## How a hit works

The crosshair stays in the middle of the screen. When you press fire, the game checks whether it lines up with a part of another player that your camera can actually see. You can hold the button to keep firing, and the game makes that check for every round. A miss still uses ammo. You can reload whenever you have room in the magazine, and the game starts a reload automatically when it runs empty.

## How the room changes the game

The room you're standing in is the map. If a couch hides part of another player, only the part you can see can register a hit. If they disappear from view entirely, they're out of sight in the game too. Where everyone is standing and what the camera can see change from one moment to the next as people move around.

## How a round plays out

Before the countdown, everyone checks that their camera view is clear. Once the round starts, confirmed hits take away health. When your health runs out, the other player gets an elimination and your fire button stops working. You stay where you are and wait for a short respawn timer, then come back with full health and ammo.

When time runs out, whoever has the most eliminations wins. If the leaders are tied, the round ends in a draw. You can see how many hits you landed and start a rematch from the results screen.

## Try a two-phone duel on Android 15 or 16

This is a test build. Camera timing and full matches still need verification on physical phones. Use a clear play area with consenting players.

1. On a computer with JDK 21 and Android SDK 36, run `.\gradlew.bat :app:assembleDebug` from the repository root (macOS/Linux users can run `./gradlew :app:assembleDebug`). The first build needs internet access.
2. Copy `app/build/outputs/apk/debug/app-debug.apk` to both phones. Open it in Files, allow installation from that source if prompted, install, then turn that permission back off. Alternatively, connect one authorized USB debugging device at a time and run `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
3. Connect both phones to the same Wi-Fi network with device-to-device traffic allowed. Internet access is unnecessary for LAN play. Open the app, allow camera access for aiming and QR scanning, and hold the phones sideways.
4. Open **Local play** on both phones. The host taps **Create**, then **Share invitation**. The second player taps **Scan QR** or pastes the host's invitation into **Verified invitation**, then taps **Join** if prompted. **Find rooms** can locate a host but still requires their invitation. The host taps **Admit** if a join request appears.
5. Select **Duel** and the round length. Both players tap **Ready** once their cameras and local models are ready. The host taps **Start calibration**. Each player centers the crosshair on the other player and taps **Confirm calibration** when enabled.
6. During play, center the crosshair on the other player, hold fire for repeated shots and reload as needed. Keep the host app open. At results the host can choose **Rematch**.

If discovery fails, try a fresh invitation directly. If that also fails, check for guest Wi-Fi or client isolation and switch networks. If the preview is blank, check camera permission in Android app settings.

If calibration stays disabled, open **Camera check** in good light. In debug builds, check the mask outline and frame age. Observations older than 100 ms cannot qualify even when the preview looks smooth. A slower device may be unable to play with the current model.

For online testing, follow the [dedicated server setup and container instructions](dedicated/README.md). Start the server on a reachable address with a trusted TLS certificate. In **Internet play**, enter the certificate hostname and server port (default 8443) on both phones. One player selects **Create** and shares the room code privately. The other enters it and selects **Join**. Continue from the lobby as above.

The app uses network access for room connections and Wi-Fi state for routing. For a hotspot, enable it in the phone's system settings and connect the second phone before opening Local play. The LAN library declares nearby Wi-Fi access for hotspot control. A shared router is sufficient for a duel.

See the [build and verification report](DELIVERY.md) for package paths, dependencies and audit scope.

### Physical device checks still required

Run each scenario with Android 15 and 16, swapping host roles. Record device, build, network, measurements and failures.

| Scenario | Verify |
| --- | --- |
| Camera | Preview alignment, mask edges, fixture comparison and frame age against 100 ms |
| Offline duel | Fresh install, elimination, respawn, rematch, discovery blocked, isolation errors, reconnect and immediate room recreation |
| Dedicated | Complete a match across two networks |
| Presentation | Transparency, layer order, surface recreation, mirrored controls, accessibility, mute, reduced motion and interrupted bursts |
| Thermal | Three five-minute rounds including hotspot hosting, comparing CPU and accelerator latency |
| Group play | Keep disabled pending held-out crossings, similar clothing and occlusions. Report counts and confidence intervals per size with wrong attribution below 1% and correct attribution at least 85% |
