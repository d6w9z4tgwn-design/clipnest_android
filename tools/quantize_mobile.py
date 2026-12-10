"""Create isolated weight-only INT8 candidates; never overwrite verified FP32 assets."""
import argparse
import json
from pathlib import Path

import numpy as np
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic


SHAPES = {
    "mdx": {"input": (1, 4, 3072, 256)},
    "features": {"audio": (1, 96320)},
    "pitch": {"mel": (1, 128, 608)},
    "voice": {
        "features": (1, 600, 768), "coarse": (1, 600), "pitch": (1, 600),
        "speaker": (1,), "latent_noise": (1, 192, 600), "source_noise": (1, 240000, 1),
    },
}


def feed(name, session):
    rng = np.random.default_rng(4200)
    values = {}
    for item in session.get_inputs():
        shape = SHAPES[name][item.name]
        if item.type == "tensor(int64)":
            values[item.name] = np.zeros(shape, dtype=np.int64)
        elif item.name == "coarse":
            values[item.name] = np.full(shape, 120, dtype=np.int64)
        elif item.name == "pitch":
            values[item.name] = np.full(shape, 220, dtype=np.float32)
        else:
            values[item.name] = rng.normal(0, 0.04, shape).astype(np.float32)
    return values


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--models", nargs="+", default=["mdx", "features", "pitch", "voice"])
    args = parser.parse_args()
    args.destination.mkdir(parents=True, exist_ok=True)
    report = {}
    for name in args.models:
        source, output = args.source / f"{name}.onnx", args.destination / f"{name}.onnx"
        # ConvInteger is not implemented by the Android CPU package. Restrict
        # this candidate to weight-heavy matrix operations supported by ORT.
        quantize_dynamic(str(source), str(output), weight_type=QuantType.QUInt8,
                         op_types_to_quantize=["MatMul", "Gemm"])
        baseline = ort.InferenceSession(str(source), providers=["CPUExecutionProvider"])
        candidate = ort.InferenceSession(str(output), providers=["CPUExecutionProvider"])
        inputs = feed(name, baseline)
        expected, actual = baseline.run(None, inputs), candidate.run(None, inputs)
        errors = []
        for reference, value in zip(expected, actual):
            relative = float(np.sqrt(np.mean((value-reference)**2)) / max(1e-6, np.sqrt(np.mean(reference**2))))
            if value.shape != reference.shape or not np.isfinite(value).all():
                raise RuntimeError(f"{name}: invalid quantized output")
            errors.append(relative)
        report[name] = {"bytes": output.stat().st_size, "relativeRmsErrors": errors}
        print(name, report[name], flush=True)
    (args.destination / "report.json").write_text(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
