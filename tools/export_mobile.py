"""Prepare fixed-window MDX-Net + RVC Android graphs without changing the PC app.

Only trusted local, weights-only checkpoints and an explicitly supplied MDX ONNX file
are read. No model/code downloads are performed by this script.
"""
import argparse
import gc
import hashlib
import json
import math
from pathlib import Path
import shutil
import sys
import time
import types

import numpy as np
import torch
import torch.nn.functional as F

SCHEMA = 2
SAMPLES = 242550  # 5.5 seconds of stereo input, 44.1 kHz
VOICE_INPUT = 96320  # 0.26 s context + 5.5 s + 0.26 s; ContentVec yields 300 frames
ENGINE_REVISION = 'android-mdx-net-v3-long-window'
MDX_SHA256 = '534b2070fcc7df514b13ef660dc8cbb328679c2374d04354a5c42bb14ecce111'
MDX_SHAPE = [1, 4, 3072, 256]
RVC_ASSETS = {
    'engine/rvc/models/embedders/contentvec/config.json': '2ddde063b795d38d9051a7215a092fecf4cfe148b54251e38de51d88d356898b',
    'engine/rvc/models/embedders/contentvec/pytorch_model.bin': 'd8dd400e054ddf4e6be75dab5a2549db748cc99e756a097c496c099f65a4854e',
    'engine/rvc/models/predictors/rmvpe.pt': '6d62215f4306e3ca278246188607209f09af3dc77ed4232efdd069798c4ec193',
}


def digest(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


class Features(torch.nn.Module):
    def __init__(self, model, version):
        super().__init__()
        self.model, self.version = model, version

    def forward(self, audio):
        values = self.model(audio, output_hidden_states=True).hidden_states[9 if self.version == 'v1' else 12]
        if self.version == 'v1':
            values = self.model.final_proj(values)
        return F.interpolate(values.transpose(1, 2), scale_factor=2).transpose(1, 2)


class Voice(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model
        sine = model.dec.m_source.l_sin_gen
        if sine.waveform_dim != 1:
            raise ValueError('Only the standard fundamental-only NSF source is supported')
        def source_forward(generator, f0, upsampling_factor):
            f0 = f0.unsqueeze(-1)
            sine_wave = generator._generate_sine_wave(f0, upsampling_factor) * generator.sine_amplitude
            voiced = F.interpolate((f0 > generator.voiced_threshold).float().transpose(2, 1),
                                   scale_factor=float(upsampling_factor), mode='nearest').transpose(2, 1)
            amplitude = voiced * generator.noise_stddev + (1 - voiced) * (generator.sine_amplitude / 3)
            noise = amplitude * generator.mobile_noise
            return sine_wave * voiced + noise, voiced, noise
        sine.forward = types.MethodType(source_forward, sine)

    def forward(self, features, coarse, pitch, speaker, latent_noise, source_noise):
        lengths = torch.tensor([600], dtype=torch.int64)
        model = self.model
        model.dec.m_source.l_sin_gen.mobile_noise = source_noise
        embedding = model.emb_g(speaker).unsqueeze(-1)
        mean, logs, mask = model.enc_p(features, coarse, lengths)
        latent = (mean + torch.exp(logs) * latent_noise * .66666) * mask
        decoded = model.flow(latent, mask, g=embedding, reverse=True)
        return model.dec(decoded * mask, pitch, g=embedding)


def export(name, model, inputs, names, outputs, destination, compare=True, validate=True):
    import onnx
    path = destination / f'{name}.onnx'
    model = model.eval()
    started = time.monotonic()
    print(f'Exporting {name}…', flush=True)
    with torch.inference_mode():
        reference = model(*inputs)
        torch.onnx.export(model, inputs, str(path), opset_version=17,
                          input_names=names, output_names=outputs, dynamo=False)
    onnx.checker.check_model(str(path))
    if not validate:
        return {'sha256': digest(path), 'bytes': path.stat().st_size, 'verified': False,
                'status': 'ONNX structure checked; runtime comparison pending'}
    import onnxruntime as ort
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(str(path), sess_options=options, providers=['CPUExecutionProvider'])
    feed = {key: value.numpy() for key, value in zip(names, inputs) if key in {i.name for i in session.get_inputs()}}
    actual = session.run(None, feed)
    expected = reference if isinstance(reference, tuple) else (reference,)
    errors = []
    for value, ref in zip(actual, expected):
        ref = ref.numpy()
        if value.shape != ref.shape or not np.isfinite(value).all():
            raise ValueError(f'{name}: invalid output {value.shape}, expected {ref.shape}')
        relative = float(np.sqrt(np.mean((value - ref)**2)) / max(1e-6, np.sqrt(np.mean(ref**2))))
        errors.append(relative)
        if compare and relative > .02:
            raise ValueError(f'{name}: ONNX numerical mismatch: {relative}')
    result = {'sha256': digest(path), 'bytes': path.stat().st_size, 'verified': True,
              'inputs': {i.name: i.shape for i in session.get_inputs()},
              'outputs': {i.name: i.shape for i in session.get_outputs()},
              'relativeErrors': errors, 'seconds': round(time.monotonic() - started, 2)}
    print(f'{name}: {result}', flush=True)
    del session, reference, actual
    gc.collect()
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--rvc-root', type=Path, required=True)
    parser.add_argument('--model-id', default='faf5a0e7bbfcec4493458b513b03db9b')
    parser.add_argument('--mdx-model', type=Path, required=True,
                        help='Verified UVR-MDX-NET-Voc_FT.onnx file')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--only', choices=['mdx', 'features', 'pitch', 'voice'])
    parser.add_argument('--export-only', action='store_true', help='Check ONNX structure only; never create a ready manifest')
    args = parser.parse_args()
    if len(args.model_id) != 32 or any(c not in '0123456789abcdef' for c in args.model_id):
        parser.error('Invalid model ID')
    root, output, mdx_source = args.rvc_root.resolve(), args.output.resolve(), args.mdx_model.resolve()
    output.mkdir(parents=True, exist_ok=True)
    torch.set_num_threads(4)
    # The fused native MHA has no legacy ONNX symbolic; export the equivalent explicit attention.
    torch.backends.mha.set_fastpath_enabled(False)
    torch.manual_seed(42)
    sys.path.insert(0, str(root / 'engine'))
    for relative, sha in RVC_ASSETS.items():
        if digest(root / relative) != sha:
            raise ValueError(f'Asset verification failed: {relative}')
    source = root / 'models' / args.model_id
    info = json.loads((source / 'model.json').read_text())
    if digest(source / 'model.pth') != info['sha256']:
        raise ValueError('Voice checkpoint hash mismatch')
    checkpoint = torch.load(source / 'model.pth', map_location='cpu', weights_only=True)
    if checkpoint.get('version') != 'v2' or not checkpoint.get('f0', 1):
        raise ValueError('Initial mobile graph requires standard RVC v2 with F0')
    sr = checkpoint['config'][-1]
    results = {}
    report_path = output / 'export-report.json'
    exporter_hash = digest(__file__)
    if report_path.is_file():
        previous = json.loads(report_path.read_text())
        if (previous.get('sourceHash') == info['sha256'] and previous.get('engineRevision') == ENGINE_REVISION
                and previous.get('exporterHash') == exporter_hash):
            results = previous.get('graphs', {})
    def record(name, result):
        results[name] = result
        report_path.write_text(json.dumps({'sourceHash': info['sha256'], 'engineRevision': ENGINE_REVISION, 'exporterHash': exporter_hash,
                                          'graphs': results}, indent=2))
    for name in ['mdx', 'features', 'pitch', 'voice']:
        if args.only and args.only != name:
            continue
        if name in results and results[name].get('verified') and (output / f'{name}.onnx').is_file() and digest(output / f'{name}.onnx') == results[name]['sha256']:
            print(f'Reusing verified {name}', flush=True)
            continue
        if name == 'mdx':
            if not mdx_source.is_file() or digest(mdx_source) != MDX_SHA256:
                raise ValueError('MDX-Net model hash mismatch')
            import onnx
            onnx.checker.check_model(str(mdx_source))
            import onnxruntime as ort
            session=ort.InferenceSession(str(mdx_source),providers=['CPUExecutionProvider'])
            if len(session.get_inputs())!=1 or len(session.get_outputs())!=1:
                raise ValueError('Unexpected MDX-Net I/O count')
            input_shape=session.get_inputs()[0].shape
            output_shape=session.get_outputs()[0].shape
            if list(input_shape[1:])!=MDX_SHAPE[1:] or list(output_shape[1:])!=MDX_SHAPE[1:]:
                raise ValueError(f'Unexpected MDX-Net shapes: {input_shape}, {output_shape}')
            target=output/'mdx.onnx'; shutil.copyfile(mdx_source,target)
            verified=not args.export_only
            if verified:
                values=session.run(None,{session.get_inputs()[0].name:np.zeros(MDX_SHAPE,dtype=np.float32)})[0]
                if list(values.shape)!=MDX_SHAPE or not np.isfinite(values).all():
                    raise ValueError('MDX-Net runtime output is invalid')
                del values
            result={'sha256':digest(target),'bytes':target.stat().st_size,'verified':verified,
                    'inputs':{session.get_inputs()[0].name:input_shape},
                    'outputs':{session.get_outputs()[0].name:output_shape}}
            del session
        elif name == 'features':
            from rvc.lib.utils import HubertModelWithFinalProj
            hubert = HubertModelWithFinalProj.from_pretrained(str(root / 'engine/rvc/models/embedders/contentvec'), local_files_only=True, attn_implementation='eager')
            model = Features(hubert, 'v2')
            result = export(name, model, (torch.randn(1, VOICE_INPUT) * .03,), ['audio'], ['features'], output, validate=not args.export_only)
            del hubert
        elif name == 'pitch':
            from rvc.lib.predictors.RMVPE import RMVPE0Predictor
            predictor = RMVPE0Predictor(str(root / 'engine/rvc/models/predictors/rmvpe.pt'), device='cpu')
            model = predictor.model
            predictor.mel_extractor.mel_basis.numpy().astype('<f4').tofile(output / 'mel.bin')
            result = export(name, model, (torch.randn(1, 128, 608),), ['mel'], ['salience'], output, validate=not args.export_only)
            del predictor
        else:
            from rvc.lib.algorithm.synthesizers import Synthesizer
            config = list(checkpoint['config'])
            if config[2] != 192:
                raise ValueError('Initial mobile graph requires 192 latent channels')
            config[-3] = checkpoint['weight']['emb_g.weight'].shape[0]
            synth = Synthesizer(*config, use_f0=True, text_enc_hidden_dim=768)
            del synth.enc_q
            incompatible = synth.load_state_dict(checkpoint['weight'], strict=False)
            if incompatible.missing_keys or any(not key.startswith('enc_q.') for key in incompatible.unexpected_keys):
                raise ValueError('Incompatible voice weights')
            from rvc.lib.algorithm.normalization import LayerNorm
            def static_norm(layer, x):
                y = x.transpose(1, -1)
                y = F.layer_norm(y, (int(layer.gamma.numel()),), layer.gamma, layer.beta, layer.eps)
                return y.transpose(1, -1)
            for layer in synth.modules():
                if isinstance(layer, LayerNorm):
                    layer.forward = types.MethodType(static_norm, layer)
            model = Voice(synth)
            result = export(name, model, (torch.randn(1, 600, 768) * .1,
                            torch.full((1, 600), 120, dtype=torch.int64), torch.full((1, 600), 220.),
                            torch.tensor([0], dtype=torch.int64), torch.randn(1, 192, 600), torch.randn(1, sr * 6, 1)),
                            ['features', 'coarse', 'pitch', 'speaker', 'latent_noise', 'source_noise'], ['audio'], output, validate=not args.export_only)
            del synth
        record(name, result)
        if name != 'mdx': del model
        gc.collect()
    if set(results) == {'mdx', 'features', 'pitch', 'voice'} and all(item.get('verified') for item in results.values()):
        from scipy.signal import butter, lfilter_zi
        b, a = butter(5, 48, btype='high', fs=16000)
        files = {f'{name}.onnx': {k: results[name][k] for k in ('sha256', 'bytes')} for name in results}
        files['mel.bin'] = {'sha256': digest(output / 'mel.bin'), 'bytes': (output / 'mel.bin').stat().st_size}
        manifest = {'schema': SCHEMA, 'name': info['name'], 'sourceHash': info['sha256'],
                    'engineRevision': ENGINE_REVISION, 'personalOnly': True, 'sampleRate': sr,
                    'inputSamples': SAMPLES, 'voiceInputSamples': VOICE_INPUT, 'featureFrames': 600,
                    'separator': {'architecture': 'MDX-Net', 'model': 'UVR-MDX-NET-Voc_FT',
                                  'nFft': 7680, 'hopLength': 1024, 'dimF': 3072, 'frames': 256,
                                  'chunkSamples': 261120, 'cropStart': (261120 - SAMPLES) // 2, 'compensate': 1.021},
                    'indexSupported': False,
                    'highpass': {'a': a.tolist(), 'b': b.tolist(), 'zi': lfilter_zi(b, a).tolist()},
                    'files': files, 'source': 'https://huggingface.co/kuwacom/RVC-Models',
                    'terms': 'https://zunko.jp/multimodal_dev/login.php'}
        (output / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
        print('Complete: ' + str(output / 'manifest.json'), flush=True)


if __name__ == '__main__':
    main()
