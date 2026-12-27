# Person model

The app finds people with [RTMDet-Ins tiny](https://github.com/open-mmlab/mmdetection/tree/v3.3.0/configs/rtmdet) from OpenMMLab's mmdetection, under Apache-2.0. It runs on the phone's processor through [NCNN](https://github.com/Tencent/ncnn), under BSD-3-Clause. `import_rtmdet.py` converts the published weights and keeps only the person class. Both licences ship beside the model.

```sh
python tools/import_rtmdet.py
```

This checks the bundled files against their pinned sizes and SHA-256 digests. The other options need Python 3.12 and `pip install -r tools/rtmdet-requirements.txt`:

```sh
python tools/import_rtmdet.py --smoke-test
python tools/import_rtmdet.py --rebuild
```

`--smoke-test` runs the model on a picture of one person standing in front of another. `--rebuild` downloads the weights and converts them again. The result must match the pinned digests.

## Input and outputs

The input is 512 x 224 pixels, blue first, with the camera picture centred on grey 114. A place is one cell of the grids with strides 8, 16 and 32, in that order.

| Output | Shape | Meaning |
| --- | --- | --- |
| `out0` | 2352 x 1 | Person logit for each place |
| `out1` | 2352 x 4 | Distance to the left, top, right and bottom of the box, in strides |
| `out2` | 2352 x 169 | Weights of a small network that draws this person's mask |
| `out3` | 28 x 64 x 8 | Picture features that those networks read |

`PersonDecoder.kt` and `decode` in `import_rtmdet.py` do the same work. Each mask cell belongs only to the person whose mask is strongest there, which is the person in front.

## Telling people apart

Before a duel each player scans the opponent. `OpponentLook.kt` keeps colour shares of the torso in memory and marks everybody else as a stranger. A round that reaches a stranger is a miss. People in near-identical clothes can still be confused.

## Measure on a phone

With a debug build installed, this compares the phone with the computer and prints median and 95th percentile times for four and two threads:

```sh
python tools/phone_benchmark.py 4 2
```
