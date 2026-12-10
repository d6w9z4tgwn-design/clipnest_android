const fs = require('node:fs');
const assert = require('node:assert/strict');

if (!global.CustomEvent) global.CustomEvent = class extends Event {
  constructor(type, options = {}) { super(type); this.detail = options.detail; }
};

class Parameter {
  constructor(value = 0) { this.value = value; }
  setValueAtTime(value) { this.value = value; }
  linearRampToValueAtTime(value) { this.value = value; }
  cancelScheduledValues() {}
}
class Node {
  constructor() { this.gain = new Parameter(); this.playbackRate = new Parameter(1); }
  connect() {} disconnect() {} start() {} stop() {}
}
class Audio extends EventTarget {
  constructor() {
    super(); Object.assign(this, { paused: false, seeking: false, muted: false, readyState: 4,
      currentTime: 6, duration: 100, playbackRate: 1, preservesPitch: true, volume: 1 });
  }
  pause() { this.paused = true; }
  async play() { this.paused = false; }
}

(async () => {
  const source = fs.readFileSync('mobile/build/generated/clipnestPython/static/core/rvc_playback.js', 'utf8');
  const { RVCPlayback } = await import(`data:text/javascript;base64,${Buffer.from(source).toString('base64')}`);
  const ac = { currentTime: 1, createGain: () => new Node(), createBufferSource: () => new Node(), resume: async () => {} };
  const audio = new Audio(), events = new EventTarget();
  const ctx = { audio, events, audioEngine: { ensure: () => ac, registerEffect: () => () => {}, resume: async () => {} },
    onCleanup: () => {}, getCurrentVideo: () => ({ duration: 100 }) };
  const correction = new Node(); correction.output = new Node();
  correction.parameters = new Map([['sourceRate', new Parameter(1)]]);
  correction.port = { postMessage() {}, close() {} };
  let finish;
  const playback = new RVCPlayback(ctx, correction, () => new Promise(resolve => { finish = resolve; }), () => {});
  playback.active = true; playback.input.gain.value = 0; playback.tick();
  assert.equal(audio.paused, false); assert.equal(playback.originalFallback, true); assert.equal(playback.input.gain.value, 1);
  finish({ voice: { duration: 5.5 }, background: { duration: 5.5 }, duration: 5.5 });
  await new Promise(resolve => setTimeout(resolve, 0));
  assert.equal(playback.originalFallback, false); assert.equal(playback.input.gain.value, 0); assert.equal(playback.scheduled.size, 1);
  clearInterval(playback.timer);
  console.log('PASS: late RVC chunk keeps original playing and switches back to RVC');

  const startupAudio = new Audio(); startupAudio.currentTime = 0;
  const startupCtx = { ...ctx, audio: startupAudio };
  const waiting = new Map(), requested = [], completed = [];
  const startup = new RVCPlayback(startupCtx, correction, (start) => {
    requested.push(start);
    return new Promise(resolve => waiting.set(start, () => {
      completed.push(start);
      resolve({ voice: { duration: 5.5 }, background: { duration: 5.5 }, duration: 5.5 });
    }));
  }, () => {});
  const started = startup.start(4);
  await new Promise(resolve => setTimeout(resolve, 0));
  assert.deepEqual(requested, [0, 5.5]);
  waiting.get(0)(); waiting.get(5.5)();
  await new Promise(resolve => setTimeout(resolve, 0));
  assert.deepEqual(requested, [0, 5.5, 11, 16.5]);
  assert.equal(startupAudio.paused, true);
  waiting.get(11)(); waiting.get(16.5)();
  await started;
  assert.deepEqual(completed, [0, 5.5, 11, 16.5]);
  assert.equal(startupAudio.paused, false);
  assert.deepEqual(requested.slice(4), [22, 27.5]);
  clearInterval(startup.timer);
  console.log('PASS: stable startup prepares 22 seconds in two-job batches before playback');
})().catch(error => { console.error(error); process.exitCode = 1; });
