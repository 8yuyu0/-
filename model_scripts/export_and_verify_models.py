"""
Export and numerically verify the three real on-device AI models to ONNX format
for Android ONNX Runtime Mobile deployment:
  1. SCRFD-500M-KPS  (Face Detection + 5-point Landmarks)
  2. EdgeFace-XXS    (Face Recognition Embedding, 512-D)
  3. MiniFASNetV2    (Face Anti-Spoofing / Liveness PAD, 3-class)

All models come from their official open-source repositories referenced in the course guide.
"""

import os
import sys
from collections import OrderedDict
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch

CACHE_DIR = Path(r"D:\Android\model_cache")
OUT_DIR = Path(r"d:\操作系统\work\app\src\main\assets\models")
OUT_DIR.mkdir(parents=True, exist_ok=True)


def prepare_scrfd():
    print("\n=== [1/3] Preparing SCRFD-500M-KPS ===")
    src_onnx = CACHE_DIR / "buffalo_sc" / "det_500m.onnx"
    dst_onnx = OUT_DIR / "scrfd_500m_kps.onnx"
    assert src_onnx.exists(), f"Missing {src_onnx}"

    model = onnx.load(str(src_onnx))
    # Clear static dim-0 on outputs so 320x320 and 640x640 both run cleanly without ORT warnings
    for out in model.graph.output:
        if len(out.type.tensor_type.shape.dim) >= 1:
            out.type.tensor_type.shape.dim[0].ClearField("dim_value")
            out.type.tensor_type.shape.dim[0].dim_param = "num_anchors"
    onnx.save(model, str(dst_onnx))

    sess = ort.InferenceSession(str(dst_onnx), providers=["CPUExecutionProvider"])
    dummy = np.random.randn(1, 3, 320, 320).astype(np.float32)
    outs = sess.run(None, {sess.get_inputs()[0].name: dummy})
    print(f"Saved: {dst_onnx} ({dst_onnx.stat().st_size / 1024 / 1024:.2f} MB)")
    print("Input:", [(i.name, i.shape) for i in sess.get_inputs()])
    print("Outputs @320x320:", [(o.name, arr.shape) for o, arr in zip(sess.get_outputs(), outs)])


def prepare_edgeface():
    print("\n=== [2/3] Exporting & Verifying EdgeFace-XXS ===")
    edgeface_dir = CACHE_DIR / "edgeface"
    ckpt_path = edgeface_dir / "checkpoints" / "edgeface_xxs.pt"
    dst_onnx = OUT_DIR / "edgeface_xxs.onnx"
    assert ckpt_path.exists(), f"Missing {ckpt_path}"

    sys.path.insert(0, str(edgeface_dir))
    from backbones import get_model

    model = get_model("edgeface_xxs")
    state = torch.load(str(ckpt_path), map_location="cpu", weights_only=False)
    model.load_state_dict(state)
    model.eval()

    dummy = torch.randn(1, 3, 112, 112, dtype=torch.float32)
    with torch.no_grad():
        pt_out = model(dummy).numpy()

    torch.onnx.export(
        model,
        dummy,
        str(dst_onnx),
        input_names=["input"],
        output_names=["embedding"],
        opset_version=13,
        do_constant_folding=True,
    )

    onnx_model = onnx.load(str(dst_onnx))
    onnx.checker.check_model(onnx_model)

    sess = ort.InferenceSession(str(dst_onnx), providers=["CPUExecutionProvider"])
    ort_out = sess.run(None, {"input": dummy.numpy()})[0]
    max_diff = float(np.max(np.abs(pt_out - ort_out)))
    cos_sim = float(
        np.dot(pt_out.ravel(), ort_out.ravel())
        / (np.linalg.norm(pt_out) * np.linalg.norm(ort_out) + 1e-12)
    )
    print(f"Saved: {dst_onnx} ({dst_onnx.stat().st_size / 1024 / 1024:.2f} MB)")
    print(f"Output shape: {ort_out.shape}, PyTorch vs ORT max_abs_diff={max_diff:.2e}, cos_sim={cos_sim:.7f}")
    assert max_diff < 1e-3 and cos_sim > 0.99999, "EdgeFace ONNX numerical mismatch!"


def prepare_minifasnet():
    print("\n=== [3/3] Exporting & Verifying MiniFASNetV2 ===")
    fas_dir = CACHE_DIR / "Silent-Face-Anti-Spoofing"
    ckpt_path = fas_dir / "resources" / "anti_spoof_models" / "2.7_80x80_MiniFASNetV2.pth"
    dst_onnx = OUT_DIR / "minifasnet_v2.onnx"
    assert ckpt_path.exists(), f"Missing {ckpt_path}"

    sys.path.insert(0, str(fas_dir))
    from src.model_lib.MiniFASNet import MiniFASNetV2
    from src.utility import get_kernel

    kernel_size = get_kernel(80, 80)
    model = MiniFASNetV2(conv6_kernel=kernel_size)
    state_dict = torch.load(str(ckpt_path), map_location="cpu", weights_only=False)
    first_key = next(iter(state_dict))
    if "module." in first_key:
        clean_state = OrderedDict((k[7:], v) for k, v in state_dict.items())
        model.load_state_dict(clean_state)
    else:
        model.load_state_dict(state_dict)
    model.eval()

    # MiniFASNetV2 expects float32 BGR in [0, 255] range (see Silent-Face-Anti-Spoofing functional.py)
    dummy = torch.rand(1, 3, 80, 80, dtype=torch.float32) * 255.0
    with torch.no_grad():
        pt_logits = model(dummy).numpy()

    torch.onnx.export(
        model,
        dummy,
        str(dst_onnx),
        input_names=["input"],
        output_names=["logits"],
        opset_version=13,
        do_constant_folding=True,
    )

    onnx_model = onnx.load(str(dst_onnx))
    onnx.checker.check_model(onnx_model)

    sess = ort.InferenceSession(str(dst_onnx), providers=["CPUExecutionProvider"])
    ort_logits = sess.run(None, {"input": dummy.numpy()})[0]
    max_diff = float(np.max(np.abs(pt_logits - ort_logits)))
    print(f"Saved: {dst_onnx} ({dst_onnx.stat().st_size / 1024 / 1024:.2f} MB)")
    print(f"Output shape: {ort_logits.shape}, PyTorch vs ORT max_abs_diff={max_diff:.2e}")
    assert max_diff < 1e-3, "MiniFASNetV2 ONNX numerical mismatch!"


if __name__ == "__main__":
    prepare_scrfd()
    prepare_edgeface()
    prepare_minifasnet()
    print("\nALL 3 MODELS EXPORTED AND VERIFIED SUCCESSFULLY!")
