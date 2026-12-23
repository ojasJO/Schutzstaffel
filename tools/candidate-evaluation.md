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
2. The M55 result below misses the 100 ms budget. Measure the wide profiles in [Smaller inputs from the same weights](#smaller-inputs-from-the-same-weights) on that phone before looking for another model.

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

## Smaller inputs from the same weights

The analysis crop on the M55 is about 1280x590. Fitting it into a 550x550 square leaves more than half of the input as padding. The network is fully convolutional, so [`resize_yolact.py`](resize_yolact.py) can derive a wide input from the pinned weights without retraining. The weights, class list and license stay the same. Only size-dependent constants change. The tool first rebuilds the 550x550 constants and refuses to continue if any value differs from the pinned file.

These desktop figures use LiteRT 2.5.0 with two CPU threads. The accuracy columns come from [`compare_profiles.py`](compare_profiles.py), which pastes two public photos into 144 synthetic 1280x590 frames. Each column gives the share of the visible body that registers when the person fills that fraction of the frame height.

| Input | Compute | Desktop inference (ms) | 1.10 | 0.80 | 0.56 | 0.42 | 0.35 | 0.28 | Bust | More than one person reported |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 550x550 | 100% | 117 | 0.96 | 0.95 | 0.94 | 0.92 | 0.85 | 0.77 | 0.95 | 0 |
| 486x230 | 37% | 44 | 0.91 | 0.84 | 0.86 | 0.85 | 0.74 | 0.59 | 0.95 | 4 |
| 422x198 | 28% | 33 | 0.91 | 0.90 | 0.82 | 0.60 | 0.61 | 0.38 | 0.95 | 2 |
| 358x166 | 20% | 24 | 0.88 | 0.80 | 0.73 | 0.45 | 0.21 | 0.08 | 0.84 | 5 |
| 294x134 | 13% | 16 | 0.82 | 0.76 | 0.56 | 0.29 | 0.00 | 0.15 | 0.80 | 11 |

No profile found a person in the four empty frames. At most 0.1% of each claimed mask lay clearly outside the body. Below a height of 0.28 every profile is unreliable, the pinned one included.

486x230 loses the least range. 358x166 and 294x134 lose people at medium distance.

This ranks input sizes against each other. It has two subjects and simulated backgrounds, so it does not establish accuracy with real players. Production stays on the pinned 550x550 model.

### Wide inputs on the SM-M556B

These runs used a debug build on Android 16 with power saving off and thermal status 0. The controlled benchmark takes the median of ten runs on the pinned portrait. CPU profiles matched the desktop score and mask area exactly, and GPU profiles stayed within the tool's tolerance.

| Input | GPU (ms) | CPU, 2 threads (ms) | CPU, 4 threads (ms) |
| --- | ---: | ---: | ---: |
| 550x550 | 163 | 555 | not run |
| 486x230 | 87 | 206 | 210 |
| 422x198 | 84 | 155 | 154 |

GPU time falls much less than compute does, so 422x198 gains almost nothing over 486x230 there.

Camera Check then ran for about 20 seconds per size on the GPU while the phone moved between empty views and people. All times are medians.

| Input | Frames | Frame age (ms) | Before analysis (ms) | Inference (ms) | Decode with a person (ms) | Frames under 100 ms | Moments with a frame captured within 100 ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 550x550 | 44 | 417 | 104 | 237 | 92 | 0 | 59% |
| 486x230 | 130 | 237 | 101 | 101 | 50 | 0 | 98% |
| 422x198 | 104 | 280 | 98 | 100 | 65 | 0 | 100% |

The view differed between runs, so these counts do not compare accuracy. The 486x230 run also reported up to eight people for a short stretch. Nobody checked whether that many were in view.

About 100 ms passes between capture and the start of analysis, and the fastest frame in an earlier run took 74 ms. That delay alone uses the budget, so no smaller model can meet a 100 ms limit measured from capture to result on this phone. The last column measures something else. With a wide input, almost every moment has a frame captured within 100 ms of it, but the result arrives about a quarter of a second later.

Decoding read the mask values one at a time during these runs. It now copies whole rows. The unit tests pass, but the change has not been timed on a phone.
