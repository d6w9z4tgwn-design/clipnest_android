"""Compare the real Android Java DSP against PyTorch/SciPy, not a second Java implementation."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import time
import numpy as np
import torch
import torch.nn.functional as F
from scipy.signal import butter, filtfilt, lfilter_zi
import librosa

BASE=Path(__file__).resolve().parents[1]


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--report',type=Path)
    args=parser.parse_args()
    torch.set_num_threads(4)
    rng=np.random.default_rng(1234)
    classes=BASE/'.private/test-classes'
    classes.mkdir(parents=True,exist_ok=True)
    java=BASE/'app/src/main/java/jp/clipnest/android'
    subprocess.run(['javac','-d',str(classes),str(java/'AudioDsp.java'),str(java/'WaveFile.java'),str(BASE/'tests/DspCheck.java')],check=True)
    command=['java','-cp',str(classes),'jp.clipnest.android.DspCheck']
    subprocess.run(command,check=True)
    report={}
    with tempfile.TemporaryDirectory(prefix='clipnest-android-dsp-') as folder:
        root=Path(folder)
        def compare(name,data,reference,*extra,limit=1e-4):
            data.astype('<f4').tofile(root/'input.bin')
            started=time.monotonic()
            subprocess.run([*command,name,str(root/'input.bin'),str(root/'output.bin'),*map(str,extra)],check=True)
            seconds=time.monotonic()-started
            actual=np.fromfile(root/'output.bin',dtype='<f4').reshape(reference.shape)
            relative=float(np.sqrt(np.mean((actual-reference)**2))/max(1e-6,np.sqrt(np.mean(reference**2))))
            if not np.isfinite(actual).all() or relative>limit: raise AssertionError((name,relative))
            report[name]={'relativeRmsError':relative,'shape':list(actual.shape),'hostSeconds':seconds}
            print(name,report[name],flush=True)
        length,mdx_length,frames,n_fft,hop,bins=242550,261120,256,7680,1024,3072
        audio=rng.normal(0,.05,(2,length)).astype('float32')
        side=(mdx_length-length)//2
        wave=F.pad(torch.from_numpy(audio),(side,side),mode='reflect')
        spec=torch.stft(wave,n_fft,hop,window=torch.hann_window(n_fft),return_complex=True)
        packed=torch.view_as_real(spec[:,:bins]).permute(0,3,1,2).reshape(4,bins,frames)
        compare('mdx-spectrum',audio,packed.numpy(),limit=2e-4)
        full=F.pad(spec[:,:bins],(0,0,0,n_fft//2+1-bins))
        inverse=torch.istft(full,n_fft,hop,window=torch.hann_window(n_fft),length=mdx_length)[:,side:side+length]
        compare('mdx-inverse',packed.numpy(),inverse.numpy(),limit=2e-4)
        signal=rng.normal(0,.05,96320).astype('float32')
        bank=librosa.filters.mel(sr=16000,n_fft=1024,n_mels=128,fmin=30,fmax=8000,htk=True)
        bank.astype('<f4').tofile(root/'mel.bin')
        stft=torch.stft(torch.from_numpy(signal)[None],1024,160,window=torch.hann_window(1024),return_complex=True)
        mel=torch.log(torch.clamp(torch.from_numpy(bank)@stft.abs(),min=1e-5))
        reference=F.pad(mel,(0,608-mel.shape[-1]),mode='reflect').numpy()
        compare('mel',signal,reference,root/'mel.bin')
        b,a=butter(5,48,btype='high',fs=16000)
        (root/'filter.txt').write_text(' '.join(map(repr,[*b,*a,*lfilter_zi(b,a)])))
        compare('filter',signal,filtfilt(b,a,signal).astype('float32'),root/'filter.txt',limit=1e-4)
    if args.report: args.report.write_text(json.dumps(report,indent=2))
    print('All native DSP reference comparisons passed.',flush=True)


if __name__=='__main__':main()
