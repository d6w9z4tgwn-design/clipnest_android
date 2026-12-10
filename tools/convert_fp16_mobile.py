"""Create isolated FP16-weight candidates while preserving float32 public I/O."""
import argparse
import json
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.transformers.float16 import convert_float_to_float16

from quantize_mobile import feed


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
        model = convert_float_to_float16(onnx.load(str(source)), keep_io_types=True)
        onnx.save(model, str(output))
        baseline = ort.InferenceSession(str(source), providers=["CPUExecutionProvider"])
        candidate = ort.InferenceSession(str(output), providers=["CPUExecutionProvider"])
        inputs = feed(name, baseline)
        expected, actual = baseline.run(None, inputs), candidate.run(None, inputs)
        errors = []
        for reference, value in zip(expected, actual):
            relative = float(np.sqrt(np.mean((value-reference)**2)) / max(1e-6, np.sqrt(np.mean(reference**2))))
            if value.shape != reference.shape or not np.isfinite(value).all():
                raise RuntimeError(f"{name}: invalid FP16 output")
            errors.append(relative)
        report[name] = {"bytes": output.stat().st_size, "relativeRmsErrors": errors}
        print(name, report[name], flush=True)
    (args.destination / "report.json").write_text(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
