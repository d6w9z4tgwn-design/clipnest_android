const {_android}=require('../.tools/browser/node_modules/playwright');
const assert=require('node:assert/strict');
(async()=>{
  const device=(await _android.devices()).find(item=>item.serial()==='emulator-5560');
  assert.ok(device,'Test emulator is not connected');
  const page=await (await device.webView({pkg:'jp.clipnest.android.personal'})).page();
  page.setDefaultTimeout(45000); const errors=[];
  page.on('pageerror',error=>errors.push(error.message));
  try {
    await page.locator('#modulesButton').click();
    const row=page.locator('.module-manager-row').filter({has:page.locator('strong',{hasText:'Pitch / Tempo Control'})});
    const toggle=row.locator('input[type=checkbox]');
    if(!(await toggle.isChecked())) await toggle.check();
    await page.waitForFunction(()=>localStorage.getItem('clipnest.module.pitch-tempo.enabled')==='true');
    await row.getByRole('button',{name:'Pitch / Tempo Controlの設定を開く',exact:true}).click();
    const dialog=page.getByRole('dialog',{name:'Pitch / Tempo Control',exact:true});
    assert.ok(await dialog.isVisible());
    const ranges=dialog.locator('input[type=range]');
    const degraded=await ranges.nth(0).isDisabled();
    if(!degraded) await ranges.nth(0).fill('3');
    await ranges.nth(1).fill('0.8');
    await page.waitForTimeout(1500);
    const state=await page.locator('#audio').evaluate(audio=>({rate:audio.playbackRate,preservesPitch:audio.preservesPitch,currentTime:audio.currentTime}));
    assert.equal(state.rate,0.8); assert.equal(state.preservesPitch,degraded);
    assert.deepEqual(errors,[]);
    console.log(degraded?'PASS: Android native pitch-preserving 0.8x fallback':'PASS: Android pitch + independent 0.8x tempo',JSON.stringify(state));
  } finally { await device.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
