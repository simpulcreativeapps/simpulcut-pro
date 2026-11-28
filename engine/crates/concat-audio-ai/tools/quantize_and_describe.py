# SPDX-License-Identifier: AGPL-3.0-or-later
"""int8 dynamic quantization of the two OpenVoice graphs, plus their I/O and a
shape-only load check on random input (no voice inference)."""
import hashlib, os, sys
import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic

out = sys.argv[1] if len(sys.argv) > 1 else "."

def sha(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for c in iter(lambda: f.read(1 << 20), b""):
            h.update(c)
    return h.hexdigest()

def describe(p):
    m = onnx.load(p, load_external_data=False)
    dims = lambda t: [d.dim_param or d.dim_value for d in t.type.tensor_type.shape.dim]
    elem = lambda t: onnx.TensorProto.DataType.Name(t.type.tensor_type.elem_type)
    print(f"{os.path.basename(p)}  {os.path.getsize(p)} bytes  sha256 {sha(p)}  opset {m.opset_import[0].version}")
    for i in m.graph.input:
        print(f"  in  {i.name} {elem(i)} {dims(i)}")
    for o in m.graph.output:
        print(f"  out {o.name} {elem(o)} {dims(o)}")

for name in ("openvoice_v2_extractor", "openvoice_v2_converter"):
    src = os.path.join(out, name + ".onnx")
    dst = os.path.join(out, name + "_int8.onnx")
    s = None
    # ORT's CPU ConvInteger takes uint8 weights only; then MatMul-only as a fallback.
    for wt, ops in ((QuantType.QUInt8, ["MatMul", "Gemm", "Conv"]), (QuantType.QInt8, ["MatMul", "Gemm"])):
        try:
            quantize_dynamic(src, dst, weight_type=wt, op_types_to_quantize=ops)
            s = ort.InferenceSession(dst, providers=["CPUExecutionProvider"])
            print(f"{name}_int8: weights {wt.name}, ops {ops}")
            break
        except Exception as e:
            print(f"{name}_int8 with {wt.name} {ops} failed: {str(e)[:160]}")
            s = None
    try:
        if s is None:
            raise RuntimeError("no quantized variant loads")
        feeds = {}
        for i in s.get_inputs():
            if i.name == "spec":
                feeds[i.name] = np.random.rand(1, 513, 120).astype(np.float32)
            elif i.name == "spec_len":
                feeds[i.name] = np.array([120], dtype=np.int64)
            elif i.name == "tau":
                feeds[i.name] = np.array([0.3], dtype=np.float32)
            else:
                feeds[i.name] = np.random.rand(1, 256, 1).astype(np.float32)
        shapes = [o.shape for o in s.run(None, feeds)]
        print(f"{name}_int8 loads; output shapes {shapes}")
    except Exception as e:
        print(f"{name}_int8 FAILED: {e}")
        if os.path.exists(dst):
            os.remove(dst)

for f in sorted(os.listdir(out)):
    if f.endswith(".onnx"):
        describe(os.path.join(out, f))
