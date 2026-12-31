// What the page's own players are playing. The network alone misses it: Gecko hands a second player for the same address what it
// already holds, so after a reload there can be no request at all for background.js to see.
(function () {
  const seen = new Set();
  function report(el) {
    const url = el.currentSrc || el.src;
    if (!url || !/^https?:/.test(url) || seen.has(url)) return;
    seen.add(url);
    browser.runtime.sendMessage({ type: 'media', url: url, audio: el.localName === 'audio' }).catch(function () {});
  }
  function heard(e) {
    const el = e.target;
    if (el && (el.localName === 'audio' || el.localName === 'video')) report(el);
  }
  document.addEventListener('loadedmetadata', heard, true);
  document.addEventListener('play', heard, true);

  // new Audio(url).play() never joins the page, so none of its events reach the document: listen in on play() itself.
  const page = window.wrappedJSObject;
  if (!page || !page.HTMLMediaElement || typeof exportFunction !== 'function') return;
  const proto = page.HTMLMediaElement.prototype;
  const play = proto.play;
  exportFunction(function () {
    try {
      if (!this.isConnected) {
        report(this);
        this.addEventListener('loadedmetadata', heard, { once: true });
      }
    } catch (e) { /* the page's play() must work whatever happens here */ }
    return play.call(this);
  }, proto, { defineAs: 'play' });
})();
