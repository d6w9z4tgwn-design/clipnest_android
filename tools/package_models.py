"""Create a flat, verified private model pack; never includes source pickle/index files."""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile

FILES={'manifest.json','mdx.onnx','features.onnx','pitch.onnx','voice.onnx','mel.bin'}


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('directory',type=Path)
    parser.add_argument('output',type=Path)
    args=parser.parse_args()
    manifest=json.loads((args.directory/'manifest.json').read_text())
    if (manifest.get('schema')!=2 or manifest.get('separator',{}).get('architecture')!='MDX-Net'
            or set(manifest['files'])!=FILES-{'manifest.json'}):raise ValueError('Invalid manifest')
    for name,entry in manifest['files'].items():
        file=args.directory/name
        with file.open('rb')as stream:sha=hashlib.file_digest(stream,'sha256').hexdigest()
        if sha!=entry['sha256'] or file.stat().st_size!=entry['bytes']:raise ValueError('Hash mismatch: '+name)
    if args.output.exists():raise FileExistsError('Choose a new output path; existing pack was not overwritten')
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with zipfile.ZipFile(args.output,'x',compression=zipfile.ZIP_STORED)as archive:
        for name in sorted(FILES):archive.write(args.directory/name,name)
    print(args.output)


if __name__=='__main__':main()
