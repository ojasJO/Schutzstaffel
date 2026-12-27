# Local Person-Segmentation Candidate Evaluation

## Decision

The app uses [RTMDet-Ins tiny on NCNN](person-model.md). In 200 public photos with several people, each model was asked who stands at a chosen point:

| Model | Licence of the weights | Right person | Wrong person | Nobody found |
| --- | --- | ---: | ---: | ---: |
| YOLACT-Edge 550x550 | MIT | 78.6% | 7.9% | 13.5% |
| YOLO26n-seg 320x320 | AGPL-3.0 or paid | 88.8% | 1.4% | 9.8% |
| **RTMDet-Ins tiny 512x224** | Apache-2.0 | **93.7%** | 1.9% | **4.3%** |

RTMDet takes 37 ms with four threads and 63 ms with two on the desktop used for this test. Its speed on real phones has not been measured.

YOLO26n-seg gives slightly fewer wrong answers and is faster, but AGPL-3.0 weights inside the app would require publishing the whole app under AGPL-3.0 or buying a licence. This project has not chosen that.

The rest of this file is the earlier evaluation. Links to removed tools open the last version that had them.

## Earlier decision

YOLACT-Edge (`yolact-edge.tflite`, `550x550` INT8, MIT) stayed on standalone LiteRT with the 100 ms freshness gate. BlazePose Lite, Selfie Segmentation and the stock MediaPipe Tasks SDK were rejected:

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

The analysis crop on the M55 is about 1280x590. Fitting it into a 550x550 square leaves more than half of the input as padding. The network is fully convolutional, so [`resize_yolact.py`](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/tools/resize_yolact.py) can derive a wide input from the pinned weights without retraining. The weights, class list and license stay the same. Only size-dependent constants change. The tool first rebuilds the 550x550 constants and refuses to continue if any value differs from the pinned file.

These desktop figures use LiteRT 2.5.0 with two CPU threads. The accuracy columns come from [`compare_profiles.py`](https://github.com/ojasJO/Schutzstaffel/blob/3463df4/tools/compare_profiles.py), which pastes two public photos into 144 synthetic 1280x590 frames. Each column gives the share of the visible body that registers when the person fills that fraction of the frame height.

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

## OnePlus Nord 3 5G on Android 16

The CPH2491 (MT6983) ran the bundled YOLACT model through the same pinned portrait fixture and blank control. The debug instrumentation passed all five inference profiles. Each p95 is the highest of ten measured calls using nearest-rank percentiles.

| Requested profile | Inference p50/p95 (ms) | Person score | Mask cells |
| --- | ---: | ---: | ---: |
| XNNPACK, 2 threads (production) | 287.5 / 323 | 0.9883 | 7830 |
| XNNPACK, 4 threads | 289 / 315 | 0.9883 | 7830 |
| CPU without XNNPACK, 4 threads | 866.5 / 922 | 0.9844 | 7862 |
| NNAPI | 45 / 56 | 0.9883 | 7859 |
| GPU | 66.5 / 83 | 0.9883 | 7846 |

The NNAPI and GPU rows measure the debug inference profiles on a preprocessed image. Camera capture and delivery add time, so hardware qualification requires end-to-end observation age. The standalone YUV benchmark passed all eight byte-parity cases and measured Kotlin at 4.883/4.980 ms p50/p95 and C++ at 2.547/2.611 ms over 50 samples.

Two short Camera Check runs used the production CPU model and capture timestamps. The second launch passed `--ez benchmark_kotlin_yuv true`. Timing came from the app process's `CameraTiming` logs and was summarized with `python -B tools/phone_benchmark.py --timing-log <file>`.

| Preprocessing path | Preprocess p50/p95 (ms) | Inference p50/p95 (ms) | Delivered age p50/p95 (ms) | Within 100 ms |
| --- | ---: | ---: | ---: | ---: |
| C++ | 2.860 / 8.641 | 372.168 / 579.291 | 498.993 / 694.118 | 0 / 36 |
| Kotlin | 3.966 / 8.777 | 376.036 / 405.888 | 496.606 / 558.815 | 0 / 37 |

Median age at analysis start was already about 112 ms in both runs. These short samples leave sustained performance and accelerated live inference open.

## Desktop comparison of YOLO26n-seg exports

Tested on a Windows Intel Core i7-13620H with two inference threads, three warm-up runs, and twenty measured runs per case. The probe uses a blank image, the pinned NASA portrait, and a side-by-side copy with one portrait flipped. It includes input packing, model execution, and mask reconstruction. Resize and letterbox are prepared before the timed loop. The runtime differs across models and the host was also running a Gradle build, so these numbers are a shortlist for further testing.

| Profile | Blank p50/p95 | One person p50/p95 | Two people p50/p95 |
| --- | ---: | ---: | ---: |
| YOLO26n-seg 320 FP32 ONNX | 35.04 / 50.21 ms | 36.07 / 45.02 ms | 39.76 / 68.20 ms |
| YOLO26n-seg 416 FP32 ONNX | 54.78 / 69.62 ms | 75.62 / 101.75 ms | 61.66 / 88.23 ms |
| Bundled YOLACT-Edge INT8 LiteRT | 477.72 / 588.69 ms | 160.71 / 195.24 ms | 138.44 / 149.29 ms |

All profiles returned zero, one, and two masks respectively. These three images verify basic output handling. They do not establish mask accuracy, overlapping-player separation, or phone freshness. Shortlist 320 first for further testing. Leave the production model unchanged until device results and the model's distribution terms are verified. [Ultralytics export and license notes](https://docs.ultralytics.com/integrations/litert)

The local ONNX exports used Ultralytics `8.4.254`, PyTorch `2.9.1+cpu`, opset 17, and `simplify=False end2end=False`. Weights came from the [Ultralytics v8.4.0 asset](https://github.com/ultralytics/assets/releases/tag/v8.4.0) and hashed to `361fbfab ab285c32 37700b6b b91d7ecf a602cd94 5fffda8d be124282 9b71e73f` (SHA-256, spaces for readability). Exports and weights stay outside the repo. The desktop comparison ran with ONNX Runtime 1.32.0, LiteRT 2.5.0 and NumPy 2.5.5.

~~~sh
# Export to separate local paths, using imgsz=320 and imgsz=416 in two invocations.
yolo export model=yolo26n-seg.pt format=onnx imgsz=320 opset=17 simplify=False end2end=False

# From the repo root, with the exact local export paths.
uv run --no-project --with-requirements tools/yolact-smoke-requirements.txt --with onnxruntime==1.32.0 python -B tools/compare_vision_models.py /path/to/yolo26n-seg-320.onnx /path/to/yolo26n-seg-416.onnx --threads 2 --runs 20
~~~

### CPH2491 LiteRT benchmark (YOLACT-Edge vs YOLO26n-seg 320)

Verified on OnePlus Nord 3 5G (`CPH2491`, Android 16 / API 36) using the checksummed portrait fixture and blank control. The `yolo26n-seg-320` FP32 `.tflite` was exported externally via `onnx2tf` (`flatbuffer_direct`, NCHW prototype output `[1, 32, 80, 80]`).

| Model | Profile | Inference p50/p95 (ms) | Decode (ms) | Person score | Mask area | Blank |
| --- | --- | ---: | ---: | ---: | ---: | --- |
| YOLACT-Edge 550x550 INT8 | GPU | 71 / 77 | — | 0.9883 | 7846 / 19044 (41.2%) | 0.0703 |
| YOLACT-Edge 550x550 INT8 | NNAPI | 77 / 116 | — | 0.9883 | 7859 / 19044 | — |
| YOLACT-Edge 550x550 INT8 | CPU 2t | 294 / 299 | — | 0.9883 | 7830 / 19044 | — |
| YOLO26n-seg 320x320 FP32 | CPU 2t | 53 / 54 | 0 | 0.8905 | 2658 / 6400 (41.5%) | `blankMasks=0` |
| YOLO26n-seg 320x320 FP32 | CPU 4t | 54 / 57 | 0 | — | — | — |
| YOLO26n-seg 320x320 FP32 | GPU | Rejected (`Error applying delegate`) | — | — | — | — |
| YOLO26n-seg 320x320 FP32 | NNAPI | Rejected (`Error applying delegate`) | — | — | — | — |

On the same phone, CameraX `camera_us` shows a ~100–115 ms floor even at `192x108`, while `transform_us` is only `0.099 ms`. That confirms the capture-to-analysis bottleneck is inside the CameraX/ISP delivery path rather than frame transformation or YOLO26 CPU inference.

### External conversion checks (NHWC prototype and NCNN tooling)

- **ONNX/TFLite graph inspection (`onnx2tf 2.6.9`)**: The NCHW-proto export (`yolo26n-seg-320_float32.tflite`, 11,032,656 bytes) contains 460 ops including 4 `BATCH_MATMUL` ops (attention blocks), 28 `TRANSPOSE` ops, and a trailing `TRANSPOSE` `[1, 80, 80, 32]` -> `[1, 32, 80, 80]` before the final SiLU (`LOGISTIC` + `MUL`) on `output1`. Passing `-ofgd` (`--optimization_for_gpu_delegate`) under the default `flatbuffer_direct` backend produced no op changes (still 460 ops, 4 `BATCH_MATMUL`, 28 `TRANSPOSE`, `[1, 32, 80, 80]` output).
- **NHWC-prototype TFLite export**: Appending a `Transpose([0, 2, 3, 1])` node to `output1` in an external ONNX copy and converting with `onnx2tf 2.6.9` cancelled the trailing `NHWC -> NCHW` transpose:
  - `yolo26n-seg-320-nhwc-proto_float32.tflite` (11,032,396 bytes): 459 ops (27 `TRANSPOSE`, 4 `BATCH_MATMUL`), input `[1, 320, 320, 3]`, outputs `output0` `[1, 116, 2100]` and `output1_nhwc` `[1, 80, 80, 32]`. Passes LiteRT CPU validation with `0.000e+00` max abs diff against the NCHW-proto FP32 export (transposed) on `person_yolo.rgb`. Verified on `CPH2491`: **CPU 2t PASS** (`nchw=false`, `masks=1`, `blankMasks=0`, `score=0.8905`, `area=2658`, `decode=0 ms`, `infer_ms=[69, 60, 71, 56, 129, 58, 57, 55, 53, 53]`); **GPU / NNAPI still rejected** (`Error applying delegate` — caused by `onnx2tf`'s `4x BATCH_MATMUL` / `27x TRANSPOSE` ops rather than prototype layout).
  - `yolo26n-seg-320-nhwc-proto_float16.tflite` (5,576,620 bytes): Fails both CPU and GPU/NNAPI on `CPH2491` at `CONV_2D` input type check (`tflite/kernels/conv.cc:360`) because `onnx2tf` quantized activations to FP16 rather than keeping FP32 I/O with FP16 weights.
- **Live `CPH2491` `YOLO320/CPU` with bulk buffer packing (throttled state)**:
  - Replacing per-element `ByteBuffer.put` with bulk `FloatArray` writes cut `preprocess_us` from **`20–32 ms` down to `1.2–1.8 ms`**.
  - Even under moderate thermal throttling (`19%` battery, `40.5°C` battery, `CPU/GPU/NPU 71.1°C`, `shell_skin 41.0°C mStatus=2`), live `CameraTiming` measured `camera_us=94–126 ms`, `preprocess_us=1.2–1.8 ms`, `inference_us=55–68 ms`, `decode_us=0.24–0.46 ms`, `age_us=157–192 ms` (~15 FPS steady).
- **NCNN / PNNX FP16 conversion & `CPH2491` hardware benchmark**:
  - `pnnx yolo26n-seg-320.onnx inputshape=[1,3,320,320] fp16=1` (`pnnx 20261020`, `ncnn 1.0.20261020`) converted cleanly with **0 unsupported ops** (`2.329 GFLOPs`, `33.995M` memory OPS): `yolo26n_seg_320.ncnn.bin` (**5.49 MB**), `yolo26n_seg_320.ncnn.param` (31 KB), inputs `['in0']`, outputs `['out0' (116, 2100), 'out1' (32, 80, 80)]`.
  - Desktop **NCNN 2t CPU**: **`16.50 ms` p50 / `23.47 ms` p95**, top person score **`0.8907`**, box `[119.36, 164.23, 217.04, 310.58]`.
  - **`CPH2491` (`Mali-G710 MC10`, 50 runs each, standalone static `arm64-v8a` binary via NDK 30 + `ncnn-20261020-android-vulkan`)**:
    - **`NCNN cpu2` (FP16)**: `min=19.57 ms`, **`p50=20.60 ms`**, **`p95=21.89 ms`**, `max=25.56 ms`, `score=0.8857`, box `[119.5, 163.9, 216.5, 311.2]` (**exact match**)
    - **`NCNN cpu4` (FP16)**: `min=13.84 ms`, **`p50=16.07 ms`**, `p95=23.37 ms`, `max=25.76 ms`, `score=0.8857`, box `[119.5, 163.9, 216.5, 311.2]` (**exact match**)
    - `NCNN vulkan_fp16`: `min=36.15 ms`, `p50=43.29 ms`, `p95=79.58 ms`, `max=89.70 ms`, `score=0.8906`, box `[13.9, 19.2, 25.3, 36.2]` (**incorrect box scaling** under `fp16_arithmetic=true`, and 2.7× slower than CPU)
  - **Winner on `CPH2491`**: **`NCNN FP16` CPU** (`16.07 ms` p50 on 4t / `20.60 ms` p50 on 2t) — **2.6–3.3× faster** than LiteRT FP32 CPU (`53 ms`), **4.4× faster** than YOLACT-Edge GPU (`71 ms`), and **18.3× faster** than YOLACT-Edge CPU (`294 ms`). Combined with `1.3 ms` preprocessing and `0.3 ms` decode, total on-device vision work is **`~18–22 ms`**.

### Licensing boundary

YOLO26 was removed from the app in favour of RTMDet-Ins (Apache-2.0). Ultralytics YOLO26 weights and derived exports carry **AGPL-3.0 / Enterprise** terms (compatible if the full repository/app is distributed under AGPL-3.0).

