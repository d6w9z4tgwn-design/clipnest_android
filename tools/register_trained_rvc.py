"""Register a locally trained, inference-ready RVC checkpoint for mobile export.

The source checkpoint is loaded with ``weights_only=True`` and is copied into a
new content-addressed model directory. Existing models are never overwritten.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile

import torch


def digest(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("--rvc-root", type=Path, required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--parent-sha256", required=True)
    parser.add_argument("--source", required=True)
    parser.add_argument("--terms", required=True)
    args = parser.parse_args()

    source = args.checkpoint.resolve(strict=True)
    checkpoint = torch.load(source, map_location="cpu", weights_only=True)
    if checkpoint.get("version") != "v2" or checkpoint.get("f0") != 1:
        raise ValueError("A standard RVC v2 F0 inference checkpoint is required")
    config = checkpoint.get("config")
    weights = checkpoint.get("weight")
    if not isinstance(config, list) or len(config) != 18 or not isinstance(weights, dict):
        raise ValueError("Invalid RVC inference checkpoint")
    sample_rate = int(config[-1])
    if sample_rate not in (32000, 40000, 48000):
        raise ValueError(f"Unsupported sample rate: {sample_rate}")
    speaker_weight = weights.get("emb_g.weight")
    if speaker_weight is None or speaker_weight.ndim != 2:
        raise ValueError("Speaker embedding is missing")

    sha256 = digest(source)
    model_id = sha256[:32]
    models = args.rvc_root.resolve() / "models"
    target = models / model_id
    metadata = {
        "version": "v2",
        "sampleRate": sample_rate,
        "speakers": int(speaker_weight.shape[0]),
        "id": model_id,
        "name": args.name,
        "sha256": sha256,
        "personalOnly": True,
        "source": args.source,
        "terms": args.terms,
        "derivedFromSha256": args.parent_sha256,
        "training": "mobile-32k teacher fine-tune",
    }
    models.mkdir(parents=True, exist_ok=True)
    if target.exists():
        existing = json.loads((target / "model.json").read_text())
        if existing.get("sha256") != sha256:
            raise FileExistsError(f"Refusing to replace {target}")
        print(target)
        return
    with tempfile.TemporaryDirectory(prefix="rvc-register-", dir=models) as temporary:
        stage = Path(temporary)
        shutil.copyfile(source, stage / "model.pth")
        (stage / "model.json").write_text(
            json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        stage.rename(target)
    print(target)


if __name__ == "__main__":
    main()
