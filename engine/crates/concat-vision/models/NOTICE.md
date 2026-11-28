# The compiled-in models

The downloaded models are listed in THIRD_PARTY_NOTICES.md at the
repository root and named in `src/models.rs`.

`selfie-segmentation.onnx` is Google's MediaPipe Selfie Segmentation model
(the general, 256 × 256 variant), converted to ONNX and published by the
ONNX Community at
<https://huggingface.co/onnx-community/mediapipe_selfie_segmentation>.
Both the model and the conversion are licensed under the Apache License,
Version 2.0; see THIRD_PARTY_NOTICES.md at the repository root.

The file is compiled into `concat-vision` with `include_bytes!`, so a
cutout needs no download and works the same on a desk and on a phone. The
model takes one RGB picture as `[1, 3, 256, 256]` floats in `0..=1` and
answers with `[1, 1, 256, 256]` probabilities that each pixel is a person.

`face_detection_yunet_2023mar.onnx` is YuNet, the face detector of OpenCV
Zoo, by Shiqi Yu and contributors, taken unchanged from
<https://github.com/opencv/opencv_zoo/tree/f12e12798e8314f7c074a6656816c048dcc95b7a/models/face_detection_yunet>
(SHA-256 `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4`).
It is licensed under the MIT License:

> MIT License
>
> Copyright (c) 2020 Shiqi Yu <shiqi.yu@gmail.com>
>
> Permission is hereby granted, free of charge, to any person obtaining a copy
> of this software and associated documentation files (the "Software"), to deal
> in the Software without restriction, including without limitation the rights
> to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
> copies of the Software, and to permit persons to whom the Software is
> furnished to do so, subject to the following conditions:
>
> The above copyright notice and this permission notice shall be included in all
> copies or substantial portions of the Software.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
> IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
> FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
> AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
> LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
> OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
> SOFTWARE.

AutoCut runs it on frames scaled to fit 640 × 640, BGR, values 0..255,
and decodes its twelve outputs (class, objectness, box and landmarks at
strides 8, 16 and 32) as OpenCV's `FaceDetectorYN` does; see
`src/faces.rs`.
