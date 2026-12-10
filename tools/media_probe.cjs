const {_android}=require('../.tools/browser/node_modules/playwright');
(async()=>{
  const device=(await _android.devices()).find(item=>item.serial()==='emulator-5560');
  if(!device) throw new Error('emulator missing');
  const page=await (await device.webView({pkg:'jp.clipnest.android.personal'})).page();
  try {
    const result=await page.evaluate(async()=>{
      const started=performance.now();
      const response=await fetch('/api/media/jNQXAC9IVRw?format=m4a',{headers:{Range:'bytes=0-65535'}});
      const bytes=await response.arrayBuffer();
      const type=response.headers.get('content-type');
      return {status:response.status,type,range:response.headers.get('content-range'),bytes:bytes.byteLength,
        body:type?.includes('json')?new TextDecoder().decode(bytes).slice(0,1200):'',elapsed:Math.round(performance.now()-started)};
    });
    console.log(JSON.stringify(result));
  } finally { await device.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
