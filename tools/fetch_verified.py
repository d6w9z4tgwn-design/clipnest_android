"""Resumable-by-part HTTPS download with a pinned SHA-256, for build tools only."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import math
from pathlib import Path
import shutil
import urllib.request


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('url')
    parser.add_argument('sha256')
    parser.add_argument('output',type=Path)
    parser.add_argument('--size',type=int,required=True)
    args=parser.parse_args()
    if not args.url.startswith('https://') or len(args.sha256)!=64 or not 0<args.size<2*1024**3:
        parser.error('HTTPS, SHA-256 and bounded size are required')
    def sha(path):
        with path.open('rb')as f:return hashlib.file_digest(f,'sha256').hexdigest()
    if args.output.exists() and sha(args.output)==args.sha256:
        print('Already verified',args.output);return
    args.output.parent.mkdir(parents=True,exist_ok=True)
    parts=args.output.parent/(args.output.name+'.parts');parts.mkdir(exist_ok=True)
    size=4*1024*1024
    def get(i):
        first=i*size;last=min(args.size,first+size)-1
        target=parts/str(i);temp=parts/(str(i)+'.partial')
        if target.exists()and target.stat().st_size==last-first+1:return
        for attempt in range(3):
            try:
                written=temp.stat().st_size if temp.exists()else 0
                if written>last-first+1:raise ValueError('Oversized partial file')
                if written==last-first+1:
                    temp.replace(target);return
                resume=first+written
                request=urllib.request.Request(args.url,headers={'Range':f'bytes={resume}-{last}'})
                with urllib.request.urlopen(request,timeout=120)as response,temp.open('ab')as output:
                    if response.status!=206 or not response.headers.get('Content-Range','').startswith(f'bytes {resume}-{last}/'):
                        raise ValueError('Server did not honor bounded range')
                    total=written
                    while chunk:=response.read(65536):
                        total+=len(chunk)
                        if total>last-first+1:raise ValueError('Oversized part')
                        output.write(chunk)
                if total!=last-first+1:raise ValueError('Truncated part')
                temp.replace(target)
                print(f'{i+1}/{math.ceil(args.size/size)} parts',flush=True)
                return
            except Exception:
                if attempt==2:raise
    with ThreadPoolExecutor(max_workers=6)as pool:
        list(pool.map(get,range(math.ceil(args.size/size))))
    assembled=args.output.parent/(args.output.name+'.assembled')
    with assembled.open('wb')as output:
        for i in range(math.ceil(args.size/size)):
            with (parts/str(i)).open('rb')as source:shutil.copyfileobj(source,output)
    if sha(assembled)!=args.sha256:raise ValueError('SHA-256 mismatch; original destination was not changed')
    assembled.replace(args.output)
    print('Verified',args.output,flush=True)


if __name__=='__main__':main()
