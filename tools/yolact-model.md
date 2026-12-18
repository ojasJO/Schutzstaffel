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
