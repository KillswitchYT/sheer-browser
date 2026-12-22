'use strict';

// Reads a QR code with the camera. The picture is looked at in this page only (jsQR, no network), and nothing is opened by itself:
// the text of the code is shown first, and a web address opens only when you press Open.

(function () {
  const v = document.getElementById('v');
  const c = document.getElementById('c');
  const ctx = c.getContext('2d', { willReadFrequently: true });
  const msg = document.getElementById('msg');
  const result = document.getElementById('result');
  const textBox = document.getElementById('text');
  const openBtn = document.getElementById('open');
  let stream = null;
  let running = false;
  let current = '';

  function stop() {
    running = false;
    if (stream) { stream.getTracks().forEach(function (t) { t.stop(); }); stream = null; }
    v.srcObject = null;
  }

  function found(text) {
    stop();
    current = text;
    textBox.textContent = text;
    openBtn.hidden = !/^https?:\/\//i.test(text);
    result.hidden = false;
    msg.hidden = true;
    try { if (navigator.vibrate) navigator.vibrate(40); } catch (e) { /* no vibration */ }
  }

  function tick() {
    if (!running) return;
    if (v.readyState >= 2 && v.videoWidth) {
      const w = Math.min(480, v.videoWidth);
      const h = Math.round(v.videoHeight * (w / v.videoWidth));
      c.width = w;
      c.height = h;
      ctx.drawImage(v, 0, 0, w, h);
      const img = ctx.getImageData(0, 0, w, h);
      const code = jsQR(img.data, w, h, { inversionAttempts: 'dontInvert' });
      if (code && code.data) { found(code.data); return; }
    }
    setTimeout(function () { requestAnimationFrame(tick); }, 80); // about twelve looks a second is plenty
  }

  async function start() {
    result.hidden = true;
    msg.hidden = false;
    msg.textContent = 'Point the camera at a QR code.';
    try {
      stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' } }, audio: false });
    } catch (e) {
      msg.textContent = 'The camera is not available. Allow it when Sheer asks, then open this again.';
      return;
    }
    v.srcObject = stream;
    try { await v.play(); } catch (e) { /* the browser starts it when it can */ }
    running = true;
    requestAnimationFrame(tick);
  }

  openBtn.addEventListener('click', function () { if (/^https?:\/\//i.test(current)) location.href = current; });
  document.getElementById('copy').addEventListener('click', function () {
    navigator.clipboard.writeText(current).then(function () { document.getElementById('copy').textContent = 'Copied'; }).catch(function () { /* not allowed */ });
  });
  document.getElementById('again').addEventListener('click', function () { document.getElementById('copy').textContent = 'Copy'; start(); });
  // The camera is let go as soon as the page is not on screen.
  document.addEventListener('visibilitychange', function () { if (document.hidden) stop(); else if (result.hidden) start(); });
  window.addEventListener('pagehide', stop);

  start();
})();
