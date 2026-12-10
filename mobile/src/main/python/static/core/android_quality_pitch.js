// Android WebView-safe pitch/tempo node. The desktop Signalsmith WASM worklet
// is too large to initialise reliably in the WebView audio render process.
// This uses ClipNest's bounded WSOLA/Lanczos processor and has a true bypass
// at 1x/0 semitones, so enabling RVC cannot degrade normal playback.
export async function createQualityPitch(ac, engine) {
  const input = ac.createGain(), output = ac.createGain();
  let processor;
  try {
    await Promise.race([
      engine.loadWorklet('/core/pitch_processor.js'),
      new Promise((_, reject) => setTimeout(() => reject(new Error('AudioWorklet timeout')), 5000)),
    ]);
    processor = new AudioWorkletNode(ac, 'clipnest-pitch', {
      outputChannelCount: [2], channelCount: 2, channelCountMode: 'explicit',
    });
    input.connect(processor); processor.connect(output);
    processor.addEventListener('processorerror', () => input.dispatchEvent(new Event('processorerror')));
    input.parameters = processor.parameters;
  } catch {
    input.connect(output);
    input.degraded = true;
    input.parameters = new Map([
      ['semitones', { setValueAtTime() {} }],
      ['sourceRate', { setValueAtTime() {} }],
    ]);
  }
  input.output = output;
  input.latency = processor ? 0.016 : 0;
  input.setMode = () => processor?.port.postMessage('reset');
  let closed = false;
  input.port = {
    postMessage(action) {
      if (closed) return;
      processor?.port.postMessage(action);
      if (action === 'stop') {
        closed = true;
        try { input.disconnect(); } catch {}
        try { processor?.disconnect(); } catch {}
        try { output.disconnect(); } catch {}
      }
    },
    close() { processor?.port.close(); },
  };
  return input;
}
