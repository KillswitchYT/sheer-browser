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
  // Resource timing lists what the page fetched however it was served: network, cache or its own service worker. For sound that a
  // page decodes itself from a stored copy there is no request and no player element, only this.
  const AUDIO = /\.(mp3|m4a|m4b|aac|ogg|oga|opus|wav|flac|weba)$/i;
  const MEDIA = /\.(mp3|m4a|m4b|aac|ogg|oga|opus|wav|flac|weba|mp4|m4v|webm|mkv|mov|m3u8|mpd)$/i;
  function fetched(e) {
    let url;
    try { url = new URL(e.name); } catch (x) { return; }
    if (!/^https?:$/.test(url.protocol) || !MEDIA.test(url.pathname) || e.responseStatus >= 400 || seen.has(e.name)) return;
    seen.add(e.name);
    // Only a whole answer to the page's own fetch says how big the file is; a player's request may be for a slice.
    const whole = e.responseStatus === 200 && e.initiatorType !== 'audio' && e.initiatorType !== 'video';
    browser.runtime.sendMessage({ type: 'media', url: e.name, audio: AUDIO.test(url.pathname), fetched: true,
      size: whole && e.decodedBodySize > 0 ? e.decodedBodySize : -1 }).catch(function () {});
  }
  try {
    new PerformanceObserver(function (list) { list.getEntries().forEach(fetched); }).observe({ type: 'resource', buffered: true });
  } catch (x) { /* no resource timing: the other two ways still work */ }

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
