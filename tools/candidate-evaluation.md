# Local Person-Segmentation Candidate Evaluation

## Decision

Keep the bundled MIT-licensed `yolact-edge.tflite` (`550x550` INT8) on standalone LiteRT (`com.google.ai.edge.litert:litert:1.4.1`) with the 100 ms freshness gate (`maxAgeNanos = 100_000_000L`) in production. Do **not** switch production to BlazePose Lite, Selfie Segmentation, or stock MediaPipe Tasks SDK:

- Stock MediaPipe Tasks SDK includes telemetry and is disqualified.
- Selfie Segmentation and DeepLabV3 produce single-class semantic masks rather than per-person instance masks, breaking multi-person ambiguity rejection (`ReticleResult.AMBIGUOUS`) and per-person torso isolation (`GroupAppearance`).
- BlazePose Lite is a single-person ROI model; multi-person scenes require an external person detector front-end plus per-person ROI passes.
- `yolact-edge.tflite` meets the licensing and multi-person instance mask requirements, and the measured M55 profile misses the freshness gate.

## Candidate Comparison

| Candidate | Runtime / Telemetry | License | Mask Semantics | Observed / Reference Performance | Production Verdict |
| --- | --- | --- | --- | --- | --- |
| **YOLACT-Edge MobileNetV2 INT8** (`yolact-edge.tflite`, `550x550`) | Standalone LiteRT `1.4.1` (no telemetry) | **MIT** (`NXP-LICENSE.txt`, `YOLACT-EDGE-MODEL-LICENSE.txt`) | Multi-person instance masks (`138x138` prototypes, COCO class 0) | 400–488 ms desktop CPU; see M55 results below | **Keep** (gated by 100 ms freshness check) |
| **BlazePose Lite** (`pose_landmark_lite.tflite`) | Standalone LiteRT (no telemetry) | **Apache 2.0** | Single-person ROI mask + 33 keypoints; requires detector front-end for 2+ people | Local probe: ~28 ms p95 (1p) / ~43 ms (2p) | **Do not switch** (no native multi-person instance separation) |
| **Selfie Segmentation** (`256x256` / `144x256` landscape) | Standalone LiteRT (no telemetry) | **Apache 2.0** | Semantic foreground/background mask only; portrait-biased | Fast on mobile CPU, but no instance separation | **Do not switch** (cannot separate overlapping/adjacent players) |
| **DeepLabV3 MobileNet** (`257x257` / `513x513`) | Standalone LiteRT (no telemetry) | **Apache 2.0 / MIT** (checkpoint-dependent) | Semantic segmentation only; no instance separation | ~80–200+ ms typical mobile CPU | **Do not switch** (no instance separation; borderline CPU budget) |
| **Stock MediaPipe Tasks SDK** (`tasks-vision`) | MediaPipe Tasks SDK (**has telemetry**) | Apache 2.0 | Depends on task | N/A | **Disqualified** (telemetry) |

## Next Steps for Hardware Qualification

1. Measure `YolactModel.open` + `observe` inference time on physical Android devices (CPU XNNPACK vs GPU delegate) against the 100 ms freshness gate.
2. Only evaluate a smaller `320x320` or `416x416` person-only instance-segmentation model on standalone LiteRT if physical-device YOLACT-Edge latency misses the 100 ms freshness budget.

## Samsung SM-M556B on Android 16

A debug build on one phone ran the checksummed NASA image and blank control with two warm-up invocations and ten timed person invocations per profile. Use the installed debug APK, one authorized phone, Python with Pillow and adb on PATH. The command downloads the pinned public fixture on the computer and removes its temporary phone copies afterward.

~~~sh
python -B tools/phone_benchmark.py gpu cpu4 cpu2 nnapi plain
~~~

| Profile | Median inference (ms) | Person score | Mask cells |
| --- | ---: | ---: | ---: |
| GPU OpenCL with CPU fallback | 158 | 0.9883 | 7886 |
| XNNPACK 2 threads | 471 | 0.9883 | 7830 |
| XNNPACK 4 threads | 521 | 0.9883 | 7830 |
| NNAPI requested, XNNPACK observed | 531.5 | 0.9883 | 7830 |
| CPU without XNNPACK, 4 threads | 751 | 0.9844 | 7862 |

All five passed the reference bounds. GPU delegated 151 of 167 nodes. The app selects this GPU profile on SM-M556B API 36 only, with CPU fallback on initialization failure. All other devices retain the two-thread CPU profile. The GPU adds the standalone LiteRT GPU library at the same version as LiteRT.

In Camera check, the initial queued frame was 6189 ms old during GPU setup. Across the next 57 frames, median inference was 171 ms (p95 182) and median age at observation delivery was 293 ms (p95 320, minimum 268). Zero frames met 100 ms. This short run measures timing only. It does not establish live mask accuracy, battery impact or thermal stability. The next candidate should be a smaller per-person segmentation graph with a separately validated decoder. Keep stale observations ineligible.
