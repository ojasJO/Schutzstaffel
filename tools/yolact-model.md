# Android person segmentation model

The Android app bundles the hardware-independent INT8 YOLACT-Edge MobileNetV2 model published by NXP. The pinned model includes the MIT notices for NXP and the original model authors. Keep both notices beside the model when redistributing it. [Publisher model card](https://huggingface.co/nxp/yolact-edge-imx/tree/9887a8c134739415307626a2342f549e42bd7537)

From the repository root, use Python 3.10 or later to check the bundled model and notices against their pinned byte counts and SHA-256 digests. Add `--fetch` to restore missing or invalid files from the exact upstream revision. This is a developer command. The Android app reads its local packaged asset.

```sh
python tools/import_yolact.py
python tools/import_yolact.py --fetch
```

For the original quantization procedure, see the first stage of NXP's recipe. It converts the MobileNetV2 ONNX export through onnx2tf and calibrates INT8 on a seeded sample of COCO 2017 validation images. The import script restores the publisher's artifact byte-for-byte. The later stages of the recipe target NXP accelerators. [Pinned conversion recipe](https://huggingface.co/nxp/yolact-edge-imx/blob/9887a8c134739415307626a2342f549e42bd7537/recipe.sh)

## Decoder contract

Feed horizontal and vertical pixel axes as NHWC `[1,550,550,3]`. The intake matches the publisher's Python inference example, which reverses the RGB array to BGR before quantizing it, even though the card describes RGB. The signed input uses scale 1 and zero point −128. Outputs are FP32 in tensor position order.

| Output | Shape | Meaning |
| --- | --- | --- |
| 0 | `[1,19248,4]` | Normalized box coordinates in x1, y1, x2, y2 order |
| 1 | `[1,80,19248]` | Class probabilities, class-major. Person is class 0 |
| 2 | `[1,138,138,32]` | Mask prototypes indexed by y, x, component |
| 3 | `[1,19248,32]` | Mask coefficients for each candidate |

For a selected candidate, a mask cell belongs to its instance when the prototype and coefficient dot product is positive and the cell is within the normalized box. [Publisher inference example](https://huggingface.co/nxp/yolact-edge-imx/blob/9887a8c134739415307626a2342f549e42bd7537/example.py)

## Desktop fixture check

Run in a Python 3.12 virtual environment. The smoke check downloads a pinned public-domain NASA image of Eileen Collins via scikit-image and generates a black image locally. It checks the tensor contract, rejects the blank input, and verifies the expected person confidence and mask geometry against the desktop reference. Neither image is bundled with the app. [Fixture provenance](https://scikit-image.org/docs/0.26.x/api/skimage.data.html#skimage.data.astronaut)

```sh
python -m pip install -r tools/yolact-smoke-requirements.txt
python tools/import_yolact.py --smoke-test
```

Desktop inference checks the actual bundle. Phone inference speed, frame alignment, and sustained freshness still require the physical-device runs in the implementation plan.

## Derive and measure a smaller input

These commands use the same Python environment as the fixture check. The first writes a derived model to the ignored `build/vision-profiles` directory. The second repeats the synthetic comparison and downloads its two pinned photos. See the [results](candidate-evaluation.md#smaller-inputs-from-the-same-weights).

~~~sh
python -B tools/resize_yolact.py 486x230 422x198
python -B tools/compare_profiles.py 550x550 486x230 422x198
~~~

A derived model keeps the output order above. Its box values are pixel positions divided by 550 on both axes, which keeps the pinned INT8 ranges valid. For an input of W by H, multiply x by 550/W and y by 550/H to normalize them. `YolactGeometry` holds these factors with the matching anchor count and mask size.

To measure one on a phone, install the debug APK and connect one authorized device. The command derives the model, copies it into the debug app and compares the phone's person score and mask area with a desktop run of the same tensor.

~~~sh
python -B tools/phone_benchmark.py --candidate 486x230 gpu cpu2
~~~

Turn power saving off first. It slows the phone, and the command warns when it is on. The model file stays in the debug app's private storage. Open Camera Check or a duel with it, then summarize the log as described below. The app remembers the size and uses [delayed hits](#delayed-hits-in-debug-builds) until you switch back.

~~~sh
adb shell am start -S -n dev.cameramatch.app/.MainActivity --es vision_candidate 486x230
~~~

Debug builds draw the mask outline in cyan while a frame is under 100 ms old and in yellow after that. With the pinned model, a yellow outline can never score a hit.

Release builds ignore the flag and always load the pinned asset. The release audit rejects an APK that contains it.

## Delayed hits in debug builds

A phone such as the Galaxy M55 finishes a frame about 240 ms after capture, so no result is ever under the 100 ms limit when a shot is fired. Debug builds that use a derived input size therefore judge duel shots later:

1. The shot plays its sound and recoil at once and uses a round. The target's current life is fixed at that moment.
2. The app picks the frame nearest the scene on screen, which it estimates as 80 ms before the shot. The frame must be within 100 ms of that scene and cannot be newer than the shot.
3. The app sends the shot when that frame has finished. After 500 ms without one, the shot misses.
4. A fast pan, a pause or a preview change before the decision also makes it miss.

Shots reach the authority in firing order at the normal fire rate, so the protocol and server are unchanged. A reload waits for shots that are still being judged. The crosshair, **Ready** and calibration accept results up to 500 ms old in this mode. Group modes keep the 100 ms limit for hits.

The app remembers the size after the first `--es vision_candidate 486x230` launch. To return to the pinned model and the 100 ms rule:

```powershell
adb shell am start -S -n dev.cameramatch.app/.MainActivity --es vision_candidate pinned
```

The idea of playing the shot first and judging the frame the player saw comes from [RealStrike](https://github.com/RisHUB63/RealStrike) and [RollbackHitbox](https://github.com/michaelvqq/RollbackHitbox). No code was copied.

## Compare Kotlin and C++ preprocessing

Build and install the debug APK. The Android build uses NDK 30.0.16248370 and SDK CMake 3.22.1. The C++ path packs CameraX YUV planes directly into the input tensor inside the frame lease. Kotlin packs the same inputs when the native library or direct buffers are unavailable.

Run the synthetic preprocessing benchmark on the phone. It verifies that both paths produce byte-identical tensors across four rotations and two chroma layouts. Then it reports preprocessing p50 and p95 after warm-up. This mode requires neither camera permission nor a downloaded image. Use `--serial` when multiple ADB devices are attached.

~~~sh
python -B tools/phone_benchmark.py preprocess
python -B tools/phone_benchmark.py cpu2 gpu
~~~

For a live comparison, open **Camera Check** in each run and collect a comparable sample with the same phone, scene and settings. Keep the first run separate from steady-state measurements. Stop the app between runs or relaunch it with the flags below. The debug-only extra selects Kotlin for Camera Check.

~~~sh
# C++ Camera Check
adb shell am start -S -n dev.cameramatch.app/.MainActivity
# Kotlin Camera Check
adb shell am start -S -n dev.cameramatch.app/.MainActivity --ez benchmark_kotlin_yuv true
# After each run, capture and summarize the log
adb logcat -d -s CameraTiming:D > camera-timing.log
python -B tools/phone_benchmark.py --timing-log camera-timing.log
~~~

The summary groups frames by inference backend, input size, preprocessing path, and timestamp source. It also counts frames with no person, one person, and more than one. A capture timestamp measures camera-to-delivery age. An arrival timestamp measures analysis-to-delivery when the camera clock cannot be compared. Compare age and freshness alongside preprocessing p95. The 100 ms limit, model weights, and detection rules are the same in both runs.
