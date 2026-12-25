# Camera2 Latency Probe (Debug-Only)

`Camera2LatencyProbe` lives in `camera/src/debug/kotlin/dev/cameramatch/camera/Camera2LatencyProbe.kt` and is excluded from release builds. It bypasses CameraX to measure `arrivedAtNanos - sensorTimestampNanos` directly from `ImageReader(1280, 720, ImageFormat.YUV_420_888, maxImages)` using `CONTROL_CAPTURE_INTENT_PREVIEW`.

## Why

On `CPH2491` (Android 16 / API 36), CameraX `ImageAnalysis` shows a ~100–115 ms `camera_us` floor even at `192x108` (`transform_us` = 0.099 ms). Running this probe compares:

- `maxImages = 2` vs `maxImages = 4` (CameraX default)
- `NOISE_REDUCTION_MODE_FAST` vs `NOISE_REDUCTION_MODE_OFF`
- `EDGE_MODE_FAST` vs `EDGE_MODE_OFF`

## How to invoke

Call from a debug-only harness (with `android.permission.CAMERA` granted and CameraX stopped so the camera device is free):

```kotlin
import android.hardware.camera2.CaptureRequest
import dev.cameramatch.camera.Camera2LatencyProbe

val probe = Camera2LatencyProbe(
    context = context,
    maxImages = 2, // compare against 4
    targetFrames = 60,
    warmupFrames = 10,
    noiseReductionMode = CaptureRequest.NOISE_REDUCTION_MODE_OFF, // compare against FAST
    edgeMode = CaptureRequest.EDGE_MODE_OFF, // compare against FAST
    onComplete = { summary -> /* probe has already called close() */ },
    onError = { message, cause -> /* handle failure */ },
)
probe.start()
```

Call `probe.close()` in teardown if stopping early; `close()` is idempotent and also runs automatically after `targetFrames` samples are logged or on error.

## Reading results

```powershell
adb logcat -s Camera2Probe
```

Expected output format:

```text
I Camera2Probe: start camera=0 size=1280x720 maxImages=2 targetFrames=60 warmup=10 nr=0 edge=0 tsSource=REALTIME
I Camera2Probe: result camera=0 size=1280x720 maxImages=2 frames=60 warmup=10 nr=0 edge=0 tsSource=REALTIME min_us=... p50_us=... p95_us=... max_us=... mean_us=...
```
