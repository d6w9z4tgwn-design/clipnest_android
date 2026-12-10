// Android-only presentation; all search/library/player modules are the existing ClipNest code.
document.documentElement.classList.add('clipnest-android');
// WebView does not save blob: downloads itself. Hand JSON exports to Android's document picker.
document.addEventListener('click', async event => {
  const link = event.target.closest?.('a[download]');
  if (!link || !link.href.startsWith('blob:')) return;
  event.preventDefault();
  try {
    const content = await fetch(link.href).then(response => response.text());
    const response = await fetch('/api/android/export', { method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({content}) });
    const result = await response.json();
    if (!response.ok) throw new Error(result.error?.message || '保存できませんでした。');
    window.location.href = result.url;
  } catch (error) { alert(error.message); }
}, true);
const ready = () => {
  const brand = document.querySelector('.brand small');
  if (brand) brand.textContent = 'ANDROID';
  const hints = document.querySelector('.library-entry > span');
  if (hints) hints.textContent = 'PC不要 · この端末に保存';
  // A native file picker is used for trusted ONNX packs, not desktop Python/pickle import.
  const settings = document.querySelector('#settingsDialog');
  if (settings) {
    const info = document.createElement('p'); info.className = 'module-note';
    info.textContent = 'Android版：検索・取得はYouTubeへ接続し、ライブラリとRVC処理は端末内で管理します。現在は画面を離れると再生・変換を停止します。VOICEVOXエンジン・Whisperは未搭載です。';
    settings.append(info);
  }
};
if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', ready, { once:true }); else ready();
