"""Build isolated calibrated QOperator INT8 candidates for Android CPU testing."""
import argparse
import json
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch
import torch.nn.functional as F
from scipy.io import wavfile
from onnxruntime.quantization import CalibrationDataReader, QuantFormat, QuantType, quantize_static

from quantize_mobile import SHAPES, feed


def mdx_input(sample, gain=1.0, noise=0.0, seed=0):
    rate, audio = wavfile.read(sample)
    if rate != 44100:
        raise ValueError("Calibration sample must be 44.1 kHz")
    audio = audio.astype(np.float32) / (32768 if audio.dtype == np.int16 else 1)
    if audio.ndim == 1:
        audio = np.repeat(audio[:, None], 2, axis=1)
    audio = audio[:242550, :2].T
    if audio.shape[1] < 242550:
        audio = np.pad(audio, ((0, 0), (0, 242550-audio.shape[1])))
    rng = np.random.default_rng(seed)
    audio = audio * gain + rng.normal(0, noise, audio.shape).astype(np.float32)
    side = (261120-242550)//2
    wave = F.pad(torch.from_numpy(audio), (side, side), mode="reflect")
    spectrum = torch.stft(wave, 7680, 1024, window=torch.hann_window(7680), return_complex=True)
    packed = torch.view_as_real(spectrum[:, :3072]).permute(0, 3, 1, 2).reshape(1, 4, 3072, 256)
    return {"input": packed.numpy()}


class Reader(CalibrationDataReader):
    def __init__(self, name, session, sample, count=8):
        self.items = []
        for seed in range(count):
            rng = np.random.default_rng(9100 + seed)
            if name == "mdx":
                values = mdx_input(sample, rng.uniform(0.35, 1.2), rng.uniform(0, 0.002), seed)
            else:
                values = feed(name, session)
                for key, value in values.items():
                    if value.dtype == np.float32:
                        values[key] = value * rng.uniform(0.35, 1.4)
            self.items.append(values)
        self.iterator = iter(self.items)

    def get_next(self):
        return next(self.iterator, None)

    def rewind(self):
        self.iterator = iter(self.items)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--models", nargs="+", default=["mdx", "voice"])
    parser.add_argument("--sample", type=Path, required=True)
    args = parser.parse_args()
    args.destination.mkdir(parents=True, exist_ok=True)
    report = {}
    for name in args.models:
        source, output = args.source / f"{name}.onnx", args.destination / f"{name}.onnx"
        baseline = ort.InferenceSession(str(source), providers=["CPUExecutionProvider"])
        reader = Reader(name, baseline, args.sample)
        quantize_static(str(source), str(output), reader, quant_format=QuantFormat.QDQ,
                        activation_type=QuantType.QInt8, weight_type=QuantType.QInt8,
                        per_channel=True, op_types_to_quantize=["Conv", "MatMul", "Gemm"])
        candidate = ort.InferenceSession(str(output), providers=["CPUExecutionProvider"])
        errors = []
        for inputs in reader.items[:3]:
            expected, actual = baseline.run(None, inputs), candidate.run(None, inputs)
            for reference, value in zip(expected, actual):
                relative = float(np.sqrt(np.mean((value-reference)**2)) / max(1e-6, np.sqrt(np.mean(reference**2))))
                if value.shape != reference.shape or not np.isfinite(value).all():
                    raise RuntimeError(f"{name}: invalid quantized output")
                errors.append(relative)
        report[name] = {"bytes": output.stat().st_size, "relativeRmsErrors": errors,
                        "maxRelativeRmsError": max(errors)}
        print(name, report[name], flush=True)
    (args.destination / "report.json").write_text(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
