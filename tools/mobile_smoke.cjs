// Live checks against the isolated Android emulator, not the user's phone/library.
const {_android}=require('../.tools/browser/node_modules/playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
(async()=>{
  const device=(await _android.devices()).find(d=>d.serial()==='emulator-5560');
  assert.ok(device,'Test emulator is not connected');
  const page=await (await device.webView({pkg:'jp.clipnest.android.personal'})).page();
  page.setDefaultTimeout(20000);
  const errors=[],jobs=new Map();
  page.on('pageerror',error=>{errors.push(error.message);console.log('JS ERROR',error.message);});
  page.on('requestfailed',request=>console.log('NETWORK',new URL(request.url()).hostname,request.failure()?.errorText));
  page.on('response',async response=>{
    try{
      const path=new URL(response.url()).pathname;
      if(path.startsWith('/api/media/')&&response.status()>=400)console.log('MEDIA HTTP',response.status(),(await response.text()).slice(0,600));
      if(path==='/api/rvc/job'){
        const job=await response.json();
        if(job.state==='done'&&!jobs.has(job.jobId)){jobs.set(job.jobId,job);console.log('RVC CHUNK',JSON.stringify(job));}
      }
    }catch{}
  });
  try{
    const status=await page.evaluate(()=>fetch('/api/status').then(r=>r.json()));
    assert.equal(status.ytDlp.available,true);console.log('ENGINE',status.ytDlp.currentVersion);
    await page.locator('#searchInput').fill('https://www.youtube.com/watch?v=jNQXAC9IVRw');
    await page.locator('#searchForm button').click();
    await page.waitForFunction(()=>document.querySelector('#content').getAttribute('aria-busy')!=='true',null,{timeout:120000});
    assert.ok(await page.locator('.card').count(),await page.locator('#message').innerText());
    console.log('SEARCH',await page.locator('.card').count());
    await page.locator('.card-media').first().click();
    await page.waitForFunction(()=>document.querySelector('#audio').currentTime>.5,null,{timeout:120000});
    console.log('PLAYBACK',await page.locator('#audio').evaluate(a=>({time:a.currentTime,duration:a.duration,ready:a.readyState})));
    if(await page.locator('#autoplayButton').getAttribute('aria-pressed')==='true')await page.locator('#autoplayButton').evaluate(b=>b.click());
    await page.locator('#modulesButton').click();
    const row=page.locator('.module-manager-row').filter({has:page.locator('strong',{hasText:'RVC 声変換'})});
    await row.locator('input[type=checkbox]').check();
    await page.waitForFunction(()=>localStorage.getItem('clipnest.module.rvc-conversion.enabled')==='true',null,{timeout:60000});
    await page.locator('#modulesDialog').evaluate(d=>d.close());
    await page.locator('#playerSettingsToggle').click();
    await page.getByRole('button',{name:'RVC 声変換',exact:true}).click();
    const dialog=page.getByRole('dialog',{name:'RVC 声変換',exact:true});
    await dialog.getByRole('button',{name:'声を変えて再生',exact:true}).click();
    console.log('RVC STARTED');
    const deadline=Date.now()+240000;
    while(jobs.size<2&&Date.now()<deadline){
      await new Promise(resolve=>setTimeout(resolve,1000));
      const error=await dialog.locator('[role=status]').innerText();
      if(/失敗|見つかりません|確認してください|実行できません/.test(error))throw new Error(error);
    }
    assert.ok(jobs.size>=2,'Two consecutive voice-converted chunks were not completed');
    await page.screenshot({path:'.private/mobile-rvc.png'});
    await dialog.getByRole('button',{name:'原音に戻す',exact:true}).click();
    await dialog.evaluate(d=>d.close());
    await page.locator('#audio').evaluate(a=>a.pause());
    await page.locator('#seek').fill('500');
    await page.waitForFunction(()=>{const a=document.querySelector('#audio');return !a.seeking&&!a.muted&&a.currentTime>5;},{},{timeout:30000});
    console.log('SEEK',await page.locator('#audio').evaluate(a=>({time:a.currentTime,duration:a.duration})));
    assert.deepEqual(errors,[]);
    const report={date:new Date().toISOString(),engine:status.ytDlp.currentVersion,jobs:[...jobs.values()],jsErrors:errors};
    fs.writeFileSync('.private/mobile-smoke-report.json',JSON.stringify(report,null,2));
    console.log('PASS: live search, media, two RVC chunks, seek');
  }finally{
    await page.screenshot({path:'.private/mobile-last.png'}).catch(()=>{});
    await device.close();
  }
})().catch(error=>{console.error(error);process.exitCode=1;});
