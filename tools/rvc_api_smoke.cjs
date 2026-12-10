// End-to-end Android RVC check through the authenticated in-app HTTP API.
const {_android}=require('../.tools/browser/node_modules/playwright');
const assert=require('node:assert/strict');

(async()=>{
  const device=(await _android.devices()).find(item=>item.serial()==='emulator-5560');
  assert.ok(device,'Test emulator is not connected');
  const page=await (await device.webView({pkg:'jp.clipnest.android.personal'})).page();
  page.setDefaultTimeout(30000);
  try {
    const status=await page.evaluate(()=>fetch('/api/rvc/status').then(async response=>({code:response.status,data:await response.json()})));
    assert.equal(status.code,200);
    assert.equal(status.data.available,true,status.data.message);
    const modelId=status.data.models[0].id;
    console.log('MODEL',status.data.models[0].name,modelId);
    const completed=[];
    for(const start of [0,4]) {
      let job=await page.evaluate(async ({modelId,start})=>{
        const response=await fetch('/api/rvc/start',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({
          videoId:'jNQXAC9IVRw',modelId,start,seconds:4,pitch:0,indexRate:0,device:'cpu'
        })});
        return {code:response.status,data:await response.json()};
      },{modelId,start});
      assert.equal(job.code,200,JSON.stringify(job.data));
      const deadline=Date.now()+12*60*1000;
      while(job.data.state==='running'&&Date.now()<deadline) {
        await new Promise(resolve=>setTimeout(resolve,1000));
        job.data=await page.evaluate(id=>fetch('/api/rvc/job?jobId='+id).then(response=>response.json()),job.data.jobId);
      }
      assert.equal(job.data.state,'done',JSON.stringify(job.data));
      for(const stem of ['voice','background']) {
        const audio=await page.evaluate(async ({id,stem})=>{
          const response=await fetch(`/api/rvc/audio?jobId=${id}&stem=${stem}`);
          return {code:response.status,type:response.headers.get('content-type'),bytes:(await response.arrayBuffer()).byteLength};
        },{id:job.data.jobId,stem});
        assert.equal(audio.code,200); assert.match(audio.type,/audio\/wav/); assert.ok(audio.bytes>100000,JSON.stringify(audio));
      }
      completed.push(job.data);
      console.log('CHUNK',start,JSON.stringify(job.data));
    }
    assert.equal(completed[1].modelsReused,true);
    console.log('PASS: two real 5.5-second Android RVC chunks');
  } finally { await device.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
