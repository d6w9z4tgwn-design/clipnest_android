// RVC already produces the target pitch. At normal speed its playback path is
// a transparent gain node and must not depend on a WebView AudioWorklet.
export async function createQualityPitch(ac) {
  const input=ac.createGain(), output=ac.createGain();
  input.connect(output);
  let sourceRate=1, closed=false;
  const update=()=>{
    // RVCPlayback keeps the media clock authoritative. Non-1 values are
    // retained for diagnostics; the module stops on rate changes on Android.
    input.datasetSourceRate=sourceRate;
  };
  input.parameters=new Map([
    ['semitones',{setValueAtTime(){}}],
    ['sourceRate',{setValueAtTime(value){sourceRate=Number(value)||1;update();}}],
  ]);
  input.output=output;
  input.latency=0;
  input.setMode=()=>{};
  input.port={
    postMessage(action){
      if(action==='stop'&&!closed){closed=true;try{input.disconnect();}catch{}try{output.disconnect();}catch{}}
    },
    close(){},
  };
  return input;
}
