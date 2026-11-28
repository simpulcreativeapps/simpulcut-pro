# The compiled-in model

`object_tracking_vittrack_2023sep.onnx` is VitTrack, the object tracker of
OpenCV Zoo, contributed by Pengyu Liu (Google Summer of Code 2023), taken
unchanged from
<https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/object_tracking_vittrack>
(714,726 bytes, SHA-256
`2990f0b7cd44d92afa48cd97db6de7be113fc1d9594fddb74e2725c10478e91d`).

It is licensed under the Apache License, Version 2.0 (the `LICENSE` file
in that folder); see THIRD_PARTY_NOTICES.md at the repository root for the
full text.

It takes `template` `[1, 3, 128, 128]` and `search` `[1, 3, 256, 256]`
(BGR planes normalised with the ImageNet mean and spread) and answers
`output1` (confidence, 16 × 16), `output2` (size, 2 × 16 × 16) and
`output3` (offset, 2 × 16 × 16).
