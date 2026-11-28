# SPDX-License-Identifier: AGPL-3.0-or-later
# SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors
"""Exports OpenVoice V2's tone-colour converter (MIT, myshell-ai) to two ONNX
graphs for the phone:

  openvoice_v2_extractor.onnx  spec [1, 513, T]                -> se [1, 256, 1]
  openvoice_v2_converter.onnx  spec [1, 513, T], spec_len [1],
                               src_se [1, 256, 1], tgt_se [1, 256, 1],
                               tau [1]                          -> audio [1, 1, T*256]

Run once on a PC, then upload both files (and their sha256) to our model
mirror and pin them in src/catalog.rs. No inference on user data happens
here; the only check runs the exported graphs on random spectrograms.

Setup (Python 3.10, CPU is enough):
  python -m venv ov && ov/Scripts/activate        (Windows)   or  . ov/bin/activate
  pip install torch==2.4.1 --index-url https://download.pytorch.org/whl/cpu
  pip install onnx==1.17.0 onnxruntime==1.20.1 "numpy<2" librosa huggingface_hub
  pip install "git+https://github.com/myshell-ai/OpenVoice@74a1d147b17a8c3092dd5430504bd83ef6c7eb23" --no-deps
  python tools/export_openvoice_onnx.py --out ./openvoice-onnx

The OpenVoice commit above is main as of 2025-04-19 (MIT); pin
whatever commit you actually use in the mirror notes.
"""

import argparse
import hashlib
import os

import numpy as np
import torch
from huggingface_hub import hf_hub_download

REPO = "myshell-ai/OpenVoiceV2"
REVISION = "f36e7edfe1684461a8343844af60babc2efbb727"
CHECKPOINT_SHA256 = "9652c27e92b6b2a91632590ac9962ef7ae2b712e5c5b7f4c34ec55ee2b37ab9e"


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


class Extractor(torch.nn.Module):
    """spec [1, 513, T] -> tone colour [1, 256, 1] (ToneColorConverter.extract_se)."""

    def __init__(self, model):
        super().__init__()
        self.ref_enc = model.ref_enc

    def forward(self, spec):
        return self.ref_enc(spec.transpose(1, 2)).unsqueeze(-1)


class Converter(torch.nn.Module):
    """ToneColorConverter.convert without the file I/O."""

    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, spec, spec_len, src_se, tgt_se, tau):
        audio = self.model.voice_conversion(spec, spec_len, sid_src=src_se, sid_tgt=tgt_se, tau=tau[0])[0]
        return audio


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default="openvoice-onnx")
    parser.add_argument("--opset", type=int, default=17)
    args = parser.parse_args()
    os.makedirs(args.out, exist_ok=True)

    # Only the model classes: openvoice.api pulls in the TTS text frontend
    # (inflect, eng_to_ipa, jieba...) and, for ToneColorConverter, the
    # wavmark watermark model, none of which the converter needs.
    from openvoice import utils as ov_utils  # noqa: E402 (installed above)
    from openvoice.models import SynthesizerTrn  # noqa: E402

    config = hf_hub_download(REPO, "converter/config.json", revision=REVISION)
    checkpoint = hf_hub_download(REPO, "converter/checkpoint.pth", revision=REVISION)
    assert sha256(checkpoint) == CHECKPOINT_SHA256, "checkpoint digest changed"

    hps = ov_utils.get_hparams_from_file(config)
    model = SynthesizerTrn(
        len(getattr(hps, "symbols", [])),
        hps.data.filter_length // 2 + 1,
        n_speakers=hps.data.n_speakers,
        **hps.model,
    )
    state = torch.load(checkpoint, map_location="cpu", weights_only=True)  # sha checked above; tensors only, no pickled code
    missing, unexpected = model.load_state_dict(state["model"], strict=False)
    print("missing keys:", missing, "unexpected keys:", unexpected)
    model = model.eval()
    # the watermark model is never loaded or exported: the owner chose no watermark
    torch.manual_seed(0)

    frames = 200
    spec = torch.rand(1, 513, frames)
    spec_len = torch.tensor([frames], dtype=torch.long)
    se = torch.rand(1, 256, 1)
    tau = torch.tensor([0.3])

    extractor_path = os.path.join(args.out, "openvoice_v2_extractor.onnx")
    torch.onnx.export(
        Extractor(model),
        (spec,),
        extractor_path,
        input_names=["spec"],
        output_names=["se"],
        dynamic_axes={"spec": {2: "frames"}},
        opset_version=args.opset,
    )
    converter_path = os.path.join(args.out, "openvoice_v2_converter.onnx")
    torch.onnx.export(
        Converter(model),
        (spec, spec_len, se, se, tau),
        converter_path,
        input_names=["spec", "spec_len", "src_se", "tgt_se", "tau"],
        output_names=["audio"],
        dynamic_axes={"spec": {2: "frames"}, "audio": {2: "samples"}},
        opset_version=args.opset,
    )

    # check: the graphs load and give the shapes the engine expects
    import onnxruntime as ort

    e = ort.InferenceSession(extractor_path, providers=["CPUExecutionProvider"])
    out = e.run(None, {"spec": np.random.rand(1, 513, 321).astype(np.float32)})[0]
    assert out.shape == (1, 256, 1), out.shape
    with torch.no_grad():
        ref = Extractor(model)(spec).numpy()
    got = e.run(None, {"spec": spec.numpy()})[0]
    assert np.abs(ref - got).max() < 1e-3, np.abs(ref - got).max()

    c = ort.InferenceSession(converter_path, providers=["CPUExecutionProvider"])
    frames = 150
    audio = c.run(
        None,
        {
            "spec": np.random.rand(1, 513, frames).astype(np.float32),
            "spec_len": np.array([frames], dtype=np.int64),
            "src_se": np.random.rand(1, 256, 1).astype(np.float32),
            "tgt_se": np.random.rand(1, 256, 1).astype(np.float32),
            "tau": np.array([0.3], dtype=np.float32),
        },
    )[0]
    assert audio.shape[:2] == (1, 1) and audio.shape[2] == frames * 256, audio.shape

    for path in (extractor_path, converter_path):
        print(f"{os.path.basename(path)}  {os.path.getsize(path)} bytes  sha256 {sha256(path)}")


if __name__ == "__main__":
    main()
